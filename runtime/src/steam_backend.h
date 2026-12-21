/*
 * steam_backend.h - Decoupled Steamworks backend interface with lock-fast
 * C RAM cache (O(1) reads on SDLThread, zero blocking network I/O) and
 * asynchronous callback queue drained strictly in SteamAPI_RunCallbacks().
 */
#pragma once
#include <stdint.h>

#define MEW_STEAM_APPID 686060u
#define MEW_DEFAULT_FAKE_STEAMID 0x0110000100000001ull /* 76561197960265729 */

/* Callback event types queued from async backend and drained on SDLThread. */
enum {
    STEAM_CB_NONE           = 0,
    STEAM_CB_STATS_RECEIVED = 1101, /* UserStatsReceived_t */
    STEAM_CB_STATS_STORED   = 1102, /* UserStatsStored_t */
    STEAM_CB_ACH_STORED     = 1103, /* UserAchievementStored_t */
    STEAM_CB_LOGIN_CHANGED  = 2001, /* Internal runtime notification */
    STEAM_CB_CLOUD_STATUS   = 2002  /* Internal Cloud sync status */
};

typedef struct steam_backend {
    const char *name;
    int  (*init)(void);
    void (*shutdown)(void);
    /* All write/sync operations MUST be non-blocking fire-and-forget. */
    void (*request_stats_async)(void);
    void (*set_achievement_async)(const char *api_name);
    void (*clear_achievement_async)(const char *api_name);
    void (*set_stat_int_async)(const char *api_name, int32_t val);
    void (*set_stat_float_async)(const char *api_name, float val);
    void (*store_stats_async)(void);
    void (*on_save_closed_async)(const char *host_path);
} steam_backend_t;

/* Register platform backend (e.g. Android JNI bridge). Host falls back to mock. */
void steam_register_backend(const steam_backend_t *be);

/* Thread-safe RAM cache updates (called by JNI/background threads or mock). */
void steam_cache_set_identity(uint64_t steam_id, const char *persona, const char *lang, int logged_on);
void steam_cache_put_achievement(const char *name, int unlocked, uint32_t unlock_time, int mark_dirty);
void steam_cache_put_stat_int(const char *name, int32_t val, int mark_dirty);
void steam_cache_put_stat_float(const char *name, float val, int mark_dirty);
void steam_cache_set_stats_ready(int ready);

/* Thread-safe callback enqueue (drained on SDLThread in SteamAPI_RunCallbacks). */
void steam_cb_enqueue(int type, const char *arg, int32_t code, uint64_t u64);

/* Called from k32_file.c:CloseHandle_ when a written .sav file is closed. */
void steam_notify_save_closed(const char *host_path);
