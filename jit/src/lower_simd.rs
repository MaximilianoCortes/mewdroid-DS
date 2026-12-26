// MewDroid Duo, Copyright (C) 2026 espi0207 <https://github.com/espi0207/mewdroid-duo>
// SPDX-License-Identifier: GPL-3.0-or-later
//! SSE instructions that work on several lanes, each as one or a few NEON instructions. Before, these went a lane at a time:
//! `packuswb` was over a hundred ARM64 instructions, and the image scaler of the game spent a third of the loading there.
//! `packed_instructions_match_the_processor` (difftest.rs) runs every one of them against a real x86-64 processor.

#![allow(deprecated)]

use crate::lower::{mf_xmm, xmm_index, Lowerer, XmmLazy};
use cranelift_codegen::ir::condcodes::{FloatCC, IntCC};
use cranelift_codegen::ir::types::{self, Type};
use cranelift_codegen::ir::{InstBuilder, Value};
use iced_x86::{Instruction, Mnemonic, OpKind};

/// The bytes of lane `i` (of `sz` bytes) of two vectors side by side, for `shuffle`.
fn lanes(sz: usize, pick: &[usize]) -> [u8; 16] {
    core::array::from_fn(|k| (pick[k / sz] * sz + k % sz) as u8)
}

impl<'a, 'b> Lowerer<'a, 'b> {
    fn vcast(&mut self, v: Value, ty: Type) -> Value {
        if self.b.func.dfg.value_type(v) == ty { v } else { self.b.ins().bitcast(ty, Self::le(), v) }
    }

    fn vzero(&mut self) -> Value {
        let z = self.b.ins().iconst(types::I8, 0);
        self.b.ins().splat(types::I8X16, z)
    }

    /// Bytes picked from `a` (0-15) and `b` (16-31).
    fn vpick(&mut self, a: Value, b: Value, mut mask: [u8; 16]) -> Value {
        let (a, b) = (self.vcast(a, types::I8X16), self.vcast(b, types::I8X16));
        if a == b {
            mask = mask.map(|k| k & 15);        // the backend knows more patterns of one vector
        }
        let imm = self.b.func.dfg.immediates.push(mask.to_vec().into());
        self.b.ins().shuffle(a, b, imm)
    }

    fn vdst(&mut self, ins: &Instruction, v: Value) {
        let off = Self::xmm_offset(xmm_index(ins.op0_register()).unwrap());
        self.cstore(mf_xmm(), v, off);
    }

    /// An operand of which only the low 8, 4 or 2 bytes count: from memory no more than those are read.
    fn vlow(&mut self, ins: &Instruction, op: u32, bytes: u32, ty: Type) -> Value {
        if ins.op_kind(op) == OpKind::Register {
            return self.load_xmm_v128(ins, op, ty);
        }
        let a = self.effective_addr(ins);
        let raw = self.mem_load(a, bytes);
        let (sty, vty) = match bytes {
            8 => (types::I64, types::I64X2),
            4 => (types::I32, types::I32X4),
            _ => (types::I16, types::I16X8),
        };
        let s = if sty == types::I64 { raw } else { self.b.ins().ireduce(sty, raw) };
        let v = self.b.ins().scalar_to_vector(vty, s);
        self.vcast(v, ty)
    }

    /// The scalar of a register that is known to hold it and zeros, when it is a `ty`.
    fn vscalar(&mut self, ins: &Instruction, ty: Type) -> Option<Value> {
        if ins.op1_kind() != OpKind::Register {
            return None;
        }
        match self.xlazy[xmm_index(ins.op1_register())?] {
            XmmLazy::Zext(v) if self.b.func.dfg.value_type(v) == ty => Some(v),
            _ => None,
        }
    }

    /// `None`: not one of these.
    pub(crate) fn lower_simd(&mut self, ins: &Instruction) -> Option<()> {
        use Mnemonic::*;
        use types::{F32, F32X4, F64, F64X2, I16X8, I32, I32X4, I64, I64X2, I8, I8X16};
        let m = ins.mnemonic();
        let imm = || ins.immediate8() as usize;
        let r = match m {
            // ---- lanes that change place
            Shufps | Shufpd => {
                let (a, b) = (self.load_xmm_v128(ins, 0, I8X16), self.load_xmm_v128(ins, 1, I8X16));
                let i = imm();
                let mask = if m == Shufps {
                    lanes(4, &[i & 3, i >> 2 & 3, 4 + (i >> 4 & 3), 4 + (i >> 6 & 3)])
                } else {
                    lanes(8, &[i & 1, 2 + (i >> 1 & 1)])
                };
                self.vpick(a, b, mask)
            }
            Pshufd | Pshuflw | Pshufhw => {
                let a = self.load_xmm_v128(ins, 1, I8X16);
                let i = imm();
                let s = |k: usize| i >> (2 * k) & 3;
                let mask = match m {
                    Pshufd => lanes(4, &[s(0), s(1), s(2), s(3)]),
                    Pshuflw => lanes(2, &[s(0), s(1), s(2), s(3), 4, 5, 6, 7]),
                    _ => lanes(2, &[0, 1, 2, 3, 4 + s(0), 4 + s(1), 4 + s(2), 4 + s(3)]),
                };
                self.vpick(a, a, mask)
            }
            Unpcklps | Unpckhps | Unpcklpd | Unpckhpd | Punpcklbw | Punpckhbw | Punpcklwd | Punpckhwd | Punpckldq | Punpckhdq
            | Punpcklqdq | Punpckhqdq | Movlhps => {
                let (sz, hi) = match m {
                    Punpcklbw => (1, false),
                    Punpckhbw => (1, true),
                    Punpcklwd => (2, false),
                    Punpckhwd => (2, true),
                    Punpckldq | Unpcklps => (4, false),
                    Punpckhdq | Unpckhps => (4, true),
                    Punpcklqdq | Unpcklpd | Movlhps => (8, false),
                    _ => (8, true),
                };
                let (a, b) = (self.load_xmm_v128(ins, 0, I8X16), self.load_xmm_v128(ins, 1, I8X16));
                let n = 16 / sz;
                let pick: Vec<usize> = (0..n).map(|k| k / 2 + if hi { n / 2 } else { 0 } + (k % 2) * n).collect();
                self.vpick(a, b, lanes(sz, &pick))
            }
            Movhlps => {
                let (a, b) = (self.load_xmm_v128(ins, 0, I8X16), self.load_xmm_v128(ins, 1, I8X16));
                self.vpick(b, a, lanes(8, &[1, 3]))
            }
            Psrldq | Pslldq => {
                let a = self.load_xmm_v128(ins, 0, I8X16);
                let z = self.vzero();
                let n = imm().min(16) as u8;
                if m == Psrldq {
                    self.vpick(a, z, core::array::from_fn(|k| k as u8 + n))
                } else {
                    self.vpick(z, a, core::array::from_fn(|k| k as u8 + 16 - n))
                }
            }
            Palignr => {
                let (a, b) = (self.load_xmm_v128(ins, 0, I8X16), self.load_xmm_v128(ins, 1, I8X16));
                let n = imm();
                if n <= 16 {
                    self.vpick(b, a, core::array::from_fn(|k| (k + n) as u8))
                } else {
                    let z = self.vzero();
                    let n = n.min(32) - 16;
                    self.vpick(a, z, core::array::from_fn(|k| (k + n) as u8))
                }
            }
            Pshufb => {
                let (a, c) = (self.load_xmm_v128(ins, 0, I8X16), self.load_xmm_v128(ins, 1, I8X16));
                // out of range is 0 for swizzle: that is what bit 7 asks for, bits 4 to 6 do not count
                let k = self.b.ins().iconst(I8, 0x8f);
                let k = self.b.ins().splat(I8X16, k);
                let c = self.b.ins().band(c, k);
                self.b.ins().swizzle(a, c)
            }

            // ---- narrower and wider
            Packsswb | Packuswb | Packssdw | Packusdw => {
                let ty = if matches!(m, Packsswb | Packuswb) { I16X8 } else { I32X4 };
                let (a, b) = (self.load_xmm_v128(ins, 0, ty), self.load_xmm_v128(ins, 1, ty));
                if matches!(m, Packsswb | Packssdw) { self.b.ins().snarrow(a, b) } else { self.b.ins().unarrow(a, b) }
            }
            Pmovzxbw | Pmovzxwd | Pmovzxdq | Pmovsxbw | Pmovsxwd | Pmovsxdq | Pmovzxbd | Pmovzxwq | Pmovsxbd | Pmovsxwq | Pmovzxbq | Pmovsxbq => {
                let (from, bytes, steps) = match m {
                    Pmovzxbw | Pmovsxbw => (I8X16, 8, 1),
                    Pmovzxwd | Pmovsxwd => (I16X8, 8, 1),
                    Pmovzxdq | Pmovsxdq => (I32X4, 8, 1),
                    Pmovzxbd | Pmovsxbd => (I8X16, 4, 2),
                    Pmovzxwq | Pmovsxwq => (I16X8, 4, 2),
                    _ => (I8X16, 2, 3),
                };
                let signed = matches!(m, Pmovsxbw | Pmovsxwd | Pmovsxdq | Pmovsxbd | Pmovsxwq | Pmovsxbq);
                let mut v = self.vlow(ins, 1, bytes, from);
                for _ in 0..steps {
                    v = if signed { self.b.ins().swiden_low(v) } else { self.b.ins().uwiden_low(v) };
                }
                v
            }

            // ---- whole numbers
            Pmullw | Pmulld => {
                let ty = if m == Pmullw { I16X8 } else { I32X4 };
                let (a, b) = (self.load_xmm_v128(ins, 0, ty), self.load_xmm_v128(ins, 1, ty));
                self.b.ins().imul(a, b)
            }
            Pmulhw | Pmulhuw | Pmaddwd => {
                let (a, b) = (self.load_xmm_v128(ins, 0, I16X8), self.load_xmm_v128(ins, 1, I16X8));
                let w = if m == Pmulhuw {
                    [self.b.ins().uwiden_low(a), self.b.ins().uwiden_low(b), self.b.ins().uwiden_high(a), self.b.ins().uwiden_high(b)]
                } else {
                    [self.b.ins().swiden_low(a), self.b.ins().swiden_low(b), self.b.ins().swiden_high(a), self.b.ins().swiden_high(b)]
                };
                let (lo, hi) = (self.b.ins().imul(w[0], w[1]), self.b.ins().imul(w[2], w[3]));
                if m == Pmaddwd {
                    self.b.ins().iadd_pairwise(lo, hi)
                } else {
                    self.vpick(lo, hi, lanes(2, &[1, 3, 5, 7, 9, 11, 13, 15]))
                }
            }
            Pmuludq | Pmuldq => {
                let (a, b) = (self.load_xmm_v128(ins, 0, I32X4), self.load_xmm_v128(ins, 1, I32X4));
                let even = lanes(4, &[0, 2, 4, 6]);
                let (a, b) = (self.vpick(a, a, even), self.vpick(b, b, even));
                let (a, b) = (self.vcast(a, I32X4), self.vcast(b, I32X4));
                let (a, b) = if m == Pmuldq {
                    (self.b.ins().swiden_low(a), self.b.ins().swiden_low(b))
                } else {
                    (self.b.ins().uwiden_low(a), self.b.ins().uwiden_low(b))
                };
                self.b.ins().imul(a, b)
            }
            Pminub | Pmaxub | Pminsb | Pmaxsb | Pminuw | Pmaxuw | Pminsw | Pmaxsw | Pminud | Pmaxud | Pminsd | Pmaxsd => {
                let ty = match m {
                    Pminub | Pmaxub | Pminsb | Pmaxsb => I8X16,
                    Pminuw | Pmaxuw | Pminsw | Pmaxsw => I16X8,
                    _ => I32X4,
                };
                let (a, b) = (self.load_xmm_v128(ins, 0, ty), self.load_xmm_v128(ins, 1, ty));
                match m {
                    Pminub | Pminuw | Pminud => self.b.ins().umin(a, b),
                    Pmaxub | Pmaxuw | Pmaxud => self.b.ins().umax(a, b),
                    Pminsb | Pminsw | Pminsd => self.b.ins().smin(a, b),
                    _ => self.b.ins().smax(a, b),
                }
            }
            Paddsb | Paddsw | Paddusb | Paddusw | Psubsb | Psubsw | Psubusb | Psubusw | Pavgb | Pavgw => {
                let ty = if matches!(m, Paddsb | Paddusb | Psubsb | Psubusb | Pavgb) { I8X16 } else { I16X8 };
                let (a, b) = (self.load_xmm_v128(ins, 0, ty), self.load_xmm_v128(ins, 1, ty));
                match m {
                    Paddsb | Paddsw => self.b.ins().sadd_sat(a, b),
                    Paddusb | Paddusw => self.b.ins().uadd_sat(a, b),
                    Psubsb | Psubsw => self.b.ins().ssub_sat(a, b),
                    Psubusb | Psubusw => self.b.ins().usub_sat(a, b),
                    _ => self.b.ins().avg_round(a, b),
                }
            }
            Pabsb | Pabsw | Pabsd => {
                let v = self.load_xmm_v128(ins, 1, match m { Pabsb => I8X16, Pabsw => I16X8, _ => I32X4 });
                self.b.ins().iabs(v)
            }
            Pcmpeqq | Pcmpgtq => {
                let (a, b) = (self.load_xmm_v128(ins, 0, I64X2), self.load_xmm_v128(ins, 1, I64X2));
                self.b.ins().icmp(if m == Pcmpeqq { IntCC::Equal } else { IntCC::SignedGreaterThan }, a, b)
            }
            Psadbw => {
                let (a, b) = (self.load_xmm_v128(ins, 0, I8X16), self.load_xmm_v128(ins, 1, I8X16));
                let (hi, lo) = (self.b.ins().umax(a, b), self.b.ins().umin(a, b));
                let d = self.b.ins().isub(hi, lo);
                let (l, h) = (self.b.ins().uwiden_low(d), self.b.ins().uwiden_high(d));
                let s = self.b.ins().iadd_pairwise(l, h);
                let s = self.b.ins().iadd_pairwise(s, s);
                let s = self.b.ins().iadd_pairwise(s, s);           // the two sums, up to 2040, in the first two words
                let s = self.b.ins().uwiden_low(s);
                self.b.ins().uwiden_low(s)
            }
            Psllw | Pslld | Psllq | Psrlw | Psrld | Psrlq | Psraw | Psrad => {
                let (ty, bits) = match m {
                    Psllw | Psrlw | Psraw => (I16X8, 16i64),
                    Pslld | Psrld | Psrad => (I32X4, 32),
                    _ => (I64X2, 64),
                };
                let arith = matches!(m, Psraw | Psrad);
                let a = self.load_xmm_v128(ins, 0, ty);
                // too far: all zeros, or all sign
                let (amount, too_far) = if ins.op1_kind() == OpKind::Immediate8 {
                    let n = ins.immediate8() as i64;
                    if n >= bits && !arith {
                        let z = self.vzero();
                        self.vdst(ins, z);
                        return Some(());
                    }
                    (self.b.ins().iconst(I32, n.min(bits - 1)), None)
                } else {
                    let n = self.vlow(ins, 1, 8, I64X2);
                    let n = self.b.ins().extractlane(n, 0);
                    let far = self.b.ins().icmp_imm(IntCC::UnsignedGreaterThanOrEqual, n, bits);
                    let max = self.b.ins().iconst(I64, bits - 1);
                    let n = self.b.ins().select(far, max, n);
                    (self.b.ins().ireduce(I32, n), Some(far))
                };
                let v = match m {
                    Psllw | Pslld | Psllq => self.b.ins().ishl(a, amount),
                    Psrlw | Psrld | Psrlq => self.b.ins().ushr(a, amount),
                    _ => self.b.ins().sshr(a, amount),
                };
                match too_far {
                    Some(far) if !arith => {
                        let z = self.vzero();
                        let z = self.vcast(z, ty);
                        self.b.ins().select(far, z, v)
                    }
                    _ => v,
                }
            }

            // ---- one bit per lane, to a general register
            Pmovmskb | Movmskps | Movmskpd => {
                let v = self.load_xmm_v128(ins, 1, match m { Pmovmskb => I8X16, Movmskps => I32X4, _ => I64X2 });
                let bits = self.b.ins().vhigh_bits(I32, v);
                let bits = self.b.ins().uextend(I64, bits);
                self.write_op(ins, 0, bits, self.op_size(ins, 0));
                return Some(());
            }

            // ---- numbers with decimals. A register with one number and zeros stays that way.
            Cvtdq2ps => {
                if let Some(v) = self.vscalar(ins, I32) {
                    let f = self.b.ins().fcvt_from_sint(F32, v);
                    self.xmm_set_zext(xmm_index(ins.op0_register())?, f);
                    return Some(());
                }
                let v = self.load_xmm_v128(ins, 1, I32X4);
                self.b.ins().fcvt_from_sint(F32X4, v)
            }
            Cvtdq2pd => {
                if let Some(v) = self.vscalar(ins, I32) {
                    let f = self.b.ins().fcvt_from_sint(F64, v);
                    self.xmm_set_zext(xmm_index(ins.op0_register())?, f);
                    return Some(());
                }
                let v = self.vlow(ins, 1, 8, I32X4);
                let v = self.b.ins().swiden_low(v);
                self.b.ins().fcvt_from_sint(F64X2, v)
            }
            Cvtps2pd => {
                if let Some(v) = self.vscalar(ins, F32) {
                    let f = self.b.ins().fpromote(F64, v);
                    self.xmm_set_zext(xmm_index(ins.op0_register())?, f);
                    return Some(());
                }
                let v = self.vlow(ins, 1, 8, F32X4);
                self.b.ins().fvpromote_low(v)
            }
            Cvtpd2ps => {
                if let Some(v) = self.vscalar(ins, F64) {
                    let f = self.b.ins().fdemote(F32, v);
                    self.xmm_set_zext(xmm_index(ins.op0_register())?, f);
                    return Some(());
                }
                let v = self.load_xmm_v128(ins, 1, F64X2);
                self.b.ins().fvdemote(v)
            }
            Cvttps2dq | Cvtps2dq => {
                let v = self.load_xmm_v128(ins, 1, F32X4);
                let v = if m == Cvtps2dq { self.b.ins().nearest(v) } else { v };
                // what does not fit, and NaN, is 0x80000000 on x86
                let lim = self.b.ins().f32const(2_147_483_648.0);
                let lim = self.b.ins().splat(F32X4, lim);
                let mag = self.b.ins().fabs(v);
                let ok = self.b.ins().fcmp(FloatCC::LessThan, mag, lim);
                let i = self.b.ins().fcvt_to_sint_sat(I32X4, v);
                let min = self.b.ins().iconst(I32, 0x8000_0000);
                let min = self.b.ins().splat(I32X4, min);
                self.b.ins().bitselect(ok, i, min)
            }
            Minps | Maxps | Minpd | Maxpd => {
                let ty = if matches!(m, Minps | Maxps) { F32X4 } else { F64X2 };
                let (a, b) = (self.load_xmm_v128(ins, 0, ty), self.load_xmm_v128(ins, 1, ty));
                // a < b ? a : b, so the second one when they are equal (0 and -0) or either is a NaN
                let c = self.b.ins().fcmp(if matches!(m, Minps | Minpd) { FloatCC::LessThan } else { FloatCC::GreaterThan }, a, b);
                let c = self.vcast(c, ty);
                self.b.ins().bitselect(c, a, b)
            }
            Cmpps | Cmppd => {
                let ty = if m == Cmpps { F32X4 } else { F64X2 };
                let (a, b) = (self.load_xmm_v128(ins, 0, ty), self.load_xmm_v128(ins, 1, ty));
                let not = |s: &mut Self, v: Value| s.b.ins().bnot(v);
                match imm() & 7 {
                    0 => self.b.ins().fcmp(FloatCC::Equal, a, b),
                    1 => self.b.ins().fcmp(FloatCC::LessThan, a, b),
                    2 => self.b.ins().fcmp(FloatCC::LessThanOrEqual, a, b),
                    4 => self.b.ins().fcmp(FloatCC::NotEqual, a, b),
                    5 => { let v = self.b.ins().fcmp(FloatCC::LessThan, a, b); not(self, v) }
                    6 => { let v = self.b.ins().fcmp(FloatCC::LessThanOrEqual, a, b); not(self, v) }
                    p => {
                        let (x, y) = (self.b.ins().fcmp(FloatCC::Equal, a, a), self.b.ins().fcmp(FloatCC::Equal, b, b));
                        let v = self.b.ins().band(x, y);
                        if p == 3 { not(self, v) } else { v }
                    }
                }
            }
            Haddps | Hsubps | Haddpd | Hsubpd => {
                let ps = matches!(m, Haddps | Hsubps);
                let ty = if ps { F32X4 } else { F64X2 };
                let (a, b) = (self.load_xmm_v128(ins, 0, ty), self.load_xmm_v128(ins, 1, ty));
                let (x, y) = if ps { (lanes(4, &[0, 2, 4, 6]), lanes(4, &[1, 3, 5, 7])) } else { (lanes(8, &[0, 2]), lanes(8, &[1, 3])) };
                let (x, y) = (self.vpick(a, b, x), self.vpick(a, b, y));
                let (x, y) = (self.vcast(x, ty), self.vcast(y, ty));
                if matches!(m, Haddps | Haddpd) { self.b.ins().fadd(x, y) } else { self.b.ins().fsub(x, y) }
            }
            Rcpps | Rsqrtps => {
                let v = self.load_xmm_v128(ins, 1, F32X4);
                let v = if m == Rsqrtps { self.b.ins().sqrt(v) } else { v };
                let one = self.b.ins().f32const(1.0);
                let one = self.b.ins().splat(F32X4, one);
                self.b.ins().fdiv(one, v)
            }
            _ => return None,
        };
        self.vdst(ins, r);
        Some(())
    }
}
