package ch.plum.mewgenics.steam

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.Build
import android.util.Log
import ch.plum.mewgenics.GameProfile
import ch.plum.mewgenics.MewSave
import com.google.protobuf.ByteString
import `in`.dragonbra.javasteam.enums.EResult
import `in`.dragonbra.javasteam.protobufs.steamclient.SteammessagesCloudSteamclient.CCloud_BeginAppUploadBatch_Request
import `in`.dragonbra.javasteam.protobufs.steamclient.SteammessagesCloudSteamclient.CCloud_ClientBeginFileUpload_Request
import `in`.dragonbra.javasteam.protobufs.steamclient.SteammessagesCloudSteamclient.CCloud_ClientCommitFileUpload_Request
import `in`.dragonbra.javasteam.protobufs.steamclient.SteammessagesCloudSteamclient.CCloud_ClientConflictResolution_Notification
import `in`.dragonbra.javasteam.protobufs.steamclient.SteammessagesCloudSteamclient.CCloud_ClientFileDownload_Request
import `in`.dragonbra.javasteam.protobufs.steamclient.SteammessagesCloudSteamclient.CCloud_CompleteAppUploadBatch_Request
import `in`.dragonbra.javasteam.protobufs.steamclient.SteammessagesCloudSteamclient.CCloud_EnumerateUserFiles_Request
import `in`.dragonbra.javasteam.protobufs.steamclient.SteammessagesCloudSteamclient.CCloud_GetAppFileChangelist_Request
import `in`.dragonbra.javasteam.protobufs.steamclient.SteammessagesCloudSteamclient.CCloud_GetClientEncryptionKey_Request
import `in`.dragonbra.javasteam.protobufs.steamclient.SteammessagesCloudSteamclient.ClientCloudFileUploadBlockDetails
import `in`.dragonbra.javasteam.util.crypto.CryptoHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class CloudSyncResult(
    val ok: Boolean,
    val downloaded: Int = 0,
    val uploaded: Int = 0,
    val conflicts: Int = 0,
    val failedDownloads: Int = 0,
    val blockedByBeta: Boolean = false,
    val summary: String = ""
)

enum class ConflictChoice {
    USE_LOCAL,
    USE_REMOTE,
    SKIP
}

data class CloudFileEntry(
    val baseName: String,
    val remotePath: String,
    val localSize: Long,
    val localModifiedMs: Long,
    val localSha1: String,
    val localDetails: String,
    val remoteSize: Long,
    val remoteTimestampSec: Long,
    val remoteSha1: String
)

data class CloudSyncPlan(
    val ok: Boolean,
    val blockedByBeta: Boolean = false,
    val toPull: List<CloudFileEntry> = emptyList(),
    val toPush: List<CloudFileEntry> = emptyList(),
    val conflicts: List<CloudFileEntry> = emptyList(),
    val upToDateCount: Int = 0,
    val legacyOfflineCount: Int = 0,
    val error: String = ""
)

/**
 * Steam Auto-Cloud synchronization for Mewgenics (`AppID 686060`) save files (`*.sav`).
 *
 * Canonical SteamDB UFS rule #0 for AppID 686060:
 *   root    = WinAppDataRoaming
 *   path    = Glaiel Games/Mewgenics/{64BitSteamID}/saves
 *   pattern = *.sav
 * Remote Auto-Cloud key:
 *   `%WinAppDataRoaming%Glaiel Games/Mewgenics/<SteamID64>/saves/<filename>.sav`
 */
object SteamCloudManager {
    private const val TAG = "MewSteamCloud"
    private const val MAX_BACKUPS = 5
    private const val DEBOUNCE_MS = 3500L
    private const val AUTOCLOUD_ROOT = "%WinAppDataRoaming%"

    private val SQLITE_MAGIC = "SQLite format 3\u0000".toByteArray(StandardCharsets.US_ASCII)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val syncMutex = Mutex()
    @Volatile private var debounceJob: Job? = null
    @Volatile private var cachedEncryptionKey: ByteArray? = null

    private data class RemoteCloudFile(
        val fullPath: String,
        val baseName: String,
        val shaHex: String,
        val timestamp: Long,
        val rawSize: Int
    )

    @JvmStatic
    fun isPushBlocked(ctx: Context): Boolean = GameProfile.isCloudPushBlocked(ctx)

    fun canonicalAutoCloudPrefix(steamId64: Long): String =
        "${AUTOCLOUD_ROOT}Glaiel Games/Mewgenics/$steamId64/saves/"

    @JvmStatic
    fun savesDir(ctx: Context): File {
        val userDir = GameProfile.userDir(ctx)
        val steamId = SteamSessionStore.activeSteamIdString(ctx)
        val dir = File(userDir, "pref/Glaiel Games/Mewgenics/$steamId/saves")
        if (!dir.isDirectory) dir.mkdirs()
        return dir
    }

    /**
     * Checks if there are offline saves left under the fallback SteamID (`76561197960265729`)
     * that do not yet exist under the signed-in user's real SteamID saves folder.
     */
    @JvmStatic
    fun listMigratableLegacySaves(ctx: Context): List<File> {
        val session = SteamSessionStore.load(ctx)
        if (!session.isValid || session.steamId64 == SteamSessionStore.FALLBACK_STEAM_ID) return emptyList()
        val userDir = GameProfile.userDir(ctx)
        val legacyDir = File(userDir, "pref/Glaiel Games/Mewgenics/${SteamSessionStore.FALLBACK_STEAM_ID_STR}/saves")
        if (!legacyDir.isDirectory) return emptyList()
        val realDir = savesDir(ctx)
        return legacyDir.listFiles()?.filter { f ->
            f.isFile && isSyncableSaveFile(f) && !File(realDir, f.name).let { it.isFile && it.length() > 0L }
        } ?: emptyList()
    }

    /**
     * Copies offline saves from the fallback SteamID folder into the signed-in SteamID folder
     * without overwriting any existing save.
     */
    @JvmStatic
    fun migrateLegacyOfflineSaves(ctx: Context): Int {
        val candidates = listMigratableLegacySaves(ctx)
        if (candidates.isEmpty()) return 0
        val realDir = savesDir(ctx)
        if (!realDir.isDirectory) realDir.mkdirs()
        var copied = 0
        for (src in candidates) {
            try {
                val bytes = readConsistentSaveBytes(ctx, src)
                if (!isValidSqlite(bytes)) continue
                val dst = File(realDir, src.name)
                if (dst.isFile && dst.length() > 0L) continue
                writeSaveAtomically(dst, bytes)
                dst.setLastModified(src.lastModified())
                copied++
            } catch (e: Exception) {
                Log.w(TAG, "Legacy save migration failed for ${src.name}: ${e.message}")
            }
        }
        if (copied > 0) {
            logCloud(ctx, "Migrated $copied offline save(s) from fallback ID to ${SteamSessionStore.activeSteamIdString(ctx)}")
        }
        return copied
    }

    /**
     * Fast local check used by `SteamCloudWorker` and `Launcher.onResume()` to avoid opening a
     * Steam CM3 session when all local saves already match the last synced SHA-1.
     */
    @JvmStatic
    fun hasDirtyLocalSaves(ctx: Context): Boolean {
        val session = SteamSessionStore.load(ctx)
        if (!session.isValid || !session.autoCloudEnabled || isPushBlocked(ctx)) return false
        if (session.initialCloudPullSteamId != session.steamId64) return false
        val dir = savesDir(ctx)
        val localFiles = dir.listFiles()?.filter { it.isFile && isSyncableSaveFile(it) } ?: return false
        if (localFiles.isEmpty()) return false
        val db = SteamSyncDb.get(ctx)
        for (f in localFiles) {
            val bytes = try {
                readConsistentSaveBytes(ctx, f)
            } catch (_: Exception) {
                continue
            }
            if (!isValidSqlite(bytes)) continue
            // Never treat an unplayed Day 0 / <= 32 KB skeleton save as dirty for background push
            if (isUnplayedEmptySave(ctx, f, bytes.size.toLong())) continue
            val sha = sha1Hex(bytes)
            val prev = db.getCloudFileState(f.name)
            if (prev == null) {
                return true
            }
            if (!sha.equals(prev.remoteSha1, ignoreCase = true) ||
                !prev.remotePath.startsWith(AUTOCLOUD_ROOT)
            ) {
                return true
            }
        }
        return false
    }

    /**
     * Triggers a debounced Cloud push after the game commits/closes a written `.sav` file.
     * Immediately returns without blocking `SDLThread`.
     */
    fun scheduleDebouncedPush(ctx: Context, hostPath: String) {
        if (isPushBlocked(ctx)) {
            Log.i(TAG, "Auto-push skipped for '$hostPath': Beta build Cloud lock active.")
            return
        }
        val session = SteamSessionStore.load(ctx)
        if (!session.isValid || !session.autoCloudEnabled) return
        if (session.initialCloudPullSteamId != session.steamId64) {
            logCloud(ctx, "Auto-push blocked for '$hostPath': initial Cloud pull has not completed for SteamID ${session.steamId64}")
            return
        }

        val appCtx = ctx.applicationContext
        debounceJob?.cancel()
        debounceJob = scope.launch {
            delay(DEBOUNCE_MS)
            val res = pushSaves(appCtx)
            Log.i(TAG, "Debounced push done: ${res.summary}")
        }
    }

    /**
     * Inspects local and Steam Cloud saves without modifying anything, returning a structured plan
     * with pulls, pushes, and any 3-way conflicts (with human-readable save details) for interactive UI.
     */
    suspend fun inspectSyncPlan(ctx: Context): CloudSyncPlan = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            val session = SteamSessionStore.load(ctx)
            if (!session.isValid) {
                return@withLock CloudSyncPlan(ok = false, error = "Not signed in to Steam")
            }
            if (!SteamClientService.ensureLoggedIn(ctx)) {
                return@withLock CloudSyncPlan(ok = false, error = "Offline (could not reach Steam)")
            }
            val cloud = SteamClientService.getCloudService()
                ?: return@withLock CloudSyncPlan(ok = false, error = "Steam Cloud service unavailable")

            try {
                val blocked = isPushBlocked(ctx)
                val legacyCount = listMigratableLegacySaves(ctx).size
                val remoteList = listRemoteFiles(ctx, cloud).filter { isSyncableRemoteSave(it) }
                val remoteByBase = selectBestRemoteByBase(remoteList, session.steamId64)
                val canonicalPrefix = canonicalAutoCloudPrefix(session.steamId64)
                val dir = savesDir(ctx)
                val db = SteamSyncDb.get(ctx)

                val localByBase = (dir.listFiles()?.filter { it.isFile && isSyncableSaveFile(it) } ?: emptyList())
                    .associateBy { it.name }

                val allNames = (remoteByBase.keys + localByBase.keys).toSortedSet()
                val toPull = mutableListOf<CloudFileEntry>()
                val toPush = mutableListOf<CloudFileEntry>()
                val conflicts = mutableListOf<CloudFileEntry>()
                var upToDate = 0

                for (name in allNames) {
                    val localFile = localByBase[name]
                    val remote = remoteByBase[name]

                    val localBytes = if (localFile != null) runCatching { readConsistentSaveBytes(ctx, localFile) }.getOrNull() else null
                    val localValid = localBytes != null && localBytes.isNotEmpty() && isValidSqlite(localBytes)
                    val localSha = if (localValid) sha1Hex(localBytes!!) else ""
                    val localSize = if (localValid) localBytes!!.size.toLong() else 0L
                    val localMod = localFile?.lastModified() ?: 0L
                    val remoteSha = remote?.shaHex?.lowercase(Locale.ROOT) ?: ""
                    val remotePath = remote?.fullPath?.takeIf { it.startsWith("%") } ?: "$canonicalPrefix$name"
                    val prev = db.getCloudFileState(name)
                    val localProg = if (localValid && localFile != null) inspectLocalSaveProgress(ctx, localFile) else null
                    val localUnplayed = localValid && isUnplayedProgress(localProg, localSize)

                    if (localValid && remote != null && localSha.equals(remoteSha, ignoreCase = true)) {
                        // Already identical; keep tracking metadata up to date (unless remote was on a non-canonical path)
                        if (remote.fullPath.startsWith(AUTOCLOUD_ROOT)) {
                            db.putCloudFileState(
                                CloudFileState(name, remote.fullPath, localSha, remoteSha, remote.timestamp, System.currentTimeMillis())
                            )
                            upToDate++
                            continue
                        } else if (!localUnplayed) {
                            // Re-upload under canonical %WinAppDataRoaming% key so PC Steam picks it up!
                            val details = localProg?.formatSummary().orEmpty()
                            toPush += CloudFileEntry(name, "$canonicalPrefix$name", localSize, localMod, localSha, details, remote.rawSize.toLong(), remote.timestamp, remoteSha)
                            continue
                        } else {
                            upToDate++
                            continue
                        }
                    }

                    val entry = CloudFileEntry(
                        baseName = name,
                        remotePath = remotePath,
                        localSize = localSize,
                        localModifiedMs = localMod,
                        localSha1 = localSha,
                        localDetails = localProg?.formatSummary().orEmpty(),
                        remoteSize = remote?.rawSize?.toLong() ?: 0L,
                        remoteTimestampSec = remote?.timestamp ?: 0L,
                        remoteSha1 = remoteSha
                    )

                    when {
                        remote != null && !localValid -> toPull += entry
                        localValid && remote == null -> {
                            // Never suggest pushing an unplayed Day-0 / <= 32 KB skeleton save
                            if (!localUnplayed) {
                                toPush += entry
                            }
                        }
                        localValid && remote != null -> {
                            val localChanged = prev == null || !localSha.equals(prev.localSha1, ignoreCase = true)
                            val remoteChanged = prev == null || !remoteSha.equals(prev.remoteSha1, ignoreCase = true)
                            val localLooksFreshStub = (prev == null && (
                                (localSize <= 32768L && remote.rawSize > localSize * 2) ||
                                    (localUnplayed && remote.rawSize >= localSize)
                                )) || (localUnplayed && remote.rawSize > 32768 && remote.rawSize > localSize)
                            when {
                                localLooksFreshStub -> toPull += entry
                                remoteChanged && !localChanged -> toPull += entry
                                !remoteChanged && localChanged -> {
                                    if (!localUnplayed) {
                                        toPush += entry
                                    } else {
                                        logCloud(ctx, "inspectSyncPlan: skipping push of unplayed Day-0 save '$name' ($localSize B)")
                                        upToDate++
                                    }
                                }
                                else -> conflicts += entry
                            }
                        }
                    }
                }

                // Only mark initial pull complete once Cloud is empty or has no pending pulls/conflicts
                if (toPull.isEmpty() && conflicts.isEmpty()) {
                    SteamSessionStore.markInitialCloudPullDone(ctx, session.steamId64)
                }

                logCloud(
                    ctx,
                    "inspectSyncPlan: pull=${toPull.size} push=${toPush.size} conflicts=${conflicts.size} upToDate=$upToDate legacy=$legacyCount betaLocked=$blocked"
                )
                CloudSyncPlan(
                    ok = true,
                    blockedByBeta = blocked,
                    toPull = toPull,
                    toPush = toPush,
                    conflicts = conflicts,
                    upToDateCount = upToDate,
                    legacyOfflineCount = legacyCount
                )
            } catch (e: Exception) {
                Log.w(TAG, "inspectSyncPlan failed: ${e.message}", e)
                logCloud(ctx, "inspectSyncPlan ERROR: ${e.message}")
                CloudSyncPlan(ok = false, error = "Cloud inspect error: ${e.message}")
            }
        }
    }

    /**
     * Executes a previously inspected [CloudSyncPlan] with explicit user [resolutions] for any conflicts.
     */
    suspend fun executeSyncPlan(
        ctx: Context,
        plan: CloudSyncPlan,
        resolutions: Map<String, ConflictChoice>
    ): CloudSyncResult = withContext(Dispatchers.IO) {
        if (!plan.ok) {
            return@withContext CloudSyncResult(false, summary = plan.error.ifEmpty { "Sync failed" })
        }

        val pullTargets = mutableListOf<CloudFileEntry>()
        val pushForceNames = mutableSetOf<String>()
        var choseLocalAny = false
        var choseRemoteAny = false

        pullTargets += plan.toPull
        for (c in plan.conflicts) {
            when (resolutions[c.baseName] ?: ConflictChoice.SKIP) {
                ConflictChoice.USE_REMOTE -> {
                    pullTargets += c
                    choseRemoteAny = true
                }
                ConflictChoice.USE_LOCAL -> {
                    pushForceNames += c.baseName
                    choseLocalAny = true
                }
                ConflictChoice.SKIP -> Unit
            }
        }

        var downloaded = 0
        var failedDownloads = 0
        if (pullTargets.isNotEmpty()) {
            val pullRes = downloadEntries(ctx, pullTargets)
            downloaded = pullRes.downloaded
            failedDownloads = pullRes.failedDownloads
            if (failedDownloads > 0) {
                val msg = "Pull incomplete: $downloaded ok, $failedDownloads failed"
                SteamSessionStore.updateCloudStatus(ctx, msg)
                return@withContext CloudSyncResult(
                    ok = false,
                    downloaded = downloaded,
                    failedDownloads = failedDownloads,
                    summary = msg
                )
            }
        }

        val session = SteamSessionStore.load(ctx)
        if (session.isValid && failedDownloads == 0) {
            SteamSessionStore.markInitialCloudPullDone(ctx, session.steamId64)
        }

        if (choseLocalAny || choseRemoteAny) {
            notifyConflictResolution(choseLocalAny && !choseRemoteAny)
        }

        if (isPushBlocked(ctx)) {
            val summary = if (downloaded > 0) "↓$downloaded (push locked: Beta)" else "Up to date (push locked: Beta)"
            SteamSessionStore.updateCloudStatus(ctx, summary)
            return@withContext CloudSyncResult(
                ok = true,
                downloaded = downloaded,
                blockedByBeta = true,
                summary = summary
            )
        }

        val wantPushNames = (plan.toPush.map { it.baseName } + pushForceNames).toSet()
        var uploaded = 0
        var pushOk = true
        var pushErr = ""
        if (wantPushNames.isNotEmpty()) {
            if (pushForceNames.isNotEmpty()) {
                createRotatingBackupZip(GameProfile.userDir(ctx), savesDir(ctx), "pre_conflict_push")
            }
            val pushRes = pushSaves(ctx, forceFilenames = pushForceNames, onlyFilenames = wantPushNames)
            uploaded = pushRes.uploaded
            pushOk = pushRes.ok
            if (!pushOk) pushErr = pushRes.summary
        }

        val skippedConflicts = plan.conflicts.count { (resolutions[it.baseName] ?: ConflictChoice.SKIP) == ConflictChoice.SKIP }
        val summary = when {
            !pushOk -> pushErr
            downloaded == 0 && uploaded == 0 && skippedConflicts == 0 ->
                "Steam Cloud up to date (${plan.upToDateCount} save(s))"
            else ->
                "↓$downloaded ↑$uploaded" + (if (skippedConflicts > 0) " ($skippedConflicts skipped)" else "")
        }
        SteamSessionStore.updateCloudStatus(ctx, summary)
        logCloud(ctx, "executeSyncPlan done: ok=$pushOk $summary")
        CloudSyncResult(
            ok = pushOk,
            downloaded = downloaded,
            uploaded = uploaded,
            conflicts = skippedConflicts,
            summary = summary
        )
    }

    /**
     * Full bidirectional sync (pull first, then push if not Beta).
     */
    suspend fun syncBidirectional(ctx: Context): CloudSyncResult = withContext(Dispatchers.IO) {
        val pull = pullSaves(ctx)
        if (!pull.ok || pull.failedDownloads > 0) {
            val msg = if (pull.failedDownloads > 0) "${pull.summary} (push blocked: ${pull.failedDownloads} pull failure(s))" else pull.summary
            SteamSessionStore.updateCloudStatus(ctx, msg)
            return@withContext pull.copy(ok = false, summary = msg)
        }
        if (isPushBlocked(ctx)) {
            val summary = "${pull.summary} (push locked: Beta)"
            SteamSessionStore.updateCloudStatus(ctx, summary)
            return@withContext pull.copy(blockedByBeta = true, summary = summary)
        }
        val push = pushSaves(ctx)
        val combined = CloudSyncResult(
            ok = pull.ok && push.ok,
            downloaded = pull.downloaded,
            uploaded = push.uploaded,
            conflicts = pull.conflicts + push.conflicts,
            blockedByBeta = push.blockedByBeta,
            summary = if (!push.ok) push.summary else {
                "↓${pull.downloaded} ↑${push.uploaded}" +
                    (if (pull.conflicts + push.conflicts > 0) " (${pull.conflicts + push.conflicts} conflict)" else "")
            }
        )
        SteamSessionStore.updateCloudStatus(ctx, combined.summary)
        combined
    }

    /**
     * Pre-launch pull from Steam Cloud. Verifies SHA-1, creates rotating `.zip` backups before
     * overwriting local saves, and resolves 3-way conflicts according to [SteamSession.cloudConflictPolicy].
     */
    suspend fun pullSaves(ctx: Context): CloudSyncResult = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            val session = SteamSessionStore.load(ctx)
            if (!session.isValid) {
                return@withLock CloudSyncResult(false, summary = "Not signed in to Steam")
            }
            if (!SteamClientService.ensureLoggedIn(ctx)) {
                return@withLock CloudSyncResult(false, summary = "Offline (could not reach Steam)")
            }
            val cloud = SteamClientService.getCloudService()
                ?: return@withLock CloudSyncResult(false, summary = "Steam Cloud service unavailable")

            try {
                val remoteFiles = listRemoteFiles(ctx, cloud)
                val savFiles = selectBestRemoteByBase(remoteFiles.filter { isSyncableRemoteSave(it) }, session.steamId64).values.toList()
                logCloud(ctx, "pullSaves: found ${remoteFiles.size} remote file(s), ${savFiles.size} unique save(s)")
                if (savFiles.isEmpty()) {
                    SteamSessionStore.markInitialCloudPullDone(ctx, session.steamId64)
                    val summary = "No remote saves in Steam Cloud (${remoteFiles.size} files)"
                    SteamSessionStore.updateCloudStatus(ctx, summary)
                    return@withLock CloudSyncResult(true, summary = summary)
                }

                val dir = savesDir(ctx)
                val db = SteamSyncDb.get(ctx)
                var downloaded = 0
                var conflicts = 0
                var failedDownloads = 0
                var backupCreated = false

                for (rf in savFiles) {
                    val baseName = rf.baseName
                    val localFile = File(dir, baseName)
                    val remoteSha = rf.shaHex.lowercase(Locale.ROOT)
                    val localBytes = if (localFile.isFile && localFile.length() > 0L) {
                        runCatching { readConsistentSaveBytes(ctx, localFile) }.getOrNull()
                    } else null
                    val localSize = localBytes?.size?.toLong() ?: 0L
                    val localSha = if (localBytes != null && localBytes.isNotEmpty() && isValidSqlite(localBytes)) sha1Hex(localBytes) else ""
                    val prev = db.getCloudFileState(baseName)

                    if (localSha.isNotEmpty() && localSha.equals(remoteSha, ignoreCase = true)) {
                        db.putCloudFileState(
                            CloudFileState(baseName, rf.fullPath, localSha, remoteSha, rf.timestamp, System.currentTimeMillis())
                        )
                        continue
                    }

                    val localChanged = localSha.isNotEmpty() && (prev == null || !localSha.equals(prev.localSha1, ignoreCase = true))
                    val remoteChanged = prev == null || !remoteSha.equals(prev.remoteSha1, ignoreCase = true)
                    val localProg = if (localSha.isNotEmpty()) inspectLocalSaveProgress(ctx, localFile) else null
                    val localUnplayed = localSha.isNotEmpty() && isUnplayedProgress(localProg, localSize)
                    val localLooksFreshStub = (prev == null && (
                        (localSize <= 32768L && rf.rawSize > localSize * 2) ||
                            (localUnplayed && rf.rawSize >= localSize)
                        )) || (localUnplayed && rf.rawSize > 32768 && rf.rawSize > localSize)

                    val shouldDownload = when {
                        !localFile.isFile || localSize == 0L || localSha.isEmpty() -> true
                        localLooksFreshStub -> true
                        remoteChanged && !localChanged -> true
                        !remoteChanged && localChanged -> false
                        else -> {
                            conflicts++
                            val localSec = localFile.lastModified() / 1000L
                            when (session.cloudConflictPolicy) {
                                SteamSession.POLICY_REMOTE -> true
                                SteamSession.POLICY_LOCAL -> false
                                SteamSession.POLICY_ASK -> false
                                else -> rf.timestamp >= localSec // POLICY_NEWEST
                            }
                        }
                    }

                    logCloud(ctx, "pullSaves[$baseName]: local=$localSize B remote=${rf.rawSize} B prev=${prev != null} pull=$shouldDownload path=${rf.fullPath}")
                    if (!shouldDownload) continue

                    if (!backupCreated && hasAnyLocalSaves(dir)) {
                        createRotatingBackupZip(GameProfile.userDir(ctx), dir, "pre_pull")
                        backupCreated = true
                    }

                    val bytes = downloadCloudFile(cloud, rf.fullPath, remoteSha)
                    if (bytes == null) {
                        logCloud(ctx, "Skipped '${rf.fullPath}': download or SHA-1 verification failed")
                        failedDownloads++
                        continue
                    }
                    if (!isValidSqlite(bytes)) {
                        logCloud(ctx, "Skipped '${rf.fullPath}': downloaded payload (${bytes.size} B) is not valid SQLite3")
                        failedDownloads++
                        continue
                    }

                    writeSaveAtomically(localFile, bytes)
                    if (rf.timestamp > 0L) {
                        localFile.setLastModified(rf.timestamp * 1000L)
                    }
                    val actualSha = sha1Hex(bytes)
                    db.putCloudFileState(
                        CloudFileState(baseName, rf.fullPath, actualSha, actualSha, rf.timestamp, System.currentTimeMillis())
                    )
                    downloaded++
                }

                if (failedDownloads == 0) {
                    SteamSessionStore.markInitialCloudPullDone(ctx, session.steamId64)
                }

                val summary = when {
                    failedDownloads > 0 -> "Pull incomplete: $downloaded ok, $failedDownloads failed"
                    downloaded > 0 -> "Pulled $downloaded save(s) from Steam Cloud"
                    conflicts > 0 -> "$conflicts Cloud conflict(s) — use Sync Cloud Now"
                    else -> "Saves up to date (${savFiles.size} in Cloud)"
                }
                SteamSessionStore.updateCloudStatus(ctx, summary)
                CloudSyncResult(
                    ok = failedDownloads == 0,
                    downloaded = downloaded,
                    conflicts = conflicts,
                    failedDownloads = failedDownloads,
                    summary = summary
                )
            } catch (e: Exception) {
                Log.w(TAG, "pullSaves failed: ${e.message}", e)
                logCloud(ctx, "pullSaves ERROR: ${e.message}")
                CloudSyncResult(false, summary = "Cloud pull error: ${e.message}")
            }
        }
    }

    /**
     * Pushes locally modified `.sav` files to Steam Cloud under Mewgenics' canonical Auto-Cloud
     * path `%WinAppDataRoaming%Glaiel Games/Mewgenics/<SteamID64>/saves/<name>.sav`.
     *
     * Safety invariants:
     * - Blocked on isolated Beta branch / non-public Steam Beta installs (`GameProfile.isCloudPushBlocked`).
     * - Automatic pushes are HARD-BLOCKED until an initial Cloud pull/inspect has succeeded for the
     *   current SteamID64, so a fresh install can NEVER push an empty save and wipe PC Cloud saves.
     * - If querying remote Cloud files fails, the push aborts immediately (never assumes Cloud is empty).
     * - Optimistic concurrency (CAS) refuses to overwrite any remote save whose SHA-1 was not previously
     *   synced by this device unless explicitly forced by the user via the conflict dialog.
     */
    suspend fun pushSaves(
        ctx: Context,
        forceFilenames: Set<String> = emptySet(),
        onlyFilenames: Set<String>? = null
    ): CloudSyncResult = withContext(Dispatchers.IO) {
        if (isPushBlocked(ctx)) {
            logCloud(ctx, "pushSaves BLOCKED: Beta branch Cloud lock active")
            return@withContext CloudSyncResult(
                ok = true,
                blockedByBeta = true,
                summary = "Cloud push blocked on Beta build"
            )
        }
        syncMutex.withLock {
            val session = SteamSessionStore.load(ctx)
            if (!session.isValid) {
                return@withLock CloudSyncResult(false, summary = "Not signed in to Steam")
            }
            val isManualExplicit = forceFilenames.isNotEmpty() || onlyFilenames != null
            if (!isManualExplicit && session.initialCloudPullSteamId != session.steamId64) {
                val msg = "Push blocked until initial Cloud pull completes — tap Sync Cloud Now"
                logCloud(ctx, "pushSaves BLOCKED: initialCloudPullSteamId=${session.initialCloudPullSteamId} != ${session.steamId64}")
                return@withLock CloudSyncResult(false, summary = msg)
            }
            if (!SteamClientService.ensureLoggedIn(ctx)) {
                return@withLock CloudSyncResult(false, summary = "Offline (push deferred)")
            }
            val cloud = SteamClientService.getCloudService()
                ?: return@withLock CloudSyncResult(false, summary = "Steam Cloud service unavailable")

            try {
                val dir = savesDir(ctx)
                val localFiles = dir.listFiles()?.filter { f ->
                    f.isFile && isSyncableSaveFile(f) &&
                        (onlyFilenames == null || f.name in onlyFilenames)
                } ?: emptyList()
                if (localFiles.isEmpty()) {
                    return@withLock CloudSyncResult(true, summary = "No local saves to upload")
                }

                val db = SteamSyncDb.get(ctx)
                // NEVER swallow listRemoteFiles errors: assuming Cloud is empty on an RPC error could wipe PC saves!
                val remoteList = listRemoteFiles(ctx, cloud).filter { isSyncableRemoteSave(it) }
                val remoteByBase = selectBestRemoteByBase(remoteList, session.steamId64)
                val canonicalPrefix = canonicalAutoCloudPrefix(session.steamId64)
                val existingCanonicalPrefix = remoteList
                    .firstOrNull { it.fullPath.startsWith(AUTOCLOUD_ROOT, ignoreCase = true) }
                    ?.let { rf ->
                        val norm = normalizeCloudPath(rf.fullPath)
                        val idx = norm.lastIndexOf('/')
                        if (idx >= 0) norm.substring(0, idx + 1) else canonicalPrefix
                    } ?: canonicalPrefix

                data class UploadCandidate(
                    val file: File,
                    val remoteName: String,
                    val bytes: ByteArray,
                    val sha1Bytes: ByteArray,
                    val sha1Hex: String,
                    val timestampSec: Long
                )

                val toUpload = mutableListOf<UploadCandidate>()
                var skippedConflicts = 0

                for (f in localFiles) {
                    val bytes = readConsistentSaveBytes(ctx, f)
                    if (!isValidSqlite(bytes)) {
                        logCloud(ctx, "Refusing to upload '${f.name}': invalid SQLite header")
                        continue
                    }
                    val shaBytes = sha1Raw(bytes)
                    val shaHex = bytesToHex(shaBytes)
                    val prev = db.getCloudFileState(f.name)
                    val remoteMatch = remoteByBase[f.name]
                    val isForced = f.name in forceFilenames
                    val remoteIsCanonical = remoteMatch != null &&
                        remoteMatch.fullPath.startsWith(AUTOCLOUD_ROOT, ignoreCase = true)

                    if (!isForced && remoteMatch != null && remoteIsCanonical &&
                        remoteMatch.shaHex.equals(shaHex, ignoreCase = true)
                    ) {
                        db.putCloudFileState(
                            CloudFileState(f.name, remoteMatch.fullPath, shaHex, shaHex, remoteMatch.timestamp, System.currentTimeMillis())
                        )
                        continue
                    }

                    // Never auto-push an unplayed Day 0 / <= 32 KB skeleton save during background sync,
                    // even if a Day 0 save was previously pulled from Cloud.
                    if (!isForced && !isManualExplicit && isUnplayedEmptySave(ctx, f, bytes.size.toLong())) {
                        logCloud(ctx, "Skipping background upload of unplayed Day-0 save '${f.name}' (${bytes.size} B)")
                        continue
                    }

                    // Never silently overwrite a larger real remote save with a <= 32 KB stub without explicit user override
                    if (!isForced && remoteMatch != null && remoteMatch.rawSize > 32768 && bytes.size <= 32768) {
                        skippedConflicts++
                        logCloud(
                            ctx,
                            "SHRINK BLOCK on '${f.name}': local=${bytes.size} B vs remote=${remoteMatch.rawSize} B (user resolution required)"
                        )
                        continue
                    }

                    // Optimistic concurrency (CAS): never blindly overwrite an existing remote save
                    // unless this device previously synced that exact remote SHA-1 lineage OR the user explicitly forced it.
                    if (!isForced && remoteMatch != null &&
                        !remoteMatch.shaHex.equals(shaHex, ignoreCase = true)
                    ) {
                        if (prev == null || !prev.remoteSha1.equals(remoteMatch.shaHex, ignoreCase = true)) {
                            skippedConflicts++
                            logCloud(
                                ctx,
                                "CAS BLOCK on '${f.name}': remoteSha=${remoteMatch.shaHex.take(10)} vs synced=${prev?.remoteSha1?.take(10) ?: "none"} (user resolution required)"
                            )
                            continue
                        }
                    }

                    // Always target the canonical %WinAppDataRoaming% Auto-Cloud path so PC Steam syncs it into %APPDATA%!
                    val remoteName = when {
                        remoteIsCanonical -> normalizeCloudPath(remoteMatch!!.fullPath)
                        prev != null && prev.remotePath.startsWith(AUTOCLOUD_ROOT, ignoreCase = true) ->
                            normalizeCloudPath(prev.remotePath)
                        else -> "$existingCanonicalPrefix${f.name}"
                    }

                    toUpload += UploadCandidate(
                        file = f,
                        remoteName = remoteName,
                        bytes = bytes,
                        sha1Bytes = shaBytes,
                        sha1Hex = shaHex,
                        timestampSec = (f.lastModified() / 1000L).coerceAtLeast(1L)
                    )
                }

                if (toUpload.isEmpty()) {
                    if (skippedConflicts > 0) {
                        val msg = "$skippedConflicts Cloud conflict(s) — open Sync Cloud Now to resolve"
                        SteamSessionStore.updateCloudStatus(ctx, msg)
                        return@withLock CloudSyncResult(
                            ok = false,
                            conflicts = skippedConflicts,
                            summary = msg
                        )
                    }
                    return@withLock CloudSyncResult(true, summary = "Steam Cloud already up to date")
                }

                val clientId = SteamSessionStore.ensureClientId(ctx)
                val appBuildId = GameProfile.installedBuildId(ctx)

                // 1. BeginAppUploadBatch (with client_id and app_build_id)
                val batchReq = CCloud_BeginAppUploadBatch_Request.newBuilder()
                    .setAppid(SteamSessionStore.APP_ID)
                    .setMachineName("${Build.MANUFACTURER} ${Build.MODEL}")
                    .setClientId(clientId)
                    .setAppBuildId(appBuildId)
                    .addAllFilesToUpload(toUpload.map { it.remoteName })
                    .build()
                val batchResp = cloud.beginAppUploadBatch(batchReq).toFuture().get(20, TimeUnit.SECONDS)
                if (batchResp.result != EResult.OK || batchResp.body.batchId == 0L) {
                    val err = "BeginAppUploadBatch failed: ${batchResp.result} (batchId=${batchResp.body.batchId})"
                    logCloud(ctx, err)
                    return@withLock CloudSyncResult(false, summary = err)
                }
                val batchId = batchResp.body.batchId
                logCloud(ctx, "BeginAppUploadBatch ok: batchId=$batchId files=${toUpload.map { it.remoteName }}")

                var uploaded = 0
                var batchOk = true
                var lastErr = ""

                for (cand in toUpload) {
                    val beginReq = CCloud_ClientBeginFileUpload_Request.newBuilder()
                        .setAppid(SteamSessionStore.APP_ID)
                        .setFilename(cand.remoteName)
                        .setFileSize(cand.bytes.size)
                        .setRawFileSize(cand.bytes.size)
                        .setFileSha(ByteString.copyFrom(cand.sha1Bytes))
                        .setTimeStamp(cand.timestampSec)
                        .setUploadBatchId(batchId)
                        .setCellId(SteamClientService.currentCellId())
                        .setCanEncrypt(false)
                        .setIsSharedFile(false)
                        .setPlatformsToSync(-1)
                        .build()

                    val beginResp = cloud.clientBeginFileUpload(beginReq).toFuture().get(20, TimeUnit.SECONDS)
                    if (beginResp.result != EResult.OK) {
                        lastErr = "ClientBeginFileUpload(${cand.file.name}) failed: ${beginResp.result}"
                        logCloud(ctx, lastErr)
                        batchOk = false
                        continue
                    }

                    val blocks = beginResp.body.blockRequestsList
                    if (blocks.isEmpty()) {
                        // Steam deduplicates identical SHA-1 blobs server-side: empty block list means already stored.
                        logCloud(ctx, "SHA-1 dedup hit for '${cand.remoteName}' (${cand.bytes.size} B) — already stored in batch")
                        db.putCloudFileState(
                            CloudFileState(
                                filename = cand.file.name,
                                remotePath = cand.remoteName,
                                localSha1 = cand.sha1Hex,
                                remoteSha1 = cand.sha1Hex,
                                remoteTimestamp = cand.timestampSec,
                                syncedAt = System.currentTimeMillis()
                            )
                        )
                        uploaded++
                        continue
                    }

                    var allBlocksOk = true
                    for (blk in blocks) {
                        if (!uploadBlock(ctx, blk, cand.bytes)) {
                            allBlocksOk = false
                            break
                        }
                    }

                    val commitReq = CCloud_ClientCommitFileUpload_Request.newBuilder()
                        .setAppid(SteamSessionStore.APP_ID)
                        .setFilename(cand.remoteName)
                        .setFileSha(ByteString.copyFrom(cand.sha1Bytes))
                        .setTransferSucceeded(allBlocksOk)
                        .build()
                    val commitResp = cloud.clientCommitFileUpload(commitReq).toFuture().get(20, TimeUnit.SECONDS)
                    val committed = allBlocksOk && commitResp.result == EResult.OK && commitResp.body.fileCommitted

                    if (committed) {
                        logCloud(ctx, "Committed '${cand.remoteName}' (${cand.bytes.size} B, sha=${cand.sha1Hex.take(10)})")
                        db.putCloudFileState(
                            CloudFileState(
                                filename = cand.file.name,
                                remotePath = cand.remoteName,
                                localSha1 = cand.sha1Hex,
                                remoteSha1 = cand.sha1Hex,
                                remoteTimestamp = cand.timestampSec,
                                syncedAt = System.currentTimeMillis()
                            )
                        )
                        uploaded++
                    } else {
                        batchOk = false
                        lastErr = "Commit failed for ${cand.file.name}: blocks=$allBlocksOk res=${commitResp.result} committed=${commitResp.body.fileCommitted}"
                        logCloud(ctx, lastErr)
                    }
                }

                // 3. CompleteAppUploadBatchBlocking — MUST await server confirmation so Steam finalizes the batch!
                val completeReq = CCloud_CompleteAppUploadBatch_Request.newBuilder()
                    .setAppid(SteamSessionStore.APP_ID)
                    .setBatchId(batchId)
                    .setBatchEresult((if (batchOk && uploaded > 0) EResult.OK else EResult.Fail).code())
                    .build()
                val completeResp = cloud.completeAppUploadBatchBlocking(completeReq).toFuture().get(20, TimeUnit.SECONDS)
                if (completeResp.result != EResult.OK) {
                    batchOk = false
                    lastErr = "CompleteAppUploadBatchBlocking failed: ${completeResp.result}"
                    logCloud(ctx, lastErr)
                } else {
                    logCloud(ctx, "CompleteAppUploadBatchBlocking ok: batchId=$batchId uploaded=$uploaded/${toUpload.size}")
                }

                val summary = if (batchOk) {
                    "Uploaded $uploaded/${toUpload.size} save(s) to Steam Cloud" +
                        (if (skippedConflicts > 0) " ($skippedConflicts conflict)" else "")
                } else {
                    lastErr.ifEmpty { "Upload failed ($uploaded/${toUpload.size})" }
                }
                SteamSessionStore.updateCloudStatus(ctx, summary)
                CloudSyncResult(
                    ok = batchOk && skippedConflicts == 0,
                    uploaded = uploaded,
                    conflicts = skippedConflicts,
                    summary = summary
                )
            } catch (e: Exception) {
                Log.w(TAG, "pushSaves failed: ${e.message}", e)
                logCloud(ctx, "pushSaves ERROR: ${e.message}")
                CloudSyncResult(false, summary = "Cloud push error: ${e.message}")
            }
        }
    }

    private suspend fun downloadEntries(ctx: Context, entries: List<CloudFileEntry>): CloudSyncResult {
        return syncMutex.withLock {
            if (!SteamClientService.ensureLoggedIn(ctx)) {
                return@withLock CloudSyncResult(false, failedDownloads = entries.size, summary = "Offline")
            }
            val cloud = SteamClientService.getCloudService()
                ?: return@withLock CloudSyncResult(false, failedDownloads = entries.size, summary = "Cloud unavailable")
            val dir = savesDir(ctx)
            val db = SteamSyncDb.get(ctx)
            var downloaded = 0
            var failed = 0
            var backedUp = false

            for (entry in entries) {
                if (!backedUp && hasAnyLocalSaves(dir)) {
                    createRotatingBackupZip(GameProfile.userDir(ctx), dir, "pre_pull")
                    backedUp = true
                }
                val bytes = downloadCloudFile(cloud, entry.remotePath, entry.remoteSha1)
                if (bytes == null || !isValidSqlite(bytes)) {
                    failed++
                    logCloud(ctx, "Failed downloading '${entry.remotePath}' (valid=${bytes != null})")
                    continue
                }
                val localFile = File(dir, entry.baseName)
                writeSaveAtomically(localFile, bytes)
                if (entry.remoteTimestampSec > 0L) {
                    localFile.setLastModified(entry.remoteTimestampSec * 1000L)
                }
                val sha = sha1Hex(bytes)
                db.putCloudFileState(
                    CloudFileState(entry.baseName, entry.remotePath, sha, sha, entry.remoteTimestampSec, System.currentTimeMillis())
                )
                logCloud(ctx, "Downloaded '${entry.remotePath}' (${bytes.size} B, ts=${entry.remoteTimestampSec}, sha=${sha.take(10)})")
                downloaded++
            }
            CloudSyncResult(ok = failed == 0, downloaded = downloaded, failedDownloads = failed)
        }
    }

    private fun notifyConflictResolution(choseLocal: Boolean) {
        try {
            val cloud = SteamClientService.getCloudService() ?: return
            val notif = CCloud_ClientConflictResolution_Notification.newBuilder()
                .setAppid(SteamSessionStore.APP_ID)
                .setChoseLocalFiles(choseLocal)
                .build()
            cloud.clientConflictResolution(notif)
        } catch (e: Exception) {
            Log.w(TAG, "ClientConflictResolution notification warning: ${e.message}")
        }
    }

    /**
     * Queries Steam Client Auto-Cloud via `Cloud.GetAppFileChangelist(syncedChangeNumber=0)`
     * (which returns ALL Auto-Cloud and RemoteStorage files with their exact path prefixes),
     * falling back to `Cloud.EnumerateUserFiles` if the changelist RPC fails.
     */
    private fun listRemoteFiles(
        ctx: Context,
        cloud: `in`.dragonbra.javasteam.rpc.service.Cloud
    ): List<RemoteCloudFile> {
        val out = mutableListOf<RemoteCloudFile>()
        var changelistOk = false
        var lastError: String? = null
        try {
            val req = CCloud_GetAppFileChangelist_Request.newBuilder()
                .setAppid(SteamSessionStore.APP_ID)
                .setSyncedChangeNumber(0L)
                .build()
            val resp = cloud.getAppFileChangelist(req).toFuture().get(20, TimeUnit.SECONDS)
            logCloud(
                ctx,
                "GetAppFileChangelist: res=${resp.result} change=${resp.body.currentChangeNumber} files=${resp.body.filesCount} prefixes=${resp.body.pathPrefixesList}"
            )
            if (resp.result == EResult.OK) {
                changelistOk = true
                if (resp.body.filesCount > 0) {
                    val prefixes = resp.body.pathPrefixesList
                    for (f in resp.body.filesList) {
                        val persist = f.persistState.number
                        val pIdx = f.pathPrefixIndex
                        val prefix = if (pIdx in prefixes.indices) prefixes[pIdx] else ""
                        val fullPath = normalizeCloudPath(joinCloudPath(prefix, f.fileName))
                        val baseName = File(fullPath).name
                        val shaHex = if (!f.shaFile.isEmpty) bytesToHex(f.shaFile.toByteArray()) else ""
                        logCloud(
                            ctx,
                            "  remote '$fullPath' size=${f.rawFileSize} B ts=${f.timeStamp} persist=$persist sha=${shaHex.take(10)}"
                        )
                        if (persist != 0) continue // skip forgotten (1) / deleted (2)
                        out += RemoteCloudFile(
                            fullPath = fullPath,
                            baseName = baseName,
                            shaHex = shaHex,
                            timestamp = f.timeStamp,
                            rawSize = f.rawFileSize
                        )
                    }
                    return out
                }
            } else {
                lastError = "GetAppFileChangelist returned ${resp.result}"
            }
        } catch (e: Exception) {
            lastError = "GetAppFileChangelist failed: ${e.message}"
            logCloud(ctx, "$lastError, trying EnumerateUserFiles")
        }

        // Fallback: Cloud.EnumerateUserFiles
        var start = 0
        var enumOk = false
        while (true) {
            val req = CCloud_EnumerateUserFiles_Request.newBuilder()
                .setAppid(SteamSessionStore.APP_ID)
                .setExtendedDetails(true)
                .setCount(100)
                .setStartIndex(start)
                .build()
            val resp = cloud.enumerateUserFiles(req).toFuture().get(20, TimeUnit.SECONDS)
            logCloud(
                ctx,
                "EnumerateUserFiles(start=$start): res=${resp.result} count=${resp.body.filesCount} total=${resp.body.totalFiles}"
            )
            if (resp.result != EResult.OK) {
                if (!changelistOk && !enumOk) {
                    throw IllegalStateException("Steam Cloud listing failed (${lastError ?: "none"}; EnumerateUserFiles=${resp.result})")
                }
                break
            }
            enumOk = true
            val list = resp.body.filesList
            if (list.isEmpty()) break
            for (rf in list) {
                val norm = normalizeCloudPath(rf.filename)
                val baseName = File(norm).name
                val sha = rf.fileSha.lowercase(Locale.ROOT)
                logCloud(ctx, "  enum '$norm' size=${rf.fileSize} B ts=${rf.timestamp} sha=${sha.take(10)}")
                out += RemoteCloudFile(
                    fullPath = norm,
                    baseName = baseName,
                    shaHex = sha,
                    timestamp = rf.timestamp,
                    rawSize = rf.fileSize
                )
            }
            start += list.size
            if (start >= resp.body.totalFiles) break
        }
        if (!changelistOk && !enumOk) {
            throw IllegalStateException("Steam Cloud listing failed (${lastError ?: "unknown"})")
        }
        return out
    }

    /**
     * When duplicate remote entries exist for the same save filename (e.g. a legacy `"saves/steamcampaign01.sav"`
     * from v1.0.0 alongside the real `"%WinAppDataRoaming%Glaiel Games/Mewgenics/<id>/saves/steamcampaign01.sav"`),
     * always prefer the active SteamID's canonical `%WinAppDataRoaming%` entry that PC Steam uses.
     */
    private fun selectBestRemoteByBase(
        files: List<RemoteCloudFile>,
        steamId64: Long
    ): Map<String, RemoteCloudFile> {
        val canonicalPrefix = canonicalAutoCloudPrefix(steamId64)
        fun rank(rf: RemoteCloudFile): Int = when {
            rf.fullPath.equals("$canonicalPrefix${rf.baseName}", ignoreCase = true) -> 3
            rf.fullPath.startsWith(AUTOCLOUD_ROOT, ignoreCase = true) &&
                rf.fullPath.endsWith("/saves/${rf.baseName}", ignoreCase = true) -> 2
            rf.fullPath.startsWith(AUTOCLOUD_ROOT, ignoreCase = true) -> 1
            else -> 0
        }
        val map = LinkedHashMap<String, RemoteCloudFile>()
        for (rf in files) {
            val existing = map[rf.baseName]
            if (existing == null) {
                map[rf.baseName] = rf
            } else {
                val rPrev = rank(existing)
                val rNext = rank(rf)
                if (rNext > rPrev ||
                    (rNext == rPrev && (rf.timestamp > existing.timestamp ||
                        (rf.timestamp == existing.timestamp && rf.rawSize > existing.rawSize)))
                ) {
                    map[rf.baseName] = rf
                }
            }
        }
        return map
    }

    private fun joinCloudPath(prefix: String, fileName: String): String {
        if (prefix.isEmpty()) return fileName
        val cleanName = fileName.trimStart('/', '\\')
        return if (prefix.endsWith("/") || prefix.endsWith("\\") || prefix.endsWith("%")) {
            "$prefix$cleanName"
        } else {
            "$prefix/$cleanName"
        }
    }

    private fun normalizeCloudPath(path: String): String =
        path.replace('\\', '/').replace(Regex("/{2,}"), "/")

    private fun getEncryptionKey(cloud: `in`.dragonbra.javasteam.rpc.service.Cloud): ByteArray? {
        cachedEncryptionKey?.let { return it }
        return try {
            val resp = cloud.getClientEncryptionKey(CCloud_GetClientEncryptionKey_Request.getDefaultInstance())
                .toFuture().get(15, TimeUnit.SECONDS)
            if (resp.result == EResult.OK && !resp.body.key.isEmpty) {
                val key = resp.body.key.toByteArray()
                cachedEncryptionKey = key
                key
            } else {
                Log.w(TAG, "GetClientEncryptionKey failed: ${resp.result}")
                null
            }
        } catch (e: Exception) {
            Log.w(TAG, "GetClientEncryptionKey exception: ${e.message}")
            null
        }
    }

    private fun downloadCloudFile(
        cloud: `in`.dragonbra.javasteam.rpc.service.Cloud,
        remoteFilename: String,
        expectedShaHex: String
    ): ByteArray? {
        val req = CCloud_ClientFileDownload_Request.newBuilder()
            .setAppid(SteamSessionStore.APP_ID)
            .setFilename(remoteFilename)
            .setRealm(1)
            .build()
        val resp = cloud.clientFileDownload(req).toFuture().get(20, TimeUnit.SECONDS)
        if (resp.result != EResult.OK) {
            Log.w(TAG, "ClientFileDownload($remoteFilename) failed: ${resp.result}")
            return null
        }
        val b = resp.body
        Log.i(TAG, "ClientFileDownload($remoteFilename): host=${b.urlHost} enc=${b.encrypted} fileSize=${b.fileSize} rawSize=${b.rawFileSize} del=${b.isExplicitDelete}")
        if (b.isExplicitDelete || b.urlHost.isNullOrEmpty()) return null

        val scheme = if (b.useHttps) "https" else "http"
        val path = if (b.urlPath.startsWith("/")) b.urlPath else "/${b.urlPath}"
        val conn = (URL("$scheme://${b.urlHost}$path").openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15_000
            readTimeout = 30_000
            setRequestProperty("User-Agent", "Valve/Steam HTTP Client 1.0")
            for (h in b.requestHeadersList) {
                setRequestProperty(h.name, h.value)
            }
        }
        val rawBytes = try {
            val code = conn.responseCode
            if (code !in 200..299) {
                Log.w(TAG, "HTTP GET $remoteFilename returned $code")
                return null
            }
            conn.inputStream.use { it.readBytes() }
        } finally {
            conn.disconnect()
        }

        val decrypted = if (b.encrypted) {
            val key = getEncryptionKey(cloud)
            if (key == null) {
                Log.w(TAG, "Cloud file '$remoteFilename' is encrypted and encryption key unavailable")
                return null
            }
            try {
                CryptoHelper.symmetricDecrypt(rawBytes, key)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to decrypt '$remoteFilename': ${e.message}")
                return null
            }
        } else {
            rawBytes
        }

        val payload = if (isGzip(decrypted) && (b.rawFileSize != b.fileSize || !isValidSqlite(decrypted))) {
            GZIPInputStream(ByteArrayInputStream(decrypted)).use { it.readBytes() }
        } else {
            decrypted
        }

        val expected = if (!b.shaFile.isEmpty) bytesToHex(b.shaFile.toByteArray()) else expectedShaHex
        val actual = sha1Hex(payload)
        if (expected.isNotEmpty() && !actual.equals(expected, ignoreCase = true)) {
            Log.w(TAG, "SHA-1 mismatch on $remoteFilename: expected=$expected actual=$actual")
            return null
        }
        return payload
    }

    private fun uploadBlock(ctx: Context, blk: ClientCloudFileUploadBlockDetails, fileBytes: ByteArray): Boolean {
        val scheme = if (blk.useHttps) "https" else "http"
        val path = if (blk.urlPath.startsWith("/")) blk.urlPath else "/${blk.urlPath}"
        val method = when (blk.httpMethod) {
            1 -> "GET"
            2 -> "HEAD"
            3 -> "POST"
            5 -> "DELETE"
            else -> "PUT" // 4 = PUT (standard Steam Cloud block upload)
        }
        val bodyBytes = if (blk.hasExplicitBodyData() && !blk.explicitBodyData.isEmpty) {
            blk.explicitBodyData.toByteArray()
        } else {
            val off = blk.blockOffset.toInt()
            val len = blk.blockLength
            if (off < 0 || len < 0 || off + len > fileBytes.size) {
                logCloud(ctx, "Invalid block bounds off=$off len=$len size=${fileBytes.size}")
                return false
            }
            fileBytes.copyOfRange(off, off + len)
        }

        val conn = (URL("$scheme://${blk.urlHost}$path").openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 15_000
            readTimeout = 30_000
            doOutput = method != "GET" && method != "HEAD"
            if (doOutput) {
                setFixedLengthStreamingMode(bodyBytes.size)
            }
            var hasUa = false
            for (h in blk.requestHeadersList) {
                if (h.name.equals("Content-Length", ignoreCase = true)) continue
                if (h.name.equals("User-Agent", ignoreCase = true)) hasUa = true
                setRequestProperty(h.name, h.value)
            }
            if (!hasUa) {
                setRequestProperty("User-Agent", "Valve/Steam HTTP Client 1.0")
            }
        }
        return try {
            if (conn.doOutput) {
                conn.outputStream.use { it.write(bodyBytes) }
            }
            val code = conn.responseCode
            if (code in 200..299) {
                true
            } else {
                val errBody = runCatching { conn.errorStream?.readBytes()?.toString(StandardCharsets.UTF_8)?.take(240) }.getOrNull().orEmpty()
                logCloud(ctx, "Block upload $method ${blk.urlHost} returned HTTP $code ${errBody.replace('\n', ' ')}")
                false
            }
        } catch (e: Exception) {
            logCloud(ctx, "Block upload exception: ${e.message}")
            false
        } finally {
            conn.disconnect()
        }
    }

    /**
     * Reads a consistent `.sav` byte snapshot. If SQLite left a non-empty `-wal` sidecar next to
     * the save file, checkpoints a temporary copy in cacheDir so uncommitted WAL frames are included
     * without ever mutating the live game file.
     */
    @JvmStatic
    fun readConsistentSaveBytes(ctx: Context, file: File): ByteArray {
        val wal = File("${file.path}-wal")
        if (!wal.isFile || wal.length() == 0L) {
            return file.readBytes()
        }
        val snap = File(ctx.cacheDir, "cloud_snap_${System.nanoTime()}_${file.name}")
        val snapWal = File("${snap.path}-wal")
        val snapShm = File("${snap.path}-shm")
        val srcShm = File("${file.path}-shm")
        return try {
            file.copyTo(snap, overwrite = true)
            wal.copyTo(snapWal, overwrite = true)
            if (srcShm.isFile) srcShm.copyTo(snapShm, overwrite = true)
            val db = SQLiteDatabase.openDatabase(
                snap.absolutePath,
                null,
                SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.NO_LOCALIZED_COLLATORS
            )
            try {
                db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
            } finally {
                db.close()
            }
            val merged = snap.readBytes()
            if (isValidSqlite(merged) && merged.size >= file.length()) merged else file.readBytes()
        } catch (e: Exception) {
            Log.w(TAG, "WAL snapshot checkpoint fallback for ${file.name}: ${e.message}")
            file.readBytes()
        } finally {
            snap.delete()
            snapWal.delete()
            snapShm.delete()
        }
    }

    private data class LocalSaveProgress(
        val day: Long,
        val cats: Int,
        val parsed: Boolean
    ) {
        fun formatSummary(): String {
            if (!parsed) return ""
            val parts = mutableListOf<String>()
            if (day >= 0L) parts += "Day $day"
            if (cats >= 0) parts += "$cats cats"
            return parts.joinToString(" · ")
        }
    }

    /** Reads compact campaign progress (day + cat count) from a local save via a read-only copy. */
    private fun inspectLocalSaveProgress(ctx: Context, file: File): LocalSaveProgress {
        val work = File(ctx.cacheDir, "cloud_meta_${System.nanoTime()}.db")
        return try {
            MewSave.readableCopy(file, work)
            SQLiteDatabase.openDatabase(
                work.absolutePath,
                null,
                SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS
            ).use { db ->
                var day = -1L
                var cats = -1
                runCatching {
                    db.rawQuery("SELECT data FROM properties WHERE key = 'current_day' LIMIT 1", null).use { c ->
                        if (c.moveToFirst()) day = c.getLong(0)
                    }
                }
                runCatching {
                    db.rawQuery("SELECT COUNT(*) FROM cats", null).use { c ->
                        if (c.moveToFirst()) cats = c.getInt(0)
                    }
                }
                LocalSaveProgress(day = day, cats = cats, parsed = day >= 0L || cats >= 0)
            }
        } catch (_: Exception) {
            LocalSaveProgress(day = -1L, cats = -1, parsed = false)
        } finally {
            SQLiteDatabase.deleteDatabase(work)
        }
    }

    /**
     * Returns true when a save looks like a freshly created empty skeleton (no cats and Day 0, or
     * tiny SQLite shell <= 32 KB with no parsed progress) that must never be auto-pushed over nothing
     * or over a real PC save.
     */
    private fun isUnplayedProgress(prog: LocalSaveProgress?, sizeBytes: Long): Boolean {
        if (sizeBytes <= 4096L) return true
        if (prog != null && prog.parsed) {
            return prog.day <= 0L && (prog.cats == 0 || sizeBytes <= 32768L)
        }
        return sizeBytes <= 32768L
    }

    private fun isUnplayedEmptySave(ctx: Context, file: File, sizeBytes: Long): Boolean {
        if (sizeBytes <= 4096L) return true
        return isUnplayedProgress(inspectLocalSaveProgress(ctx, file), sizeBytes)
    }

    @JvmStatic
    fun listBackupZips(userDir: File): List<File> {
        val bakDir = File(userDir, "cloud_backups")
        if (!bakDir.isDirectory) return emptyList()
        return bakDir.listFiles { f -> f.isFile && f.name.endsWith(".zip") && f.length() > 0L }
            ?.sortedByDescending { it.lastModified() }
            ?: emptyList()
    }

    @JvmStatic
    fun createRotatingBackupZip(userDir: File, savesDir: File, reason: String): File? {
        val files = savesDir.listFiles()?.filter { it.isFile && isSyncableSaveFile(it) }
            ?: return null
        if (files.isEmpty()) return null

        val bakDir = File(userDir, "cloud_backups")
        if (!bakDir.isDirectory) bakDir.mkdirs()

        val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date())
        val zipFile = File(bakDir, "saves_${reason}_$ts.zip")
        return try {
            ZipOutputStream(FileOutputStream(zipFile)).use { zos ->
                val buf = ByteArray(65536)
                for (f in files) {
                    zos.putNextEntry(ZipEntry(f.name))
                    FileInputStream(f).use { fis ->
                        while (true) {
                            val n = fis.read(buf)
                            if (n <= 0) break
                            zos.write(buf, 0, n)
                        }
                    }
                    zos.closeEntry()
                }
            }
            val allZips = bakDir.listFiles { f -> f.isFile && f.name.endsWith(".zip") }
                ?.sortedByDescending { it.lastModified() }
                ?: emptyList()
            for (i in MAX_BACKUPS until allZips.size) {
                allZips[i].delete()
            }
            Log.i(TAG, "Created rotating save backup: ${zipFile.name}")
            zipFile
        } catch (e: Exception) {
            Log.w(TAG, "Backup zip creation failed: ${e.message}")
            zipFile.delete()
            null
        }
    }

    private fun logCloud(ctx: Context, msg: String) {
        Log.i(TAG, msg)
        SteamSessionStore.appendCloudLog(ctx, msg)
    }

    private fun hasAnyLocalSaves(dir: File): Boolean =
        dir.listFiles()?.any { it.isFile && isSyncableSaveFile(it) } == true

    private fun isSyncableSaveName(name: String): Boolean =
        isSaveFilename(name) && !name.equals("test00.sav", ignoreCase = true)

    private fun isSyncableRemoteSave(rf: RemoteCloudFile): Boolean =
        isSyncableSaveName(rf.baseName) && !rf.fullPath.contains("/backups/", ignoreCase = true)

    private fun isSyncableSaveFile(f: File): Boolean =
        isSyncableSaveName(f.name) && f.length() > 0L

    private fun isSaveFilename(name: String): Boolean =
        name.lowercase(Locale.ROOT).endsWith(".sav")

    private fun isValidSqlite(bytes: ByteArray): Boolean {
        if (bytes.size < SQLITE_MAGIC.size) return false
        for (i in SQLITE_MAGIC.indices) if (bytes[i] != SQLITE_MAGIC[i]) return false
        return true
    }

    private fun isGzip(bytes: ByteArray): Boolean =
        bytes.size >= 2 && (bytes[0].toInt() and 0xFF) == 0x1F && (bytes[1].toInt() and 0xFF) == 0x8B

    private fun writeSaveAtomically(target: File, bytes: ByteArray) {
        val parent = target.parentFile
        if (parent != null && !parent.isDirectory) parent.mkdirs()
        val tmp = File(parent, "${target.name}.cloud_tmp")
        tmp.writeBytes(bytes)
        File("${target.path}-wal").delete()
        File("${target.path}-shm").delete()
        File("${target.path}-journal").delete()
        if (!tmp.renameTo(target)) {
            target.delete()
            if (!tmp.renameTo(target)) {
                tmp.delete()
                throw IllegalStateException("Failed atomic replace of ${target.name}")
            }
        }
    }

    private fun sha1Raw(bytes: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-1").digest(bytes)

    private fun sha1Hex(bytes: ByteArray): String = bytesToHex(sha1Raw(bytes))

    private fun bytesToHex(bytes: ByteArray): String {
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) sb.append(String.format(Locale.ROOT, "%02x", b.toInt() and 0xFF))
        return sb.toString()
    }
}
