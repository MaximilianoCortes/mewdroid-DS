/*
 * steam.c - Decoupled steam_api64.dll implementation backed by steam_backend_t.
 *
 * Concurrency contract:
 *  - All reads from the game thread (SDLThread) hit the in-RAM cache in C (O(1),
 *    zero blocking network or JNI calls).
 *  - Writes (SetAchievement, SetStat, StoreStats, .sav CloseHandle) update the
 *    RAM cache immediately and fire non-blocking notifications to the active
 *    backend (Android JNI -> JavaSteam on Dispatchers.IO, or Linux host mock).
 *  - Asynchronous completions from the backend enter a ring buffer drained
 *    exclusively on SDLThread inside SteamAPI_RunCallbacks().
 *
 * Environment switches:
 *  - W64_STEAM=fail : SteamInternal_SteamAPI_Init returns NoSteamClient (2).
 *  - W64_STEAM=fake : Forces the built-in mock backend even if another is registered.
 */
#include "w64.h"
#include "steam_backend.h"
#include <pthread.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

const char *w64_current_hostfn(void);

static int steam_fail_mode(void)
{
    const char *m = getenv("W64_STEAM");
    return m && !strcmp(m, "fail");
}

static int steam_force_mock(void)
{
    const char *m = getenv("W64_STEAM");
    return m && !strcmp(m, "fake");
}

/* ------------------------------------------------------------------ RAM cache */
#define MAX_ACH   512
#define MAX_STATS 256
#define CB_RING   256

typedef struct {
    char     name[128];
    uint8_t  unlocked;
    uint32_t unlock_time;
    uint8_t  dirty;
} ach_ent_t;

typedef struct {
    char    name[128];
    int32_t ival;
    float   fval;
    uint8_t is_float;
    uint8_t dirty;
} stat_ent_t;

typedef struct {
    int      type;
    char     arg[128];
    int32_t  code;
    uint64_t u64;
} cb_ev_t;

static pthread_mutex_t g_cache_mu = PTHREAD_MUTEX_INITIALIZER;
static uint64_t g_steam_id = MEW_DEFAULT_FAKE_STEAMID;
static char     g_persona[128] = "Player";
static char     g_lang[32] = "english";
static int      g_logged_on = 1;
static int      g_stats_ready = 0;

static ach_ent_t  g_ach[MAX_ACH];
static int        g_nach;
static stat_ent_t g_stats[MAX_STATS];
static int        g_nstats;

static cb_ev_t g_cb_ring[CB_RING];
static uint32_t g_cb_head, g_cb_tail;

/* Registered guest CCallbackBase pointers (if game uses SteamAPI_RegisterCallback) */
#define MAX_GUEST_CBS 128
typedef struct { uint64_t obj; int32_t cb_id; } guest_cb_t;
static guest_cb_t g_guest_cbs[MAX_GUEST_CBS];
static int        g_nguest_cbs;

/* ------------------------------------------------------------------ Built-in Linux Host Mock */
static int mock_init(void)
{
    w64_log("[steam-mock] initialized (SteamID %llu, persona %s)",
            (unsigned long long)g_steam_id, g_persona);
    return 0;
}
static void mock_shutdown(void) { }
static void mock_request_stats(void)
{
    steam_cache_set_stats_ready(1);
    steam_cb_enqueue(STEAM_CB_STATS_RECEIVED, "", 1 /* k_EResultOK */, g_steam_id);
}
static void mock_set_ach(const char *name)
{
    w64_log("[steam-mock] SetAchievement(%s)", name ? name : "");
    steam_cb_enqueue(STEAM_CB_ACH_STORED, name ? name : "", 1, 0);
}
static void mock_clear_ach(const char *name)
{
    w64_log("[steam-mock] ClearAchievement(%s)", name ? name : "");
}
static void mock_set_stat_int(const char *name, int32_t v)
{
    if (w64_trace) w64_log("[steam-mock] SetStatInt(%s, %d)", name ? name : "", v);
}
static void mock_set_stat_float(const char *name, float v)
{
    if (w64_trace) w64_log("[steam-mock] SetStatFloat(%s, %.3f)", name ? name : "", v);
}
static void mock_store_stats(void)
{
    w64_log("[steam-mock] StoreStats()");
    steam_cb_enqueue(STEAM_CB_STATS_STORED, "", 1, 0);
}
static void mock_on_save_closed(const char *path)
{
    w64_log("[steam-mock] save closed: %s", path ? path : "");
}

static const steam_backend_t g_mock_backend = {
    .name                  = "mock",
    .init                  = mock_init,
    .shutdown              = mock_shutdown,
    .request_stats_async   = mock_request_stats,
    .set_achievement_async = mock_set_ach,
    .clear_achievement_async = mock_clear_ach,
    .set_stat_int_async    = mock_set_stat_int,
    .set_stat_float_async  = mock_set_stat_float,
    .store_stats_async     = mock_store_stats,
    .on_save_closed_async  = mock_on_save_closed,
};

static const steam_backend_t *g_registered_backend = NULL;

static const steam_backend_t *active_backend(void)
{
    if (steam_force_mock() || !g_registered_backend) return &g_mock_backend;
    return g_registered_backend;
}

void steam_register_backend(const steam_backend_t *be)
{
    g_registered_backend = be;
    if (be) w64_log("[steam] registered backend: %s", be->name ? be->name : "?");
}

/* ------------------------------------------------------------------ Cache mutators (thread-safe) */
void steam_cache_set_identity(uint64_t steam_id, const char *persona, const char *lang, int logged_on)
{
    pthread_mutex_lock(&g_cache_mu);
    if (steam_id) g_steam_id = steam_id;
    if (persona && *persona) snprintf(g_persona, sizeof g_persona, "%s", persona);
    if (lang && *lang) snprintf(g_lang, sizeof g_lang, "%s", lang);
    g_logged_on = logged_on ? 1 : 0;
    pthread_mutex_unlock(&g_cache_mu);
    w64_log("[steam] identity updated: id=%llu persona=%s lang=%s logged_on=%d",
            (unsigned long long)g_steam_id, g_persona, g_lang, g_logged_on);
}

static ach_ent_t *find_or_add_ach_locked(const char *name, int create)
{
    if (!name || !*name) return NULL;
    for (int i = 0; i < g_nach; i++) {
        if (!strcmp(g_ach[i].name, name)) return &g_ach[i];
    }
    if (!create || g_nach >= MAX_ACH) return NULL;
    ach_ent_t *e = &g_ach[g_nach++];
    memset(e, 0, sizeof *e);
    snprintf(e->name, sizeof e->name, "%s", name);
    return e;
}

static stat_ent_t *find_or_add_stat_locked(const char *name, int create)
{
    if (!name || !*name) return NULL;
    for (int i = 0; i < g_nstats; i++) {
        if (!strcmp(g_stats[i].name, name)) return &g_stats[i];
    }
    if (!create || g_nstats >= MAX_STATS) return NULL;
    stat_ent_t *e = &g_stats[g_nstats++];
    memset(e, 0, sizeof *e);
    snprintf(e->name, sizeof e->name, "%s", name);
    return e;
}

void steam_cache_put_achievement(const char *name, int unlocked, uint32_t unlock_time, int mark_dirty)
{
    pthread_mutex_lock(&g_cache_mu);
    ach_ent_t *e = find_or_add_ach_locked(name, 1);
    if (e) {
        /* Never regress an already-unlocked achievement when syncing remote schema unless explicit clear */
        if (unlocked || mark_dirty) {
            e->unlocked = unlocked ? 1 : 0;
            e->unlock_time = unlock_time ? unlock_time : (unlocked ? (uint32_t)time(NULL) : 0);
        }
        if (mark_dirty) e->dirty = 1;
    }
    pthread_mutex_unlock(&g_cache_mu);
}

void steam_cache_put_stat_int(const char *name, int32_t val, int mark_dirty)
{
    pthread_mutex_lock(&g_cache_mu);
    stat_ent_t *e = find_or_add_stat_locked(name, 1);
    if (e) { e->ival = val; e->fval = (float)val; e->is_float = 0; if (mark_dirty) e->dirty = 1; }
    pthread_mutex_unlock(&g_cache_mu);
}

void steam_cache_put_stat_float(const char *name, float val, int mark_dirty)
{
    pthread_mutex_lock(&g_cache_mu);
    stat_ent_t *e = find_or_add_stat_locked(name, 1);
    if (e) { e->fval = val; e->ival = (int32_t)val; e->is_float = 1; if (mark_dirty) e->dirty = 1; }
    pthread_mutex_unlock(&g_cache_mu);
}

void steam_cache_set_stats_ready(int ready)
{
    pthread_mutex_lock(&g_cache_mu);
    g_stats_ready = ready ? 1 : 0;
    pthread_mutex_unlock(&g_cache_mu);
}

void steam_cb_enqueue(int type, const char *arg, int32_t code, uint64_t u64)
{
    pthread_mutex_lock(&g_cache_mu);
    uint32_t next = (g_cb_head + 1u) & (CB_RING - 1u);
    if (next != g_cb_tail) {
        cb_ev_t *ev = &g_cb_ring[g_cb_head];
        ev->type = type;
        ev->code = code;
        ev->u64 = u64;
        snprintf(ev->arg, sizeof ev->arg, "%s", arg ? arg : "");
        g_cb_head = next;
    }
    pthread_mutex_unlock(&g_cache_mu);
}

void steam_notify_save_closed(const char *host_path)
{
    if (!host_path || !*host_path) return;
    const steam_backend_t *be = active_backend();
    if (be && be->on_save_closed_async) be->on_save_closed_async(host_path);
}

/* ------------------------------------------------------------------ C API exports */
static void SteamAPI_RestartAppIfNecessary_(CPU *c) { RET(0); }

static void steam_apply_env_identity(void)
{
    static int checked;
    if (checked) return;
    checked = 1;
    const char *id_s = getenv("W64_STEAM_ID");
    const char *ps = getenv("W64_STEAM_PERSONA");
    if (id_s && *id_s) {
        uint64_t id = strtoull(id_s, NULL, 10);
        if (id) {
            pthread_mutex_lock(&g_cache_mu);
            if (g_steam_id == MEW_DEFAULT_FAKE_STEAMID) {
                g_steam_id = id;
                if (ps && *ps) snprintf(g_persona, sizeof g_persona, "%s", ps);
                g_logged_on = 1;
            }
            pthread_mutex_unlock(&g_cache_mu);
            w64_log("[steam] env identity fallback: id=%llu persona=%s",
                    (unsigned long long)g_steam_id, g_persona);
        }
    }
}

static void SteamInternal_SteamAPI_Init_(CPU *c)
{
    steam_apply_env_identity();
    char vers[1024] = "";
    if (A(0)) {
        size_t o = 0;
        for (const char *p = AS(0); *p && o < sizeof vers - 80; p += strlen(p) + 1)
            o += (size_t)snprintf(vers + o, sizeof vers - o, "%s ", p);
    }
    if (steam_fail_mode()) {
        w64_log("[steam] SteamInternal_SteamAPI_Init(%s) -> fail (W64_STEAM=fail)", vers);
        if (A(1)) {
            static char msg[1024] = "Steam is not available on this device";
            memcpy(AP(1), msg, strlen(msg) + 1);
        }
        RET(2); /* k_ESteamAPIInitResult_NoSteamClient */
    }
    const steam_backend_t *be = active_backend();
    int rc = (be && be->init) ? be->init() : 0;
    w64_log("[steam] SteamInternal_SteamAPI_Init(%s) -> ok (backend=%s rc=%d id=%llu)",
            vers, be ? be->name : "none", rc, (unsigned long long)g_steam_id);
    if (be && be->request_stats_async) be->request_stats_async();
    RET(0); /* k_ESteamAPIInitResult_OK */
}

static void SteamAPI_GetHSteamUser_(CPU *c) { RET(1); }

/* Dispatch queued callbacks to any registered guest CCallbackBase on SDLThread. */
static void dispatch_guest_cb(CPU *c, int32_t cb_id, const void *payload, size_t sz)
{
    (void)sz;
    uint64_t targets[MAX_GUEST_CBS];
    int nt = 0;
    pthread_mutex_lock(&g_cache_mu);
    for (int i = 0; i < g_nguest_cbs && nt < MAX_GUEST_CBS; i++) {
        if (g_guest_cbs[i].cb_id == cb_id) targets[nt++] = g_guest_cbs[i].obj;
    }
    pthread_mutex_unlock(&g_cache_mu);
    for (int i = 0; i < nt; i++) {
        uint64_t obj = targets[i];
        uint64_t vtbl = rd64(obj);
        uint64_t run_fn = vtbl ? rd64(vtbl) : 0; /* CCallbackBase::Run(void *pvParam) is vtable slot 0 */
        if (run_fn) w64_call(c, run_fn, 2, obj, (uint64_t)(uintptr_t)payload);
    }
}

static void SteamAPI_RunCallbacks_(CPU *c)
{
    for (int budget = 0; budget < 32; budget++) {
        cb_ev_t ev;
        int has = 0;
        pthread_mutex_lock(&g_cache_mu);
        if (g_cb_tail != g_cb_head) {
            ev = g_cb_ring[g_cb_tail];
            g_cb_tail = (g_cb_tail + 1u) & (CB_RING - 1u);
            has = 1;
        }
        pthread_mutex_unlock(&g_cache_mu);
        if (!has) break;

        if (ev.type == STEAM_CB_STATS_RECEIVED) {
            /* UserStatsReceived_t { uint64 m_nGameID; EResult m_eResult; CSteamID m_steamIDUser; } */
            struct __attribute__((packed)) { uint64_t game_id; int32_t res; uint64_t sid; } p = {
                MEW_STEAM_APPID, ev.code ? ev.code : 1, ev.u64 ? ev.u64 : g_steam_id
            };
            dispatch_guest_cb(c, STEAM_CB_STATS_RECEIVED, &p, sizeof p);
        } else if (ev.type == STEAM_CB_STATS_STORED) {
            struct __attribute__((packed)) { uint64_t game_id; int32_t res; } p = {
                MEW_STEAM_APPID, ev.code ? ev.code : 1
            };
            dispatch_guest_cb(c, STEAM_CB_STATS_STORED, &p, sizeof p);
        } else if (ev.type == STEAM_CB_ACH_STORED) {
            struct __attribute__((packed)) {
                uint64_t game_id; uint8_t group_ach; char name[128]; uint32_t cur; uint32_t max;
            } p;
            memset(&p, 0, sizeof p);
            p.game_id = MEW_STEAM_APPID;
            snprintf(p.name, sizeof p.name, "%s", ev.arg);
            dispatch_guest_cb(c, STEAM_CB_ACH_STORED, &p, sizeof p);
        } else if (ev.type == STEAM_CB_CLOUD_STATUS) {
            w64_log("[steam-cloud] status=%d %s", ev.code, ev.arg);
        }
    }
    RETV();
}

static void SteamAPI_Shutdown_(CPU *c)
{
    const steam_backend_t *be = active_backend();
    if (be && be->shutdown) be->shutdown();
    RETV();
}

static void SteamAPI_RegisterCallback_(CPU *c)
{
    uint64_t obj = A(0);
    int32_t cb_id = AI(1);
    pthread_mutex_lock(&g_cache_mu);
    if (obj && g_nguest_cbs < MAX_GUEST_CBS) {
        int dup = 0;
        for (int i = 0; i < g_nguest_cbs; i++)
            if (g_guest_cbs[i].obj == obj && g_guest_cbs[i].cb_id == cb_id) { dup = 1; break; }
        if (!dup) { g_guest_cbs[g_nguest_cbs].obj = obj; g_guest_cbs[g_nguest_cbs++].cb_id = cb_id; }
    }
    pthread_mutex_unlock(&g_cache_mu);
    RETV();
}

static void SteamAPI_UnregisterCallback_(CPU *c)
{
    uint64_t obj = A(0);
    pthread_mutex_lock(&g_cache_mu);
    for (int i = 0; i < g_nguest_cbs; ) {
        if (g_guest_cbs[i].obj == obj) g_guest_cbs[i] = g_guest_cbs[--g_nguest_cbs];
        else i++;
    }
    pthread_mutex_unlock(&g_cache_mu);
    RETV();
}

static void SteamAPI_RegisterCallResult_(CPU *c) { RETV(); }
static void SteamAPI_UnregisterCallResult_(CPU *c) { RETV(); }

/* CSteamAPIContext init data: { void (*pFn)(void *ctx); uintp counter; ctx... } */
static void SteamInternal_ContextInit_(CPU *c)
{
    uint64_t d = A(0);
    if (rd64(d + 8) != 1) {
        wr64(d + 8, 1);
        w64_call(c, rd64(d), 1, d + 16);
    }
    RET(d + 16);
}

/* ------------------------------------------------------------------ Interface vtables */
#define NMETH 160
typedef struct { char ver[64]; uint64_t vtbl[NMETH]; uint64_t self_vptr; } iface_t;
static iface_t *g_if[64];
static int g_nif;
static pthread_mutex_t g_mu = PTHREAD_MUTEX_INITIALIZER;

static uint64_t g_seen[1024];
static int g_nseen;

/* Parse trailing digits of interface name (e.g. "STEAMUSERSTATS_INTERFACE_VERSION013" -> 13). */
static int iface_version_num(const char *ifn)
{
    size_t len = strlen(ifn);
    while (len > 0 && ifn[len - 1] >= '0' && ifn[len - 1] <= '9') len--;
    return atoi(ifn + len);
}

static uint64_t handle_user_stats(CPU *c, const char *ifn, int k, int *handled)
{
    /* ISteamUserStats012 has RequestCurrentStats at #0; ISteamUserStats013 removed it (all slots -1). */
    int ver = iface_version_num(ifn);
    int slot = (ver >= 13) ? (k + 1) : k;
    const steam_backend_t *be = active_backend();
    *handled = 1;

    switch (slot) {
    case 0: /* RequestCurrentStats() -> bool (v012 only) */
        if (be && be->request_stats_async) be->request_stats_async();
        return 1;
    case 1: { /* MSVC overload order: GetStat(const char *name, float *pData) */
        const char *nm = A(1) ? AS(1) : "";
        float *out = (float *)AP(2);
        pthread_mutex_lock(&g_cache_mu);
        stat_ent_t *e = find_or_add_stat_locked(nm, 0);
        if (out) *out = e ? e->fval : 0.0f;
        pthread_mutex_unlock(&g_cache_mu);
        return 1;
    }
    case 2: { /* MSVC overload order: GetStat(const char *name, int32 *pData) */
        const char *nm = A(1) ? AS(1) : "";
        int32_t *out = (int32_t *)AP(2);
        pthread_mutex_lock(&g_cache_mu);
        stat_ent_t *e = find_or_add_stat_locked(nm, 0);
        if (out) *out = e ? e->ival : 0;
        pthread_mutex_unlock(&g_cache_mu);
        return 1;
    }
    case 3: { /* MSVC overload order: SetStat(const char *name, float fData) */
        const char *nm = A(1) ? AS(1) : "";
        float v = AF(2);
        steam_cache_put_stat_float(nm, v, 1);
        if (be && be->set_stat_float_async) be->set_stat_float_async(nm, v);
        return 1;
    }
    case 4: { /* MSVC overload order: SetStat(const char *name, int32 nData) */
        const char *nm = A(1) ? AS(1) : "";
        int32_t v = AI(2);
        steam_cache_put_stat_int(nm, v, 1);
        if (be && be->set_stat_int_async) be->set_stat_int_async(nm, v);
        return 1;
    }
    case 5: /* UpdateAvgRateStat(name, count, dSessionLength) */
        return 1;
    case 6: { /* GetAchievement(const char *name, bool *pbAchieved) */
        const char *nm = A(1) ? AS(1) : "";
        uint8_t *out = (uint8_t *)AP(2);
        pthread_mutex_lock(&g_cache_mu);
        ach_ent_t *e = find_or_add_ach_locked(nm, 0);
        if (out) *out = e ? e->unlocked : 0;
        pthread_mutex_unlock(&g_cache_mu);
        return 1;
    }
    case 7: { /* SetAchievement(const char *name) */
        const char *nm = A(1) ? AS(1) : "";
        if (*nm) {
            pthread_mutex_lock(&g_cache_mu);
            ach_ent_t *prev = find_or_add_ach_locked(nm, 0);
            int was = prev ? prev->unlocked : 0;
            pthread_mutex_unlock(&g_cache_mu);
            steam_cache_put_achievement(nm, 1, (uint32_t)time(NULL), 1);
            w64_log("[steam] SetAchievement(%.96s) (cached_before=%d)", nm, was);
            if (be && be->set_achievement_async) be->set_achievement_async(nm);
        }
        return 1;
    }
    case 8: /* ClearAchievement(const char *name): never allow wiping a Steam achievement */
        return 1;
    case 9: { /* GetAchievementAndUnlockTime(const char *name, bool *pb, uint32_t *pTime) */
        const char *nm = A(1) ? AS(1) : "";
        uint8_t *out_b = (uint8_t *)AP(2);
        uint32_t *out_t = (uint32_t *)AP(3);
        pthread_mutex_lock(&g_cache_mu);
        ach_ent_t *e = find_or_add_ach_locked(nm, 0);
        if (out_b) *out_b = e ? e->unlocked : 0;
        if (out_t) *out_t = e ? e->unlock_time : 0;
        pthread_mutex_unlock(&g_cache_mu);
        return 1;
    }
    case 10: /* StoreStats() -> bool */
        w64_log("[steam] StoreStats()");
        if (be && be->store_stats_async) be->store_stats_async();
        return 1;
    case 12: /* GetAchievementDisplayAttribute */
        return (uintptr_t)"";
    case 13: /* IndicateAchievementProgress(name, cur, max) */
        return 1;
    case 14: { /* GetNumAchievements() */
        pthread_mutex_lock(&g_cache_mu);
        int n = g_nach;
        pthread_mutex_unlock(&g_cache_mu);
        return (uint64_t)n;
    }
    case 15: { /* GetAchievementName(uint32 iAchievement) */
        uint32_t idx = AU(1);
        const char *res = "";
        pthread_mutex_lock(&g_cache_mu);
        if ((int)idx < g_nach) res = g_ach[idx].name;
        pthread_mutex_unlock(&g_cache_mu);
        return (uintptr_t)res;
    }
    default:
        *handled = 0;
        return 0;
    }
}

static void method(CPU *c)
{
    const char *n = w64_current_hostfn();       /* "SteamUser023#5" */
    uint64_t key = (uint64_t)(uintptr_t)n;
    int dup = 0;
    pthread_mutex_lock(&g_mu);
    for (int i = 0; i < g_nseen; i++) if (g_seen[i] == key) { dup = 1; break; }
    if (!dup && g_nseen < 1024) g_seen[g_nseen++] = key;
    pthread_mutex_unlock(&g_mu);
    const char *h = strchr(n, '#');
    int k = h ? atoi(h + 1) : -1;
    size_t pl = h ? (size_t)(h - n) : strlen(n);
    char ifn[64];
    snprintf(ifn, sizeof ifn, "%.*s", (int)pl, n);

    steam_apply_env_identity();
    pthread_mutex_lock(&g_cache_mu);
    uint64_t steamid = g_steam_id;
    pthread_mutex_unlock(&g_cache_mu);

    uint64_t r = 0;
    int sret = 0;                         /* method returns CSteamID through the hidden pointer in rdx */
    int handled = 0;

    if (!strncmp(ifn, "STEAMUSERSTATS_INTERFACE_VERSION", 32) || !strncmp(ifn, "SteamUserStats", 14)) {
        r = handle_user_stats(c, ifn, k, &handled);
    } else if (!strncmp(ifn, "SteamUser", 9)) {
        if (k == 0 || k == 1) r = 1;                          /* GetHSteamUser, BLoggedOn (always 1 like Steam Offline Mode) */
        else if (k == 2) sret = 1;                            /* GetSteamID */
        else if (k == 18) r = 0;                              /* UserHasLicenseForApp: HasLicense */
        else if (k == 24 || k == 23) r = 1;
    } else if (!strncmp(ifn, "SteamFriends", 12)) {
        if (k == 0) r = (uintptr_t)g_persona;                 /* GetPersonaName */
        else if (k == 1) r = 1;                               /* GetPersonaState: online */
        else if (k == 2) r = 0;                               /* GetFriendCount: 0 */
        else if (k == 3) { wr64(c->rdx, 0); r = c->rdx; }     /* GetFriendByIndex: k_steamIDNil via sret */
        else if (k == 6 || k == 8) r = (uintptr_t)"";         /* GetFriendPersonaName / History */
    } else if (!strncmp(ifn, "SteamUtils", 10)) {
        if (k == 2) r = 1;                                    /* GetConnectedUniverse: public */
        else if (k == 3) r = (uint64_t)time(NULL);            /* GetServerRealTime */
        else if (k == 4) r = (uintptr_t)"US";                 /* GetIPCountry */
        else if (k == 7) r = 255;                             /* GetCurrentBatteryPower: AC */
        else if (k == 8) r = MEW_STEAM_APPID;                 /* GetAppID */
        else if (k == 21) r = (uintptr_t)g_lang;              /* GetSteamUILanguage */
    } else if (!strncmp(ifn, "STEAMAPPS_INTERFACE_VERSION", 27) || !strncmp(ifn, "SteamApps", 9)) {
        if (k == 0 || k == 6) r = 1;                          /* BIsSubscribed, BIsSubscribedApp */
        else if (k == 4) r = (uintptr_t)g_lang;               /* GetCurrentGameLanguage */
        else if (k == 5) r = (uintptr_t)"english,spanish,french,german,italian,brazilian,russian,koreana,japanese,schinese";
        else if (k == 15) {                                   /* GetCurrentBetaName(pchName, cchBufferSize) */
            const char *b = getenv("W64_IS_BETA");
            if (b && b[0] == '1' && A(1) && AI(2) > 0) {
                snprintf((char *)AP(1), (size_t)AI(2), "beta");
                r = 1;
            } else r = 0;
        }
        else if (k == 19) r = 1;                              /* BIsAppInstalled */
        else if (k == 20) sret = 1;                           /* GetAppOwner */
    }
    if (sret) { wr64(c->rdx, steamid); r = c->rdx; }
    if (!dup) w64_log("[steam] %s (rdx %#llx r8 %#llx) -> %#llx%s", n,
                      (unsigned long long)c->rdx, (unsigned long long)c->r8,
                      (unsigned long long)r, sret ? " (CSteamID via rdx)" : "");
    (void)handled;
    RET(r);
}

static void SteamInternal_FindOrCreateUserInterface_(CPU *c)
{
    const char *ver = A(1) ? AS(1) : "?";
    if (steam_fail_mode()) RET(0);
    pthread_mutex_lock(&g_mu);
    for (int i = 0; i < g_nif; i++)
        if (!strcmp(g_if[i]->ver, ver)) { pthread_mutex_unlock(&g_mu); RET((uintptr_t)&g_if[i]->self_vptr); }
    iface_t *f = calloc(1, sizeof *f);
    snprintf(f->ver, sizeof f->ver, "%s", ver);
    for (int k = 0; k < NMETH; k++) {
        char *nm = malloc(96);
        snprintf(nm, 96, "%s#%d", ver, k);
        f->vtbl[k] = w64_hostfn(nm, method);
    }
    f->self_vptr = (uint64_t)(uintptr_t)f->vtbl;
    if (g_nif < 64) g_if[g_nif++] = f;
    pthread_mutex_unlock(&g_mu);
    w64_log("[steam] interface %s -> %s", ver, active_backend()->name);
    RET((uintptr_t)&f->self_vptr);
}

static const w64_export_t steam_exports[] = {
    { "steam_api64.dll", "SteamAPI_RestartAppIfNecessary", SteamAPI_RestartAppIfNecessary_ },
    { "steam_api64.dll", "SteamInternal_SteamAPI_Init", SteamInternal_SteamAPI_Init_ },
    { "steam_api64.dll", "SteamAPI_GetHSteamUser", SteamAPI_GetHSteamUser_ },
    { "steam_api64.dll", "SteamAPI_RunCallbacks", SteamAPI_RunCallbacks_ },
    { "steam_api64.dll", "SteamAPI_Shutdown", SteamAPI_Shutdown_ },
    { "steam_api64.dll", "SteamAPI_RegisterCallback", SteamAPI_RegisterCallback_ },
    { "steam_api64.dll", "SteamAPI_UnregisterCallback", SteamAPI_UnregisterCallback_ },
    { "steam_api64.dll", "SteamAPI_RegisterCallResult", SteamAPI_RegisterCallResult_ },
    { "steam_api64.dll", "SteamAPI_UnregisterCallResult", SteamAPI_UnregisterCallResult_ },
    { "steam_api64.dll", "SteamInternal_ContextInit", SteamInternal_ContextInit_ },
    { "steam_api64.dll", "SteamInternal_FindOrCreateUserInterface", SteamInternal_FindOrCreateUserInterface_ },
    { 0 }
};
__attribute__((constructor)) static void steam_init(void) { w64_register(steam_exports); }
