package ch.plum.mewgenics.steam

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Non-blocking JNI bridge matching `runtime/src/steam_jni_bridge.c`.
 *
 * Concurrency contract:
 * - Every `onNative*` method called from `SDLThread` returns immediately (fire-and-forget onto
 *   [Dispatchers.IO]); zero network or SQLite blocking on the game thread.
 * - Pre-populates the C RAM cache immediately when `MewActivity` starts (before `SDLThread` boots)
 *   so `GetSteamID`, `GetPersonaName`, and `GetAchievement` are O(1) RAM reads from frame 0.
 */
object SteamNativeBridge {
    private const val TAG = "MewSteamJNI"

    // Must match enum in runtime/src/steam_backend.h
    private const val STEAM_CB_STATS_RECEIVED = 1101
    private const val STEAM_CB_STATS_STORED = 1102
    private const val STEAM_CB_ACH_STORED = 1103

    fun interface AchievementToastListener {
        fun onAchievementUnlocked(apiName: String, title: String, description: String, iconName: String)
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    // Single-threaded serialized lane so SetAchievement ALWAYS commits to SQLite before StoreStats reads it.
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val statsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    @Volatile private var appCtx: Context? = null
    @Volatile private var nativeAttached = false
    @Volatile private var statsDebounceJob: Job? = null
    @Volatile private var toastListener: AchievementToastListener? = null

    @JvmStatic
    fun setAchievementToastListener(listener: AchievementToastListener?) {
        toastListener = listener
    }

    @JvmStatic
    fun triggerTestAchievementToast(ctx: Context) {
        val app = ctx.applicationContext
        statsScope.launch {
            val list = SteamClientService.getAchievementsList(app)
            val sample = list.firstOrNull { it.unlocked && it.icon.isNotEmpty() } ?: list.firstOrNull { it.icon.isNotEmpty() }
            val unlocked = list.count { it.unlocked }
            val total = list.size
            val title = sample?.displayName ?: "MewDroid DS · Steam"
            val desc = if (total > 0) "$unlocked / $total" else "Steam Achievements OK"
            toastListener?.onAchievementUnlocked(sample?.apiName ?: "__test__", title, desc, sample?.icon ?: "")
        }
    }

    @JvmStatic external fun nativeRegisterBridge()
    @JvmStatic external fun nativeSetIdentity(steamId: Long, persona: String?, lang: String?, loggedOn: Boolean)
    @JvmStatic external fun nativePutAchievement(apiName: String, unlocked: Boolean, unlockTime: Int)
    @JvmStatic external fun nativePutStatInt(apiName: String, value: Int)
    @JvmStatic external fun nativePutStatFloat(apiName: String, value: Float)
    @JvmStatic external fun nativeSetStatsReady(ready: Boolean)
    @JvmStatic external fun nativeEnqueueCallback(type: Int, arg: String?, code: Int, u64: Long)

    /**
     * Call in `MewActivity.onCreate()` right after `super.onCreate()` (after `libmain.so` is loaded
     * and before `SDLThread` launches). Registers the JNI backend and primes C RAM cache from disk.
     */
    @JvmStatic
    fun attachToNative(ctx: Context) {
        val app = ctx.applicationContext
        appCtx = app
        try {
            nativeRegisterBridge()
            nativeAttached = true
            val session = SteamSessionStore.load(app)
            if (session.isValid) {
                nativeSetIdentity(session.steamId64, session.personaName.ifBlank { session.accountName }, "english", true)
                Log.i(TAG, "Primed C runtime with SteamID=${session.steamId64} (${session.personaName})")
            } else {
                nativeSetIdentity(SteamSessionStore.FALLBACK_STEAM_ID, "Player", "english", true)
            }
            // Prime cached achievements/stats asynchronously (fast local SQLite read)
            statsScope.launch {
                pushCachedStatsToNative(app)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "attachToNative failed: ${t.message}")
            nativeAttached = false
        }
    }

    internal fun pushIdentityFromState(steamId64: Long, persona: String, loggedOn: Boolean) {
        if (!nativeAttached || steamId64 == 0L) return
        runCatching {
            nativeSetIdentity(steamId64, persona, "english", loggedOn)
        }
    }

    internal fun pushAchievementToNative(apiName: String, unlocked: Boolean, unlockTime: Int) {
        if (!nativeAttached) return
        runCatching { nativePutAchievement(apiName, unlocked, unlockTime) }
    }

    internal fun pushStatIntToNative(apiName: String, value: Int) {
        if (!nativeAttached) return
        runCatching { nativePutStatInt(apiName, value) }
    }

    internal fun pushStatFloatToNative(apiName: String, value: Float) {
        if (!nativeAttached) return
        runCatching { nativePutStatFloat(apiName, value) }
    }

    internal fun notifyStatsReady(ok: Boolean, steamId64: Long) {
        if (!nativeAttached) return
        runCatching {
            nativeSetStatsReady(true)
            nativeEnqueueCallback(STEAM_CB_STATS_RECEIVED, null, if (ok) 1 else 2, steamId64)
        }
    }

    internal fun notifyStatsStored(ok: Boolean) {
        if (!nativeAttached) return
        runCatching {
            nativeEnqueueCallback(STEAM_CB_STATS_STORED, null, if (ok) 1 else 2, 0L)
        }
    }

    internal fun notifyAchievementStored(apiName: String) {
        if (!nativeAttached) return
        runCatching {
            nativeEnqueueCallback(STEAM_CB_ACH_STORED, apiName, 1, 0L)
        }
    }

    internal fun pushCachedStatsToNative(ctx: Context) {
        if (!nativeAttached) return
        try {
            val db = SteamSyncDb.get(ctx)
            for (a in db.getCachedAchievements()) {
                nativePutAchievement(a.apiName, a.unlocked, a.unlockTime)
            }
            for (p in db.getPendingAchievements()) {
                if (p.unlocked) nativePutAchievement(p.apiName, true, p.unlockTime)
            }
            for (s in db.getCachedStats()) {
                if (s.isFloat) nativePutStatFloat(s.apiName, s.floatVal)
                else nativePutStatInt(s.apiName, s.intVal)
            }
            for (p in db.getPendingStats()) {
                if (p.isFloat) nativePutStatFloat(p.apiName, p.floatVal)
                else nativePutStatInt(p.apiName, p.intVal)
            }
            nativeSetStatsReady(true)
            nativeEnqueueCallback(STEAM_CB_STATS_RECEIVED, null, 1, SteamSessionStore.activeSteamId(ctx))
        } catch (e: Exception) {
            Log.w(TAG, "pushCachedStatsToNative error: ${e.message}")
        }
    }

    private fun scheduleDebouncedStatsFlush(ctx: Context) {
        if (!SteamSessionStore.isLoggedIn(ctx)) return
        statsDebounceJob?.cancel()
        statsDebounceJob = statsScope.launch {
            delay(1500L)
            SteamClientService.flushPendingStats(ctx)
        }
    }

    // ---- Callbacks invoked directly from C (runtime/src/steam_jni_bridge.c) ----
    // MUST NEVER block the calling thread!

    @JvmStatic
    fun onNativeInit() {
        val ctx = appCtx ?: return
        statsScope.launch {
            if (!SteamSessionStore.isLoggedIn(ctx)) return@launch
            if (SteamClientService.ensureLoggedIn(ctx)) {
                SteamClientService.announcePlaying(true)
                SteamClientService.requestAndMergeUserStats(ctx)
            } else {
                pushCachedStatsToNative(ctx)
            }
        }
    }

    @JvmStatic
    fun onNativeShutdown() {
        val ctx = appCtx ?: return
        statsDebounceJob?.cancel()
        statsScope.launch {
            SteamClientService.flushPendingStats(ctx)
            SteamClientService.announcePlaying(false)
            if (!SteamCloudManager.isPushBlocked(ctx)) {
                SteamCloudManager.pushSaves(ctx)
            }
        }
    }

    @JvmStatic
    fun onNativeRequestStats() {
        val ctx = appCtx ?: return
        statsScope.launch {
            SteamClientService.requestAndMergeUserStats(ctx)
        }
    }

    @JvmStatic
    fun onNativeSetAchievement(apiName: String) {
        val ctx = appCtx ?: return
        val nowSec = (System.currentTimeMillis() / 1000L).toInt()
        statsScope.launch {
            val db = SteamSyncDb.get(ctx)
            val prev = db.getCachedAchievement(apiName)
            val alreadyUnlocked = prev?.unlocked == true
            val (title, desc) = SteamClientService.getAchievementMeta(ctx, apiName)
            val iconName = prev?.icon?.takeIf { it.isNotBlank() } ?: SteamClientService.getAchievementIcon(ctx, apiName)
            if (!alreadyUnlocked) {
                db.markCachedAchievementUnlocked(apiName, nowSec, title, desc)
                db.queueAchievement(apiName, unlocked = true, unlockTime = nowSec)
                Log.i(TAG, "New achievement unlocked: $apiName -> $title")
                toastListener?.onAchievementUnlocked(apiName, title, desc, iconName)
                scheduleDebouncedStatsFlush(ctx)
            } else {
                Log.i(TAG, "Achievement already unlocked on account: $apiName")
            }
        }
    }

    @JvmStatic
    fun onNativeClearAchievement(apiName: String) {
        // Monotonic unlock-only: never clear achievements on Steam.
        Log.d(TAG, "Ignoring ClearAchievement($apiName)")
    }

    @JvmStatic
    fun onNativeSetStatInt(apiName: String, value: Int) {
        val ctx = appCtx ?: return
        statsScope.launch {
            val db = SteamSyncDb.get(ctx)
            db.queueStatInt(apiName, value)
            db.upsertCachedStatInt(apiName, value)
            scheduleDebouncedStatsFlush(ctx)
        }
    }

    @JvmStatic
    fun onNativeSetStatFloat(apiName: String, value: Float) {
        val ctx = appCtx ?: return
        statsScope.launch {
            val db = SteamSyncDb.get(ctx)
            db.queueStatFloat(apiName, value)
            db.upsertCachedStatFloat(apiName, value)
            scheduleDebouncedStatsFlush(ctx)
        }
    }

    @JvmStatic
    fun onNativeStoreStats() {
        val ctx = appCtx ?: return
        statsScope.launch {
            statsDebounceJob?.cancel()
            SteamClientService.flushPendingStats(ctx)
        }
    }

    @JvmStatic
    fun onNativeSaveClosed(hostPath: String) {
        val ctx = appCtx ?: return
        SteamCloudManager.scheduleDebouncedPush(ctx, hostPath)
    }

    /**
     * Triggered from `MewActivity.onStop()` / lid-close to flush stats & modified `.sav` files
     * immediately over `:game`'s already-open Steam CM3 connection (avoiding a redundant dual-process login).
     */
    @JvmStatic
    fun onActivityStop(ctx: Context) {
        val app = ctx.applicationContext
        if (!SteamSessionStore.isLoggedIn(app)) return
        scope.launch {
            runCatching { SteamClientService.flushPendingStats(app) }
            val session = SteamSessionStore.load(app)
            if (session.autoCloudEnabled && !SteamCloudManager.isPushBlocked(app)) {
                runCatching {
                    val res = SteamCloudManager.pushSaves(app)
                    Log.i(TAG, "onActivityStop Cloud push: ${res.summary}")
                }
            }
        }
    }
}
