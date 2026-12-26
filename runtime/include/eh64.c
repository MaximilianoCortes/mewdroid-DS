/*
 * eh64.c - see eh64.h.
 *
 * Two halves. The first is an ordinary x64 virtual unwind, run over GUEST
 * registers and the GUEST stack using the original image's .pdata/.xdata: the
 * lifter pushes real return addresses and executes the original prologues, so
 * the frames the unwind data describes are the frames that are really there.
 * The second reads the FuncInfo behind __CxxFrameHandler4 to decide which of
 * those frames catches, and what the ones in between have to destroy.
 *
 * Everything is read out of the loaded guest image, so no table has to be
 * generated alongside the lifted code and none can go stale against it.
 */

#define ES3_JMP_IMPL
#include "cpu64.h"

#include <stdio.h>
#include <string.h>

uint64_t es3_eh_image_base;     /* set by the loader */
int      g_eh_trace;

extern void dispatch(CPU *c, uint64_t target);
extern int  es3_cs_depth_get(void);
extern void es3_cs_depth_set(int d);

static __thread es3_ehframe_t *eh_top;

void es3_eh_push(es3_ehframe_t *f, uint64_t func, es3_jmp_buf *jb)
{
    f->prev = eh_top;
    f->jb = jb;
    f->func = func;
    f->resume = 0;
    f->cs_depth = es3_cs_depth_get();
    eh_top = f;
}

void es3_eh_pop(es3_ehframe_t *f) { eh_top = f->prev; }

es3_ehframe_t **es3_eh_top(void) { return &eh_top; }

/* ---- image access ---------------------------------------------------------
 * RVAs, because every pointer in unwind and EH data is one. */
static uint8_t *img(uint32_t rva)
{
    return (uint8_t *)(es3_eh_image_base + rva);
}

static uint32_t ru32(uint32_t rva)
{
    uint32_t v;
    memcpy(&v, img(rva), 4);
    return v;
}

static uint16_t ru16(uint32_t rva)
{
    uint16_t v;
    memcpy(&v, img(rva), 2);
    return v;
}

static int32_t ri32(uint32_t rva)
{
    int32_t v;
    memcpy(&v, img(rva), 4);
    return v;
}

typedef struct { uint32_t begin, end, unwind; } rfunc_t;

static rfunc_t *pdata;
static uint32_t pdata_n;
static uint32_t g_image_size, g_code_end;

static void eh_init(void)
{
    uint32_t pe, dd;
    if (__atomic_load_n(&pdata, __ATOMIC_ACQUIRE) || !es3_eh_image_base) return;
    pe = ru32(0x3c);
    /* OptionalHeader at pe+0x18, data directories 0x70 into it, exception is
     * entry 3. */
    dd = pe + 0x18 + 0x70 + 3 * 8;
    pdata_n = ru32(dd + 4) / 12;
    g_image_size = ru32(pe + 0x18 + 56);
    g_code_end = ru32(pe + 0x18 + 20) + ru32(pe + 0x18 + 4);    /* BaseOfCode + SizeOfCode */
    /* Last: another thread that sees it set takes the other two as good. */
    __atomic_store_n(&pdata, (rfunc_t *)img(ru32(dd)), __ATOMIC_RELEASE);
}

static rfunc_t *pdata_find(uint32_t rva)
{
    int lo = 0, hi = (int)pdata_n - 1;
    while (lo <= hi) {
        int m = (lo + hi) / 2;
        if (rva < pdata[m].begin) hi = m - 1;
        else if (rva >= pdata[m].end) lo = m + 1;
        else return &pdata[m];
    }
    return 0;
}

/* ---- virtual unwind -------------------------------------------------------
 * Unwinds one guest frame: restores the non-volatile registers it saved, pops
 * the return address, and leaves *pc and c->rsp describing its caller.
 *
 * The non-volatiles matter as much as rsp does. The lifted body executed the
 * `push rbx` and never reached the matching `pop`, so a frame that catches
 * without this resumes with a callee's value in its own register - which does
 * not fault, and is wrong in a way nothing reports.
 */
static uint64_t *gpr(CPU *c, int n) { return &((uint64_t *)c)[n]; }

/* Where this frame's locals are measured from: rsp once the prologue has run,
 * which is what rsp already is at a call site in the body - unless the function
 * keeps a frame register, and then it is that. Every EH offset (the catch
 * object, the unwind help slot) is relative to this. */
static uint64_t frame_establisher(CPU *c, const rfunc_t *rf)
{
    uint32_t u;
    uint8_t fr, freg, foff, ncodes;

    if (!rf) return c->rsp;
    u = rf->unwind;
    for (;;) {
        uint8_t ver_flags = *img(u);
        ncodes = *img(u + 2);
        fr = *img(u + 3);
        freg = fr & 0xf;
        foff = fr >> 4;
        if (freg) return *gpr(c, freg) - (uint64_t)foff * 16;
        if (!(ver_flags & 0x20)) break;                 /* UNW_FLAG_CHAININFO */
        u = ru32(u + 4 + (((uint32_t)ncodes + 1) & ~1u) * 2 + 8);
    }
    return c->rsp;
}

static int unwind_one(CPU *c, uint64_t *pc, uint64_t *establisher)
{
    uint32_t rva = (uint32_t)(*pc - es3_eh_image_base);
    rfunc_t *rf = pdata_find(rva);
    uint32_t u, off;
    uint64_t frame_base;

    if (!rf) {                          /* leaf: only a return address */
        if (establisher) *establisher = c->rsp;
        *pc = rd64(c->rsp);
        c->rsp += 8;
        return *pc != 0;
    }
    u = rf->unwind;
    off = rva - rf->begin;
    frame_base = c->rsp;

    for (;;) {
        uint8_t ver_flags = *img(u);
        uint8_t ncodes = *img(u + 2);
        uint8_t fr = *img(u + 3);
        uint8_t freg = fr & 0xf, foff = fr >> 4;
        uint32_t codes = u + 4;
        int i;

        /* A frame register pins the establisher frame independently of how far
         * into the prologue we are, which is what the EH offsets are relative
         * to. */
        if (freg) frame_base = *gpr(c, freg) - (uint64_t)foff * 16;

        for (i = 0; i < ncodes; ) {
            uint8_t coff = *img(codes + i * 2);
            uint8_t opinfo = *img(codes + i * 2 + 1);
            uint8_t op = opinfo & 0xf, info = opinfo >> 4;
            int slots = 1;
            int apply = coff <= off;

            switch (op) {
            case 0:                                     /* PUSH_NONVOL */
                if (apply) {
                    *gpr(c, info) = rd64(c->rsp);
                    c->rsp += 8;
                }
                break;
            case 1:                                     /* ALLOC_LARGE */
                if (info == 0) {
                    slots = 2;
                    if (apply) c->rsp += (uint64_t)ru16(codes + (i + 1) * 2) * 8;
                } else {
                    slots = 3;
                    if (apply) c->rsp += ru32(codes + (i + 1) * 2);
                }
                break;
            case 2:                                     /* ALLOC_SMALL */
                if (apply) c->rsp += (uint64_t)info * 8 + 8;
                break;
            case 3:                                     /* SET_FPREG */
                if (apply) c->rsp = *gpr(c, freg) - (uint64_t)foff * 16;
                break;
            case 4:                                     /* SAVE_NONVOL */
                slots = 2;
                if (apply)
                    *gpr(c, info) =
                        rd64(frame_base + (uint64_t)ru16(codes + (i + 1) * 2) * 8);
                break;
            case 5:                                     /* SAVE_NONVOL_FAR */
                slots = 3;
                if (apply)
                    *gpr(c, info) = rd64(frame_base + ru32(codes + (i + 1) * 2));
                break;
            case 8:                                     /* SAVE_XMM128 */
                slots = 2;
                if (apply) rd128(frame_base + (uint64_t)ru16(codes + (i + 1) * 2) * 16, &c->xmm[info]);
                break;
            case 9:                                     /* SAVE_XMM128_FAR */
                slots = 3;
                if (apply) rd128(frame_base + ru32(codes + (i + 1) * 2), &c->xmm[info]);
                break;
            default: break;                             /* PUSH_MACHFRAME */
            }
            i += slots;
        }
        if (ver_flags & 0x20) {                         /* UNW_FLAG_CHAININFO */
            uint32_t chain = u + 4 + (((uint32_t)ncodes + 1) & ~1u) * 2;
            u = ru32(chain + 8);
            off = 0xffffffffu;                          /* parent codes all apply */
            continue;
        }
        break;
    }
    if (establisher) *establisher = c->rsp;
    *pc = rd64(c->rsp);
    c->rsp += 8;
    return *pc != 0;
}

/* ---- __CxxFrameHandler4 data ----------------------------------------------
 * What MSVC 2019 and later write for x64: a function, its unwind map, its try blocks and its map from addresses to states,
 * with most numbers packed in 1 to 5 bytes. Mewgenics has 11,810 functions like this. The __CxxFrameHandler3 format of the
 * older compilers is left in five, from the CRT, and none of those has a try block. */
typedef struct {
    uint32_t fn;                                        /* where the function starts */
    uint8_t  head;
    uint32_t unwind_map, try_map, ip_map;
    uint32_t parent_frame;                              /* catch funclets: where they keep the frame of their function */
} funcinfo_t;
#define FI_CATCH     0x01
#define FI_SEPARATED 0x02
#define FI_BBT       0x04
#define FI_UNWIND    0x08
#define FI_TRY       0x10
#define FI_NOEXCEPT  0x40

typedef struct { uint32_t low, high, catch_high, handlers; } tryblock_t;
typedef struct {
    uint32_t adjectives, type, obj_off, funclet;
    uint32_t cont[2];                                   /* where to go on, by the number the funclet returns */
    int      n_cont;
} handler_t;
#define HT_CONST     0x01
#define HT_VOLATILE  0x02
#define HT_UNALIGNED 0x04
#define HT_REFERENCE 0x08

/* The number of trailing ones says how many bytes follow; the value is what is left above them. */
static uint32_t r_num(uint32_t *p)
{
    uint8_t b = *img(*p);
    uint32_t v, a = *p;
    if (!(b & 1))      { *p += 1; return b >> 1; }
    if (!(b & 2))      { *p += 2; return (uint32_t)ru16(a) >> 2; }
    if (!(b & 4))      { *p += 3; v = ru16(a) | (uint32_t)*img(a + 2) << 16; return v >> 3; }
    if (!(b & 8))      { *p += 4; return ru32(a) >> 4; }
    *p += 5;
    return ru32(a + 1);
}
static uint32_t r_rva(uint32_t *p) { uint32_t v = ru32(*p); *p += 4; return v; }

static int funcinfo_at(const rfunc_t *rf, funcinfo_t *fi)
{
    uint32_t u = rf->unwind, p;
    uint8_t flags = *img(u) >> 3;

    if ((flags & 4) || !(flags & 3)) return 0;          /* no UNW_FLAG_EHANDLER nor UNW_FLAG_UHANDLER */
    p = ru32(u + 4 + (((uint32_t)*img(u + 2) + 1) & ~1u) * 2 + 4);
    /* The other personality routines keep something else here: __C_specific_handler, how many scopes it has;
     * __GSHandlerCheck, the place of its cookie in the stack; __CxxFrameHandler3, a structure that starts with a magic
     * number. The tables come after the code, and no count or stack is that large. */
    if (p < g_code_end || p >= g_image_size - 64 || (ru32(p) & 0xfffffff0u) == 0x19930520u) return 0;
    memset(fi, 0, sizeof *fi);
    fi->fn = rf->begin;
    fi->head = *img(p++);
    if (fi->head & (FI_SEPARATED | 0x80)) return 0;
    if (fi->head & FI_BBT) r_num(&p);
    if (fi->head & FI_UNWIND) fi->unwind_map = r_rva(&p);
    if (fi->head & FI_TRY) fi->try_map = r_rva(&p);
    fi->ip_map = r_rva(&p);
    if (fi->head & FI_CATCH) fi->parent_frame = r_num(&p);
    return 1;
}

/* The return address itself, and not the call before it: the compiler places the borders of the states for that. */
static int state_at(const funcinfo_t *fi, uint32_t rva)
{
    uint32_t p = fi->ip_map, n, at = fi->fn;
    int st = -1;
    if (!p) return -1;
    for (n = r_num(&p); n; n--) {
        at += r_num(&p);
        if (at > rva) break;
        st = (int)r_num(&p) - 1;
    }
    return st;
}

static uint32_t next_try(uint32_t *p, tryblock_t *t)
{
    t->low = r_num(p); t->high = r_num(p); t->catch_high = r_num(p);
    return t->handlers = r_rva(p);
}

static void next_handler(uint32_t *p, uint32_t fn, handler_t *h)
{
    uint8_t b = *img((*p)++);
    memset(h, 0, sizeof *h);
    if (b & 1) h->adjectives = r_num(p);
    if (b & 2) h->type = r_rva(p);
    if (b & 4) h->obj_off = r_num(p);
    h->funclet = r_rva(p);
    h->n_cont = b >> 4 & 3;
    if (h->n_cont > 2) h->n_cont = 2;
    for (int i = 0; i < h->n_cont; i++) h->cont[i] = b & 8 ? r_rva(p) : fn + r_num(p);
}

static const char *td_name(uint32_t td)
{
    return td ? (const char *)img(td + 16) : 0;
}

/* ThrowInfo: +0 attributes (HT_CONST, …), +4 destructor, +12 the types it can be caught as.
 * Each of those: +0 properties, +4 type, +8 +12 +16 where that base is, +20 size, +24 copy constructor. */
#define CT_SIMPLE       1
#define CT_BY_REFERENCE 2
#define CT_VIRTUAL_BASE 4

/* Does this catch accept the thrown type? *ct is the entry it matched, 0 for catch (...). */
static int catch_matches(const handler_t *h, uint32_t ti, uint32_t *ct)
{
    uint32_t cta, n, i, attr = ru32(ti);
    const char *want = td_name(h->type);

    *ct = 0;
    if (!want || !*want) return 1;                      /* catch (...) */
    if ((attr & HT_CONST) && !(h->adjectives & HT_CONST)) return 0;
    if ((attr & HT_VOLATILE) && !(h->adjectives & HT_VOLATILE)) return 0;
    if ((attr & HT_UNALIGNED) && !(h->adjectives & HT_UNALIGNED)) return 0;
    cta = ru32(ti + 12);
    if (!cta) return 0;
    n = ru32(cta);
    for (i = 0; i < n && i < 64; i++) {
        uint32_t t = ru32(cta + 4 + 4 * i);
        const char *have = td_name(ru32(t + 4));
        if (!have || strcmp(have, want)) continue;
        if ((ru32(t) & CT_BY_REFERENCE) && !(h->adjectives & HT_REFERENCE)) continue;
        *ct = t;
        return 1;
    }
    return 0;
}

static uint64_t base_of(uint64_t obj, uint32_t ct)
{
    uint64_t p = obj + (uint64_t)(int64_t)ri32(ct + 8);
    int32_t pdisp = ri32(ct + 12);
    if (pdisp >= 0) p += (uint64_t)(int64_t)(pdisp + (int32_t)rd32(rd64(obj + (uint64_t)pdisp) + (uint64_t)(int64_t)ri32(ct + 16)));
    return p;
}

/* ---- running guest code while throwing ------------------------------------
 * Below the frame that throws, which still holds the exception. Two return addresses that are not in the image tell a
 * throw inside that code where it is: a catch block goes on in the function it belongs to; a destructor that throws, or
 * anything else the host called, ends the search as it does on Windows. */
#define RET_CATCH 0x00000000E5E2FFE0ull
#define RET_HOST  0x00000000E5E2FFD0ull

static uint64_t guest_call(CPU *c, const CPU *frame, uint64_t rsp, uint64_t ret, uint64_t fn, uint64_t a, uint64_t b, uint64_t d)
{
    struct w64_hot *hot = c->hot;
    *c = *frame;
    c->hot = hot;
    c->rsp = rsp;
    c->rcx = a;
    c->rdx = b;
    c->r8 = d;
    push64(c, ret);
    dispatch(c, fn);
    return c->rax;
}

/* A catch block that is running. */
typedef struct active_catch {
    struct active_catch *prev;
    es3_ehframe_t *f;                                   /* the function it belongs to, */
    CPU            at;                                  /* its registers, */
    uint64_t       pc;                                  /* and where it was */
    tryblock_t     tb;
    uint64_t       obj, throw_info;
} active_catch_t;
static __thread active_catch_t *t_catches;

/* ---- the walk -------------------------------------------------------------
 * From the throw outwards, one function of the game at a time. */
typedef struct {
    CPU             at;                                 /* the registers this function sees */
    uint64_t        pc;
    es3_ehframe_t  *f;                                  /* landing pads from here on */
    active_catch_t *catches;                            /* catch blocks from here on */
    /* the function we are in */
    int             has_info, state;
    funcinfo_t      fi;
    uint64_t        frame;                              /* what its locals are measured from */
    active_catch_t *owner;                              /* set when we got here from one of its catch blocks */
} walk_t;

static int in_image(uint64_t pc) { return pc > es3_eh_image_base && pc < es3_eh_image_base + g_image_size; }

/* Look at the function that w->pc is in. 0: there is no more to walk. */
static int walk_enter(walk_t *w)
{
    rfunc_t *rf;
    w->owner = 0;
    if (w->pc == RET_CATCH && w->catches) {
        active_catch_t *a = w->owner = w->catches;
        w->catches = a->prev;
        w->at = a->at;
        w->pc = a->pc;
        w->f = a->f;
    }
    if (!in_image(w->pc)) return 0;
    rf = pdata_find((uint32_t)(w->pc - es3_eh_image_base));
    w->has_info = rf && funcinfo_at(rf, &w->fi);
    if (!w->has_info) return 1;
    w->frame = frame_establisher(&w->at, rf);
    if (w->fi.head & FI_CATCH) w->frame = rd64(w->frame + w->fi.parent_frame);
    /* Left by its catch block, the try block is over and what was outside it is not. */
    w->state = w->owner ? (int)w->owner->tb.low : state_at(&w->fi, (uint32_t)(w->pc - es3_eh_image_base));
    /* Its landing pad: the next one of this function, since it can be in the stack more than once. */
    for (es3_ehframe_t *f = w->f; f; f = f->prev)
        if (f->func == es3_eh_image_base + w->fi.fn) { w->f = f; break; }
    return 1;
}

static int walk_out(walk_t *w)
{
    if (w->has_info && w->f && w->f->func == es3_eh_image_base + w->fi.fn) w->f = w->f->prev;
    return unwind_one(&w->at, &w->pc, 0);
}

/* The catch block of this function that takes the exception, if there is one. */
static int walk_catch(const walk_t *w, uint32_t ti, tryblock_t *tb, handler_t *h, uint32_t *ct)
{
    uint32_t p = w->fi.try_map, n;
    if (!w->has_info || !p) return 0;
    for (n = r_num(&p); n; n--) {                       /* inner ones first */
        uint32_t q, k;
        next_try(&p, tb);
        if (w->state < (int)tb->low || w->state > (int)tb->high) continue;
        if (w->owner && tb->high < w->owner->tb.catch_high) continue;   /* the one we come from, or one inside it */
        q = tb->handlers;
        for (k = r_num(&q); k; k--) {
            next_handler(&q, w->fi.fn, h);
            if (catch_matches(h, ti, ct)) return 1;
        }
    }
    return 0;
}

/* Destroy what this function had alive, from its state down to `target`. */
static void walk_destroy(CPU *c, const walk_t *w, int target, uint64_t rsp)
{
    uint32_t p, n, at, first, stop;
    if (!w->has_info || !w->fi.unwind_map || w->state <= target) return;
    p = w->fi.unwind_map;
    n = r_num(&p);
    if (w->state >= (int)n) return;
    first = at = p;
    stop = 0;
    for (int i = 0; i < w->state; i++) {                /* entries have no fixed size */
        uint32_t t;
        if (i == target) stop = at;
        t = r_num(&at);
        if (t & 3) at += 4;
        if ((t & 3) == 1 || (t & 3) == 2) r_num(&at);
    }
    while (at >= first && at > stop) {
        uint32_t e = at, t = r_num(&at), kind = t & 3, back = t >> 2;
        if (kind) {
            uint64_t fn = es3_eh_image_base + r_rva(&at);
            if (kind == 3) guest_call(c, &w->at, rsp, RET_HOST, fn, w->frame, w->frame, 0);
            else {
                uint64_t o = w->frame + r_num(&at);
                guest_call(c, &w->at, rsp, RET_HOST, fn, kind == 2 ? rd64(o) : o, w->frame, 0);
            }
        }
        if (!back || back > e) break;
        at = e - back;                                  /* the state around it; before the first one, none */
    }
}

/* Nobody can see this exception any more. */
static void drop_exception(CPU *c, const CPU *frame, uint64_t rsp, uint64_t obj, uint64_t throw_info, const active_catch_t *others)
{
    uint32_t dtor;
    for (; others; others = others->prev) if (others->obj == obj) return;       /* one outside threw it again */
    dtor = obj && throw_info ? ru32((uint32_t)(throw_info - es3_eh_image_base) + 4) : 0;
    if (dtor) guest_call(c, frame, rsp, RET_HOST, es3_eh_image_base + dtor, obj, 0, 0);
}

static void eh_log(const char *what, const walk_t *w)
{
    if (g_eh_trace)
        fprintf(stderr, "[eh] %s %#llx fn %#llx state %d\n", what, (unsigned long long)w->pc,
                (unsigned long long)(w->has_info ? es3_eh_image_base + w->fi.fn : 0), w->has_info ? w->state : -1);
}

/* ---- the throw ------------------------------------------------------------
 * In two passes, as on Windows: first find who catches, without touching anything, so that an exception nobody wants
 * is reported from where it was thrown; then destroy the locals of every function in between, and run the catch block. */
int es3_eh_throw(CPU *c, uint64_t ret_pc, uint64_t obj, uint64_t throw_info)
{
    const CPU thrown = *c;
    const uint64_t rsp = (c->rsp - 0x100) & ~(uint64_t)15;
    walk_t w, start;
    tryblock_t tb;
    handler_t h;
    uint32_t ct = 0, ti;
    int depth, found = 0;
    active_catch_t now;
    uint64_t cont;

    if (!ret_pc) return 0;
    eh_init();
    if (!pdata) return 0;
    if (!obj && !throw_info && t_catches) {             /* throw; */
        obj = t_catches->obj;
        throw_info = t_catches->throw_info;
    }
    if (!obj || !in_image(throw_info)) return 0;
    ti = (uint32_t)(throw_info - es3_eh_image_base);

    memset(&w, 0, sizeof w);
    w.at = thrown;
    w.pc = ret_pc;
    w.f = eh_top;
    w.catches = t_catches;
    start = w;
    for (depth = 0; depth < 4096 && walk_enter(&w); depth++) {
        eh_log("in", &w);
        if (walk_catch(&w, ti, &tb, &h, &ct)) { found = 1; break; }
        if (w.has_info && (w.fi.head & FI_NOEXCEPT)) break;     /* std::terminate */
        if (!walk_out(&w)) break;
    }
    if (!found || !w.f || w.f->func != es3_eh_image_base + w.fi.fn) {
        eh_log(found ? "no landing pad" : "nobody catches it, stopped at", &w);
        return 0;
    }

    for (w = start; walk_enter(&w) && depth-- > 0; walk_out(&w)) {
        walk_destroy(c, &w, -1, rsp);
        if (w.owner && w.owner->obj != obj) drop_exception(c, &w.at, rsp, w.owner->obj, w.owner->throw_info, w.catches);
    }
    walk_destroy(c, &w, (int)tb.low, rsp);
    if (w.owner && w.owner->obj != obj) drop_exception(c, &w.at, rsp, w.owner->obj, w.owner->throw_info, w.catches);

    if (h.obj_off && ct) {                              /* the variable of the catch, a local of its function */
        uint64_t to = w.frame + h.obj_off;
        uint32_t props = ru32(ct), size = ru32(ct + 20), copy = ru32(ct + 24);
        if (h.adjectives & HT_REFERENCE) wr64(to, base_of(obj, ct));
        else if (props & CT_SIMPLE) {
            memmove((void *)(uintptr_t)to, (void *)(uintptr_t)obj, size);
            if (size == 8 && rd64(to)) wr64(to, base_of(rd64(to), ct));
        } else if (!copy) memmove((void *)(uintptr_t)to, (void *)(uintptr_t)base_of(obj, ct), size);
        else guest_call(c, &w.at, rsp, RET_HOST, es3_eh_image_base + copy, to, base_of(obj, ct), props & CT_VIRTUAL_BASE ? 1 : 0);
    }

    now.prev = w.catches;
    now.f = w.f;
    now.at = w.at;
    now.pc = w.pc;
    now.tb = tb;
    now.obj = obj;
    now.throw_info = throw_info;
    t_catches = &now;
    /* A funclet reaches the locals of its function through rdx and returns where to go on. */
    cont = guest_call(c, &w.at, rsp, RET_CATCH, es3_eh_image_base + h.funclet, w.frame, w.frame, 0);
    if (cont < (uint64_t)h.n_cont) cont = es3_eh_image_base + h.cont[cont];
    t_catches = now.prev;
    drop_exception(c, &w.at, rsp, obj, throw_info, t_catches);
    eh_log("caught in", &w);

    {
        struct w64_hot *hot = c->hot;
        *c = w.at;
        c->hot = hot;
        c->rax = c->rip = cont;
    }
    w.f->resume = cont;
    es3_cs_depth_set(w.f->cs_depth);
    eh_top = w.f;
    es3_longjmp(*w.f->jb);
}
