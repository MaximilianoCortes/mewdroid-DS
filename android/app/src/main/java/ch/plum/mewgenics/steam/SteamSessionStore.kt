package ch.plum.mewgenics.steam

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.nio.charset.StandardCharsets

/**
 * Multi-process-safe Steam session store backed by atomic JSON file write-rename under
 * `<filesDir>/steam/session.json` so both `Launcher` (main process) and `MewActivity`
 * (`android:process=":game"`) always observe consistent Steam identity and tokens.
 */
data class SteamSession(
    val steamId64: Long = 0L,
    val accountName: String = "",
    val personaName: String = "",
    val refreshToken: String = "",
    val guardData: String = "",
    val autoCloudEnabled: Boolean = true,
    val cloudConflictPolicy: String = POLICY_NEWEST,
    val lastCloudSyncMs: Long = 0L,
    val lastCloudSummary: String = "",
    val clientId: Long = 0L,
    val initialCloudPullSteamId: Long = 0L
) {
    val isValid: Boolean
        get() = steamId64 > 0L && accountName.isNotEmpty() && refreshToken.isNotEmpty()

    companion object {
        const val POLICY_ASK = "ask"
        const val POLICY_NEWEST = "newest"
        const val POLICY_REMOTE = "remote"
        const val POLICY_LOCAL = "local"
    }
}

object SteamSessionStore {
    private const val TAG = "MewSteam"
    const val APP_ID = 686060
    const val FALLBACK_STEAM_ID = 76561197960265729L
    const val FALLBACK_STEAM_ID_STR = "76561197960265729"

    @JvmStatic
    fun steamDir(ctx: Context): File {
        val dir = File(ctx.applicationContext.filesDir, "steam")
        if (!dir.isDirectory) dir.mkdirs()
        return dir
    }

    private fun sessionFile(ctx: Context): File = File(steamDir(ctx), "session.json")

    @JvmStatic
    fun cloudLogFile(ctx: Context): File = File(steamDir(ctx), "cloud_sync.log")

    @JvmStatic
    @Synchronized
    fun appendCloudLog(ctx: Context, line: String) {
        try {
            val f = cloudLogFile(ctx)
            val ts = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.ROOT).format(java.util.Date())
            val entry = "[$ts] $line\n"
            if (f.isFile && f.length() > 128 * 1024) {
                val tail = f.readText(StandardCharsets.UTF_8).takeLast(64 * 1024)
                f.writeText(tail + entry, StandardCharsets.UTF_8)
            } else {
                f.appendText(entry, StandardCharsets.UTF_8)
            }
        } catch (_: Exception) {
        }
    }

    @JvmStatic
    fun load(ctx: Context): SteamSession {
        val f = sessionFile(ctx)
        if (!f.isFile || f.length() == 0L) return SteamSession()
        return try {
            val raw = f.readText(StandardCharsets.UTF_8)
            val j = JSONObject(raw)
            SteamSession(
                steamId64 = j.optLong("steamId64", 0L),
                accountName = j.optString("accountName", ""),
                personaName = j.optString("personaName", ""),
                refreshToken = j.optString("refreshToken", ""),
                guardData = j.optString("guardData", ""),
                autoCloudEnabled = j.optBoolean("autoCloudEnabled", true),
                cloudConflictPolicy = j.optString("cloudConflictPolicy", SteamSession.POLICY_NEWEST),
                lastCloudSyncMs = j.optLong("lastCloudSyncMs", 0L),
                lastCloudSummary = j.optString("lastCloudSummary", ""),
                clientId = j.optLong("clientId", 0L),
                initialCloudPullSteamId = j.optLong("initialCloudPullSteamId", 0L)
            )
        } catch (e: Exception) {
            Log.w(TAG, "Failed to parse session.json: ${e.message}")
            SteamSession()
        }
    }

    @JvmStatic
    @Synchronized
    fun save(ctx: Context, session: SteamSession) {
        val dir = steamDir(ctx)
        val tmp = File(dir, "session.json.tmp")
        val dst = sessionFile(ctx)
        val cid = if (session.clientId != 0L) session.clientId else generateClientId()
        val j = JSONObject().apply {
            put("steamId64", session.steamId64)
            put("accountName", session.accountName)
            put("personaName", session.personaName)
            put("refreshToken", session.refreshToken)
            put("guardData", session.guardData)
            put("autoCloudEnabled", session.autoCloudEnabled)
            put("cloudConflictPolicy", session.cloudConflictPolicy)
            put("lastCloudSyncMs", session.lastCloudSyncMs)
            put("lastCloudSummary", session.lastCloudSummary)
            put("clientId", cid)
            put("initialCloudPullSteamId", session.initialCloudPullSteamId)
        }
        try {
            tmp.writeText(j.toString(2), StandardCharsets.UTF_8)
            if (!tmp.renameTo(dst)) {
                dst.delete()
                tmp.renameTo(dst)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to save session.json: ${e.message}")
            tmp.delete()
        }
    }

    @JvmStatic
    @Synchronized
    fun markInitialCloudPullDone(ctx: Context, steamId64: Long) {
        val cur = load(ctx)
        if (!cur.isValid || cur.steamId64 != steamId64) return
        if (cur.initialCloudPullSteamId == steamId64) return
        save(ctx, cur.copy(initialCloudPullSteamId = steamId64))
    }

    @JvmStatic
    fun isInitialCloudPullDone(ctx: Context): Boolean {
        val cur = load(ctx)
        return cur.isValid && cur.initialCloudPullSteamId == cur.steamId64
    }

    @JvmStatic
    @Synchronized
    fun ensureClientId(ctx: Context): Long {
        val cur = load(ctx)
        if (cur.clientId != 0L) return cur.clientId
        val cid = generateClientId()
        if (cur.isValid) {
            save(ctx, cur.copy(clientId = cid))
        }
        return cid
    }

    private fun generateClientId(): Long {
        val v = java.security.SecureRandom().nextLong() and Long.MAX_VALUE
        return if (v == 0L) 1L else v
    }

    @JvmStatic
    @Synchronized
    fun updateCloudStatus(ctx: Context, summary: String) {
        val cur = load(ctx)
        if (!cur.isValid) return
        save(ctx, cur.copy(lastCloudSyncMs = System.currentTimeMillis(), lastCloudSummary = summary))
    }

    @JvmStatic
    @Synchronized
    fun clear(ctx: Context) {
        sessionFile(ctx).delete()
    }

    @JvmStatic
    fun isLoggedIn(ctx: Context): Boolean = load(ctx).isValid

    @JvmStatic
    fun activeSteamId(ctx: Context): Long {
        val s = load(ctx)
        return if (s.isValid) s.steamId64 else FALLBACK_STEAM_ID
    }

    @JvmStatic
    fun activeSteamIdString(ctx: Context): String = activeSteamId(ctx).toString()
}
