#![allow(deprecated)]
//! Extended post-prefix x86-64 instruction lowering (SSE/SSE2/SSSE3/SSE4.1 packed FP & int,
//! double-precision shifts, rotate-through-carry, string ops, flag ops, x87 fallback).

use crate::lower::{mf_trusted, xmm_index, Lowerer};
use crate::memory::HelperId;
use cranelift_codegen::ir::condcodes::{FloatCC, IntCC};
use cranelift_codegen::ir::types;
use cranelift_codegen::ir::{InstBuilder, MachMemFlags, Value};
use iced_x86::{Instruction, Mnemonic, OpKind, Register};

impl<'a, 'b> Lowerer<'a, 'b> {
    /// Load a 128-bit XMM operand into two `i64` values `(lo, hi)`.
    pub(crate) fn load_xmm_pair(&mut self, ins: &Instruction, op: u32) -> (Value, Value) {
        let mf = mf_trusted();
        if ins.op_kind(op) == OpKind::Register {
            let off = Self::xmm_offset(xmm_index(ins.op_register(op)).unwrap());
            (
                self.cload(types::I64, mf, off),
                self.cload(types::I64, mf, off + 8),
            )
        } else {
            let a = self.effective_addr(ins);
            let a8 = self.b.ins().iadd_imm(a, 8);
            (self.mem_load(a, 8), self.mem_load(a8, 8))
        }
    }

    /// Load a 128-bit XMM operand into 4 `f32` lanes.
    fn load_xmm_f32x4(&mut self, ins: &Instruction, op: u32) -> [Value; 4] {
        let mf = mf_trusted();
        if ins.op_kind(op) == OpKind::Register {
            let off = Self::xmm_offset(xmm_index(ins.op_register(op)).unwrap());
            core::array::from_fn(|i| self.cload(types::F32, mf, off + (i as i32) * 4))
        } else {
            let a = self.effective_addr(ins);
            core::array::from_fn(|i| {
                let la = if i == 0 { a } else { self.b.ins().iadd_imm(a, (i * 4) as i64) };
                let raw = self.mem_load(la, 4);
                let r32 = self.b.ins().ireduce(types::I32, raw);
                self.b.ins().bitcast(types::F32, MachMemFlags::new(), r32)
            })
        }
    }

    /// Load a 128-bit XMM operand into 2 `f64` lanes.
    fn load_xmm_f64x2(&mut self, ins: &Instruction, op: u32) -> [Value; 2] {
        let mf = mf_trusted();
        if ins.op_kind(op) == OpKind::Register {
            let off = Self::xmm_offset(xmm_index(ins.op_register(op)).unwrap());
            [
                self.cload(types::F64, mf, off),
                self.cload(types::F64, mf, off + 8),
            ]
        } else {
            let a = self.effective_addr(ins);
            let a8 = self.b.ins().iadd_imm(a, 8);
            let r0 = self.mem_load(a, 8);
            let r1 = self.mem_load(a8, 8);
            [
                self.b.ins().bitcast(types::F64, MachMemFlags::new(), r0),
                self.b.ins().bitcast(types::F64, MachMemFlags::new(), r1),
            ]
        }
    }

    /// Load an integer lane vector of `lanes` elements of `lane_sz` bytes (`1, 2, 4, 8`) from `op`.
    fn load_xmm_lanes(&mut self, ins: &Instruction, op: u32, lane_ty: types::Type, lane_sz: i32, lanes: usize) -> Vec<Value> {
        let mf = mf_trusted();
        if ins.op_kind(op) == OpKind::Register {
            let off = Self::xmm_offset(xmm_index(ins.op_register(op)).unwrap());
            (0..lanes)
                .map(|i| self.cload(lane_ty, mf, off + (i as i32) * lane_sz))
                .collect()
        } else {
            let a = self.effective_addr(ins);
            (0..lanes)
                .map(|i| {
                    let la = if i == 0 { a } else { self.b.ins().iadd_imm(a, (i as i64) * (lane_sz as i64)) };
                    let raw = self.mem_load(la, lane_sz as u32);
                    if lane_ty == types::I64 { raw } else { self.b.ins().ireduce(lane_ty, raw) }
                })
                .collect()
        }
    }

    /// Emit x86 SSE/SSE2 `cmpps/cmppd/cmpss/cmpsd` predicate (imm8 & 7), returning all-1s or 0s mask.
    fn emit_x86_fcmp_mask(&mut self, a: Value, b: Value, pred: u8, mask_ty: types::Type) -> Value {
        let cc = match pred & 7 {
            0 => FloatCC::Equal,
            1 => FloatCC::LessThan,
            2 => FloatCC::LessThanOrEqual,
            3 => FloatCC::Unordered,
            4 => FloatCC::NotEqual,
            5 => FloatCC::UnorderedOrGreaterThanOrEqual,
            6 => FloatCC::UnorderedOrGreaterThan,
            _ => FloatCC::Ordered,
        };
        let cond = self.b.ins().fcmp(cc, a, b);
        let all1 = self.b.ins().iconst(mask_ty, -1);
        let zero = self.b.ins().iconst(mask_ty, 0);
        self.b.ins().select(cond, all1, zero)
    }

    /// Emit rounding (`roundss`/`roundsd`/`roundps`/`roundpd`) for imm8[1:0].
    fn emit_x86_fround(&mut self, v: Value, imm: u8) -> Value {
        match imm & 3 {
            0 => self.b.ins().nearest(v),
            1 => self.b.ins().floor(v),
            2 => self.b.ins().ceil(v),
            _ => self.b.ins().trunc(v),
        }
    }

    /// Lower extended post-prefix instructions.
    /// Returns `Ok(Some(terminated))` if handled, `Ok(None)` if not recognized.
    pub(crate) fn lower_ext_insn(&mut self, ins: &Instruction) -> Result<Option<bool>, String> {
        let m = ins.mnemonic();
        let pc = ins.ip();
        let next_pc = ins.next_ip();
        let mf = mf_trusted();

        match m {
            // ----------------------------------------------------------------
            // Flag / control / misc instructions
            // ----------------------------------------------------------------
            Mnemonic::Clc => {
                let z = self.b.ins().iconst(types::I8, 0);
                self.b.def_var(self.cf, z);
                return Ok(Some(false));
            }
            Mnemonic::Stc => {
                let o = self.b.ins().iconst(types::I8, 1);
                self.b.def_var(self.cf, o);
                return Ok(Some(false));
            }
            Mnemonic::Cmc => {
                let c = self.b.use_var(self.cf);
                let nc = self.b.ins().bxor_imm(c, 1);
                self.b.def_var(self.cf, nc);
                return Ok(Some(false));
            }
            Mnemonic::Lahf => {
                // AH <- SF:ZF:0:AF:0:PF:1:CF
                let mut ah = self.b.ins().iconst(types::I64, 2);
                for (var, sh) in [(self.cf, 0i64), (self.pf, 2), (self.af, 4), (self.zf, 6), (self.sf, 7)] {
                    let b = self.b.use_var(var);
                    let e = self.b.ins().uextend(types::I64, b);
                    let s = if sh == 0 { e } else { self.b.ins().ishl_imm(e, sh) };
                    ah = self.b.ins().bor(ah, s);
                }
                self.write_gpr(Register::AH, ah);
                return Ok(Some(false));
            }
            Mnemonic::Sahf => {
                let ah = self.read_gpr(Register::AH);
                for (var, mask) in [(self.cf, 1i64), (self.pf, 4), (self.af, 16), (self.zf, 64), (self.sf, 128)] {
                    let m_v = self.and_imm(ah, mask as u64);
                    let bit = self.b.ins().icmp_imm(IntCC::NotEqual, m_v, 0);
                    self.b.def_var(var, bit);
                }
                return Ok(Some(false));
            }
            Mnemonic::Leave => {
                let rbp = self.b.use_var(self.regs[5]);
                let new_rbp = self.mem_load(rbp, 8);
                let new_rsp = self.b.ins().iadd_imm(rbp, 8);
                self.b.def_var(self.regs[5], new_rbp);
                self.b.def_var(self.regs[4], new_rsp);
                return Ok(Some(false));
            }
            Mnemonic::Xlatb => {
                let rbx = self.b.use_var(self.regs[3]);
                let al = self.read_gpr(Register::AL);
                let addr = self.b.ins().iadd(rbx, al);
                let v = self.mem_load(addr, 1);
                self.write_gpr(Register::AL, v);
                return Ok(Some(false));
            }
            Mnemonic::Jrcxz | Mnemonic::Jecxz => {
                let target = ins.near_branch_target();
                let rcx = if m == Mnemonic::Jecxz {
                    self.read_gpr(Register::ECX)
                } else {
                    self.b.use_var(self.regs[1])
                };
                let taken = self.b.ins().icmp_imm(IntCC::Equal, rcx, 0);
                self.emit_cond_branch(taken, target, next_pc, pc);
                return Ok(Some(true));
            }
            Mnemonic::Loop | Mnemonic::Loope | Mnemonic::Loopne => {
                let target = ins.near_branch_target();
                let rcx = self.b.use_var(self.regs[1]);
                let nrcx = self.b.ins().iadd_imm(rcx, -1);
                self.b.def_var(self.regs[1], nrcx);
                let nz = self.b.ins().icmp_imm(IntCC::NotEqual, nrcx, 0);
                let taken = match m {
                    Mnemonic::Loop => nz,
                    Mnemonic::Loope => {
                        let z = self.b.use_var(self.zf);
                        self.b.ins().band(nz, z)
                    }
                    Mnemonic::Loopne => {
                        let z = self.b.use_var(self.zf);
                        let z0 = self.b.ins().icmp_imm(IntCC::Equal, z, 0);
                        self.b.ins().band(nz, z0)
                    }
                    _ => unreachable!(),
                };
                self.emit_cond_branch(taken, target, next_pc, pc);
                return Ok(Some(true));
            }
            Mnemonic::Wait | Mnemonic::Clflush | Mnemonic::Clflushopt
            | Mnemonic::Bndstx | Mnemonic::Bndldx | Mnemonic::Bndmov
            | Mnemonic::Bndmk | Mnemonic::Bndcl | Mnemonic::Bndcu | Mnemonic::Bndcn => {
                return Ok(Some(false));
            }
            Mnemonic::Fxsave | Mnemonic::Xsave => {
                // Save MXCSR and XMM0..15 in standard 512-byte FXSAVE layout.
                let base = self.effective_addr(ins);
                let mx = self.cload(types::I32, mf, 500);
                let mx64 = self.b.ins().uextend(types::I64, mx);
                let a24 = self.b.ins().iadd_imm(base, 24);
                self.mem_store(a24, mx64, 4);
                for i in 0..16i64 {
                    let xoff = Self::xmm_offset(i as usize);
                    let lo = self.cload(types::I64, mf, xoff);
                    let hi = self.cload(types::I64, mf, xoff + 8);
                    let a0 = self.b.ins().iadd_imm(base, 160 + i * 16);
                    let a8 = self.b.ins().iadd_imm(base, 168 + i * 16);
                    self.mem_store(a0, lo, 8);
                    self.mem_store(a8, hi, 8);
                }
                return Ok(Some(false));
            }
            Mnemonic::Fxrstor | Mnemonic::Xrstor => {
                let base = self.effective_addr(ins);
                let a24 = self.b.ins().iadd_imm(base, 24);
                let mx64 = self.mem_load(a24, 4);
                let mx32 = self.b.ins().ireduce(types::I32, mx64);
                self.cstore(mf, mx32, 500);
                for i in 0..16i64 {
                    let xoff = Self::xmm_offset(i as usize);
                    let a0 = self.b.ins().iadd_imm(base, 160 + i * 16);
                    let a8 = self.b.ins().iadd_imm(base, 168 + i * 16);
                    let lo = self.mem_load(a0, 8);
                    let hi = self.mem_load(a8, 8);
                    self.cstore(mf, lo, xoff);
                    self.cstore(mf, hi, xoff + 8);
                }
                return Ok(Some(false));
            }

            // ----------------------------------------------------------------
            // Double-precision shifts (SHLD / SHRD) & Rotate-through-carry (RCL / RCR)
            // ----------------------------------------------------------------
            Mnemonic::Shld | Mnemonic::Shrd => {
                let w = self.op_size(ins, 0);
                let bits = (w * 8) as i64;
                let mask_c = if w == 8 { 63u64 } else { 31u64 };
                let dst_raw = self.read_op(ins, 0, w);
                let dst = self.mask_width(dst_raw, w);
                let src_raw = self.read_op(ins, 1, w);
                let src = self.mask_width(src_raw, w);
                let cnt_raw = if ins.op_kind(2) == OpKind::Immediate8 {
                    self.b.ins().iconst(types::I64, ins.immediate8() as i64)
                } else {
                    self.read_gpr(Register::CL)
                };
                let cnt = self.and_imm(cnt_raw, mask_c);
                let cnt_eff = if w == 2 {
                    // For 16-bit, count mod 32; keep simple & sound for cnt < 16
                    self.and_imm(cnt, 15)
                } else {
                    cnt
                };
                let bits_v = self.b.ins().iconst(types::I64, bits);
                let inv = self.b.ins().isub(bits_v, cnt_eff);
                let res_raw = if m == Mnemonic::Shld {
                    let lo = self.b.ins().ishl(dst, cnt_eff);
                    let hi = self.b.ins().ushr(src, inv);
                    let comb = self.b.ins().bor(lo, hi);
                    self.mask_width(comb, w)
                } else {
                    let lo = self.b.ins().ushr(dst, cnt_eff);
                    let hi = self.b.ins().ishl(src, inv);
                    let comb = self.b.ins().bor(lo, hi);
                    self.mask_width(comb, w)
                };
                let is_zero = self.b.ins().icmp_imm(IntCC::Equal, cnt_eff, 0);
                let final_res = self.b.ins().select(is_zero, dst, res_raw);
                self.write_op(ins, 0, final_res, w);
                // Update ZF/SF/PF/CF when count != 0
                let old_cf = self.b.use_var(self.cf);
                let new_cf64 = if m == Mnemonic::Shld {
                    let s = self.b.ins().ushr(dst, inv);
                    self.and_imm(s, 1)
                } else {
                    let cm1 = self.b.ins().iadd_imm(cnt_eff, -1);
                    let s = self.b.ins().ushr(dst, cm1);
                    self.and_imm(s, 1)
                };
                let new_cf = self.b.ins().ireduce(types::I8, new_cf64);
                let cf_v = self.b.ins().select(is_zero, old_cf, new_cf);
                self.b.def_var(self.cf, cf_v);
                let zf_new = self.b.ins().icmp_imm(IntCC::Equal, final_res, 0);
                let old_zf = self.b.use_var(self.zf);
                let zf_v = self.b.ins().select(is_zero, old_zf, zf_new);
                self.b.def_var(self.zf, zf_v);
                let sb = self.b.ins().ushr_imm(final_res, bits - 1);
                let sf_new = self.b.ins().ireduce(types::I8, sb);
                let old_sf = self.b.use_var(self.sf);
                let sf_v = self.b.ins().select(is_zero, old_sf, sf_new);
                self.b.def_var(self.sf, sf_v);
                return Ok(Some(false));
            }
            Mnemonic::Rcl | Mnemonic::Rcr => {
                // Rotate through carry (width 1/2/4/8): exact for count 1..bits.
                let w = self.op_size(ins, 0);
                let bits = (w * 8) as i64;
                let a_raw = self.read_op(ins, 0, w);
                let a = self.mask_width(a_raw, w);
                let cnt_raw = if ins.op_count() == 1 {
                    self.b.ins().iconst(types::I64, 1)
                } else if ins.op_kind(1) == OpKind::Immediate8 {
                    self.b.ins().iconst(types::I64, ins.immediate8() as i64)
                } else {
                    self.read_gpr(Register::CL)
                };
                let mask_c = if w == 8 { 63u64 } else { 31u64 };
                let cnt = self.and_imm(cnt_raw, mask_c);
                let modulus = self.b.ins().iconst(types::I64, bits + 1);
                let c_mod = self.b.ins().urem(cnt, modulus);
                let is_zero = self.b.ins().icmp_imm(IntCC::Equal, c_mod, 0);
                let old_cf = self.b.use_var(self.cf);
                let cf64 = self.b.ins().uextend(types::I64, old_cf);

                let (res, new_cf) = if m == Mnemonic::Rcl {
                    let shl_part = self.b.ins().ishl(a, c_mod);
                    let cf_pos = self.b.ins().iadd_imm(c_mod, -1);
                    let cf_part = self.b.ins().ishl(cf64, cf_pos);
                    let inv = self.b.ins().isub(modulus, c_mod);
                    let wrap_part = self.b.ins().ushr(a, inv);
                    let c1 = self.b.ins().bor(shl_part, cf_part);
                    let comb = self.b.ins().bor(c1, wrap_part);
                    let r = self.mask_width(comb, w);
                    let bits_v = self.b.ins().iconst(types::I64, bits);
                    let cf_sh = self.b.ins().isub(bits_v, c_mod);
                    let cf_bit = self.b.ins().ushr(a, cf_sh);
                    let cf_bit1 = self.and_imm(cf_bit, 1);
                    (r, self.b.ins().ireduce(types::I8, cf_bit1))
                } else {
                    let shr_part = self.b.ins().ushr(a, c_mod);
                    let bits_v = self.b.ins().iconst(types::I64, bits);
                    let cf_pos = self.b.ins().isub(bits_v, c_mod);
                    let cf_part = self.b.ins().ishl(cf64, cf_pos);
                    let inv = self.b.ins().isub(modulus, c_mod);
                    let wrap_part = self.b.ins().ishl(a, inv);
                    let c1 = self.b.ins().bor(shr_part, cf_part);
                    let comb = self.b.ins().bor(c1, wrap_part);
                    let r = self.mask_width(comb, w);
                    let cf_sh = self.b.ins().iadd_imm(c_mod, -1);
                    let cf_bit = self.b.ins().ushr(a, cf_sh);
                    let cf_bit1 = self.and_imm(cf_bit, 1);
                    (r, self.b.ins().ireduce(types::I8, cf_bit1))
                };
                let final_r = self.b.ins().select(is_zero, a, res);
                let final_cf = self.b.ins().select(is_zero, old_cf, new_cf);
                self.write_op(ins, 0, final_r, w);
                self.b.def_var(self.cf, final_cf);
                return Ok(Some(false));
            }

            // ----------------------------------------------------------------
            // Atomic CMPXCHG16B
            // ----------------------------------------------------------------
            Mnemonic::Cmpxchg16b => {
                let addr = self.effective_addr(ins);
                self.flush_state_to_cpu();
                let fn_addr = self.helper_ptr(HelperId::LockCmpxchg16b);
                let id_v = self.b.ins().iconst(types::I32, i64::from(self.identity_mem));
                self.b.ins().call_indirect(self.sig_x87, fn_addr, &[self.cpu, addr, id_v]);
                self.load_state_from_cpu();
                return Ok(Some(false));
            }

            // ----------------------------------------------------------------
            // Extended string ops: SCAS*, CMPS* (non-SSE), LODS*
            // ----------------------------------------------------------------
            Mnemonic::Scasb | Mnemonic::Scasw | Mnemonic::Scasd | Mnemonic::Scasq
            | Mnemonic::Cmpsb | Mnemonic::Cmpsw | Mnemonic::Cmpsq
            | Mnemonic::Lodsb | Mnemonic::Lodsw | Mnemonic::Lodsd | Mnemonic::Lodsq
            | Mnemonic::Cmpsd if ins.op_count() != 3 => {
                let (op_id, esz) = match m {
                    Mnemonic::Scasb => (2u32, 1u32),
                    Mnemonic::Scasw => (2, 2),
                    Mnemonic::Scasd => (2, 4),
                    Mnemonic::Scasq => (2, 8),
                    Mnemonic::Cmpsb => (3, 1),
                    Mnemonic::Cmpsw => (3, 2),
                    Mnemonic::Cmpsd => (3, 4),
                    Mnemonic::Cmpsq => (3, 8),
                    Mnemonic::Lodsb => (4, 1),
                    Mnemonic::Lodsw => (4, 2),
                    Mnemonic::Lodsd => (4, 4),
                    Mnemonic::Lodsq => (4, 8),
                    _ => unreachable!(),
                };
                let rep_mode = if ins.has_repne_prefix() {
                    2u32
                } else if ins.has_repe_prefix() || ins.has_rep_prefix() {
                    1u32
                } else {
                    0u32
                };
                let flags = op_id | (rep_mode << 4) | if self.identity_mem { 0x100 } else { 0 };
                self.flush_state_to_cpu();
                let fn_addr = self.helper_ptr(HelperId::RepString);
                let f_v = self.b.ins().iconst(types::I32, flags as i64);
                let s_v = self.b.ins().iconst(types::I32, esz as i64);
                self.b.ins().call_indirect(self.sig_rep, fn_addr, &[self.cpu, f_v, s_v]);
                self.load_state_from_cpu();
                return Ok(Some(false));
            }

            // ----------------------------------------------------------------
            // Non-temporal stores (identical semantics to aligned stores)
            // ----------------------------------------------------------------
            Mnemonic::Movntps | Mnemonic::Movntpd | Mnemonic::Movntdq => {
                let (lo, hi) = self.load_xmm_pair(ins, 1);
                let a = self.effective_addr(ins);
                let a8 = self.b.ins().iadd_imm(a, 8);
                self.mem_store(a, lo, 8);
                self.mem_store(a8, hi, 8);
                return Ok(Some(false));
            }
            Mnemonic::Movnti => {
                let w = self.op_size(ins, 1);
                let v = self.read_op(ins, 1, w);
                let a = self.effective_addr(ins);
                self.mem_store(a, v, w);
                return Ok(Some(false));
            }

            // ----------------------------------------------------------------
            // Packed/Scalar FP: MINPS/MAXPS/MINPD/MAXPD/RCP/RSQRT/CMP/SHUFPD/HADD/DP/ROUND/BLEND
            // ----------------------------------------------------------------
            Mnemonic::Rcpss | Mnemonic::Rsqrtss => {
                let d_off = Self::xmm_offset(xmm_index(ins.op0_register()).unwrap());
                let v = if ins.op1_kind() == OpKind::Register {
                    let s_off = Self::xmm_offset(xmm_index(ins.op1_register()).unwrap());
                    self.cload(types::F32, mf, s_off)
                } else {
                    let a = self.effective_addr(ins);
                    let raw = self.mem_load(a, 4);
                    let r32 = self.b.ins().ireduce(types::I32, raw);
                    self.b.ins().bitcast(types::F32, MachMemFlags::new(), r32)
                };
                let one = self.b.ins().f32const(1.0);
                let denom = if m == Mnemonic::Rsqrtss { self.b.ins().sqrt(v) } else { v };
                let res = self.b.ins().fdiv(one, denom);
                self.cstore(mf, res, d_off);
                return Ok(Some(false));
            }
            Mnemonic::Cmpss => {
                let d_off = Self::xmm_offset(xmm_index(ins.op0_register()).unwrap());
                let pred = ins.immediate8();
                let a = self.cload(types::F32, mf, d_off);
                let b = if ins.op1_kind() == OpKind::Register {
                    let s_off = Self::xmm_offset(xmm_index(ins.op1_register()).unwrap());
                    self.cload(types::F32, mf, s_off)
                } else {
                    let addr = self.effective_addr(ins);
                    let raw = self.mem_load(addr, 4);
                    let r32 = self.b.ins().ireduce(types::I32, raw);
                    self.b.ins().bitcast(types::F32, MachMemFlags::new(), r32)
                };
                let mask = self.emit_x86_fcmp_mask(a, b, pred, types::I32);
                self.cstore(mf, mask, d_off);
                return Ok(Some(false));
            }
            Mnemonic::Cmpsd if ins.op_count() == 3 => {
                let d_off = Self::xmm_offset(xmm_index(ins.op0_register()).unwrap());
                let pred = ins.immediate8();
                let a = self.cload(types::F64, mf, d_off);
                let b = if ins.op1_kind() == OpKind::Register {
                    let s_off = Self::xmm_offset(xmm_index(ins.op1_register()).unwrap());
                    self.cload(types::F64, mf, s_off)
                } else {
                    let addr = self.effective_addr(ins);
                    let raw = self.mem_load(addr, 8);
                    self.b.ins().bitcast(types::F64, MachMemFlags::new(), raw)
                };
                let mask = self.emit_x86_fcmp_mask(a, b, pred, types::I64);
                self.cstore(mf, mask, d_off);
                return Ok(Some(false));
            }
            Mnemonic::Dpps => {
                let d_off = Self::xmm_offset(xmm_index(ins.op0_register()).unwrap());
                let imm = ins.immediate8();
                let a = self.load_xmm_f32x4(ins, 0);
                let b = self.load_xmm_f32x4(ins, 1);
                let zero = self.b.ins().f32const(0.0);
                let mut sum = zero;
                for i in 0..4 {
                    if (imm & (1 << (4 + i))) != 0 {
                        let p = self.b.ins().fmul(a[i], b[i]);
                        sum = self.b.ins().fadd(sum, p);
                    }
                }
                for i in 0..4 {
                    let out = if (imm & (1 << i)) != 0 { sum } else { zero };
                    self.cstore(mf, out, d_off + (i as i32) * 4);
                }
                return Ok(Some(false));
            }
            Mnemonic::Dppd => {
                let d_off = Self::xmm_offset(xmm_index(ins.op0_register()).unwrap());
                let imm = ins.immediate8();
                let a = self.load_xmm_f64x2(ins, 0);
                let b = self.load_xmm_f64x2(ins, 1);
                let zero = self.b.ins().f64const(0.0);
                let mut sum = zero;
                for i in 0..2 {
                    if (imm & (1 << (4 + i))) != 0 {
                        let p = self.b.ins().fmul(a[i], b[i]);
                        sum = self.b.ins().fadd(sum, p);
                    }
                }
                for i in 0..2 {
                    let out = if (imm & (1 << i)) != 0 { sum } else { zero };
                    self.cstore(mf, out, d_off + (i as i32) * 8);
                }
                return Ok(Some(false));
            }
            Mnemonic::Roundss => {
                let d_off = Self::xmm_offset(xmm_index(ins.op0_register()).unwrap());
                let imm = ins.immediate8();
                let v = if ins.op1_kind() == OpKind::Register {
                    let s_off = Self::xmm_offset(xmm_index(ins.op1_register()).unwrap());
                    self.cload(types::F32, mf, s_off)
                } else {
                    let a = self.effective_addr(ins);
                    let raw = self.mem_load(a, 4);
                    let r32 = self.b.ins().ireduce(types::I32, raw);
                    self.b.ins().bitcast(types::F32, MachMemFlags::new(), r32)
                };
                let r = self.emit_x86_fround(v, imm);
                self.cstore(mf, r, d_off);
                return Ok(Some(false));
            }
            Mnemonic::Roundsd => {
                let d_off = Self::xmm_offset(xmm_index(ins.op0_register()).unwrap());
                let imm = ins.immediate8();
                let v = if ins.op1_kind() == OpKind::Register {
                    let s_off = Self::xmm_offset(xmm_index(ins.op1_register()).unwrap());
                    self.cload(types::F64, mf, s_off)
                } else {
                    let a = self.effective_addr(ins);
                    let raw = self.mem_load(a, 8);
                    self.b.ins().bitcast(types::F64, MachMemFlags::new(), raw)
                };
                let r = self.emit_x86_fround(v, imm);
                self.cstore(mf, r, d_off);
                return Ok(Some(false));
            }
            Mnemonic::Roundps => {
                let d_off = Self::xmm_offset(xmm_index(ins.op0_register()).unwrap());
                let imm = ins.immediate8();
                let b = self.load_xmm_f32x4(ins, 1);
                for i in 0..4 {
                    let r = self.emit_x86_fround(b[i], imm);
                    self.cstore(mf, r, d_off + (i as i32) * 4);
                }
                return Ok(Some(false));
            }
            Mnemonic::Roundpd => {
                let d_off = Self::xmm_offset(xmm_index(ins.op0_register()).unwrap());
                let imm = ins.immediate8();
                let b = self.load_xmm_f64x2(ins, 1);
                for i in 0..2 {
                    let r = self.emit_x86_fround(b[i], imm);
                    self.cstore(mf, r, d_off + (i as i32) * 8);
                }
                return Ok(Some(false));
            }
            Mnemonic::Blendps | Mnemonic::Blendpd | Mnemonic::Pblendw => {
                let d_off = Self::xmm_offset(xmm_index(ins.op0_register()).unwrap());
                let imm = ins.immediate8();
                let (ty, sz, lanes) = match m {
                    Mnemonic::Blendps => (types::I32, 4i32, 4usize),
                    Mnemonic::Blendpd => (types::I64, 8, 2),
                    _ => (types::I16, 2, 8),
                };
                let a = self.load_xmm_lanes(ins, 0, ty, sz, lanes);
                let b = self.load_xmm_lanes(ins, 1, ty, sz, lanes);
                for i in 0..lanes {
                    let out = if (imm & (1 << i)) != 0 { b[i] } else { a[i] };
                    self.cstore(mf, out, d_off + (i as i32) * sz);
                }
                return Ok(Some(false));
            }
            Mnemonic::Blendvps | Mnemonic::Blendvpd | Mnemonic::Pblendvb => {
                let d_off = Self::xmm_offset(xmm_index(ins.op0_register()).unwrap());
                let mask_off = Self::xmm_offset(0); // implicit XMM0
                let (ty, sz, lanes, shift) = match m {
                    Mnemonic::Blendvps => (types::I32, 4i32, 4usize, 31i64),
                    Mnemonic::Blendvpd => (types::I64, 8, 2, 63),
                    _ => (types::I8, 1, 16, 7),
                };
                let a = self.load_xmm_lanes(ins, 0, ty, sz, lanes);
                let b = self.load_xmm_lanes(ins, 1, ty, sz, lanes);
                for i in 0..lanes {
                    let mv = self.cload(ty, mf, mask_off + (i as i32) * sz);
                    let msb = self.b.ins().ushr_imm(mv, shift);
                    let cond = self.b.ins().icmp_imm(IntCC::NotEqual, msb, 0);
                    let out = self.b.ins().select(cond, b[i], a[i]);
                    self.cstore(mf, out, d_off + (i as i32) * sz);
                }
                return Ok(Some(false));
            }

            // ----------------------------------------------------------------
            // Packed Integer SIMD: byte shifts, unpack, pack, shuffles, multiplies, sign/zero extend
            // ----------------------------------------------------------------
            Mnemonic::Pinsrb | Mnemonic::Pinsrq => {
                let d_off = Self::xmm_offset(xmm_index(ins.op0_register()).unwrap());
                let is_q = m == Mnemonic::Pinsrq;
                let imm = (ins.immediate8() & if is_q { 1 } else { 15 }) as i32;
                let val = self.read_op(ins, 1, if is_q { 8 } else { 1 });
                if is_q {
                    self.cstore(mf, val, d_off + imm * 8);
                } else {
                    let v8 = self.b.ins().ireduce(types::I8, val);
                    self.cstore(mf, v8, d_off + imm);
                }
                return Ok(Some(false));
            }
            Mnemonic::Pextrb | Mnemonic::Pextrq | Mnemonic::Extractps => {
                let s_off = Self::xmm_offset(xmm_index(ins.op1_register()).unwrap());
                let val = match m {
                    Mnemonic::Pextrb => {
                        let imm = (ins.immediate8() & 15) as i32;
                        let v8 = self.cload(types::I8, mf, s_off + imm);
                        self.b.ins().uextend(types::I64, v8)
                    }
                    Mnemonic::Extractps => {
                        let imm = (ins.immediate8() & 3) as i32;
                        let v32 = self.cload(types::I32, mf, s_off + imm * 4);
                        self.b.ins().uextend(types::I64, v32)
                    }
                    _ => {
                        let imm = (ins.immediate8() & 1) as i32;
                        self.cload(types::I64, mf, s_off + imm * 8)
                    }
                };
                self.write_op(ins, 0, val, self.op_size(ins, 0));
                return Ok(Some(false));
            }
            Mnemonic::Insertps => {
                let d_off = Self::xmm_offset(xmm_index(ins.op0_register()).unwrap());
                let imm = ins.immediate8();
                let dst_lane = ((imm >> 4) & 3) as i32;
                let src_lane = ((imm >> 6) & 3) as i32;
                let src_val = if ins.op1_kind() == OpKind::Register {
                    let s_off = Self::xmm_offset(xmm_index(ins.op1_register()).unwrap());
                    self.cload(types::I32, mf, s_off + src_lane * 4)
                } else {
                    let a = self.effective_addr(ins);
                    let raw = self.mem_load(a, 4);
                    self.b.ins().ireduce(types::I32, raw)
                };
                self.cstore(mf, src_val, d_off + dst_lane * 4);
                let z = self.b.ins().iconst(types::I32, 0);
                for lane in 0..4 {
                    if (imm & (1 << lane)) != 0 {
                        self.cstore(mf, z, d_off + lane * 4);
                    }
                }
                return Ok(Some(false));
            }
            Mnemonic::Ptest => {
                let (a0, a1) = self.load_xmm_pair(ins, 0);
                let (b0, b1) = self.load_xmm_pair(ins, 1);
                let and0 = self.b.ins().band(a0, b0);
                let and1 = self.b.ins().band(a1, b1);
                let and_or = self.b.ins().bor(and0, and1);
                let zf_v = self.b.ins().icmp_imm(IntCC::Equal, and_or, 0);
                let na0 = self.b.ins().bnot(a0);
                let na1 = self.b.ins().bnot(a1);
                let anc0 = self.b.ins().band(na0, b0);
                let anc1 = self.b.ins().band(na1, b1);
                let anc_or = self.b.ins().bor(anc0, anc1);
                let cf_v = self.b.ins().icmp_imm(IntCC::Equal, anc_or, 0);
                let z8 = self.b.ins().iconst(types::I8, 0);
                self.b.def_var(self.zf, zf_v);
                self.b.def_var(self.cf, cf_v);
                self.b.def_var(self.of, z8);
                self.b.def_var(self.sf, z8);
                self.b.def_var(self.pf, z8);
                self.b.def_var(self.af, z8);
                return Ok(Some(false));
            }

            // ----------------------------------------------------------------
            // Legacy x87 FPU instructions (delegated to clean thread-local helper)
            // ----------------------------------------------------------------
            Mnemonic::Fld | Mnemonic::Fild | Mnemonic::Fldz | Mnemonic::Fld1
            | Mnemonic::Fst | Mnemonic::Fstp | Mnemonic::Fist | Mnemonic::Fistp | Mnemonic::Fisttp
            | Mnemonic::Fadd | Mnemonic::Fsub | Mnemonic::Fmul | Mnemonic::Fdiv
            | Mnemonic::Faddp | Mnemonic::Fsubp | Mnemonic::Fmulp | Mnemonic::Fdivp
            | Mnemonic::Fiadd | Mnemonic::Fimul | Mnemonic::Fidiv | Mnemonic::Fidivr
            | Mnemonic::Fnstsw | Mnemonic::Fcom | Mnemonic::Fcomp | Mnemonic::Fcomi | Mnemonic::Fcomip
            | Mnemonic::Fchs | Mnemonic::Fabs | Mnemonic::Fsqrt | Mnemonic::Fxch | Mnemonic::Frndint
            | Mnemonic::Fcmovb | Mnemonic::Fcmovnb | Mnemonic::Fcmove | Mnemonic::Fcmovne
            | Mnemonic::Fcmovbe | Mnemonic::Fcmovnbe | Mnemonic::Fcmovu | Mnemonic::Fcmovnu => {
                let op_code: Option<(u32, bool)> = match m {
                    Mnemonic::Fld if ins.op0_kind() == OpKind::Memory => {
                        Some((if ins.memory_size().size() == 4 { 1 } else { 2 }, true))
                    }
                    Mnemonic::Fld => Some((6, false)),
                    Mnemonic::Fild => Some((
                        match ins.memory_size().size() { 2 => 3, 4 => 4, _ => 5 },
                        true,
                    )),
                    Mnemonic::Fldz => Some((7, false)),
                    Mnemonic::Fld1 => Some((8, false)),
                    Mnemonic::Fst if ins.op0_kind() == OpKind::Memory => {
                        Some((if ins.memory_size().size() == 4 { 10 } else { 12 }, true))
                    }
                    Mnemonic::Fstp if ins.op0_kind() == OpKind::Memory => {
                        Some((if ins.memory_size().size() == 4 { 11 } else { 13 }, true))
                    }
                    Mnemonic::Fstp => Some((14, false)),
                    Mnemonic::Fistp => Some((
                        match ins.memory_size().size() { 2 => 15, 4 => 16, _ => 17 },
                        true,
                    )),
                    Mnemonic::Fisttp => Some((
                        match ins.memory_size().size() { 2 => 52, 4 => 18, _ => 19 },
                        true,
                    )),
                    Mnemonic::Fist => Some((if ins.memory_size().size() == 2 { 51 } else { 20 }, true)),
                    Mnemonic::Fadd if ins.op0_kind() == OpKind::Memory => {
                        Some((if ins.memory_size().size() == 4 { 21 } else { 22 }, true))
                    }
                    Mnemonic::Fadd => Some((42, false)),
                    Mnemonic::Fsub if ins.op0_kind() == OpKind::Memory => {
                        Some((if ins.memory_size().size() == 4 { 23 } else { 24 }, true))
                    }
                    Mnemonic::Fsub => Some((44, false)),
                    Mnemonic::Fmul if ins.op0_kind() == OpKind::Memory => {
                        Some((if ins.memory_size().size() == 4 { 25 } else { 26 }, true))
                    }
                    Mnemonic::Fmul => Some((43, false)),
                    Mnemonic::Fdiv if ins.op0_kind() == OpKind::Memory => {
                        Some((if ins.memory_size().size() == 4 { 27 } else { 28 }, true))
                    }
                    Mnemonic::Fdiv => Some((45, false)),
                    Mnemonic::Faddp => Some((46, false)),
                    Mnemonic::Fmulp => Some((47, false)),
                    Mnemonic::Fsubp => Some((48, false)),
                    Mnemonic::Fdivp => Some((49, false)),
                    Mnemonic::Fiadd => Some((29, true)),
                    Mnemonic::Fimul => Some((30, true)),
                    Mnemonic::Fidiv => Some((31, true)),
                    Mnemonic::Fidivr => Some((32, true)),
                    Mnemonic::Fnstsw => Some((33, false)),
                    Mnemonic::Fcom => Some((34, true)),
                    Mnemonic::Fcomp => Some((35, true)),
                    Mnemonic::Fcomi => Some((36, false)),
                    Mnemonic::Fcomip => Some((37, false)),
                    Mnemonic::Fchs => Some((38, false)),
                    Mnemonic::Fabs => Some((39, false)),
                    Mnemonic::Fsqrt => Some((40, false)),
                    Mnemonic::Fxch => Some((41, false)),
                    Mnemonic::Frndint => Some((50, false)),
                    Mnemonic::Fcmovb => Some((53, false)),
                    Mnemonic::Fcmovnb => Some((54, false)),
                    Mnemonic::Fcmove => Some((55, false)),
                    Mnemonic::Fcmovne => Some((56, false)),
                    Mnemonic::Fcmovbe => Some((57, false)),
                    Mnemonic::Fcmovnbe => Some((58, false)),
                    Mnemonic::Fcmovu => Some((59, false)),
                    Mnemonic::Fcmovnu => Some((60, false)),
                    _ => None,
                };
                if let Some((code, uses_mem)) = op_code {
                    let arg = if uses_mem {
                        self.effective_addr(ins)
                    } else if ins.op_count() > 0 && ins.op0_kind() == OpKind::Register {
                        let r0 = ins.op0_register();
                        let st_idx = if r0 == Register::ST0
                            && ins.op_count() > 1
                            && ins.op1_kind() == OpKind::Register
                            && ins.op1_register() >= Register::ST0
                            && ins.op1_register() <= Register::ST7
                        {
                            (ins.op1_register() as u32 - Register::ST0 as u32) as i64
                        } else if r0 >= Register::ST0 && r0 <= Register::ST7 {
                            (r0 as u32 - Register::ST0 as u32) as i64
                        } else if ins.op_count() > 1 && ins.op1_kind() == OpKind::Register {
                            let r1 = ins.op1_register();
                            if r1 >= Register::ST0 && r1 <= Register::ST7 {
                                (r1 as u32 - Register::ST0 as u32) as i64
                            } else { 1 }
                        } else { 0 };
                        self.b.ins().iconst(types::I64, st_idx)
                    } else {
                        self.b.ins().iconst(types::I64, 1)
                    };
                    self.flush_state_to_cpu();
                    let fn_addr = self.helper_ptr(HelperId::X87Op);
                    let op_v = self.b.ins().iconst(types::I32, code as i64);
                    let id_v = self.b.ins().iconst(types::I32, i64::from(self.identity_mem));
                    self.b.ins().call_indirect(self.sig_x87_4, fn_addr, &[self.cpu, op_v, arg, id_v]);
                    self.load_state_from_cpu();
                    return Ok(Some(false));
                }
                return Ok(None);
            }

            _ => Ok(None),
        }
    }
}
