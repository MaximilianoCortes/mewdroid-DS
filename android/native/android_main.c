/*
 * android_main.c - SDL3 entry on Android. SDLActivity calls SDL_main on its SDLThread with
 * the arguments MewActivity.getArguments() returns: <game dir> <user dir>.
 *
 * Debug switches come from the system property debug.mew.env ("W64_TRACE=1;W64_GLCHECK=1").
 */
#define _GNU_SOURCE
#include "w64.h"
#include "mew_build.h"
#include "mew_scan.h"
#include <fcntl.h>
#include <SDL3/SDL.h>
#include <android/log.h>
#include <dirent.h>
#include <jni.h>
#include <math.h>
#include <pthread.h>
#include <sys/stat.h>
#include <sys/system_properties.h>
#include <unistd.h>

extern int w64_gles, w64_glcheck;
void w64_set_mouse_mode(int mode);
int  w64_get_mouse_mode(void);
void w64_set_middle_hold(int on);
int  w64_get_middle_hold(void);
void w64_set_display_hz(int hz);
void w64_hint_set_target_fps(int fps);
void w64_inject_mouse_rel(float dx, float dy);
void w64_inject_mouse_click(int btn);
void w64_inject_mouse_wheel(float dy);

extern void w64_frameskip_wake(void) __attribute__((weak));
extern size_t w64_arena_trim(int aggressive) __attribute__((weak));

static volatile uint64_t g_panel_epoch = 1;
static inline void panel_bump(void)
{
    __atomic_fetch_add(&g_panel_epoch, 1, __ATOMIC_RELEASE);
    if (w64_frameskip_wake) w64_frameskip_wake();
}

JNIEXPORT void JNICALL Java_ch_plum_mewgenics_MewActivity_nativeSetMouseMode(JNIEnv *e, jclass c, jint m) { (void)e; (void)c; w64_set_mouse_mode((int)m); panel_bump(); }
JNIEXPORT jint JNICALL Java_ch_plum_mewgenics_MewActivity_nativeGetMouseMode(JNIEnv *e, jclass c)         { (void)e; (void)c; return (jint)w64_get_mouse_mode(); }
JNIEXPORT void JNICALL Java_ch_plum_mewgenics_MewActivity_nativeSetDisplayRefresh(JNIEnv *e, jclass c, jint hz)
{
    (void)e; (void)c;
    w64_set_display_hz((int)hz);
}
JNIEXPORT void JNICALL Java_ch_plum_mewgenics_MewActivity_nativeSetFrameCap(JNIEnv *e, jclass c, jint fps)
{
    (void)e; (void)c;
    w64_hint_set_target_fps((int)fps);
}
JNIEXPORT void JNICALL Java_ch_plum_mewgenics_MewActivity_nativeTrimMemory(JNIEnv *e, jclass c, jint level)
{
    (void)e; (void)c;
    extern void w64_request_gl_trim(void) __attribute__((weak));
    if (w64_arena_trim) w64_arena_trim(level >= 15 ? 1 : 0);
    if (w64_request_gl_trim) w64_request_gl_trim();
}
JNIEXPORT void JNICALL Java_ch_plum_mewgenics_MewActivity_nativeInjectMouseRel(JNIEnv *e, jclass c, jfloat dx, jfloat dy) { (void)e; (void)c; w64_inject_mouse_rel((float)dx, (float)dy); if (w64_frameskip_wake) w64_frameskip_wake(); }
JNIEXPORT void JNICALL Java_ch_plum_mewgenics_MewActivity_nativeInjectMouseClick(JNIEnv *e, jclass c, jint btn)           { (void)e; (void)c; w64_inject_mouse_click((int)btn); if (w64_frameskip_wake) w64_frameskip_wake(); }
JNIEXPORT void JNICALL Java_ch_plum_mewgenics_MewActivity_nativeInjectMouseWheel(JNIEnv *e, jclass c, jfloat dy)          { (void)e; (void)c; w64_inject_mouse_wheel((float)dy); if (w64_frameskip_wake) w64_frameskip_wake(); }
JNIEXPORT jlong JNICALL Java_ch_plum_mewgenics_MewPanel_nativePanelEpoch(JNIEnv *e, jclass c)
{
    (void)e; (void)c;
    return (jlong)__atomic_load_n(&g_panel_epoch, __ATOMIC_ACQUIRE);
}
extern int w64_game_running(void);
JNIEXPORT jint JNICALL Java_ch_plum_mewgenics_MewActivity_nativeFrames(JNIEnv *e, jclass c) { (void)e; (void)c; return w64_game_running(); }
/* "Performance report": a line from the Java side (temperature state, free memory) into runtime.log */
JNIEXPORT void JNICALL Java_ch_plum_mewgenics_MewActivity_nativeDiag(JNIEnv *e, jclass c, jstring line)
{
    (void)c; if (!line) return;
    const char *s = (*e)->GetStringUTFChars(e, line, NULL);
    if (s) { w64_log("[diag] %s", s); (*e)->ReleaseStringUTFChars(e, line, s); }
}
JNIEXPORT void JNICALL Java_ch_plum_mewgenics_MewActivity_nativeSetMiddleHold(JNIEnv *e, jclass c, jboolean on) { (void)e; (void)c; w64_set_middle_hold(on ? 1 : 0); if (w64_frameskip_wake) w64_frameskip_wake(); }
JNIEXPORT jboolean JNICALL Java_ch_plum_mewgenics_MewActivity_nativeGetMiddleHold(JNIEnv *e, jclass c)    { (void)e; (void)c; return w64_get_middle_hold() ? JNI_TRUE : JNI_FALSE; }

/* ---- Panel de la pantalla de abajo: líneas del registro del juego en directo ----------------
 * mew_log_hook lo llama L_000140952760 (ver tools/mew_panel_patch.py) con el mensaje (rdx) de cada línea
 * de logs/debug.log, un std::string de MSVC: datos en línea si capacity <= 15, si no un puntero;
 * size en +0x10 y capacity en +0x18. Se guardan solo las líneas de combate en un búfer que el panel
 * vacía con nativePollLog() unas veces por segundo. */
static pthread_mutex_t g_panel_mx = PTHREAD_MUTEX_INITIALIZER;
static char g_panel_buf[32768];
static size_t g_panel_len;

static int panel_interesting(const char *s, size_t n)
{
    static const struct { const char *k; size_t len; } keys[] = {
        { "TURN", 4 }, { "LOAD LEVEL", 10 }, { "Trigger Ability", 15 }, { "character died", 14 },
        { "killed by", 9 }, { "BATTLE", 6 }, { "Battle", 6 }, { "battle", 6 },
        { "ROUND", 5 }, { "Round", 5 }, { "popped", 6 }, { "Starting Game", 13 },
        { "Map group gen", 13 }   /* partida cargada / mapa de aventura */
    };
    for (size_t k = 0; k < sizeof keys / sizeof *keys; k++) {
        if (n >= keys[k].len && memmem(s, n, keys[k].k, keys[k].len)) return 1;
    }
    return 0;
}

void mew_log_hook(const void *msg)
{
    if (!msg) return;
    const unsigned char *p = msg;
    uint64_t size = *(const uint64_t *)(p + 0x10), cap = *(const uint64_t *)(p + 0x18);
    if (size == 0 || size > 1024 || cap < size || cap > (1u << 20)) return; /* no parece un std::string */
    const char *data = cap > 15 ? *(const char *const *)p : (const char *)p;
    if (!data) return;
    if (!panel_interesting(data, (size_t)size)) return;
    static int first = 1, cada = 0, copiar = 0;
    if (first) { first = 0; w64_log("[panel] primera línea de combate: %.60s", data); }
    /* `setprop debug.mew.registro 1`: copia también estas líneas a runtime.log (para ver qué recibe el panel) */
    if (cada-- <= 0) { char v[PROP_VALUE_MAX] = ""; __system_property_get("debug.mew.registro", v); copiar = v[0] == '1'; cada = 50; }
    if (copiar) w64_log("[juego] %.*s", (int)(size < 200 ? size : 200), data);
    pthread_mutex_lock(&g_panel_mx);
    if (g_panel_len + size + 1 > sizeof g_panel_buf) g_panel_len = 0; /* nadie lo lee: empezar de nuevo */
    memcpy(g_panel_buf + g_panel_len, data, (size_t)size);
    g_panel_len += size;
    g_panel_buf[g_panel_len++] = '\n';
    pthread_mutex_unlock(&g_panel_mx);
    panel_bump();
}

/* ---- Investigación para el panel v4: volcado de la ficha de quien empieza turno ------------------
 * mew_turn_hook lo llama L_00014010A9B0 (empezar turno, ver tools/mew_turn_patch.py) con rcx = la unidad.
 * Solo funciona con `setprop debug.mew.volcar 1`. 1,5 s después (cuando ya se ha repuesto el maná y el
 * HUD está a la vista) un hilo copia la unidad y lo que cuelga de ella (dos saltos de punteros) a
 * <user>/volcados/turno_NNN.bin: registros {u64 dirección, u32 largo, bytes}. Las lecturas van por
 * process_vm_readv, que devuelve error en vez de reventar si un "puntero" no lo es. */
#include <sys/uio.h>
#include <stdarg.h>
#include <time.h>
static pthread_mutex_t g_vol_mx = PTHREAD_MUTEX_INITIALIZER;
static uint64_t g_vol_unit, g_vol_due_ms;
static int g_vol_on = -1, g_vol_n;

static uint64_t vol_now_ms(void) { struct timespec t; clock_gettime(CLOCK_MONOTONIC, &t); return (uint64_t)t.tv_sec * 1000 + t.tv_nsec / 1000000; }
static int vol_read(uint64_t a, void *dst, size_t n)
{
    struct iovec l = { dst, n }, r = { (void *)(uintptr_t)a, n };
    return process_vm_readv(getpid(), &l, 1, &r, 1, 0) == (ssize_t)n;
}
static int vol_ptr(uint64_t v) { uint64_t u = v & 0x00FFFFFFFFFFFFFFull; return u >= 0x100000 && u < 0x0001000000000000ull && (v & 7) == 0; }

#define VOL_SEEN 131072
static uint64_t *g_vol_seen;
static int vol_mark(uint64_t a)
{
    uint64_t h = (a * 0x9E3779B97F4A7C15ull) >> 47;
    for (;;) { h &= VOL_SEEN - 1; if (!g_vol_seen[h]) { g_vol_seen[h] = a; return 1; } if (g_vol_seen[h] == a) return 0; h++; }
}

static void vol_dump(uint64_t unit, int n)
{
    char path[1200];
    snprintf(path, sizeof path, "%s/volcados", w64_userdir); mkdir(path, 0775);
    snprintf(path, sizeof path, "%s/volcados/turno_%03d.bin", w64_userdir, n);
    FILE *f = fopen(path, "wb");
    if (!f) { w64_log("[volcado] no puedo crear %s", path); return; }
    fwrite("MEWV1\0\0\0", 1, 8, f);
    if (!g_vol_seen) g_vol_seen = calloc(VOL_SEEN, 8); else memset(g_vol_seen, 0, VOL_SEEN * 8);
    static const size_t len_nivel[4] = { 0x2000, 0x800, 0x400, 0x200 };
    uint64_t *cola = malloc(sizeof(uint64_t) * 60000), *sig = malloc(sizeof(uint64_t) * 60000);
    unsigned char *buf = malloc(0x2000);
    size_t ncola = 1, total = 0; int regs = 0;
    cola[0] = unit; vol_mark(unit);
    for (int nivel = 0; nivel < 4 && ncola; nivel++) {
        size_t nsig = 0;
        for (size_t i = 0; i < ncola && total < (40u << 20); i++) {
            uint64_t a = cola[i] & 0x00FFFFFFFFFFFFFFull, len = len_nivel[nivel];
            while (len >= 0x40 && !vol_read(cola[i], buf, len)) len >>= 1; /* puede acabar antes de una página */
            if (len < 0x40) continue;
            uint32_t l32 = (uint32_t)len;
            fwrite(&a, 8, 1, f); fwrite(&l32, 4, 1, f); fwrite(buf, 1, len, f);
            total += len + 12; regs++;
            if (nivel < 3) for (size_t o = 0; o + 8 <= len && nsig < 60000; o += 8) {
                uint64_t v; memcpy(&v, buf + o, 8);
                if (vol_ptr(v) && vol_mark(v)) sig[nsig++] = v;
            }
        }
        uint64_t *t = cola; cola = sig; sig = t; ncola = nsig;
    }
    fclose(f); free(cola); free(sig); free(buf);
    w64_log("[volcado] turno %d: unidad 0x%llx, %d bloques, %zu KB -> %s", n, (unsigned long long)unit, regs, total >> 10, path);
}

static uint64_t g_vol_last;
static void *vol_thread(void *arg)
{
    (void)arg;
    char visto[PROP_VALUE_MAX] = "";
    __system_property_get("debug.mew.ahora", visto);
    for (;;) {
        usleep(100000);
        /* `setprop debug.mew.ahora <otro valor>` desde el portátil = volcar ya a quien juega */
        char ahora[PROP_VALUE_MAX] = "";
        __system_property_get("debug.mew.ahora", ahora);
        if (strcmp(ahora, visto) != 0) {
            strcpy(visto, ahora);
            pthread_mutex_lock(&g_vol_mx);
            uint64_t u = g_vol_last; int n = ++g_vol_n;
            pthread_mutex_unlock(&g_vol_mx);
            if (u) vol_dump(u, n);
        }
        pthread_mutex_lock(&g_vol_mx);
        uint64_t u = g_vol_unit, due = g_vol_due_ms; int n = g_vol_n;
        if (u && vol_now_ms() >= due) g_vol_unit = 0; else u = 0;
        pthread_mutex_unlock(&g_vol_mx);
        if (u) vol_dump(u, n);
    }
    return NULL;
}

/* ---- Datos en directo para el panel v4 ----------------------------------------------------------
 * Mapa de un glaiel::Character (sacado de volcados de combates reales, ver docs/second-screen.md):
 *   +0x000 vtable 0x140f12b58 · +0x0d8 ataque básico · +0x0e8 nº de huecos · +0x0f0 → huecos (habilidades)
 *   +0x248 clave del nombre (std::string) · +0x2b0 clase · +0x4b0 vida · +0x4b4 escudo · +0x4bc vida máxima
 *   +0x5a0 7 características base · +0x5bc las actuales · +0xd18 maná · +0xd1c maná máximo
 * Habilidad: +0x28 → definición (id en std::string +0x88) · +0x4c coste de maná actual · +0x38 usos que le quedan
 *   (−1 = sin límite; en los volcados: −1 en el queso y la pata de gato, 1 en la bomba pequeña, de un uso).
 * Los personajes del combate van seguidos cada 0xEE0 bytes. Todo se lee con process_vm_readv: si algo ya
 * no existe, la lectura falla y se devuelve vacío en vez de romper el juego. */
#define CH_STRIDE 0xEE0
static volatile uint64_t g_cur_unit;
static volatile int g_turns;

static uint64_t rd_q(uint64_t a) { uint64_t v = 0; return vol_read(a, &v, 8) ? v & 0x00FFFFFFFFFFFFFFull : 0; }
static int rd_i(uint64_t a, int *v) { return vol_read(a, v, 4); }
static int is_char(uint64_t a) { uint64_t v = 0; return a && mew_syms.vt_character && vol_read(a, &v, 8) && v == mew_syms.vt_character; }
static int rd_str(uint64_t a, char *dst, size_t cap)
{
    uint64_t sz = 0, cp = 0;
    dst[0] = 0;
    if (!vol_read(a + 0x10, &sz, 8) || !vol_read(a + 0x18, &cp, 8) || sz >= cap || cp < sz || sz > 200) return 0;
    uint64_t p = cp > 15 ? rd_q(a) : a;
    if (!p || !vol_read(p, dst, sz)) { dst[0] = 0; return 0; }
    dst[sz] = 0;
    for (size_t i = 0; i < sz; i++) if ((unsigned char)dst[i] < 32 || dst[i] == '"' || dst[i] == '\\') dst[i] = '_';
    return 1;
}

typedef struct { char *p; size_t n, cap; } jbuf;
static void jb(jbuf *b, const char *fmt, ...)
{
    va_list ap; va_start(ap, fmt);
    int k = vsnprintf(b->p + b->n, b->cap - b->n, fmt, ap);
    va_end(ap);
    if (k > 0) b->n += (size_t)k < b->cap - b->n ? (size_t)k : b->cap - b->n - 1;
}

/* Lo que le falta al personaje u para pagar la habilidad h, además del maná: 1 = movimiento, 2 = ataques, 4 = vida.
 * Es la comprobación del propio juego (0x140031c79): costes en la habilidad +0x40 (movimiento), +0x44 (ataques) y +0x48
 * (vida) contra Character+0xd10, +0xd14 y +0x4b0. Al usarla, el juego los resta (0x140031d14); al empezar el turno los
 * pone a 1 (0x14010afb0) y los efectos de «ataque extra» suman en +0xd14 (0x140266947): por eso se lee y no se cuenta. */
static int hab_falta(uint64_t u, uint64_t h)
{
    static const struct { int coste, tiene; } c[3] = { { 0x40, 0xd10 }, { 0x44, 0xd14 }, { 0x48, 0x4b0 } };
    int f = 0;
    for (int i = 0; h && i < 3; i++) {
        int k = 0, t = 0;
        if (rd_i(h + (uint64_t)c[i].coste, &k) && rd_i(u + (uint64_t)c[i].tiene, &t) && k > 0 && k < 1000 && t < k) f |= 1 << i;
    }
    return f;
}
/* Listas de componentes del juego: de un componente, +0x18 → entidad, +8 → mundo, +0x20 → tabla con una lista por tipo
 * (16 bytes cada una; el tipo es el número del RTTI «DeriveComponentWithBoilerplate<X, …, N>»). La lista: +0xc cuántos,
 * +0x10 → punteros. Es lo que recorre el propio juego (p. ej. 0x140361020); si el mundo no tiene el tipo, mira el de
 * arriba, *(*mundo)+0x18 (0x140049b40). */
#define T_CHARACTER 0x1f9
#define T_COMBATMENU (mew_build ? (int)mew_build->menu : 0x222)
#define T_LEVEL (mew_build ? (int)mew_build->level : 0x4be)
#define T_TURNCONTROL (mew_build ? (int)mew_build->turn : 0x855)
#define T_HOUSE (mew_build ? (int)mew_build->house : 0x446)
#define T_FURNITUREGRID (mew_build ? (int)mew_build->grid : 0x3ed)
#define T_HOUSECAT (mew_build ? (int)mew_build->housecat : 0x448)
#define T_TACTICSTEST (mew_build ? (int)mew_build->tactics : 0x7c7)
static uint64_t mundo_de(uint64_t comp) { uint64_t e = rd_q(comp + 0x18); return e ? rd_q(e + 8) : 0; }
static uint64_t lista_de(uint64_t mundo, int tipo, int *n)
{
    *n = 0;
    uint64_t tabla = mundo ? rd_q(mundo + 0x20) : 0, l = tabla ? rd_q(tabla + 16 * (uint64_t)tipo) : 0, d = l ? rd_q(l + 0x10) : 0;
    if (!d || !rd_i(l + 0xc, n) || *n < 0 || *n > 4096) { *n = 0; return 0; }
    return d;
}
static uint64_t unico(uint64_t comp, int tipo, uint64_t clase_vt)
{
    uint64_t w = mundo_de(comp);
    for (int k = 0; k < 2 && w; k++) {
        int n; uint64_t d = lista_de(w, tipo, &n), x = n ? rd_q(d) : 0;
        if (x && rd_q(x) == clase_vt) return x;
        w = rd_q(w); w = w ? rd_q(w + 0x18) : 0;
    }
    return 0;
}
/* ¿Sigue existiendo un objeto del juego? Cada componente lleva en −8 un número de serie y el juego guarda puntero +
 * serie: si no coinciden, ya no es el mismo (lo comprueba así en todas partes, p. ej. 0x1400d31a4). Igual aquí. */
typedef struct { volatile uint64_t p, s; } asa;
static int asa_viva(const asa *a) { uint64_t s = 0; return a->p && vol_read(a->p - 8, &s, 8) && s == a->s; }
static void asa_pon(asa *a, uint64_t p) { uint64_t s = 0; a->p = 0; if (p && vol_read(p - 8, &s, 8)) { a->s = s; a->p = p; } }
static asa g_uni, g_nivel, g_casa, g_evento;   /* quien empezó turno, el combate, la casa y el evento de aventura */
static volatile int g_clean_hud_want = 0;

/* Native engine HUD toggle (glaiel::TacticsTest+0xb4): hides CombatMenu, StatusMenu (portrait),
 * TurnOrderPortrait, and combat HUD bars directly inside the game engine without scaling or cropping!
 * Note: keep CombatMenu buttons' bt+0x10 untouched (=1) because MenuButton::IsUsable() checks bt+0x10
 * for keyboard hotkeys (Q/W/E/R/T/Y/1/F5) as well as mouse clicks. */
static void apply_clean_hud_native(uint64_t comp)
{
    if (!comp || !mew_syms.panel_mem_ok || !mew_syms.vt_tactics_test) return;
    uint8_t want = g_clean_hud_want ? 1 : 0;
    uint64_t tt = unico(comp, T_TACTICSTEST, mew_syms.vt_tactics_test);
    if (tt) {
        uint8_t cur = 0;
        if (vol_read(tt + 0xb4, &cur, 1) && cur != want) {
            *(volatile uint8_t *)(uintptr_t)(tt + 0xb4) = want;
            w64_log("[hud] native clean_top_hud=%u (TacticsTest=%#llx)", (unsigned)want, (unsigned long long)tt);
        }
    }
}
/* Botones del menú de combate (glaiel::CombatMenu): +0xf0/+0xf8 vector de botones; el botón lleva en +0x218 su casilla
 * (si +0x230 == 1) de la tabla +0x128 (0x58 bytes: tipo 1 = habilidad, en +8). El juego decide en 0x1402b1f23 si se
 * puede usar y deja el botón en +0x2f0 == 4 (apagado) si no: es el gris de arriba, con todas sus reglas.
 * «Terminar turno» va aparte: lo apaga el byte +0x143 del menú (0x1402b2547), p. ej. mientras el tutorial no lo pide. */
static struct { uint64_t h; int off; } g_bot[48]; static int g_nbot, g_finoff;
static void leer_botones(uint64_t u)
{
    g_nbot = 0; g_finoff = -1;
    uint64_t m = mew_syms.vt_combat_menu ? unico(u, T_COMBATMENU, mew_syms.vt_combat_menu) : 0;
    uint64_t a = m ? rd_q(m + 0xf0) : 0, z = m ? rd_q(m + 0xf8) : 0, tab = m ? rd_q(m + 0x128) : 0;
    uint8_t fo = 0; if (m && vol_read(m + 0x143, &fo, 1)) g_finoff = fo != 0;
    for (; a && tab && a < z && g_nbot < 48; a += 8) {
        uint64_t bt = rd_q(a); int es = 0, k = -1, tipo = 0, st = 0;
        if (!bt || !rd_i(bt + 0x230, &es) || es != 1 || !rd_i(bt + 0x218, &k) || k < 0 || k > 255) continue;
        uint64_t c = tab + 0x58 * (uint64_t)k, h;
        if (!rd_i(c, &tipo) || tipo != 1 || !(h = rd_q(c + 8)) || !rd_i(bt + 0x2f0, &st)) continue;
        g_bot[g_nbot].h = h; g_bot[g_nbot++].off = st == 4;
    }
}
static int apagada(uint64_t h) { for (int i = 0; i < g_nbot; i++) if (g_bot[i].h == h) return g_bot[i].off; return -1; }
/* Nombre de un personaje, el que el juego enseña: Character+0x290, std::wstring (UTF-16) → UTF-8 modificado de JNI */
static void rd_nombre(uint64_t u, char *dst, size_t cap)
{
    uint64_t s = u + 0x290, n = 0, cp = 0; uint16_t w[96]; size_t o = 0;
    dst[0] = 0;
    if (!vol_read(s + 0x10, &n, 8) || !vol_read(s + 0x18, &cp, 8) || !n || n > 95 || cp < n) return;
    uint64_t p = cp > 7 ? rd_q(s) : s;
    if (!p || !vol_read(p, w, n * 2)) return;
    for (size_t i = 0; i < n && o + 4 < cap; i++) {
        unsigned c = w[i]; if (c < 32 || c == '"' || c == '\\') c = '_';
        if (c < 0x80) dst[o++] = (char)c;
        else if (c < 0x800) { dst[o++] = (char)(0xC0 | c >> 6); dst[o++] = (char)(0x80 | (c & 63)); }
        else { dst[o++] = (char)(0xE0 | c >> 12); dst[o++] = (char)(0x80 | (c >> 6 & 63)); dst[o++] = (char)(0x80 | (c & 63)); }
    }
    dst[o] = 0;
}
/* ¿Es de un bando enemigo? Como en 0x1403610a5: bando en Character+0x350 (i16) y tabla de amigos del jugador 0x1413c455e */
static int hostil(uint64_t u)
{
    int16_t f = 0; uint8_t amigo = 0;
    if (!vol_read(u + 0x350, &f, 2)) return 0;
    if ((uint16_t)f > 0xd || !mew_syms.va_faction_table) return f != 1;
    vol_read(mew_syms.va_faction_table + (uint64_t)f, &amigo, 1);
    return !amigo;
}
static int le_toca(uint64_t c)
{
    uint8_t ab = 0, x = 0; int n = 0;
    vol_read(c + 0x4c2, &ab, 1); if (!ab) return 1;
    vol_read(c + 0xcd8, &x, 1); if (x) return 1;
    uint64_t arr = rd_q(c + 0xf0); rd_i(c + 0xec, &n);
    for (int i = -2; i < n && i < 32; i++) {
        uint64_t h = i == -2 ? rd_q(c + 0xd0) : i == -1 ? rd_q(c + 0xd8) : arr ? rd_q(arr + 8 * (uint64_t)i) : 0;
        if (h && vol_read(h + 0x79, &x, 1) && x) return 1;
    }
    return 0;
}
static void hab_json(jbuf *b, uint64_t u, uint64_t h)
{
    char id[128]; int m = 0, us = -1;
    uint64_t d = h ? rd_q(h + 0x28) : 0;
    if (!d || !rd_str(d + 0x88, id, sizeof id)) { jb(b, "null"); return; }
    if (!rd_i(h + 0x4c, &m)) m = -1;
    if (!rd_i(h + 0x38, &us) || us < -1 || us > 999) us = -1;
    jb(b, "{\"id\":\"%s\",\"m\":%d,\"us\":%d,\"f\":%d", id, m, us, hab_falta(u, h));
    int ap = apagada(h); if (ap >= 0) jb(b, ",\"g\":%d", ap);
    jb(b, "}");
}

/* Estados (veneno, moratón, metálico…): Character+0xe70 hueco reservado, +0xe74 cuántos hay, +0xe78 → punteros a ellos.
 * De cada uno: +0x38 su personaje, +0x5c el número que el juego pinta en su icono, y qué es por su clase (vtable−8 →
 * RTTI: «.?AVBruise@glaiel@@»). El icono sale de una tabla del juego (unordered_map en 0x1413c48b0: lista en +8, tamaño
 * en +0x10; nodo: clave std::string en +0x10, fotograma de StatusIcon en +0x30, −1 = no se enseña), que se lee una vez.
 * Sacado del ejecutable: todos comparten el método 28 («mi icono»), que busca su nombre ahí (0x1404933e0). */
typedef struct { uint64_t vt; int ic; char id[48]; } est_clase;
static int est_icono(const char *id)
{
    static struct { char id[48]; int ic; } *tab; static int n = -1;
    if (!mew_syms.va_est_tabla) return -1;
    if (n < 0) {
        uint64_t cab = rd_q(mew_syms.va_est_tabla + 8), tam = rd_q(mew_syms.va_est_tabla + 0x10);
        if (!cab || !tam || tam > 4096) return -2;   /* aún sin rellenar: se vuelve a mirar */
        tab = calloc((size_t)tam, sizeof *tab); n = 0;
        for (uint64_t x = rd_q(cab); tab && x && x != cab && n < (int)tam; x = rd_q(x)) {
            char k[96]; int ic = -1;
            if (!rd_str(x + 0x10, k, sizeof k) || strlen(k) >= sizeof tab[0].id || !rd_i(x + 0x30, &ic)) continue;
            strcpy(tab[n].id, k); tab[n++].ic = ic;
        }
        w64_log("[panel] iconos de estado: %d", n);
    }
    for (int i = 0; i < n; i++) if (!strcmp(tab[i].id, id)) return tab[i].ic;
    return -1;
}
static const est_clase *est_de(uint64_t vt)
{
    static est_clase cl[512]; static int n;
    for (int i = 0; i < n; i++) if (cl[i].vt == vt) return &cl[i];
    if (n == 512 || vt < w64_image_base || vt >= w64_image_base + w64_image_size) return NULL;
    int td = 0; char nom[80] = "";
    uint64_t col = rd_q(vt - 8);
    if (!col || !rd_i(col + 0xc, &td) || !vol_read(w64_image_base + (uint64_t)(uint32_t)td + 0x10, nom, sizeof nom - 1)) return NULL;
    char *fin = strchr(nom, '@');
    if (strncmp(nom, ".?AV", 4) || !fin || fin - nom - 4 >= (long)sizeof cl[0].id) return NULL;
    *fin = 0; cl[n].vt = vt; strcpy(cl[n].id, nom + 4);
    return (cl[n].ic = est_icono(cl[n].id)) == -2 ? NULL : &cl[n++];
}
/* ,"es":[["Bruise",2,58],…] → clase, número y fotograma; los repetidos se suman, como en el juego */
static void est_json(jbuf *b, uint64_t u)
{
    struct { const est_clase *c; int k; } v[24]; int n = 0, hay = 0;
    uint64_t est = rd_q(u + 0xe78);
    if (!rd_i(u + 0xe74, &hay) || !est) return;
    for (int i = 0; i < hay && i < 64; i++) {
        uint64_t x = rd_q(est + 8 * (uint64_t)i); int k = 0, j = 0;
        if (!vol_ptr(x) || rd_q(x + 0x38) != u || !rd_i(x + 0x5c, &k)) continue;
        const est_clase *c = est_de(rd_q(x));
        if (!c || c->ic < 1) continue;
        while (j < n && v[j].c != c) j++;
        if (j < n) v[j].k += k; else if (n < 24) { v[n].c = c; v[n++].k = k; }
    }
    if (!n) return;
    jb(b, ",\"es\":[");
    for (int j = 0; j < n; j++) jb(b, "%s[\"%s\",%d,%d]", j ? "," : "", v[j].c->id, v[j].k, v[j].c->ic);
    jb(b, "]");
}

/* ¿Es de la clase «cl» o de una que desciende de ella? Con el RTTI, como el juego: vtable−8 → localizador, +0x10 → jerarquía
 * (+8 cuántas, +0xc → lista de clases base), cada una con su nombre («.?AVPlayerBrain@glaiel@@»). */
static int es_clase(uint64_t vt, const char *cl)
{
    const uint64_t im = 0x140000000ull;
    if (vt < im || vt >= im + 0x2000000) return 0;
    uint64_t col = rd_q(vt - 8); int je = 0, k = 0, l = 0, si = 0; char q[80];
    if (!col || !rd_i(col + 0x10, &je) || !rd_i(im + (uint32_t)je + 8, &k) || !rd_i(im + (uint32_t)je + 0xc, &l)) return 0;
    snprintf(q, sizeof q, ".?AV%s@glaiel@@", cl);
    for (int i = 0; i < k && i < 32 && !si; i++) {
        int b = 0, td = 0; char nom[80] = "";
        if (rd_i(im + (uint32_t)l + 4 * (uint64_t)i, &b) && rd_i(im + (uint32_t)b, &td) && vol_read(im + (uint32_t)td + 0x10, nom, sizeof nom - 1)) si = !strcmp(nom, q);
    }
    return si;
}
static int desciende(uint64_t vt, const char *cl)           /* lo mismo, recordando lo ya mirado (son pocos cerebros) */
{
    static struct { uint64_t vt; const char *cl; int si; } v[128]; static int n;
    for (int i = 0; i < n; i++) if (v[i].vt == vt && v[i].cl == cl) return v[i].si;
    int si = es_clase(vt, cl);
    if (n < 128) { v[n].vt = vt; v[n].cl = cl; v[n++].si = si; }
    return si;
}
static const char CEREBRO_JUGADOR[] = "PlayerBrain", CEREBRO_MONTURA[] = "MountBrain";
/* ¿Lo maneja quien juega? Lo que mira el propio juego al pedir la jugada:
 *   - su cerebro (Character+0x68) desciende de PlayerBrain. Al que no es del bando del jugador se lo cambia el juego por
 *     uno de la IA (0x1401057d0), y ReplaceBrain también lo cambia: por eso vale siempre el que tenga ahora;
 *   - una montura (MountBrain, 0x14077c950) hace lo que el cerebro de quien va encima: glaiel::Mount +0xc8, serie en +0xd0;
 *   - una pasiva que elige la jugada por él aunque el cerebro sea de jugador: juega_sola. */
static int cerebro_jugador(uint64_t u, uint64_t *vt)
{
    uint64_t br = is_char(u) ? rd_q(u + 0x68) : 0;
    return br && rd_q(br + 0x38) == u && (*vt = rd_q(br)) && desciende(*vt, CEREBRO_JUGADOR);
}
/* SharkySmellsBlood (0x1407dbf80; beta 0x1407f8320) apunta los números de los turnos extra que da: +0xe0 → lista, +0xdc cuántos.
 * ¿Es uno de ellos el de ahora? El del gestor de turnos: +0x128 → nodo, +0x28 su número. */
static int el_turno(uint64_t x)
{
    uint64_t turn_vt = mew_build ? mew_build->turn_vt : mew_syms.vt_turn_control;
    uint64_t tc = (g_nivel.p && turn_vt) ? unico(g_nivel.p, T_TURNCONTROL, turn_vt) : 0, nodo = tc ? rd_q(tc + 0x128) : 0, l = rd_q(x + 0xe0);
    int n = 0, yo = 0, v = 0;
    if (!nodo || !l || nodo == rd_q(tc + 0x118) || !rd_i(nodo + 0x28, &yo) || !rd_i(x + 0xdc, &n)) return 0;
    for (int i = 0; i < n && i < 256; i++) if (rd_i(l + 4 * (uint64_t)i, &v) && v == yo) return 1;
    return 0;
}
/* ¿Esta pasiva le da el turno entero a la IA? El juego se lo pregunta a todas (ranura 0x380 de su vtable) y la contestan 29.
 * Aquí van las que juegan el turno completo, con su condición, igual en la estable y en la beta. Las demás no cuentan: unas
 * solo lo mueven y luego sigue quien juega (CoinGreed, TagGreed, Fear, Attraction, Move…) y otras lo saltan (Stun, Sleep…). */
static int juega_sola(uint64_t x, uint64_t u)
{
    static const struct { const char *cl; int en, tam; } S[] = {      /* en = 0: siempre; si no, el dato que tiene que no ser 0 */
        { "Uncontrollable" }, { "Charmed" }, { "TempCharmed" }, { "ProbeCharmed" }, { "PetrifyCharmed" },
        { "Madness" }, { "TempMadness" }, { "PermanentMadness" }, { "DybbukPossessed" },
        { "Rabies" },                                /* con la inteligencia, Character+0x5c8, a 0 o menos */
        { "Possessed", 0x76, 1 },                    /* y Character+0xdf0 */
        { "AIControlNextTurn", 0x76, 1 }, { "TakeBonusTurnWithAIControl", 0xf4, 1 },
        { "SharkySmellsBlood" },                     /* solo en los turnos extra que da: el_turno */
        { "Zombie", 0xf0, 2 },                       /* de qué bando es: 1, el de quien juega; 5, aliado; ninguno de los dos es de la IA */
    };
    static struct { uint64_t vt; int i; } v[1024]; static int nv;   /* de cada tipo de pasiva se mira el nombre una sola vez */
    uint64_t vt = rd_q(x); int i = -1, k = 0, n = 0; uint16_t c = 0;
    while (k < nv && v[k].vt != vt) k++;
    if (k < nv) i = v[k].i;
    else {
        for (int j = 0; j < (int)(sizeof S / sizeof *S) && i < 0; j++) if (es_clase(vt, S[j].cl)) i = j;
        if (nv < 1024) { v[nv].vt = vt; v[nv++].i = i; }
    }
    if (i < 0) return 0;
    if (S[i].en && (!vol_read(x + (uint64_t)S[i].en, &c, (size_t)S[i].tam) || !c)) return 0;
    if (!strcmp(S[i].cl, "SharkySmellsBlood")) return el_turno(x);
    if (!strcmp(S[i].cl, "Rabies")) return rd_i(u + 0x5c8, &n) && n <= 0;
    if (!strcmp(S[i].cl, "Zombie")) return c != 1 && c != 5;
    return strcmp(S[i].cl, "Possessed") || (rd_i(u + 0xdf0, &n) && n);
}
static int maneja_jugador(uint64_t u)
{
    uint64_t vt = 0, l = rd_q(u + 0xe78); int n = 0;
    if (!cerebro_jugador(u, &vt)) return 0;
    if (rd_i(u + 0xe74, &n) && l) for (int i = 0; i < n && i < 256; i++) {
        uint64_t x = rd_q(l + 8 * (uint64_t)i);
        if (vol_ptr(x) && rd_q(x + 0x38) == u && juega_sola(x, u)) return 0;
    }
    if (!desciende(vt, CEREBRO_MONTURA)) return 1;
    if (!mew_build || !mew_build->mount_vt) return 0;
    uint64_t m = unico(u, (int)mew_build->mount, mew_build->mount_vt), j = m ? rd_q(m + 0xc8) : 0, s1 = 0, s2 = 1;
    return j && vol_read(m + 0xd0, &s1, 8) && vol_read(j - 8, &s2, 8) && s1 == s2 && cerebro_jugador(j, &vt);
}

/* Al acabar un turno poseído el estado se va medio segundo antes que el turno: si la IA lo llevaba, no se dan las cartas hasta
 * que quien juega lo tenga más de un segundo seguido. Lo contrario (pasa a la IA) se dice al momento. */
static int maneja_firme(uint64_t u)
{
    static uint64_t de, desde; static int ia;
    int j = maneja_jugador(u); uint64_t t = vol_now_ms();
    if (de != u) { de = u; ia = 0; }
    if (!j) { ia = 1; desde = 0; return 0; }
    if (!ia) return 1;
    if (!desde) desde = t;
    if (t - desde < 1200) return 0;
    ia = 0;
    return 1;
}

/* Ficha completa de una unidad; full=0 solo lo que hace falta para el equipo y el orden de turnos. */
static void unit_json(jbuf *b, uint64_t u, int full)
{
    char clave[96], clase[64], nombre[300], per[96] = ""; uint8_t tab = 0;
    int v[3] = { 0 }, mx = 0, mana[2] = { 0 };
    rd_str(u + 0x248, clave, sizeof clave);
    rd_str(u + 0x2b0, clase, sizeof clase);
    rd_str(rd_q(u + 0x240) + 0x88, per, sizeof per);       /* su ficha (GonObject) y cómo se llama: «MaggotLord»; con él elige el juego el retrato (0x1400f1efa) */
    vol_read(u + 0x4b0, v, 8); rd_i(u + 0x4bc, &mx); vol_read(u + 0xd18, mana, 8);
    rd_nombre(u, nombre, sizeof nombre); vol_read(u + 0x365, &tab, 1);   /* +0x365: está en el tablero y cuenta */
    int cat = 0; uint8_t ce[2] = { 0 };
    rd_i(u + 0xcf4, &cat); vol_read(u + 0xcde, ce, 2);   /* categoría (0x1400f7e46): 1 pequeño, 2 jefe, 3 gato, 4 objeto; campeón y élite */
    jb(b, "{\"u\":\"%llx\",\"per\":\"%s\",\"cp\":%d,\"cat\":%d,\"ce\":%d,\"n\":\"%s\",\"h\":%d,\"tab\":%d,\"clave\":\"%s\",\"clase\":\"%s\",\"vida\":[%d,%d],\"escudo\":%d,\"mana\":[%d,%d]",
       (unsigned long long)u, per, ce[0] != 0, cat, ce[1] ? 2 : ce[0] ? 1 : 0, nombre, hostil(u), tab != 0, clave, clase, v[0], mx, v[1], mana[0], mana[1]);
    /* Abatido y cuerpo: un gato a 0 de vida queda abatido (Character+0x4c2 = 1) y su cuerpo aguanta golpes antes de
     * morir de verdad. Lo que aguanta en total es +0xcc8 (corpse_health de su .gon: 3 en los gatos; 999999 = sin
     * límite). Al caer, el juego le pone un estado (vtable 0x140f787a0, lo crea 0x14070a17c) en su lista de estados
     * (Character+0xe78 → punteros; cada estado lleva su personaje en +0x38) y su +0x5c son los golpes que le quedan:
     * es el número de la calavera. Al morir de verdad, 0x140767fa0 pone +0xe50 = 1 ("fin").
     * Sacado del ejecutable y comparando volcados de un gato antes y después de pegarle (18-dic: 3 → 2). */
    {
        uint8_t ab = 0, fin = 0; int cu[2] = { -1, 0 };
        vol_read(u + 0x4c2, &ab, 1); vol_read(u + 0xe50, &fin, 1); rd_i(u + 0xcc8, &cu[1]);
        uint64_t est = rd_q(u + 0xe78);
        for (int k = 0; ab && est && k < 16; k++) {
            uint64_t x = rd_q(est + 8 * (uint64_t)k);
            if (!vol_ptr(x)) break;
            if (mew_syms.vt_corpse_status && rd_q(x) == mew_syms.vt_corpse_status && rd_q(x + 0x38) == u) { rd_i(x + 0x5c, &cu[0]); break; }
        }
        jb(b, ",\"ab\":%d,\"fin\":%d,\"cu\":[%d,%d]", ab == 1, fin == 1, cu[0], cu[1]);
    }
    est_json(b, u);
    if (full) {
        int st[14] = { 0 }, mr = 0, hr = 0;
        vol_read(u + 0x5a0, st, sizeof st);
        rd_i(u + 0x960, &mr); rd_i(u + 0x964, &hr);
        if (mr < 0 || mr > 999) mr = 0;
        if (hr < 0 || hr > 999) hr = 0;
        jb(b, ",\"j\":%d,\"mr\":%d,\"hr\":%d,\"base\":[%d,%d,%d,%d,%d,%d,%d],\"st\":[%d,%d,%d,%d,%d,%d,%d],\"basico\":",
           maneja_firme(u), mr, hr, st[0], st[1], st[2], st[3], st[4], st[5], st[6], st[7], st[8], st[9], st[10], st[11], st[12], st[13]);
        hab_json(b, u, rd_q(u + 0xd8));
        int n = 0; rd_i(u + 0xe8, &n);
        if (n < 0 || n > 8) n = 0;
        uint64_t arr = rd_q(u + 0xf0);
        jb(b, ",\"huecos\":[");
        for (int i = 0; i < n; i++) { if (i) jb(b, ","); hab_json(b, u, arr ? rd_q(arr + 8 * (uint64_t)i) : 0); }
        { uint64_t mv = rd_q(u + 0xd0); int ap = apagada(mv); jb(b, "],\"mf\":%d", ap >= 0 ? ap : hab_falta(u, mv)); }   /* ¿puede moverse aún? */
        /* Pasivas y trastornos, de donde los saca el menú de combate (0x14077b9ef): Character+0x420…+0x428, vector de 0x30
         * bytes; cada uno empieza con un puntero a {nombre, +0x20 nivel} («None» = casilla vacía). */
        uint64_t pa = rd_q(u + 0x420), pz = rd_q(u + 0x428); int np = 0;
        jb(b, ",\"pas\":[");
        for (int i = 0; pa && i < 16 && pa < pz; i++, pa += 0x30) {
            char id[96]; int nv = 1; uint64_t d = rd_q(pa);
            if (!d || !rd_str(d, id, sizeof id) || !id[0] || !strcmp(id, "None")) continue;
            rd_i(d + 0x20, &nv);
            jb(b, "%s[\"%s\",%d]", np++ ? "," : "", id, nv);
        }
        jb(b, "]");
        /* Habilidad elegida ahora en el juego (la que se está apuntando): Character+0x68 → PlayerBrain
         * (o derivada por RTTI, su +0x38 es el personaje) y PlayerBrain+0x3d8 → habilidad, 0 = ninguna
         * (la pone a 0 la función 0x14077b2b0). El panel la sigue: así se entera de B, Esc o de elegir arriba.
         * "sel": "no" nada · "mov" moverse · "bas" ataque básico · "h0".."h7" hueco · "?" otra cosa.
         * Lo que se usa en uno mismo (comida, «Hacerse el muerto»…) no pasa por aquí: la primera pulsación de su tecla lo
         * deja «preparado» (se ilumina el retrato) con "sel" en "no", y la segunda lo usa. Ese estado es
         * PlayerBrain+0x3f8 (1 = preparado): "prep". Sacado comparando volcados con y sin algo preparado (18-dic). */
        uint64_t br = rd_q(u + 0x68), vt = 0;
        if (br && vol_read(br, &vt, 8) && desciende(vt & 0x00FFFFFFFFFFFFFFull, CEREBRO_JUGADOR) && rd_q(br + 0x38) == u) {
            uint64_t s = rd_q(br + (mew_build ? mew_build->selection : 0x3d8u));
            int prep = 0; rd_i(br + (mew_build ? mew_build->prepared : 0x3f8u), &prep);
            jb(b, ",\"prep\":%d", prep == 1);
            if (!s) jb(b, ",\"sel\":\"no\"");
            else if (s == rd_q(u + 0xd0)) jb(b, ",\"sel\":\"mov\"");
            else if (s == rd_q(u + 0xd8)) jb(b, ",\"sel\":\"bas\"");
            else {
                int k = -1;
                for (int i = 0; i < n && arr; i++) if (rd_q(arr + 8 * (uint64_t)i) == s) { k = i; break; }
                if (k >= 0) jb(b, ",\"sel\":\"h%d\"", k); else jb(b, ",\"sel\":\"?\"");
            }
        }
    }
    jb(b, "}");
}

/* {"turnos":N,"ahora":{ficha},"todos":[{ficha corta}…]} o null si no hay combate a la vista. */
/* se ha pulsado «salir al menú» y el título aún no se ha abierto: lo que quede de la casa o del combate ya no cuenta */
static volatile int g_saliendo;
static uint64_t g_live_hash;
static int g_live_had;
/* Anota en el registro cuándo empieza y deja de haber datos de combate, y por qué (1 salida, 2 sin nivel, 3 sin personaje). */
static jstring sin_combate(int por)
{
    static int antes = -1;
    if (por != antes) w64_log("[panel] combate: %s (turno %d)", por == 0 ? "con datos" : por == 1 ? "el juego se cierra" : por == 2 ? "no hay nivel" : "no hay personaje", g_turns);
    antes = por;
    if (por != 0) { g_live_had = 0; g_live_hash = 0; }
    return NULL;
}

static uint64_t fnv1a64(const char *s, size_t n)
{
    uint64_t h = 14695981039346656037ull;
    for (size_t i = 0; i < n; i++) { h ^= (uint8_t)s[i]; h *= 1099511628211ull; }
    return h ? h : 1;
}

JNIEXPORT jstring JNICALL Java_ch_plum_mewgenics_MewPanel_nativeLive(JNIEnv *e, jclass c, jboolean force)
{
    (void)c;
    if (!mew_syms.panel_mem_ok) return NULL;
    uint64_t u = asa_viva(&g_uni) && is_char(g_uni.p) ? g_uni.p : 0;
    if (g_saliendo) return sin_combate(1);
    if (!asa_viva(&g_nivel)) asa_pon(&g_nivel, (u && mew_syms.vt_level) ? unico(u, T_LEVEL, mew_syms.vt_level) : 0);
    uint64_t nv = g_nivel.p, tc = (nv && mew_syms.vt_turn_control) ? unico(nv, T_TURNCONTROL, mew_syms.vt_turn_control) : 0;
    if (!nv) return sin_combate(2);                                   /* el nivel ya no existe: no hay combate */
    if (!u) u = tc ? rd_q(tc + 0x68) : 0;                   /* quien empezó el turno ya no existe: el personaje actual del gestor */
    if (!is_char(u)) return sin_combate(3);
    sin_combate(0);
    apply_clean_hud_native(nv ? nv : u);
    static char out[131072];
    leer_botones(u);
    jbuf b = { out, 0, sizeof out };
    jb(&b, "{\"turnos\":%d,\"ahora\":", g_turns);
    unit_json(&b, u, 1);
    if (g_finoff >= 0) jb(&b, ",\"tf\":%d", g_finoff);             /* ¿«Terminar turno» apagado? */
    /* Fin del combate: las marcas de glaiel::Level (0x140361267). +result victoria (no queda nadie hostil en pie ni faltan
     * oleadas) y +result+2 derrota; el juego las quita si al final sale otro enemigo. Sin nivel a la vista, no se manda. */
    uint8_t fin[3] = { 0 };
    if (vol_read(nv + (mew_build ? mew_build->result : 0x1a8u), fin, 3)) jb(&b, ",\"fin\":%d", fin[0] ? 1 : fin[2] ? 2 : 0);
    /* Orden de turnos: la cola del gestor de turnos (glaiel::TurnControl), +0x118 → lista enlazada; nodo: +0x18 personaje,
     * +0x20 su número de serie (el de personaje−8), +0x28 número de turno. +0x128 = el nodo de ahora. Quién se salta:
     * como el juego en 0x1408ec340, un abatido no juega salvo +0xcd8 o que tenga una habilidad con +0x79. */
    uint64_t cab = tc ? rd_q(tc + 0x118) : 0, yo = tc ? rd_q(tc + 0x128) : 0;
    if (cab) {
        int oi = -1, no = 0;
        jb(&b, ",\"orden\":[");
        for (uint64_t x = rd_q(cab), v = 0; x && x != cab && v < 128; x = rd_q(x), v++) {
            uint64_t c = rd_q(x + 0x18), s1 = 0, s2 = 1;
            if (!is_char(c) || !vol_read(x + 0x20, &s1, 8) || !vol_read(c - 8, &s2, 8) || s1 != s2 || !le_toca(c)) continue;
            if (x == yo) oi = no;
            jb(&b, "%s\"%llx\"", no++ ? "," : "", (unsigned long long)c);
        }
        jb(&b, "],\"oi\":%d", oi);
    }
    /* todos los personajes: la lista del propio juego, ordenada por dirección para que no bailen */
    static uint64_t ch[512]; int nc = 0, n; uint64_t d = lista_de(mundo_de(u), T_CHARACTER, &n);
    for (int i = 0; i < n && nc < 512; i++) {
        uint64_t x = rd_q(d + 8 * (uint64_t)i); if (!is_char(x)) continue;
        int k = nc++; while (k && ch[k - 1] > x) { ch[k] = ch[k - 1]; k--; }
        ch[k] = x;
    }
    jb(&b, ",\"todos\":[");
    for (int i = 0; i < nc && b.n < sizeof out - 2400; i++) { if (i) jb(&b, ","); unit_json(&b, ch[i], 0); }
    jb(&b, "]}");
    uint64_t h = fnv1a64(out, b.n);
    if (!force && g_live_had && h == g_live_hash) return (*e)->NewStringUTF(e, "="); /* unchanged sentinel: 1-byte string, zero JSON/GC churn */
    g_live_had = 1;
    g_live_hash = h;
    return (*e)->NewStringUTF(e, out);
}

void mew_turn_hook(uint64_t unit)
{
    g_cur_unit = unit & 0x00FFFFFFFFFFFFFFull;
    asa_pon(&g_uni, g_cur_unit);
    g_turns++;
    panel_bump();
    w64_log("[turno] %d a %lld ms", g_turns, (long long)vol_now_ms());   /* cuánto dura cada turno, en los informes */
    if (g_vol_on < 0) {
        char v[PROP_VALUE_MAX] = "";
        __system_property_get("debug.mew.volcar", v);
        g_vol_on = v[0] == '1';
        if (g_vol_on) { pthread_t t; pthread_create(&t, NULL, vol_thread, NULL); pthread_detach(t); w64_log("[volcado] activado"); }
    }
    if (!g_vol_on || !unit || g_vol_n >= 200) return;
    pthread_mutex_lock(&g_vol_mx);
    g_vol_unit = unit; g_vol_last = unit; g_vol_due_ms = vol_now_ms() + 1500; g_vol_n++;
    pthread_mutex_unlock(&g_vol_mx);
}

/* ---- Caja de aventura desde el panel (ver tools/mew_box_patch.py y docs/second-screen.md) ----
 * mew_housecat_hook: cada fotograma, por cada glaiel::HouseCat de casa, apunta id ([+0x80]) -> puntero y el
 *   «fotograma» en que se vio (para no usar nunca un gato que ya no existe).
 * mew_box_take/mew_box_done: desde la actualización de la caja (hilo del juego) sirven la petición del panel.
 * El panel pide con nativeCaja(id) y lee nativeCajaEstado(): resultado y quién está en la caja. */
#define HC_MAX 96
static struct { uint64_t id, ptr, visto, cont, desde; } g_hc[HC_MAX];   /* cont: su habitación (contenedor fuera de la caja) */
static volatile uint64_t g_sala;            /* una habitación cualquiera, para gatos que solo se han visto en la caja */
static volatile int g_caja_op = 1;          /* 1 meter en la caja · 2 sacar de la caja */
static int g_nhc;
static volatile uint64_t g_hc_tick;          /* sube mientras hay gatos de casa en pantalla (casa cargada) */
static volatile uint64_t g_box_frame, g_box_ptr, g_box_visto;
static volatile int64_t g_caja_id = -1;     /* gato pedido, -1 = nada */
static volatile int g_caja_res = 0;         /* 0 nada · 1 dentro · 2 el juego no lo deja · 3 no está en casa · 4 pendiente · 5 no hay caja */
static volatile int64_t g_caja_res_id = -1;
/* Una petición solo vale en el momento. El 18-dic se quedó una esperando (esa tarde no había caja, al volver de una
 * aventura) y se cumplió a la mañana siguiente, en pleno cambio de noche a día, con un gato a medio colocar: el juego
 * se cerraba («dispatch to unknown guest address», L_00014004A300). Por eso caduca, y además la caja y el gato tienen
 * que llevar un rato en pantalla. */
#define ASENTADO 20                          /* fotogramas seguidos */
static volatile uint64_t g_caja_ms, g_box_ms, g_box_desde;
static int hay_caja(void) { return g_box_ms && vol_now_ms() - g_box_ms < 500; }
static int caja_caducada(void) { return vol_now_ms() - g_caja_ms > (hay_caja() ? 2500 : 700); }

/* nombre de la clase C++ de un objeto (RTTI de MSVC), para el registro */
static const char *rtti(uint64_t o)
{
    uint64_t vt = rd_q(o), col = vt ? rd_q(vt - 8) : 0;
    int td = 0;
    static char nombre[80];
    if (!col || !rd_i(col + 12, &td) || td <= 0 || td > 0x4000000) return "?";
    memset(nombre, 0, sizeof nombre);
    if (!vol_read(w64_image_base + (uint64_t)td + 0x10, nombre, sizeof nombre - 1)) return "?";
    return nombre;
}

void mew_housecat_hook(uint64_t hc)
{
    if (!hc) return;
    g_hc_tick++;
    uint64_t a = hc & 0x00FFFFFFFFFFFFFFull;
    /* Check g_casa liveness at most once every 30 frames instead of every cat every frame (~3000 syscalls/s -> ~2/s). */
    static uint64_t casa_checked_frame;
    if (mew_syms.vt_house && (!g_casa.p || g_box_frame - casa_checked_frame >= 30)) {
        casa_checked_frame = g_box_frame;
        if (!asa_viva(&g_casa)) {
            asa_pon(&g_casa, unico(a, T_HOUSE, mew_syms.vt_house));
            w64_log("[casa] %s", g_casa.p ? "cargada" : "sin objeto House");
        }
    }
    uint64_t id = *(uint64_t *)(uintptr_t)(a + 0x80), cont = *(uint64_t *)(uintptr_t)(a + 0xe8);
    if ((cont & 0x00FFFFFFFFFFFFFFull) == g_box_ptr) cont = 0;
    if (cont && cont != g_sala) {
        static int dichos;
        if (dichos < 4) { dichos++; w64_log("[caja] habitación %llx: %s", (unsigned long long)cont, rtti(cont & 0x00FFFFFFFFFFFFFFull)); }
        g_sala = cont;
    }
    int libre = -1;
    for (int i = 0; i < g_nhc; i++) {
        if (g_hc[i].id == id) {
            if (g_hc[i].ptr != hc || g_hc[i].visto + 2 < g_box_frame) g_hc[i].desde = g_box_frame;   /* otro objeto, o no se veía */
            g_hc[i].ptr = hc; g_hc[i].visto = g_box_frame; if (cont) g_hc[i].cont = cont; return; }
        if (libre < 0 && g_box_frame > g_hc[i].visto + 120) libre = i;   /* hueco de un gato que ya no se ve */
    }
    if (libre < 0) { if (g_nhc >= HC_MAX) return; libre = g_nhc++; }
    g_hc[libre].id = id; g_hc[libre].ptr = hc; g_hc[libre].visto = g_box_frame; g_hc[libre].cont = cont; g_hc[libre].desde = g_box_frame;
}

/* dest: dónde meterlo (la caja, o su habitación si se saca) */
int mew_box_take2(uint64_t box, uint64_t *cat, uint64_t *dest)
{
    g_box_frame++;
    uint64_t b = box & 0x00FFFFFFFFFFFFFFull;
    if (!*(uint8_t *)(uintptr_t)(b + 0xf0)) return 0;               /* caja apagada: no es la de aventura */
    uint64_t now_ms = vol_now_ms();
    if (g_box_ptr != b || g_box_visto + 2 < g_box_frame || !g_box_ms || now_ms - g_box_ms >= 500) g_box_desde = g_box_frame;
    g_box_ptr = b; g_box_visto = g_box_frame; g_box_ms = now_ms;
    if ((g_box_frame & 255) == 0) {                                  /* para probar por adb: setprop debug.mew.caja ID */
        static char ant[PROP_VALUE_MAX];
        static int leida;
        char v[PROP_VALUE_MAX] = "";
        __system_property_get("debug.mew.caja", v);
        /* «ID» mete; «-ID» saca. Lo que ya hubiera al arrancar no cuenta (si no, repetiría la última prueba). */
        if (!leida) { leida = 1; strcpy(ant, v); }
        else if (v[0] && strcmp(v, ant)) {
            strcpy(ant, v);
            long long x = strtoll(v, NULL, 10);
            if (x) { g_caja_op = x < 0 ? 2 : 1; g_caja_ms = now_ms; g_caja_id = x < 0 ? -x : x; g_caja_res = 4; }
        }
    }
    int64_t id = g_caja_id;
    if (id < 0) return 0;
    if (caja_caducada()) { g_caja_id = -1; g_caja_res_id = id; g_caja_res = 5; return 0; }
    if (g_saliendo || g_box_desde + ASENTADO > g_box_frame) return 0;                  /* la caja acaba de aparecer */
    for (int i = 0; i < g_nhc; i++)
        if (g_hc[i].id == (uint64_t)id && g_hc[i].visto + 2 >= g_box_frame && g_hc[i].desde + ASENTADO > g_box_frame) return 0;
    g_caja_id = -1; g_caja_res_id = id;
    for (int i = 0; i < g_nhc; i++)
        if (g_hc[i].id == (uint64_t)id && g_hc[i].visto + 2 >= g_box_frame) {
            *cat = g_hc[i].ptr;
            if (g_caja_op == 2) {
                uint64_t ahora = rd_q((g_hc[i].ptr & 0x00FFFFFFFFFFFFFFull) + 0xe8);
                if (ahora != b) { g_caja_res = 1; w64_log("[caja] gato %lld: no estaba en la caja", (long long)id); return 0; }
                *dest = g_hc[i].cont ? g_hc[i].cont : g_sala;
                if (!*dest) { g_caja_res = 3; w64_log("[caja] gato %lld: no sé a qué habitación devolverlo", (long long)id); return 0; }
            } else *dest = box;
            return 1;
        }
    g_caja_res = 3;
    w64_log("[caja] el gato %lld no está en casa", (long long)id);
    return 0;
}

static volatile int g_gr_urgent = 0;

void mew_box_done(uint64_t dest, uint64_t cat, int ok)
{
    (void)cat;
    g_caja_res = ok ? 1 : 2;
    if (ok) g_gr_urgent = 1;
    panel_bump();
    if (g_caja_op == 2)
        w64_log("[caja] gato %lld: %s (%s)", (long long)g_caja_res_id, ok ? "fuera de la caja" : "no ha salido", rtti(dest & 0x00FFFFFFFFFFFFFFull));
    else
        w64_log("[caja] gato %lld: %s", (long long)g_caja_res_id, ok ? "a la caja" : "el juego no lo deja");
}

JNIEXPORT void JNICALL Java_ch_plum_mewgenics_MewPanel_nativeCaja(JNIEnv *e, jclass c, jlong id)
{
    (void)e; (void)c;
    g_caja_op = id < 0 ? 2 : 1;                 /* negativo = sacar de la caja */
    if (id < 0) id = -id;
    g_caja_res = 4; g_caja_res_id = id; g_caja_ms = vol_now_ms(); g_caja_id = id;
}

/* ---- Mover cualquier gato de la casa a cualquier habitación (FurnitureGrid) ---- */
static pthread_mutex_t g_mov_mx = PTHREAD_MUTEX_INITIALIZER;
static volatile int64_t g_mov_id = -1;
static char g_mov_hab[48];
static volatile int g_mov_res = 0;              /* 0 nada · 1 movido · 2 rechazado · 3 no encontrado · 4 pendiente · 5 caducado */
static volatile int64_t g_mov_res_id = -1;
static char g_mov_res_hab[48];
static volatile uint64_t g_mov_ms;

JNIEXPORT void JNICALL Java_ch_plum_mewgenics_MewPanel_nativeMoverSala(JNIEnv *e, jclass c, jlong id, jstring jhab)
{
    (void)c;
    if (id <= 0 || !jhab) return;
    const char *s = (*e)->GetStringUTFChars(e, jhab, NULL);
    if (!s) return;
    pthread_mutex_lock(&g_mov_mx);
    snprintf(g_mov_hab, sizeof g_mov_hab, "%s", s);
    snprintf(g_mov_res_hab, sizeof g_mov_res_hab, "%s", s);
    g_mov_res_id = id;
    g_mov_res = 4;
    g_mov_ms = vol_now_ms();
    g_mov_id = id;
    pthread_mutex_unlock(&g_mov_mx);
    (*e)->ReleaseStringUTFChars(e, jhab, s);
}

/* Protecciones contra punteros nulos del juego (tools/mew_box_patch.py): la función fn recibió un objeto vacío y,
 * en vez de cerrar el juego, no hace nada. Se apunta en el registro (las 30 primeras veces) con las direcciones de
 * código que haya en la pila del juego: son las funciones que la llamaron (alguna puede ser un resto antiguo). */
void mew_nulo(uint64_t fn, uint64_t rsp)
{
    static int n;
    if (n >= 30) return;
    n++;
    char t[640] = ""; size_t l = 0; int k = 0;
    for (int i = 0; i < 400 && k < 24; i++) {
        uint64_t v = rd_q(rsp + 8ull * (uint64_t)i);
        if (mew_in_text(v)) { l += (size_t)snprintf(t + l, sizeof t - l, " %llx", (unsigned long long)v); k++; }
    }
    w64_log("[nulo] %llx sin objeto: se omite (antes cerraba el juego); pila:%s", (unsigned long long)fn, t);
}

/* ---- Eventos de aventura: L_000140913A90 (empieza un evento; rcx = el evento, rdx = su nombre o «random») copia
 * el nombre elegido en [evento+0x1a10] (std::string de MSVC: texto dentro si capacidad [+0x18] <= 15, si no puntero;
 * largo en [+0x10]). mew_event_hook apunta el objeto; nativeCajaEstado lee el nombre cada vez. */
static volatile uint64_t g_ev_obj, g_ev_n;
void mew_event_hook(uint64_t ev)
{
    g_ev_obj = ev & 0x00FFFFFFFFFFFFFFull; g_ev_n++;
    asa_pon(&g_evento, g_ev_obj);
    panel_bump();
    w64_log("[evento] empieza (%s)", rtti(g_ev_obj));
}
static int ev_nombre(char *out, int max)
{
    uint64_t s = g_ev_obj ? g_ev_obj + 0x1a10 : 0, len = s ? rd_q(s + 0x10) : 0, cap = s ? rd_q(s + 0x18) : 0;
    if (!s || len == 0 || len >= (uint64_t)max || len > 80) return 0;
    uint64_t txt = cap > 15 ? rd_q(s) : s;
    if (!txt || !vol_read(txt, out, len)) return 0;
    out[len] = 0;
    for (uint64_t i = 0; i < len; i++) if (!((out[i] >= 'A' && out[i] <= 'Z') || (out[i] >= 'a' && out[i] <= 'z') || (out[i] >= '0' && out[i] <= '9') || out[i] == '_')) return 0;
    return (int)len;
}

/* ---- Números que calcula el propio juego, fuera de combate ----------------------------------------
 * mew_frame_hook lo llama SDL_GL_SwapWindow (final de cada fotograma, en el hilo del juego) y desde ahí se llaman sus
 * funciones, con una copia de la CPU y la pila más abajo (como en la caja):
 *   0x1400c1820(gato, salida[7], sustitutos[7] a −1, 1, 0)  características, con clase, pasivas, objetos, lesiones…
 *   0x1400c2360(gato, sustitutos)                           vida máxima (es la que usan la ficha y los eventos)
 *   0x1400d3130(gato)                                       ¿aún es un gatito? (no puede ir de aventura)
 *   habitación (glaiel::FurnitureGrid): método 35 → vector de efectos {std::string, double} (0x28 cada uno);
 *   0x1402ea8c0 recalcula la comodidad en +0x120 (el cartel enseña redondeo(x*10 − 10)); +0x6c gatos que hay y +0x40 su nombre.
 *   gato de la casa (glaiel::HouseCat, 0x448): +0x80 su número; está fuera (vagabundo sin adoptar) si +0x88 no es 0 y lo
 *   que tiene en +0xe8 no existe o no lleva habitación (FurnitureGrid): su método 3 da la lista de tipos (int[], cuántos en
 *   +0x40). Es la misma comprobación con la que el juego busca vagabundos en casa (0x1402097b2).
 * El gato (glaiel::CatData) sale de la base de gatos: [0x1413dac30]+0x598, lista en +0xf0 (nodo: +0x10 número,
 * +0x18 CatData). En él, +0x8 la lista de «jubiladísimo», +0x7a8 vida, +0x7ac «ha caído» y +0xbf8 sus indicadores: el bit 1 es «jubilado» (lo que mira el
 * juego para ponerle [img:retired] delante del nombre, 0x1401faf3c). Día actual: [0x1413dac30]+0x580. */
typedef struct { int64_t id; int st[7], mx, hp; uint8_t ab, nino, jub, ultra; } gato_real;
typedef struct { uint64_t p; char hab[32]; int gatos, comodidad, n; double ox, oy; int rw, rh; uint8_t geom_ok; struct { char k[24]; double v; } e[16]; } sala_real;
typedef struct { int64_t id; int si; } gato_sala;
static pthread_mutex_t g_gr_mx = PTHREAD_MUTEX_INITIALIZER;
static gato_real g_gr[2][512]; static sala_real g_sr[2][16];
static gato_sala g_hs[2][256]; static int g_nhs[2];
static int g_ngr, g_nsr, g_nfu[2], g_dia = -1; static uint64_t g_gr_ver; static int64_t g_fu[2][64];
static volatile uint64_t g_gr_pide;                 /* cuándo los pidió el panel por última vez */

static uint64_t llamar(CPU *c, uint64_t fn, uint64_t a, uint64_t b, uint64_t d, uint64_t e)
{
    CPU c2 = *c;
    c2.rcx = a; c2.rdx = b; c2.r8 = d; c2.r9 = e;
    c2.rsp = ((c->rsp - 0x2000ull) & ~0xFull) - 8ull;       /* como tras una llamada: rsp % 16 == 8 */
    memset((void *)(uintptr_t)c2.rsp, 0, 0x60);             /* quinto argumento (+0x28) = 0 */
    *(uint64_t *)(uintptr_t)c2.rsp = mew_syms.va_box_hook ? mew_syms.va_box_hook : w64_entry;
    dispatch(&c2, fn);
    return c2.rax;
}

static volatile uint64_t g_outside_cont;

static void serve_room_move(CPU *c)
{
    if (g_mov_id < 0) return;
    if (g_saliendo || !mew_syms.panel_mem_ok || !asa_viva(&g_casa) || asa_viva(&g_nivel)) {
        if (vol_now_ms() - g_mov_ms > 2500) {
            pthread_mutex_lock(&g_mov_mx);
            g_mov_id = -1; g_mov_res = 5;
            pthread_mutex_unlock(&g_mov_mx);
            panel_bump();
        }
        return;
    }
    uint64_t place_va = mew_build && mew_build->place_cat ? mew_build->place_cat : mew_syms.va_box_move;
    if (!place_va || !mew_syms.vt_furniture_grid) {
        pthread_mutex_lock(&g_mov_mx);
        g_mov_id = -1; g_mov_res = 2;
        pthread_mutex_unlock(&g_mov_mx);
        panel_bump();
        return;
    }

    int64_t id;
    char hab[48];
    pthread_mutex_lock(&g_mov_mx);
    id = g_mov_id;
    snprintf(hab, sizeof hab, "%s", g_mov_hab);
    g_mov_id = -1;
    pthread_mutex_unlock(&g_mov_mx);
    if (id <= 0 || !hab[0]) return;

    int to_outside = !strcmp(hab, "__OUTSIDE__");
    uint64_t mundo = mundo_de(g_casa.p);
    uint64_t dest = 0;
    if (to_outside) {
        uint64_t cand = g_outside_cont;
        uint64_t vt = 0;
        if (cand && vol_read(cand & 0x00FFFFFFFFFFFFFFull, &vt, 8) && vt) dest = cand;
    } else {
        int nk = 0;
        uint64_t grids = lista_de(mundo, T_FURNITUREGRID, &nk);
        for (int q = 0; q < nk && !dest; q++) {
            uint64_t h = rd_q(grids + 8 * (uint64_t)q);
            if (!h || rd_q(h) != mew_syms.vt_furniture_grid) continue;
            char nm[48] = "";
            if (rd_str(h + 0x40, nm, sizeof nm) && !strcmp(nm, hab)) dest = h;
        }
    }

    uint64_t cat = 0;
    int nc = 0;
    uint64_t cats = lista_de(mundo, T_HOUSECAT, &nc);
    for (int q = 0; q < nc && !cat; q++) {
        uint64_t h = rd_q(cats + 8 * (uint64_t)q);
        uint8_t vivo = 0; int64_t cid = 0;
        if (!h || !vol_read(h + 0x88, &vivo, 1) || !vivo || !vol_read(h + 0x80, &cid, 8)) continue;
        if (cid == id) cat = h;
    }

    int res = 3;
    if (dest && cat) {
        uint64_t dest_c = dest & 0x00FFFFFFFFFFFFFFull;
        uint64_t cat_c = cat & 0x00FFFFFFFFFFFFFFull;
        uint64_t cur_cont = rd_q(cat_c + 0xe8) & 0x00FFFFFFFFFFFFFFull;
        if (cur_cont == dest_c) {
            res = 1;
        } else {
            /* FurnitureGrid::enter checks that the cat's world Transform ([cat+0x40]+0x80/+0x88, using y-0.5)
             * lies inside the target room polygon. Position the cat safely on the target floor before calling
             * place_cat, and restore its previous coordinates if the game rejects the move. */
            uint64_t tr_c = 0;
            double old_x = 0.0, old_y = 0.0;
            int moved_pos = 0;
            if (!to_outside) {
                uint64_t tr_d = rd_q(dest_c + 0x38);
                double ox = 0.0, oy = 0.0;
                int rw = 0, rh = 0;
                tr_c = rd_q(cat_c + 0x40);
                if (tr_d && tr_c
                    && vol_read(tr_d + 0x80, &ox, 8) && vol_read(tr_d + 0x88, &oy, 8)
                    && rd_i(dest_c + 0xf0, &rw) && rd_i(dest_c + 0xf4, &rh)
                    && isfinite(ox) && isfinite(oy) && rw > 0 && rw < 200 && rh > 0 && rh < 200
                    && vol_read(tr_c + 0x80, &old_x, 8) && vol_read(tr_c + 0x88, &old_y, 8)) {
                    double frac = (double)(((uint64_t)id * 2654435761ull) % 1000u) / 1000.0;
                    double pad = rw >= 6 ? (double)rw * 0.22 : (rw >= 4 ? 1.0 : (double)rw * 0.35);
                    double span = (double)rw - 2.0 * pad;
                    if (span < 0.0) span = 0.0;
                    double nx = ox + pad + frac * span;
                    double ny = oy + (rh >= 3 ? 1.8 : (double)rh * 0.55);
                    *(double *)(uintptr_t)(tr_c + 0x80) = nx;
                    *(double *)(uintptr_t)(tr_c + 0x88) = ny;
                    moved_pos = 1;
                }
            }
            llamar(c, place_va, dest, cat, 0, 0);
            uint64_t after = rd_q(cat_c + 0xe8) & 0x00FFFFFFFFFFFFFFull;
            res = (after == dest_c) ? 1 : 2;
            if (res != 1 && moved_pos && tr_c) {
                *(double *)(uintptr_t)(tr_c + 0x80) = old_x;
                *(double *)(uintptr_t)(tr_c + 0x88) = old_y;
            }
        }
        if (res == 1) {
            if (!to_outside) {
                for (int i = 0; i < g_nhc; i++) {
                    if (g_hc[i].id == (uint64_t)id) { g_hc[i].cont = dest; break; }
                }
            }
            g_gr_urgent = 1;
        }
    } else if (to_outside && !dest) {
        res = 2;
    }
    pthread_mutex_lock(&g_mov_mx);
    g_mov_res_id = id;
    snprintf(g_mov_res_hab, sizeof g_mov_res_hab, "%s", hab);
    g_mov_res = res;
    pthread_mutex_unlock(&g_mov_mx);
    panel_bump();
    w64_log("[sala] gato %lld -> %s: res=%d (cat=%#llx dest=%#llx)",
            (long long)id, hab, res, (unsigned long long)cat, (unsigned long long)dest);
}

void mew_frame_hook(CPU *c)
{
    static int cur, n, ns; static uint64_t espera;
    /* Service any pending cat-to-room move immediately on the game thread (works with or without adventure box). */
    serve_room_move(c);

    if (g_saliendo || !g_gr_pide || !mew_syms.panel_mem_ok || !mew_syms.va_director) { cur = n = 0; espera = 0; return; }
    /* Pause full-roster background guest calls during active combat: nativeLive() handles combat directly. */
    if (asa_viva(&g_nivel)) { cur = n = 0; return; }
    uint64_t ya = vol_now_ms();
    if (g_gr_urgent) { g_gr_urgent = 0; espera = 0; cur = n = 0; }
    if (ya - g_gr_pide > 2500) { cur = n = 0; espera = 0; return; }
    if (ya < espera) return;
    asa dir; dir.p = rd_q(mew_syms.va_director); dir.s = 0; vol_read(mew_syms.va_director + 8, (void *)&dir.s, 8);
    uint64_t db = asa_viva(&dir) ? rd_q(dir.p + 0x598) : 0, fin = db ? rd_q(db + 0xf0) : 0;
    if (!fin) { cur = n = 0; return; }
    uint64_t pila = (c->rsp - 0x1000ull) & ~0xFull, menos1 = pila, sal = pila + 0x40;
    /* tres gatos por fotograma; la lista se recorre entera cada vez porque puede haber cambiado */
    int i = 0, hechos = 0; uint64_t x = rd_q(fin);
    for (; x && x != fin && i < 20000 && n < 512; x = *(uint64_t *)(uintptr_t)x, i++) {
        if (i < cur) continue;
        if (hechos == 3) break;
        uint64_t g = *(uint64_t *)(uintptr_t)(x + 0x18);
        cur = i + 1;
        if (!g) continue;
        gato_real *r = &g_gr[1][n++]; hechos++;
        r->id = *(int64_t *)(uintptr_t)(x + 0x10);
        memset((void *)(uintptr_t)menos1, 0xff, 28); memset((void *)(uintptr_t)sal, 0, 28);
        if (mew_syms.va_cat_stats) llamar(c, mew_syms.va_cat_stats, g, sal, menos1, 1);
        memcpy(r->st, (void *)(uintptr_t)sal, 28);
        memset((void *)(uintptr_t)menos1, 0xff, 28);
        r->mx = mew_syms.va_cat_maxhp ? (int)llamar(c, mew_syms.va_cat_maxhp, g, menos1, 0, 0) : 0;
        r->nino = mew_syms.va_cat_iskitten ? ((uint8_t)llamar(c, mew_syms.va_cat_iskitten, g, 0, 0, 0) != 0) : 0;
        r->hp = *(int *)(uintptr_t)(g + 0x7a8); r->ab = *(uint8_t *)(uintptr_t)(g + 0x7ac) != 0;
        r->jub = (*(uint8_t *)(uintptr_t)(g + 0xbf8) >> 1) & 1;
        /* jubiladísimo: lo que mira 0x1400aec00 para defender la casa, algún byte < 9 en la lista CatData+0x8 ({cap, n, datos}) */
        { int nl = 0; uint64_t dl = rd_q(g + 0x10); uint8_t v[64];
          if (rd_i(g + 0xc, &nl) && nl > 0 && dl && vol_read(dl, v, (size_t)(nl < 64 ? nl : 64)))
              for (int j = 0; j < nl && j < 64; j++) if (v[j] < 9) { r->ultra = 1; break; } }
    }
    if (x && x != fin && n < 512) return;                   /* quedan gatos para el siguiente fotograma */
    ns = 0;
    if (asa_viva(&g_casa) && mew_syms.vt_furniture_grid && mew_syms.va_room_effects && mew_syms.va_room_comfort) {
        int k; uint64_t d = lista_de(mundo_de(g_casa.p), T_FURNITUREGRID, &k);
        for (int q = 0; q < k && ns < 16; q++) {
            uint64_t h = rd_q(d + 8 * (uint64_t)q);
            if (!h || rd_q(h) != mew_syms.vt_furniture_grid) continue;
            sala_real *s = &g_sr[1][ns++]; memset(s, 0, sizeof *s); s->p = h & 0x00FFFFFFFFFFFFFFull;
            uint64_t v = llamar(c, mew_syms.va_room_effects, h, 0, 0, 0) & 0x00FFFFFFFFFFFFFFull;
            for (uint64_t e = v ? rd_q(v) : 0, z = v ? rd_q(v + 8) : 0; e && e < z && s->n < 16; e += 0x28)
                if (rd_str(e, s->e[s->n].k, sizeof s->e[0].k) && vol_read(e + 0x20, &s->e[s->n].v, 8)) s->n++;
            llamar(c, mew_syms.va_room_comfort, h, 0, 0, 0);
            rd_str(h + 0x40, s->hab, sizeof s->hab);           /* «Attic», «Floor1_Large»… */
            double co = 0; vol_read(h + 0x120, &co, 8); rd_i(h + 0x6c, &s->gatos);
            co = co * 10 - 10; s->comodidad = (int)(co < 0 ? co - .5 : co + .5);
            uint64_t tr = rd_q(h + 0x38);
            double ox = 0.0, oy = 0.0; int rw = 0, rh = 0;
            if (tr && vol_read(tr + 0x80, &ox, 8) && vol_read(tr + 0x88, &oy, 8)
                && rd_i(h + 0xf0, &rw) && rd_i(h + 0xf4, &rh)
                && isfinite(ox) && isfinite(oy) && rw > 0 && rw < 200 && rh > 0 && rh < 200) {
                s->ox = floor(ox * 100.0 + 0.5) / 100.0;
                s->oy = floor(oy * 100.0 + 0.5) / 100.0;
                if (s->ox == 0.0) s->ox = 0.0;
                if (s->oy == 0.0) s->oy = 0.0;
                s->rw = rw; s->rh = rh; s->geom_ok = 1;
            }
        }
    }
    g_nfu[1] = 0;
    g_nhs[1] = 0;
    if (asa_viva(&g_casa)) {
        int k; uint64_t d = lista_de(mundo_de(g_casa.p), T_HOUSECAT, &k);
        for (int q = 0; q < k; q++) {
            uint64_t h = rd_q(d + 8 * (uint64_t)q); uint8_t vivo = 0; int64_t num = 0;
            if (!h || !vol_read(h + 0x88, &vivo, 1) || !vivo || !vol_read(h + 0x80, &num, 8)) continue;
            uint64_t donde_raw = rd_q(h + 0xe8);
            uint64_t donde = donde_raw & 0x00FFFFFFFFFFFFFFull;
            int si = -1;
            for (int r = 0; r < ns; r++) if (g_sr[1][r].p == donde) { si = r; break; }
            if (si >= 0) {
                if (g_nhs[1] < 256) { g_hs[1][g_nhs[1]].id = num; g_hs[1][g_nhs[1]].si = si; g_nhs[1]++; }
                continue;
            }
            uint64_t vt = donde ? rd_q(donde) : 0, f = vt ? rd_q(vt + 0x18) : 0;
            int dentro = 0;
            if (f) {
                uint64_t s = llamar(c, f, donde, 0, 0, 0) & 0x00FFFFFFFFFFFFFFull; int64_t cu = 0;
                if (s && vol_read(s + 0x40, &cu, 8) && cu > 0 && cu <= 64)
                    for (int64_t j = 0; j < cu && !dentro; j++) { int ti = 0; dentro = rd_i(s + 4 * (uint64_t)j, &ti) && ti == T_FURNITUREGRID; }
            }
            if (!dentro) {
                if (donde && donde != g_box_ptr && g_outside_cont != donde_raw) {
                    g_outside_cont = donde_raw;
                    w64_log("[casa] contenedor exterior: %#llx (%s)", (unsigned long long)donde_raw, rtti(donde));
                }
                if (g_nfu[1] < 64) g_fu[1][g_nfu[1]++] = num;
            }
        }
    } else {
        g_outside_cont = 0;
    }
    int dia = -1; rd_i(dir.p + 0x580, &dia);
    pthread_mutex_lock(&g_gr_mx);
    if (n != g_ngr || ns != g_nsr || dia != g_dia || g_nfu[1] != g_nfu[0] || g_nhs[1] != g_nhs[0]
        || memcmp(g_fu[0], g_fu[1], sizeof(int64_t) * (size_t)g_nfu[1])
        || memcmp(g_hs[0], g_hs[1], sizeof(gato_sala) * (size_t)g_nhs[1])
        || memcmp(g_gr[0], g_gr[1], sizeof(gato_real) * (size_t)n)
        || memcmp(g_sr[0], g_sr[1], sizeof(sala_real) * (size_t)ns)) {
        memcpy(g_gr[0], g_gr[1], sizeof(gato_real) * (size_t)n); memcpy(g_sr[0], g_sr[1], sizeof(sala_real) * (size_t)ns);
        memcpy(g_fu[0], g_fu[1], sizeof(int64_t) * (size_t)g_nfu[1]); g_nfu[0] = g_nfu[1];
        memcpy(g_hs[0], g_hs[1], sizeof(gato_sala) * (size_t)g_nhs[1]); g_nhs[0] = g_nhs[1];
        g_ngr = n; g_nsr = ns; g_dia = dia; g_gr_ver++;
        panel_bump();
        w64_log("[panel] números del juego: %d gatos, %d habitaciones, día %d, %d fuera de casa", n, ns, dia, g_nfu[0]);
    }
    pthread_mutex_unlock(&g_gr_mx);
    memset(g_gr[1], 0, sizeof g_gr[1]); cur = n = 0; espera = ya + 2500;
}
/* {"dia":N,"g":{"id":[fue,des,con,int,vel,car,sue,vida máx,vida,caído,gatito,jubilado,jubiladísimo]},"f":[vagabundos fuera de casa],"h":{"id":"RoomKey"},"s":[{"hab","n":gatos,"c":comodidad,"g":[ox,oy,rw,rh],"e":{efecto:valor}}]};
 * null si no ha cambiado desde la versión que ya tiene el panel */
JNIEXPORT jstring JNICALL Java_ch_plum_mewgenics_MewPanel_nativeGatos(JNIEnv *e, jclass c, jboolean todo)
{
    (void)c;
    static uint64_t dicha; static char out[65536];
    g_gr_pide = vol_now_ms();
    jbuf b = { out, 0, sizeof out };
    pthread_mutex_lock(&g_gr_mx);
    int hay = g_gr_ver && (todo || dicha != g_gr_ver); dicha = g_gr_ver;
    if (hay) {
        jb(&b, "{\"dia\":%d,\"g\":{", g_dia);
        for (int i = 0; i < g_ngr; i++) {
            const gato_real *r = &g_gr[0][i];
            jb(&b, "%s\"%lld\":[%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d]", i ? "," : "", (long long)r->id, r->st[0], r->st[1], r->st[2], r->st[3], r->st[4], r->st[5], r->st[6], r->mx, r->hp, r->ab, r->nino, r->jub, r->ultra);
        }
        jb(&b, "},\"f\":[");
        for (int i = 0; i < g_nfu[0]; i++) jb(&b, "%s%lld", i ? "," : "", (long long)g_fu[0][i]);
        jb(&b, "],\"h\":{");
        int hfirst = 1;
        for (int i = 0; i < g_nhs[0]; i++) {
            int si = g_hs[0][i].si;
            if (si >= 0 && si < g_nsr) {
                jb(&b, "%s\"%lld\":\"%s\"", hfirst ? "" : ",", (long long)g_hs[0][i].id, g_sr[0][si].hab);
                hfirst = 0;
            }
        }
        jb(&b, "},\"s\":[");
        for (int i = 0; i < g_nsr; i++) {
            const sala_real *s = &g_sr[0][i];
            jb(&b, "%s{\"hab\":\"%s\",\"n\":%d,\"c\":%d", i ? "," : "", s->hab, s->gatos, s->comodidad);
            if (s->geom_ok) jb(&b, ",\"g\":[%.2f,%.2f,%d,%d]", s->ox, s->oy, s->rw, s->rh);
            jb(&b, ",\"e\":{");
            for (int q = 0; q < s->n; q++) jb(&b, "%s\"%s\":%g", q ? "," : "", s->e[q].k, s->e[q].v);
            jb(&b, "}}");
        }
        jb(&b, "]}");
    }
    pthread_mutex_unlock(&g_gr_mx);
    return hay ? (*e)->NewStringUTF(e, out) : NULL;
}

/* archivo de la partida que el juego tiene abierta («steamcampaign01.sav»), o null si no hay ninguna. Lo guarda la campaña al
 * cargarla (0x1403a6b90 → 0x140229cd0: MewSaveFile en +0x38, nombre en +0x510). «test00.sav» es la de mentira del menú. */
JNIEXPORT jstring JNICALL Java_ch_plum_mewgenics_MewPanel_nativePartida(JNIEnv *e, jclass c)
{
    (void)c;
    if (!mew_syms.panel_mem_ok || !mew_syms.va_director) return NULL;
    char n[64]; asa dir; dir.p = rd_q(mew_syms.va_director); dir.s = 0; vol_read(mew_syms.va_director + 8, (void *)&dir.s, 8);
    if (!asa_viva(&dir) || !rd_str(dir.p + 0x548, n, sizeof n) || !n[0] || !strcmp(n, "test00.sav")) return NULL;
    return (*e)->NewStringUTF(e, n);
}

/* pantalla de título: cuántas veces se ha abierto. Pausa: sube en cada fotograma con el menú de pausa abierto. */
static volatile uint64_t g_titulo_n, g_pausa_tick;
void mew_salir_hook(void) { g_saliendo = 1; g_titulo_n++; g_ev_obj = 0; panel_bump(); w64_log("[título] saliendo al menú"); }
void mew_titulo_hook(void) { g_saliendo = 0; g_titulo_n++; g_ev_obj = 0; panel_bump(); w64_log("[título] abierto (%llu)", (unsigned long long)g_titulo_n); }
void mew_pausa_hook(void) { g_pausa_tick++; }

JNIEXPORT jboolean JNICALL Java_ch_plum_mewgenics_MewPanel_nativeInCombat(JNIEnv *e, jclass c)
{
    (void)e; (void)c;
    if (!mew_syms.panel_mem_ok || g_saliendo) return JNI_FALSE;
    static uint64_t last_pausa;
    uint64_t cur_pausa = g_pausa_tick;
    int paused = (cur_pausa != last_pausa);
    last_pausa = cur_pausa;
    if (paused) return JNI_FALSE;
    return asa_viva(&g_nivel) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL Java_ch_plum_mewgenics_MewActivity_nativeSetCleanTopHud(JNIEnv *e, jclass c, jboolean hide)
{
    (void)e; (void)c;
    g_clean_hud_want = hide ? 1 : 0;
    uint64_t ref = asa_viva(&g_nivel) ? g_nivel.p : (asa_viva(&g_uni) ? g_uni.p : 0);
    if (ref) apply_clean_hud_native(ref);
}

/* {"casa":bool,"menu":veces que se ha abierto el título,"res":N,"id":ID,"mres":N,"mid":ID,"mhab":"...","caja":[ids] | null} */
JNIEXPORT jstring JNICALL Java_ch_plum_mewgenics_MewPanel_nativeCajaEstado(JNIEnv *e, jclass c)
{
    (void)c;
    /* En casa = el objeto House del juego sigue existiendo. El evento, lo mismo con su WorldEvent. */
    int casa = !g_saliendo && asa_viva(&g_casa);
    static uint64_t pausa_ant; int pausa = g_pausa_tick != pausa_ant; pausa_ant = g_pausa_tick;
    if (g_ev_obj && !asa_viva(&g_evento)) { g_ev_obj = 0; w64_log("[evento] su objeto ya no existe"); }
    if (g_caja_id >= 0 && caja_caducada()) { g_caja_res_id = g_caja_id; g_caja_id = -1; g_caja_res = 5; }   /* nadie la ha atendido */
    if (casa) g_ev_obj = 0;   /* el último evento de la aventura anterior ya no cuenta */
    else g_outside_cont = 0;
    int mres; int64_t mid; char mhab[48];
    pthread_mutex_lock(&g_mov_mx);
    mres = g_mov_res; mid = g_mov_res_id; snprintf(mhab, sizeof mhab, "%s", g_mov_res_hab);
    pthread_mutex_unlock(&g_mov_mx);
    char out[512], ev[96] = "";
    int n = snprintf(out, sizeof out, "{\"casa\":%s,\"hay\":%s,\"out\":%s,\"pausa\":%s,\"menu\":%llu,\"res\":%d,\"op\":%d,\"id\":%lld,\"mres\":%d,\"mid\":%lld,\"mhab\":\"%s\",",
                     casa ? "true" : "false", hay_caja() ? "true" : "false", (casa && g_outside_cont) ? "true" : "false", pausa ? "true" : "false",
                     (unsigned long long)g_titulo_n, g_caja_res, g_caja_op, (long long)g_caja_res_id,
                     mres, (long long)mid, mhab);
    if (g_ev_n && ev_nombre(ev, sizeof ev)) {
        n += snprintf(out + n, sizeof out - n, "\"ev\":\"%s\",\"evn\":%llu,", ev, (unsigned long long)g_ev_n);
        /* el gato que hace el evento: el evento guarda una copia de sus datos; su número de gato está en +0xd78
           (visto con un volcado: Shak = 389 en «CatHole»). */
        int k = 0;
        if (rd_i(g_ev_obj + 0xd78, &k) && k > 0 && k < 1000000) n += snprintf(out + n, sizeof out - n, "\"evk\":%d,", k);
    }
    n += snprintf(out + n, sizeof out - n, "\"caja\":");
    uint64_t b = g_box_ptr, huecos = 0;
    if (b && g_box_visto + 30 >= g_box_frame && (huecos = rd_q(b + 0x100))) {
        n += snprintf(out + n, sizeof out - n, "[");
        int primero = 1;
        for (int i = 0; i < 4; i++) {
            uint64_t hc = rd_q(huecos + 8 * i), id = 0;
            if (hc && (id = rd_q(hc + 0x80)) != 0) {
                n += snprintf(out + n, sizeof out - n, "%s%llu", primero ? "" : ",", (unsigned long long)id); primero = 0;
            }
        }
        n += snprintf(out + n, sizeof out - n, "]}");
    } else n += snprintf(out + n, sizeof out - n, "null}");
    return (*e)->NewStringUTF(e, out);
}

JNIEXPORT jbyteArray JNICALL Java_ch_plum_mewgenics_MewPanel_nativePollLog(JNIEnv *e, jclass c)
{
    (void)c;
    pthread_mutex_lock(&g_panel_mx);
    jbyteArray out = NULL;
    if (g_panel_len) {
        out = (*e)->NewByteArray(e, (jsize)g_panel_len);
        if (out) (*e)->SetByteArrayRegion(e, out, 0, (jsize)g_panel_len, (const jbyte *)g_panel_buf);
        g_panel_len = 0;
    }
    pthread_mutex_unlock(&g_panel_mx);
    return out;
}


void w64_shutdown(int code)
{
    w64_log("[android] exit %d", code);
    _exit(code);
}

static void env_from_property(void)
{
    char v[PROP_VALUE_MAX] = "";
    __system_property_get("debug.mew.env", v);
    if (!v[0]) return;
    char *save = NULL;
    for (char *t = strtok_r(v, ";", &save); t; t = strtok_r(NULL, ";", &save)) {
        char *eq = strchr(t, '=');
        if (!eq) continue;
        *eq = 0;
        setenv(t, eq + 1, 1);
        __android_log_print(ANDROID_LOG_INFO, "mew", "env %s=%s", t, eq + 1);
    }
}

static char g_exe[1100];
static int g_rc;
static void *game_thread(void *arg)
{
    (void)arg;
    if (w64_load(g_exe)) { w64_log("[android] cannot load %s", g_exe); g_rc = 2; return NULL; }
    g_rc = w64_run_entry();
    return NULL;
}

__attribute__((visibility("default"))) int SDL_main(int argc, char *argv[])
{
    env_from_property();
    snprintf(w64_gamedir, sizeof w64_gamedir, "%s", argc > 1 ? argv[1] : "/sdcard/Android/data/ch.plum.mewgenics/files/game");
    snprintf(w64_userdir, sizeof w64_userdir, "%s", argc > 2 ? argv[2] : "/sdcard/Android/data/ch.plum.mewgenics/files/user");
    /* mods: cada carpeta de <juego>/mods (sin espacios en el nombre; las que empiezan por «_» se saltan) se le pasa
       al juego con -modpaths, como el lanzador de PC (el exe lee las carpetas que siguen a «-modpaths») */
    {
        char md[1100], arg[4096] = "";
        snprintf(md, sizeof md, "%s/mods", w64_gamedir);
        /* por orden de nombre: si dos mods tocan lo mismo, que gane siempre el mismo (readdir los da como caigan) */
        struct dirent **v; int cuantos = scandir(md, &v, NULL, alphasort), n = 0;
        if (cuantos >= 0) {
            for (int i = 0; i < cuantos; i++) {
                struct dirent *e = v[i];
                if (e->d_name[0] == '.' || e->d_name[0] == '_' || strchr(e->d_name, ' ')) continue;
                char full[1400]; struct stat st;
                snprintf(full, sizeof full, "%s/%s", md, e->d_name);
                if (stat(full, &st) || !S_ISDIR(st.st_mode)) continue;
                size_t l = strlen(arg);
                if (l + strlen(e->d_name) + 40 > sizeof arg) { w64_log("[mods] no cabe %s", e->d_name); continue; }
                snprintf(arg + l, sizeof arg - l, "%sC:\\Game\\mods\\%s", n++ ? " " : "-modpaths ", e->d_name);
            }
            for (int i = 0; i < cuantos; i++) free(v[i]);
            free(v);
            if (n) { setenv("W64_ARGS", arg, 1); w64_log("[mods] %s", arg); }
        }
    }
    mkdir(w64_userdir, 0777);
    char logp[1200];
    snprintf(logp, sizeof logp, "%s/runtime.log", w64_userdir);
    /* el registro de las últimas 5 partidas se guarda: runtime-1.log es la anterior, runtime-5.log la más vieja */
    for (int i = 5; i >= 1; i--) {
        char de[1200], a[1200];
        if (i == 1) snprintf(de, sizeof de, "%s", logp);
        else snprintf(de, sizeof de, "%s/runtime-%d.log", w64_userdir, i - 1);
        snprintf(a, sizeof a, "%s/runtime-%d.log", w64_userdir, i);
        rename(de, a);
    }
    unlink(logp);
    setenv("W64_LOGFILE", logp, 0);
    if (getenv("W64_TRACE")) w64_trace = atoi(getenv("W64_TRACE"));
    if (getenv("W64_GLCHECK")) w64_glcheck = 1;
    w64_gles = 1;
    if (chdir(w64_gamedir)) {}
    snprintf(g_exe, sizeof g_exe, "%s/Mewgenics.exe", w64_gamedir);
    w64_log("[android] game %s user %s", w64_gamedir, w64_userdir);
    SDL_SetHint(SDL_HINT_ORIENTATIONS, "LandscapeLeft LandscapeRight");
    /* the lifted code keeps every guest call as a host frame: big stack */
    pthread_attr_t at;
    pthread_attr_init(&at);
    pthread_attr_setstacksize(&at, 256u << 20);
    pthread_t th;
    if (pthread_create(&th, &at, game_thread, NULL)) { w64_log("[android] pthread_create failed"); return 1; }
    pthread_join(th, NULL);
    w64_log("[android] game returned %d", g_rc);
    w64_shutdown(g_rc);
    return g_rc;
}

#ifdef W64_LAZY_JIT
/* ---- Translate the game from the menu (Prepare.java) ---- */
#include <sys/mman.h>
extern int mew_pretranslate(const uint8_t *exe, size_t len, const char *cache_dir, int threads,
                            int32_t (*progress)(void *, int32_t, int32_t), void *ctx);
static volatile int32_t g_tr_done, g_tr_total, g_tr_stop;
static int32_t tr_progress(void *ctx, int32_t done, int32_t total)
{
    (void)ctx;
    g_tr_total = total;
    if (done > g_tr_done) g_tr_done = done;
    return !g_tr_stop;
}
/* functions translated, or < 0 (see w64_jit_pretranslate; -3: the file cannot be read) */
JNIEXPORT jint JNICALL Java_ch_plum_mewgenics_Prepare_nativeTranslate(JNIEnv *e, jclass c, jstring exe, jstring dir, jint threads)
{
    (void)c;
    const char *path = (*e)->GetStringUTFChars(e, exe, NULL), *cd = (*e)->GetStringUTFChars(e, dir, NULL);
    int r = -3, fd = open(path, O_RDONLY | O_CLOEXEC);
    off_t len = fd >= 0 ? lseek(fd, 0, SEEK_END) : -1;
    g_tr_done = g_tr_total = g_tr_stop = 0;
    if (len > 0) {
        void *m = mmap(NULL, (size_t)len, PROT_READ, MAP_PRIVATE, fd, 0);
        if (m != MAP_FAILED) {
            r = mew_pretranslate(m, (size_t)len, cd, threads, tr_progress, NULL);
            munmap(m, (size_t)len);
        }
    }
    if (fd >= 0) close(fd);
    (*e)->ReleaseStringUTFChars(e, exe, path);
    (*e)->ReleaseStringUTFChars(e, dir, cd);
    return r;
}
extern int32_t w64_panel_make(const char *gpak, const char *mods, const char *out, int32_t threads,
                              int32_t (*progress)(void *, int32_t, int32_t), void *ctx, char *why, size_t why_len);
/* null if the second screen's package was made, or why not */
JNIEXPORT jstring JNICALL Java_ch_plum_mewgenics_Prepare_nativePanel(JNIEnv *e, jclass c, jstring gpak, jstring mods, jstring out, jint threads)
{
    (void)c;
    char why[256] = "";
    const char *g = (*e)->GetStringUTFChars(e, gpak, NULL), *m = (*e)->GetStringUTFChars(e, mods, NULL), *o = (*e)->GetStringUTFChars(e, out, NULL);
    g_tr_done = g_tr_total = g_tr_stop = 0;
    int r = w64_panel_make(g, m, o, threads, tr_progress, NULL, why, sizeof why);
    (*e)->ReleaseStringUTFChars(e, gpak, g);
    (*e)->ReleaseStringUTFChars(e, mods, m);
    (*e)->ReleaseStringUTFChars(e, out, o);
    return r < 0 ? (*e)->NewStringUTF(e, why) : NULL;
}
JNIEXPORT jlong JNICALL Java_ch_plum_mewgenics_Prepare_nativeProgress(JNIEnv *e, jclass c)
{
    (void)e; (void)c;
    return ((jlong)g_tr_done << 32) | (uint32_t)g_tr_total;
}
JNIEXPORT void JNICALL Java_ch_plum_mewgenics_Prepare_nativeStop(JNIEnv *e, jclass c) { (void)e; (void)c; g_tr_stop = 1; }
#endif
