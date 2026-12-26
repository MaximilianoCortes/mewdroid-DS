// MewDroid Duo, Copyright (C) 2026 espi0207 <https://github.com/espi0207/mewdroid-duo>
// SPDX-License-Identifier: GPL-3.0-or-later
//! Differential test: straight-line pieces of a real x86-64 program run natively and through the JIT, from the same
//! random registers, and must end with the same ones. Needs an x86-64 host and `MEW_EXE=/path/to/Mewgenics.exe`;
//! without it the test does nothing (the repository has no game code).

use crate::cpu::*;
use crate::decoder::{DecodedFunction, MappedPe};
use crate::lower;
use iced_x86::{CpuidFeature, Decoder, DecoderOptions, FlowControl, Instruction, Mnemonic, OpKind, Register};
use std::collections::{BTreeMap, BTreeSet, HashMap};

const CODE: usize = 0x3000_0000;

struct Rng(u64);
impl Rng {
    fn next(&mut self) -> u64 {
        self.0 ^= self.0 << 13;
        self.0 ^= self.0 >> 7;
        self.0 ^= self.0 << 17;
        self.0
    }
}

fn usable(ins: &Instruction) -> bool {
    if ins.is_invalid() || ins.flow_control() != FlowControl::Next || ins.has_lock_prefix() || ins.has_rep_prefix() {
        return false;
    }
    if ins.is_privileged() || ins.is_stack_instruction() || ins.fpu_stack_increment_info().writes_top() {
        return false;
    }
    if matches!(ins.mnemonic(), Mnemonic::Div | Mnemonic::Idiv | Mnemonic::Cpuid | Mnemonic::Rdtsc | Mnemonic::Xgetbv
        | Mnemonic::Pcmpestri | Mnemonic::Pcmpistri | Mnemonic::Ldmxcsr | Mnemonic::Stmxcsr | Mnemonic::Pause | Mnemonic::Syscall) {
        return false;
    }
    // Instructions whose result the manuals leave open: BSF/BSR of zero, and the approximate reciprocals.
    if matches!(ins.mnemonic(), Mnemonic::Bsf | Mnemonic::Bsr | Mnemonic::Rcpss | Mnemonic::Rcpps | Mnemonic::Rsqrtss | Mnemonic::Rsqrtps) {
        return false;
    }
    // What the CPUID of the runtime announces (w64_jit.c); the rest is behind checks in the C runtime library.
    if !ins.cpuid_features().iter().all(|f| matches!(f, CpuidFeature::INTEL8086 | CpuidFeature::INTEL186 | CpuidFeature::INTEL286
        | CpuidFeature::INTEL386 | CpuidFeature::INTEL486 | CpuidFeature::X64 | CpuidFeature::CMOV | CpuidFeature::SSE | CpuidFeature::SSE2)) {
        return false;
    }
    (0..ins.op_count()).all(|i| match ins.op_kind(i) {
        OpKind::Register => {
            let r = ins.op_register(i);
            !matches!(r.full_register(), Register::RSP) && (r.is_gpr() || r.is_xmm())
        }
        OpKind::Memory => ins.mnemonic() == Mnemonic::Lea && !ins.is_ip_rel_memory_operand() && ins.memory_base() != Register::RSP,
        OpKind::Immediate8 | OpKind::Immediate16 | OpKind::Immediate32 | OpKind::Immediate64 | OpKind::Immediate8to16
        | OpKind::Immediate8to32 | OpKind::Immediate8to64 | OpKind::Immediate32to64 | OpKind::Immediate8_2nd => true,
        _ => false,
    })
}

/// Native wrapper: load the registers from CODE+0x8000, run the bytes, store them to CODE+0x9000.
fn native(buf: *mut u8, body: &[u8], regs: &[u64; 16], xmm: &[[u8; 16]; 16]) -> ([u64; 16], [[u8; 16]; 16]) {
    let mut c: Vec<u8> = vec![0x53, 0x55, 0x41, 0x54, 0x41, 0x55, 0x41, 0x56, 0x41, 0x57];
    let gpr = |c: &mut Vec<u8>, op: u8, r: usize, at: usize| {
        let end = CODE + c.len() + 7;
        c.extend_from_slice(&[0x48 | ((r as u8 >> 3) << 2), op, 0x05 | ((r as u8 & 7) << 3)]);
        c.extend_from_slice(&((at as i64 - end as i64) as i32).to_le_bytes());
    };
    let vec = |c: &mut Vec<u8>, op: u8, r: usize, at: usize| {
        let end = CODE + c.len() + 8;
        c.extend_from_slice(&[0x40 | ((r as u8 >> 3) << 2), 0x0f, op, 0x05 | ((r as u8 & 7) << 3)]);
        c.extend_from_slice(&((at as i64 - end as i64) as i32).to_le_bytes());
    };
    for r in 0..16 {
        vec(&mut c, 0x10, r, CODE + 0x8100 + r * 16);
    }
    for r in (0..16).filter(|&r| r != 4) {
        gpr(&mut c, 0x8b, r, CODE + 0x8000 + r * 8);
    }
    c.extend_from_slice(body);
    c.push(0xfc); // CLD: even a snippet ending with STD must return with the ABI direction flag clear.
    for r in (0..16).filter(|&r| r != 4) {
        gpr(&mut c, 0x89, r, CODE + 0x9000 + r * 8);
    }
    for r in 0..16 {
        vec(&mut c, 0x11, r, CODE + 0x9100 + r * 16);
    }
    c.extend_from_slice(&[0x41, 0x5f, 0x41, 0x5e, 0x41, 0x5d, 0x41, 0x5c, 0x5d, 0x5b, 0xc3]);
    assert!(c.len() < 0x7000);
    unsafe {
        core::ptr::copy_nonoverlapping(c.as_ptr(), buf, c.len());
        core::ptr::copy_nonoverlapping(regs.as_ptr(), buf.add(0x8000) as *mut u64, 16);
        core::ptr::copy_nonoverlapping(xmm.as_ptr(), buf.add(0x8100) as *mut [u8; 16], 16);
        let f: extern "C" fn() = core::mem::transmute(buf);
        f();
        let mut g = *(buf.add(0x9000) as *const [u64; 16]);
        g[4] = regs[4];
        (g, *(buf.add(0x9100) as *const [[u8; 16]; 16]))
    }
}

fn run_jit(arena: &crate::arena::WxArena, d: &DecodedFunction, regs: &[u64; 16], xmm: &[[u8; 16]; 16]) -> Result<([u64; 16], [[u8; 16]; 16]), String> {
    let code = lower::compile_function(d, 0, true)?;
    let mut bytes = code.bytes;
    lower::patch_relocs(&mut bytes, &code.relocs)?;
    let f: SeNtFn64 = unsafe { core::mem::transmute(arena.emit(&bytes)?) };
    let mut c: Box<SeCpu> = unsafe { Box::new(core::mem::zeroed()) };
    let stack = [0x1234u64; 64];
    c.r = *regs;
    c.r[4] = stack[32..].as_ptr() as u64;
    c.xmm = *xmm;
    c.mxcsr = 0x1f80;
    c.flags = 2;
    let rc = f(&mut *c);
    if rc != SE_OK || c.rip != 0x1234 || c.r[4] != stack[33..].as_ptr() as u64 {
        return Err(format!("rc={rc} rip={:x}", c.rip));
    }
    let mut r = c.r;
    r[4] = regs[4];
    Ok((r, c.xmm))
}

#[test]
fn mmx_forms_stop_without_breaking_pretranslation() {
    for (bytes, mmx) in [
        (&[0x0f, 0xc4, 0xc0, 1, 0xc3][..], true),        // pinsrw mm0, eax, 1
        (&[0x0f, 0xc5, 0xc0, 1, 0xc3][..], true),        // pextrw eax, mm0, 1
        (&[0x66, 0x0f, 0xc4, 0xc0, 1, 0xc3][..], false), // pinsrw xmm0, eax, 1
    ] {
        let lo = CODE as u64;
        let hi = lo + bytes.len() as u64;
        let mut dec = Decoder::with_ip(64, bytes, lo, DecoderOptions::NONE);
        let d = DecodedFunction {
            entry: lo, bound_lo: lo, bound_hi: hi, instructions: dec.iter().map(|i| (i.ip(), i)).collect(),
            block_starts: BTreeSet::from([lo]), switches: HashMap::new(), tails: Default::default(), code_lo: lo, code_hi: hi,
        };
        let code = lower::compile_function_for_isa(&d, 0, true, lower::aarch64_android_isa(), true).unwrap();
        assert_eq!(code.relocs.iter().any(|&(_, id)| id == crate::memory::HelperId::Unsupported as u16), mmx);
    }
}

#[cfg(target_arch = "x86_64")]
#[test]
fn game_code_matches_the_processor() {
    let Ok(path) = std::env::var("MEW_EXE") else { return };
    let (_, img) = crate::pretranslate::map_file(&std::fs::read(path).unwrap()).unwrap();
    let pe = unsafe { MappedPe::from_memory(0x1_4000_0000, img.as_ptr(), img.len()) };
    let buf = unsafe {
        libc::mmap(CODE as *mut _, 0x10000, libc::PROT_READ | libc::PROT_WRITE | libc::PROT_EXEC,
            libc::MAP_PRIVATE | libc::MAP_ANONYMOUS | crate::functest::MAP_FIXED_NOREPLACE, -1, 0)
    } as *mut u8;
    assert_eq!(buf as usize, CODE);
    let arena = crate::arena::WxArena::new();
    let mut rng = Rng(0x9e37_79b9_7f4a_7c15);
    let want: usize = std::env::var("MEW_SNIPPETS").ok().and_then(|v| v.parse().ok()).unwrap_or(20000);
    let (mut done, mut bad) = (0, 0);
    let mut kinds: BTreeMap<String, usize> = BTreeMap::new();
    let mut guilty: BTreeMap<String, usize> = BTreeMap::new();
    let mut missing: BTreeMap<String, usize> = BTreeMap::new();
    while done < want {
        let (lo, hi) = pe.pdata[(rng.next() % pe.pdata.len() as u64) as usize];
        // a random piece of the function, only with the instructions that need nothing but registers
        let bytes = pe.slice_from(lo, (hi - lo) as usize).unwrap();
        let mut dec = Decoder::with_ip(64, bytes, lo, DecoderOptions::NONE);
        let all: Vec<Instruction> = dec.iter().filter(usable).collect();
        if all.len() < 4 {
            continue;
        }
        let n = 3 + (rng.next() % 20) as usize;
        let at = (rng.next() % all.len() as u64) as usize;
        let mut body = Vec::new();
        for ins in all.iter().skip(at).take(n) {
            let o = (ins.ip() - lo) as usize;
            body.extend_from_slice(&bytes[o..o + ins.len()]);
        }
        // picking instructions can leave a flag read after an instruction that leaves it undefined: not real code
        let mut undef = 0;
        let mut ok = true;
        for ins in all.iter().skip(at).take(n) {
            ok &= ins.rflags_read() & undef == 0;
            undef = (undef & !(ins.rflags_written() | ins.rflags_cleared() | ins.rflags_set())) | ins.rflags_undefined();
        }
        if !ok {
            continue;
        }
        let float = |rng: &mut Rng| ((rng.next() % 4000) as f64 - 2000.0) / 16.0;
        let regs: [u64; 16] = core::array::from_fn(|_| match rng.next() % 4 {
            0 => rng.next(),
            1 => rng.next() % 64,
            2 => (rng.next() as i32) as i64 as u64,
            _ => rng.next() & 0xffff_ffff,
        });
        let xmm: [[u8; 16]; 16] = core::array::from_fn(|i| {
            let mut v = [0u8; 16];
            for k in 0..4 {
                v[k * 4..k * 4 + 4].copy_from_slice(&(float(&mut rng) as f32).to_le_bytes());
            }
            if i % 2 == 1 {
                for k in 0..2 {
                    v[k * 8..k * 8 + 8].copy_from_slice(&float(&mut rng).to_le_bytes());
                }
            }
            v
        });
        let check = |body: &[u8]| -> Result<Result<(), String>, String> {
            let mut full = body.to_vec();
            full.push(0xc3);
            let mut dec = Decoder::with_ip(64, &full, lo, DecoderOptions::NONE);
            let ins: BTreeMap<u64, Instruction> = dec.iter().map(|i| (i.ip(), i)).collect();
            let d = DecodedFunction {
                entry: lo, bound_lo: lo, bound_hi: lo + full.len() as u64, instructions: ins, block_starts: BTreeSet::from([lo]),
                switches: HashMap::new(), tails: Default::default(), code_lo: pe.code_lo, code_hi: pe.code_hi,
            };
            let a = native(buf, body, &regs, &xmm);
            let b = run_jit(&arena, &d, &regs, &xmm)?;
            for i in 0..16 {
                if a.0[i] != b.0[i] {
                    return Ok(Err(format!("r{i}: {:x} / {:x}", a.0[i], b.0[i])));
                }
                // which NaN an operation gives is not defined the same way on every processor
                let same = a.1[i] == b.1[i] || {
                    let f = |v: &[u8; 16], k: usize| f32::from_le_bytes(v[k * 4..k * 4 + 4].try_into().unwrap());
                    let g = |v: &[u8; 16], k: usize| f64::from_le_bytes(v[k * 8..k * 8 + 8].try_into().unwrap());
                    (0..4).all(|k| f(&a.1[i], k).to_bits() == f(&b.1[i], k).to_bits() || (f(&a.1[i], k).is_nan() && f(&b.1[i], k).is_nan()))
                        || (0..2).all(|k| g(&a.1[i], k).to_bits() == g(&b.1[i], k).to_bits() || (g(&a.1[i], k).is_nan() && g(&b.1[i], k).is_nan()))
                };
                if !same {
                    return Ok(Err(format!("xmm{i}: {:02x?} / {:02x?}", a.1[i], b.1[i])));
                }
            }
            Ok(Ok(()))
        };
        let list = |body: &[u8]| Decoder::with_ip(64, body, lo, DecoderOptions::NONE).iter().map(|i| format!("{:?}", i.code())).collect::<Vec<_>>();
        for k in list(&body) {
            *kinds.entry(k).or_default() += 1;
        }
        match check(&body) {
            Ok(Ok(())) => {}
            Ok(Err(_)) => {
                bad += 1;
                // shrink it: drop instructions while it still fails
                let mut b = body.clone();
                loop {
                    let ins: Vec<Instruction> = Decoder::with_ip(64, &b, lo, DecoderOptions::NONE).iter().collect();
                    let smaller = (0..ins.len()).find_map(|k| {
                        let o = (ins[k].ip() - lo) as usize;
                        let mut s = b.clone();
                        s.drain(o..o + ins[k].len());
                        (!s.is_empty() && matches!(check(&s), Ok(Err(_)))).then_some(s)
                    });
                    match smaller {
                        Some(s) => b = s,
                        None => break,
                    }
                }
                let what = list(&b).join(" + ");
                let e = guilty.entry(what.clone()).or_default();
                *e += 1;
                if *e == 1 && guilty.len() <= 40 {
                    eprintln!("{what}\n    processor / JIT: {}", check(&b).unwrap().unwrap_err());
                }
            }
            Err(e) if e.starts_with("rc=3") => {
                // an instruction the JIT does not have: it stops there with the address
                let pc = u64::from_str_radix(e.rsplit('=').next().unwrap(), 16).unwrap();
                let at = (pc - lo) as usize;
                let i = Decoder::with_ip(64, &body[at..], pc, DecoderOptions::NONE).decode();
                *missing.entry(format!("{:?}", i.code())).or_default() += 1;
            }
            Err(e) => panic!("{e}: {:?}", list(&body)),
        }
        done += 1;
    }
    eprintln!("{done} snippets, {} kinds of instruction, {bad} different", kinds.len());
    for (k, n) in &guilty {
        eprintln!("{n:6} {k}");
    }
    eprintln!("not supported: {missing:?}");
    assert_eq!(bad, 0);
}

/// (name, bytes before the ModRM, immediates, bytes a memory operand has, whether any NaN will do). No game needed.
const PACKED: &[(&str, &[u8], &[u8], usize, bool)] = &[
    ("shufps", &[0x0f, 0xc6], IMM, 16, false), ("shufpd", &[0x66, 0x0f, 0xc6], &[0, 1, 2, 3], 16, false),
    ("pshufd", &[0x66, 0x0f, 0x70], IMM, 16, false), ("pshuflw", &[0xf2, 0x0f, 0x70], IMM, 16, false), ("pshufhw", &[0xf3, 0x0f, 0x70], IMM, 16, false),
    ("unpcklps", &[0x0f, 0x14], &[], 16, false), ("unpckhps", &[0x0f, 0x15], &[], 16, false), ("unpcklpd", &[0x66, 0x0f, 0x14], &[], 16, false), ("unpckhpd", &[0x66, 0x0f, 0x15], &[], 16, false),
    ("punpcklbw", &[0x66, 0x0f, 0x60], &[], 16, false), ("punpcklwd", &[0x66, 0x0f, 0x61], &[], 16, false), ("punpckldq", &[0x66, 0x0f, 0x62], &[], 16, false), ("punpcklqdq", &[0x66, 0x0f, 0x6c], &[], 16, false),
    ("punpckhbw", &[0x66, 0x0f, 0x68], &[], 16, false), ("punpckhwd", &[0x66, 0x0f, 0x69], &[], 16, false), ("punpckhdq", &[0x66, 0x0f, 0x6a], &[], 16, false), ("punpckhqdq", &[0x66, 0x0f, 0x6d], &[], 16, false),
    ("movlhps", &[0x0f, 0x16], &[], 0, false), ("movhlps", &[0x0f, 0x12], &[], 0, false),
    ("palignr", &[0x66, 0x0f, 0x3a, 0x0f], &[0, 1, 4, 7, 8, 12, 15, 16, 17, 24, 31, 32, 200], 16, false), ("pshufb", &[0x66, 0x0f, 0x38, 0x00], &[], 16, false),
    ("packsswb", &[0x66, 0x0f, 0x63], &[], 16, false), ("packuswb", &[0x66, 0x0f, 0x67], &[], 16, false), ("packssdw", &[0x66, 0x0f, 0x6b], &[], 16, false), ("packusdw", &[0x66, 0x0f, 0x38, 0x2b], &[], 16, false),
    ("pmovzxbw", &[0x66, 0x0f, 0x38, 0x30], &[], 8, false), ("pmovzxbd", &[0x66, 0x0f, 0x38, 0x31], &[], 4, false), ("pmovzxbq", &[0x66, 0x0f, 0x38, 0x32], &[], 2, false),
    ("pmovzxwd", &[0x66, 0x0f, 0x38, 0x33], &[], 8, false), ("pmovzxwq", &[0x66, 0x0f, 0x38, 0x34], &[], 4, false), ("pmovzxdq", &[0x66, 0x0f, 0x38, 0x35], &[], 8, false),
    ("pmovsxbw", &[0x66, 0x0f, 0x38, 0x20], &[], 8, false), ("pmovsxbd", &[0x66, 0x0f, 0x38, 0x21], &[], 4, false), ("pmovsxbq", &[0x66, 0x0f, 0x38, 0x22], &[], 2, false),
    ("pmovsxwd", &[0x66, 0x0f, 0x38, 0x23], &[], 8, false), ("pmovsxwq", &[0x66, 0x0f, 0x38, 0x24], &[], 4, false), ("pmovsxdq", &[0x66, 0x0f, 0x38, 0x25], &[], 8, false),
    ("pmullw", &[0x66, 0x0f, 0xd5], &[], 16, false), ("pmulld", &[0x66, 0x0f, 0x38, 0x40], &[], 16, false), ("pmulhw", &[0x66, 0x0f, 0xe5], &[], 16, false), ("pmulhuw", &[0x66, 0x0f, 0xe4], &[], 16, false),
    ("pmaddwd", &[0x66, 0x0f, 0xf5], &[], 16, false), ("pmuludq", &[0x66, 0x0f, 0xf4], &[], 16, false), ("pmuldq", &[0x66, 0x0f, 0x38, 0x28], &[], 16, false),
    ("pminub", &[0x66, 0x0f, 0xda], &[], 16, false), ("pmaxub", &[0x66, 0x0f, 0xde], &[], 16, false), ("pminsw", &[0x66, 0x0f, 0xea], &[], 16, false), ("pmaxsw", &[0x66, 0x0f, 0xee], &[], 16, false),
    ("pminsb", &[0x66, 0x0f, 0x38, 0x38], &[], 16, false), ("pminsd", &[0x66, 0x0f, 0x38, 0x39], &[], 16, false), ("pminuw", &[0x66, 0x0f, 0x38, 0x3a], &[], 16, false), ("pminud", &[0x66, 0x0f, 0x38, 0x3b], &[], 16, false),
    ("pmaxsb", &[0x66, 0x0f, 0x38, 0x3c], &[], 16, false), ("pmaxsd", &[0x66, 0x0f, 0x38, 0x3d], &[], 16, false), ("pmaxuw", &[0x66, 0x0f, 0x38, 0x3e], &[], 16, false), ("pmaxud", &[0x66, 0x0f, 0x38, 0x3f], &[], 16, false),
    ("paddsb", &[0x66, 0x0f, 0xec], &[], 16, false), ("paddsw", &[0x66, 0x0f, 0xed], &[], 16, false), ("paddusb", &[0x66, 0x0f, 0xdc], &[], 16, false), ("paddusw", &[0x66, 0x0f, 0xdd], &[], 16, false),
    ("psubsb", &[0x66, 0x0f, 0xe8], &[], 16, false), ("psubsw", &[0x66, 0x0f, 0xe9], &[], 16, false), ("psubusb", &[0x66, 0x0f, 0xd8], &[], 16, false), ("psubusw", &[0x66, 0x0f, 0xd9], &[], 16, false),
    ("pavgb", &[0x66, 0x0f, 0xe0], &[], 16, false), ("pavgw", &[0x66, 0x0f, 0xe3], &[], 16, false), ("psadbw", &[0x66, 0x0f, 0xf6], &[], 16, false),
    ("pabsb", &[0x66, 0x0f, 0x38, 0x1c], &[], 16, false), ("pabsw", &[0x66, 0x0f, 0x38, 0x1d], &[], 16, false), ("pabsd", &[0x66, 0x0f, 0x38, 0x1e], &[], 16, false),
    ("pcmpeqq", &[0x66, 0x0f, 0x38, 0x29], &[], 16, false), ("pcmpgtq", &[0x66, 0x0f, 0x38, 0x37], &[], 16, false),
    ("psllw", &[0x66, 0x0f, 0xf1], &[], 16, false), ("pslld", &[0x66, 0x0f, 0xf2], &[], 16, false), ("psllq", &[0x66, 0x0f, 0xf3], &[], 16, false),
    ("psrlw", &[0x66, 0x0f, 0xd1], &[], 16, false), ("psrld", &[0x66, 0x0f, 0xd2], &[], 16, false), ("psrlq", &[0x66, 0x0f, 0xd3], &[], 16, false),
    ("psraw", &[0x66, 0x0f, 0xe1], &[], 16, false), ("psrad", &[0x66, 0x0f, 0xe2], &[], 16, false),
    ("cvtdq2ps", &[0x0f, 0x5b], &[], 16, false), ("cvtdq2pd", &[0xf3, 0x0f, 0xe6], &[], 8, false), ("cvtps2pd", &[0x0f, 0x5a], &[], 8, true), ("cvtpd2ps", &[0x66, 0x0f, 0x5a], &[], 16, true),
    ("cvttps2dq", &[0xf3, 0x0f, 0x5b], &[], 16, false), ("cvtps2dq", &[0x66, 0x0f, 0x5b], &[], 16, false),
    ("minps", &[0x0f, 0x5d], &[], 16, false), ("maxps", &[0x0f, 0x5f], &[], 16, false), ("minpd", &[0x66, 0x0f, 0x5d], &[], 16, false), ("maxpd", &[0x66, 0x0f, 0x5f], &[], 16, false),
    ("cmpps", &[0x0f, 0xc2], &[0, 1, 2, 3, 4, 5, 6, 7], 16, false), ("cmppd", &[0x66, 0x0f, 0xc2], &[0, 1, 2, 3, 4, 5, 6, 7], 16, false),
    ("haddps", &[0xf2, 0x0f, 0x7c], &[], 16, true), ("hsubps", &[0xf2, 0x0f, 0x7d], &[], 16, true), ("haddpd", &[0x66, 0x0f, 0x7c], &[], 16, true), ("hsubpd", &[0x66, 0x0f, 0x7d], &[], 16, true),
    // to a general register (eax)
    ("pmovmskb", &[0x66, 0x0f, 0xd7], &[], 0, false), ("movmskps", &[0x0f, 0x50], &[], 0, false), ("movmskpd", &[0x66, 0x0f, 0x50], &[], 0, false),
];
const IMM: &[u8] = &[0x00, 0x55, 0xaa, 0xff, 0xe4, 0x1b, 0x4e, 0xb1, 0x39, 0x93, 0x44, 0xee, 0x88, 0xdd, 0x50, 0xfa, 0xa0, 0xf5, 0xd8, 0x08, 0xc9, 0xd2, 0x27, 0x9c, 0x31];
/// Shifts by a fixed amount: opcode, /n, name.
const SHIFTS: &[(u8, u8, &str)] = &[(0x71, 6, "psllw i"), (0x72, 6, "pslld i"), (0x73, 6, "psllq i"), (0x73, 7, "pslldq"), (0x71, 2, "psrlw i"),
    (0x72, 2, "psrld i"), (0x73, 2, "psrlq i"), (0x73, 3, "psrldq"), (0x71, 4, "psraw i"), (0x72, 4, "psrad i")];

/// Every instruction of `lower_simd.rs`, with registers, with memory and after something that leaves one number and zeros, on
/// ordinary and extreme data. On x86-64 the processor says what is right, and `MEW_PACKED_GOLD=file` writes it down; on ARM64 that
/// file is what it is compared with.
#[test]
fn packed_instructions_match_the_processor() {
    let gold_path = std::env::var("MEW_PACKED_GOLD").ok();
    if cfg!(not(target_arch = "x86_64")) && gold_path.is_none() {
        return;
    }
    let mut cases: Vec<(String, Vec<u8>, bool)> = Vec::new();
    // xmm0 with xmm1, with itself, and with what rcx points to
    for &(name, op, imms, mem, nan) in PACKED {
        for (what, modrm) in [("reg", 0xc1u8), ("same", 0xc0), ("mem", 0x01)] {
            if what == "mem" && mem == 0 {
                continue;
            }
            for &imm in if imms.is_empty() { &[0u8][..] } else { imms } {
                let mut b = op.to_vec();
                b.push(modrm);
                if !imms.is_empty() {
                    b.push(imm);
                }
                // nothing, movd xmm1/xmm0 from a general register, movss xmm1, [rcx], movq xmm1, xmm2, movss xmm1, xmm2
                for (k, before) in [&[][..], &[0x66, 0x0f, 0x6e, 0xc8 | 2], &[0x66, 0x0f, 0x6e, 0xc0 | 2], &[0xf3, 0x0f, 0x10, 0x09], &[0xf3, 0x0f, 0x7e, 0xca], &[0xf3, 0x0f, 0x10, 0xca]].iter().enumerate() {
                    let full = [before, &b[..]].concat();
                    cases.push((format!("{name} {what} {imm:#x} after {k}"), full, nan));
                }
            }
        }
    }
    for &(op, n, name) in SHIFTS {
        for imm in [0u8, 1, 3, 4, 7, 8, 12, 15, 16, 17, 31, 32, 33, 63, 64, 255] {
            cases.push((format!("{name} {imm}"), vec![0x66, 0x0f, op, 0xc0 | n << 3, imm], false));
        }
    }
    let buf = unsafe {
        let p = libc::mmap(CODE as *mut _, 0x10000, libc::PROT_READ | libc::PROT_WRITE | if cfg!(target_arch = "x86_64") { libc::PROT_EXEC } else { 0 },
            libc::MAP_PRIVATE | libc::MAP_ANONYMOUS | crate::functest::MAP_FIXED_NOREPLACE, -1, 0);
        // the other test of this file may have left its page there
        if p as usize != CODE { CODE as *mut u8 } else { p as *mut u8 }
    };
    let data = CODE + 0xa000;
    let arena = crate::arena::WxArena::new();
    let mut rng = Rng(0x1234_5678_9abc_def1);
    let lane = |rng: &mut Rng| -> u32 {
        match rng.next() % 16 {
            0 => 0,
            1 => 0x8000_0000,
            2 => 0x7fc0_0000,                                       // NaN
            3 => 0x7f80_0000 | (rng.next() as u32 & 0x8000_0000),   // infinite
            4 => [0x4f00_0000u32, 0xcf00_0000, 0x4eff_ffff, 0xcf00_0001, 0x3f00_0000, 0xbf00_0000, 0x3fc0_0000, 0x4020_0000][rng.next() as usize % 8],
            5 => [0x7fff_ffffu32, 0xffff_ffff, 0x7fff_8000, 0x8000_7fff, 0x00ff_ff00, 0x7f80_807f][rng.next() as usize % 6],
            6 => rng.next() as u32 & 0x000f_000f,                   // small: shift counts and indices
            7 | 8 => (((rng.next() % 4000) as f32 - 2000.0) / 16.0).to_bits(),
            9 => rng.next() as u32 & 0x807f_ffff,                   // denormal
            10 => (rng.next() % 300) as u32,
            _ => rng.next() as u32,
        }
    };
    let rounds: usize = std::env::var("MEW_ROUNDS").ok().and_then(|v| v.parse().ok()).unwrap_or(24);
    let gold = if cfg!(target_arch = "x86_64") { Vec::new() } else { std::fs::read(gold_path.as_ref().unwrap()).unwrap() };
    let mut out: Vec<u8> = Vec::new();
    let (mut done, mut bad, mut arm) = (0, BTreeMap::<String, usize>::new(), 0usize);
    for (k, (name, body, nan)) in cases.iter().enumerate() {
        let full = [&body[..], &[0xc3]].concat();
        let lo = CODE as u64;
        let ins: BTreeMap<u64, Instruction> = Decoder::with_ip(64, &full, lo, DecoderOptions::NONE).iter().map(|i| (i.ip(), i)).collect();
        assert_eq!(ins.values().last().unwrap().mnemonic(), Mnemonic::Ret, "{name}");
        let d = DecodedFunction { entry: lo, bound_lo: lo, bound_hi: lo + full.len() as u64, instructions: ins, block_starts: BTreeSet::from([lo]),
            switches: HashMap::new(), tails: Default::default(), code_lo: lo, code_hi: lo + 0x1000 };
        arm += lower::compile_function_for_isa(&d, 0, true, lower::aarch64_android_isa(), true).unwrap().bytes.len();
        for round in 0..rounds {
            let mut regs: [u64; 16] = core::array::from_fn(|_| rng.next());
            regs[1] = data as u64 + 16 * (rng.next() % 4);
            regs[2] = lane(&mut rng) as u64;
            let mut xmm = [[0u8; 16]; 16];
            for x in xmm.iter_mut() {
                for i in 0..4 {
                    x[i * 4..i * 4 + 4].copy_from_slice(&lane(&mut rng).to_le_bytes());
                }
                if rng.next() % 4 == 0 {
                    for i in 0..2 {
                        let v = f32::from_bits(lane(&mut rng)) as f64;
                        x[i * 8..i * 8 + 8].copy_from_slice(&v.to_le_bytes());
                    }
                }
                if rng.next() % 4 == 0 {
                    x[1..8].fill(0);                                // a count for the shifts
                    x[0] %= 70;
                }
            }
            for i in 0..20 {
                unsafe { *((data + i * 4) as *mut u32) = lane(&mut rng) };
            }
            let at = (k * rounds + round) * 24;
            let (g, x): (u64, [u8; 16]) = if cfg!(target_arch = "x86_64") {
                let n = native(buf, body, &regs, &xmm);
                out.extend_from_slice(&n.0[0].to_le_bytes());
                out.extend_from_slice(&n.1[0]);
                (n.0[0], n.1[0])
            } else {
                (u64::from_le_bytes(gold[at..at + 8].try_into().unwrap()), gold[at + 8..at + 24].try_into().unwrap())
            };
            let j = run_jit(&arena, &d, &regs, &xmm).unwrap();
            let f = |v: &[u8; 16], k: usize| f32::from_le_bytes(v[k * 4..k * 4 + 4].try_into().unwrap());
            let h = |v: &[u8; 16], k: usize| f64::from_le_bytes(v[k * 8..k * 8 + 8].try_into().unwrap());
            let same = x == j.1[0]
                || *nan && ((0..4).all(|k| f(&x, k).to_bits() == f(&j.1[0], k).to_bits() || f(&x, k).is_nan() && f(&j.1[0], k).is_nan())
                    || (0..2).all(|k| h(&x, k).to_bits() == h(&j.1[0], k).to_bits() || h(&x, k).is_nan() && h(&j.1[0], k).is_nan()));
            done += 1;
            if !same || g != j.0[0] {
                let e = bad.entry(name.clone()).or_default();
                *e += 1;
                if *e == 1 && bad.len() <= 40 {
                    eprintln!("{name}: {:02x?} with {:02x?}, processor {g:x} {x:02x?}, JIT {:x} {:02x?}", xmm[0], xmm[1], j.0[0], j.1[0]);
                }
            }
        }
    }
    if let (Some(p), true) = (&gold_path, cfg!(target_arch = "x86_64")) {
        std::fs::write(p, &out).unwrap();
    }
    eprintln!("{} forms, {done} runs, {} forms different; {} bytes of ARM64 per form", cases.len(), bad.len(), arm / cases.len());
    assert!(bad.is_empty());
}

/// Every function of the game goes through the ARM64 backend. Prints time and size. `MEW_CACHE=dir` keeps the cache file
/// there, for `functest.rs` under an emulator.
#[test]
fn whole_game_translates() {
    let Ok(path) = std::env::var("MEW_EXE") else { return };
    let (base, img) = crate::pretranslate::map_file(&std::fs::read(path).unwrap()).unwrap();
    let pe = unsafe { MappedPe::from_memory(base, img.as_ptr(), img.len()) };
    let keep = std::env::var("MEW_CACHE").ok();
    let dir = keep.as_ref().map_or(std::env::temp_dir().join("mewjit-test"), |d| d.into());
    let threads = std::env::var("MEW_THREADS").ok().and_then(|v| v.parse().ok()).unwrap_or(8);
    let t0 = std::time::Instant::now();
    let o = crate::pretranslate::run(&pe, &crate::code_sha16(&pe), &dir, threads, lower::aarch64_android_isa(), &|_, _| true).unwrap();
    eprintln!("{} functions, {} failed, {} MB of code, {:.1} s with {threads} threads", o.functions, o.failed, o.code_bytes >> 20, t0.elapsed().as_secs_f32());
    if keep.is_none() {
        let _ = std::fs::remove_dir_all(dir);
    }
    assert!(o.failed * 1000 < o.functions);
}

/// No function of the game reads a flag before setting it: what lets a jump to another function drop them.
#[test]
fn no_function_expects_flags() {
    let Ok(path) = std::env::var("MEW_EXE") else { return };
    let (base, img) = crate::pretranslate::map_file(&std::fs::read(path).unwrap()).unwrap();
    let pe = unsafe { MappedPe::from_memory(base, img.as_ptr(), img.len()) };
    let seeds = crate::pretranslate::seeds(&pe);
    let mut starts: BTreeSet<u64> = seeds.iter().copied().collect();
    let mut tails = 0;
    for &va in &seeds {
        let Ok(d) = crate::decoder::decode_function(&pe, va, 0) else { continue };
        tails += d.tails.len();
        starts.extend(&d.tails);
    }
    let mut readers = Vec::new();
    for &va in &starts {
        // a fragment of a function is not a function
        if pe.pdata_range_for(va).is_some() && !pe.starts_function(va) {
            continue;
        }
        let (mut pc, mut set) = (va, 0u32);
        for _ in 0..200 {
            let at = (pc - base) as usize;
            let i = Decoder::with_ip(64, &img[at..(at + 15).min(img.len())], pc, DecoderOptions::NONE).decode();
            if i.is_invalid() || i.mnemonic() == Mnemonic::Int3 {
                break;
            }
            // DF always crosses
            if i.rflags_read() & !iced_x86::RflagsBits::DF & !set != 0 {
                readers.push((va, i.to_string()));
                break;
            }
            set |= i.rflags_modified();
            pc = match i.flow_control() {
                FlowControl::Next => i.next_ip(),
                FlowControl::UnconditionalBranch if i.op0_kind() == OpKind::NearBranch64 => i.near_branch_target(),
                _ => break,
            };
        }
    }
    eprintln!("{} functions, {tails} jumps to another one", starts.len());
    for (va, i) in readers.iter().take(20) {
        eprintln!("{va:x} {i}");
    }
    assert!(tails > 1000 && readers.is_empty());
}
