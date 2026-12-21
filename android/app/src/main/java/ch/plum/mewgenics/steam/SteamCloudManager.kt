package ch.plum.mewgenics.steam

import android.content.Context
import android.os.Build
import android.util.Log
import ch.plum.mewgenics.GameProfile
import com.google.protobuf.ByteString
import `in`.dragonbra.javasteam.enums.EResult
import `in`.dragonbra.javasteam.protobufs.steamclient.SteammessagesCloudSteamclient.CCloud_BeginAppUploadBatch_Request
import `in`.dragonbra.javasteam.protobufs.steamclient.SteammessagesCloudSteamclient.CCloud_ClientBeginFileUpload_Request
import `in`.dragonbra.javasteam.protobufs.steamclient.SteammessagesCloudSteamclient.CCloud_ClientCommitFileUpload_Request
import `in`.dragonbra.javasteam.protobufs.steamclient.SteammessagesCloudSteamclient.CCloud_ClientFileDownload_Request
import `in`.dragonbra.javasteam.protobufs.steamclient.SteammessagesCloudSteamclient.CCloud_CompleteAppUploadBatch_Notification
import `in`.dragonbra.javasteam.protobufs.steamclient.SteammessagesCloudSteamclient.CCloud_EnumerateUserFiles_Request
import `in`.dragonbra.javasteam.protobufs.steamclient.SteammessagesCloudSteamclient.CCloud_UserFile
import `in`.dragonbra.javasteam.protobufs.steamclient.SteammessagesCloudSteamclient.ClientCloudFileUploadBlockDetails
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
import java.io.ByteArrayOutputStream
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
    val blockedByBeta: Boolean = false,
    val summary: String = ""
)

/**
 * Steam Auto-Cloud synchronization for Mewgenics (`AppID 686060`) save files (`*.sav`).
 *
 * Features:
 * - Pre-launch pull via Steam3 CM `Cloud.EnumerateUserFiles` + `Cloud.ClientFileDownload`.
 * - Debounced push on `.sav` close (`CloseHandle_`) and `WorkManager` backup on `onStop()`.
 * - SHA-1 integrity verification + SQLite header validation before replacing or uploading saves.
 * - Rotating `.zip` backups (last 5) before any overwrite or conflict resolution.
 * - Strict auto-push lock whenever running a Beta or custom build (`GameProfile.isBetaOrCustomBuild`).
 */
object SteamCloudManager {
    private const val TAG = "MewSteamCloud"
    private const val MAX_BACKUPS = 5
    private const val DEBOUNCE_MS = 4000L

    private val SQLITE_MAGIC = "SQLite format 3\u0000".toByteArray(StandardCharsets.US_ASCII)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val syncMutex = Mutex()
    @Volatile private var debounceJob: Job? = null

    @JvmStatic
    fun isPushBlocked(ctx: Context): Boolean = GameProfile.isBetaOrCustomBuild(ctx)

    @JvmStatic
    fun savesDir(ctx: Context): File {
        val userDir = GameProfile.userDir(ctx)
        val steamId = SteamSessionStore.activeSteamIdString(ctx)
        val dir = File(userDir, "pref/Glaiel Games/Mewgenics/$steamId/saves")
        if (!dir.isDirectory) dir.mkdirs()
        return dir
    }

    /**
     * Triggers a debounced Cloud push after the game closes a written `.sav` file.
     * Immediately returns without blocking `SDLThread`.
     */
    fun scheduleDebouncedPush(ctx: Context, hostPath: String) {
        if (isPushBlocked(ctx)) {
            Log.i(TAG, "Auto-push skipped for '$hostPath': Beta/custom build Cloud lock active.")
            return
        }
        val session = SteamSessionStore.load(ctx)
        if (!session.isValid || !session.autoCloudEnabled) return

        val appCtx = ctx.applicationContext
        debounceJob?.cancel()
        debounceJob = scope.launch {
            delay(DEBOUNCE_MS)
            val res = pushSaves(appCtx)
            Log.i(TAG, "Debounced push done: ${res.summary}")
        }
    }

    /**
     * Full bidirectional sync for manual "Sync now" in Launcher (pull first, then push if not Beta).
     */
    suspend fun syncBidirectional(ctx: Context): CloudSyncResult = withContext(Dispatchers.IO) {
        val pull = pullSaves(ctx)
        if (!pull.ok) return@withContext pull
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
            conflicts = pull.conflicts,
            blockedByBeta = push.blockedByBeta,
            summary = "↓${pull.downloaded} ↑${push.uploaded}" +
                (if (pull.conflicts > 0) " (${pull.conflicts} conflict)" else "")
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
                val remoteFiles = enumerateAllFiles(cloud)
                val savFiles = remoteFiles.filter { isSaveFilename(it.filename) }
                if (savFiles.isEmpty()) {
                    return@withLock CloudSyncResult(true, summary = "No remote saves in Steam Cloud")
                }

                val dir = savesDir(ctx)
                val db = SteamSyncDb.get(ctx)
                var downloaded = 0
                var conflicts = 0
                var backupCreated = false

                for (rf in savFiles) {
                    val baseName = File(rf.filename.replace('\\', '/')).name
                    val localFile = File(dir, baseName)
                    val remoteSha = rf.fileSha.lowercase(Locale.ROOT)
                    val localSha = if (localFile.isFile && localFile.length() > 0L) sha1Hex(localFile.readBytes()) else ""
                    val prev = db.getCloudFileState(baseName)

                    if (localSha.isNotEmpty() && localSha.equals(remoteSha, ignoreCase = true)) {
                        // Already identical; keep tracking metadata up to date
                        db.putCloudFileState(
                            CloudFileState(baseName, rf.filename, localSha, remoteSha, rf.timestamp, System.currentTimeMillis())
                        )
                        continue
                    }

                    val localChanged = localSha.isNotEmpty() && (prev == null || !localSha.equals(prev.localSha1, ignoreCase = true))
                    val remoteChanged = prev == null || !remoteSha.equals(prev.remoteSha1, ignoreCase = true)

                    val shouldDownload = when {
                        !localFile.isFile || localFile.length() == 0L -> true
                        remoteChanged && !localChanged -> true
                        !remoteChanged && localChanged -> false
                        else -> {
                            // 3-way conflict: both local and remote diverged since last sync
                            conflicts++
                            val localSec = localFile.lastModified() / 1000L
                            when (session.cloudConflictPolicy) {
                                SteamSession.POLICY_REMOTE -> true
                                SteamSession.POLICY_LOCAL -> false
                                else -> rf.timestamp >= localSec // POLICY_NEWEST
                            }
                        }
                    }

                    if (!shouldDownload) continue

                    if (!backupCreated && hasAnyLocalSaves(dir)) {
                        createRotatingBackupZip(GameProfile.userDir(ctx), dir, "pre_pull")
                        backupCreated = true
                    }

                    val bytes = downloadCloudFile(cloud, rf.filename, remoteSha)
                    if (bytes == null) {
                        Log.w(TAG, "Skipped '${rf.filename}': download or SHA-1 verification failed")
                        continue
                    }
                    if (!isValidSqlite(bytes)) {
                        Log.w(TAG, "Skipped '${rf.filename}': downloaded payload is not valid SQLite3")
                        continue
                    }

                    writeSaveAtomically(localFile, bytes)
                    if (rf.timestamp > 0L) {
                        localFile.setLastModified(rf.timestamp * 1000L)
                    }
                    val actualSha = sha1Hex(bytes)
                    db.putCloudFileState(
                        CloudFileState(baseName, rf.filename, actualSha, actualSha, rf.timestamp, System.currentTimeMillis())
                    )
                    downloaded++
                }

                val summary = if (downloaded > 0) "Pulled $downloaded save(s) from Steam Cloud"
                else "Saves up to date"
                SteamSessionStore.updateCloudStatus(ctx, summary)
                CloudSyncResult(true, downloaded = downloaded, conflicts = conflicts, summary = summary)
            } catch (e: Exception) {
                Log.w(TAG, "pullSaves failed: ${e.message}", e)
                CloudSyncResult(false, summary = "Cloud pull error: ${e.message}")
            }
        }
    }

    /**
     * Pushes locally modified `.sav` files to Steam Cloud.
     * HARD-BLOCKED on Beta or custom builds to protect main-branch Steam Cloud saves.
     */
    suspend fun pushSaves(ctx: Context): CloudSyncResult = withContext(Dispatchers.IO) {
        if (isPushBlocked(ctx)) {
            Log.w(TAG, "pushSaves BLOCKED: running Beta/custom build")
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
            if (!SteamClientService.ensureLoggedIn(ctx)) {
                return@withLock CloudSyncResult(false, summary = "Offline (push deferred)")
            }
            val cloud = SteamClientService.getCloudService()
                ?: return@withLock CloudSyncResult(false, summary = "Steam Cloud service unavailable")

            try {
                val dir = savesDir(ctx)
                val localFiles = dir.listFiles()?.filter { it.isFile && isSaveFilename(it.name) && it.length() > 0L }
                    ?: emptyList()
                if (localFiles.isEmpty()) {
                    return@withLock CloudSyncResult(true, summary = "No local saves to upload")
                }

                val db = SteamSyncDb.get(ctx)
                // Discover existing remote path prefix if any (e.g. "saves/steamcampaign01.sav" vs "steamcampaign01.sav")
                val remoteByBase = try {
                    enumerateAllFiles(cloud)
                        .filter { isSaveFilename(it.filename) }
                        .associateBy { File(it.filename.replace('\\', '/')).name }
                } catch (e: Exception) {
                    emptyMap()
                }

                data class UploadCandidate(
                    val file: File,
                    val remoteName: String,
                    val bytes: ByteArray,
                    val sha1Bytes: ByteArray,
                    val sha1Hex: String,
                    val timestampSec: Long
                )

                val toUpload = mutableListOf<UploadCandidate>()
                for (f in localFiles) {
                    val bytes = f.readBytes()
                    if (!isValidSqlite(bytes)) {
                        Log.w(TAG, "Refusing to upload '${f.name}': invalid SQLite header")
                        continue
                    }
                    val shaBytes = sha1Raw(bytes)
                    val shaHex = bytesToHex(shaBytes)
                    val prev = db.getCloudFileState(f.name)
                    val remoteMatch = remoteByBase[f.name]

                    if (remoteMatch != null && remoteMatch.fileSha.equals(shaHex, ignoreCase = true)) {
                        db.putCloudFileState(
                            CloudFileState(f.name, remoteMatch.filename, shaHex, shaHex, remoteMatch.timestamp, System.currentTimeMillis())
                        )
                        continue
                    }
                    if (remoteMatch == null && prev != null && prev.remoteSha1.equals(shaHex, ignoreCase = true)) {
                        continue
                    }

                    val remoteName = remoteMatch?.filename ?: prev?.remotePath ?: "saves/${f.name}"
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
                    return@withLock CloudSyncResult(true, summary = "Steam Cloud already up to date")
                }

                // 1. BeginAppUploadBatch
                val batchReq = CCloud_BeginAppUploadBatch_Request.newBuilder()
                    .setAppid(SteamSessionStore.APP_ID)
                    .setMachineName("${Build.MANUFACTURER} ${Build.MODEL}")
                    .addAllFilesToUpload(toUpload.map { it.remoteName })
                    .build()
                val batchResp = cloud.beginAppUploadBatch(batchReq).toFuture().get(20, TimeUnit.SECONDS)
                if (batchResp.result != EResult.OK) {
                    return@withLock CloudSyncResult(false, summary = "BeginAppUploadBatch failed: ${batchResp.result}")
                }
                val batchId = batchResp.body.batchId

                var uploaded = 0
                var batchOk = true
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
                        .setPlatformsToSync(-1)
                        .build()

                    val beginResp = cloud.clientBeginFileUpload(beginReq).toFuture().get(20, TimeUnit.SECONDS)
                    if (beginResp.result != EResult.OK) {
                        Log.w(TAG, "ClientBeginFileUpload(${cand.remoteName}) failed: ${beginResp.result}")
                        batchOk = false
                        continue
                    }

                    var allBlocksOk = true
                    for (blk in beginResp.body.blockRequestsList) {
                        if (!uploadBlock(blk, cand.bytes)) {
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

                    if (allBlocksOk && commitResp.result == EResult.OK) {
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
                        Log.w(TAG, "Commit failed for ${cand.remoteName}: blocks=$allBlocksOk, res=${commitResp.result}")
                    }
                }

                // 3. CompleteAppUploadBatch
                val completeNotif = CCloud_CompleteAppUploadBatch_Notification.newBuilder()
                    .setAppid(SteamSessionStore.APP_ID)
                    .setBatchId(batchId)
                    .setBatchEresult((if (batchOk) EResult.OK else EResult.Fail).code())
                    .build()
                cloud.completeAppUploadBatch(completeNotif)

                val summary = "Uploaded $uploaded/${toUpload.size} save(s) to Steam Cloud"
                SteamSessionStore.updateCloudStatus(ctx, summary)
                CloudSyncResult(ok = batchOk, uploaded = uploaded, summary = summary)
            } catch (e: Exception) {
                Log.w(TAG, "pushSaves failed: ${e.message}", e)
                CloudSyncResult(false, summary = "Cloud push error: ${e.message}")
            }
        }
    }

    private fun enumerateAllFiles(cloud: `in`.dragonbra.javasteam.rpc.service.Cloud): List<CCloud_UserFile> {
        val out = mutableListOf<CCloud_UserFile>()
        var start = 0
        while (true) {
            val req = CCloud_EnumerateUserFiles_Request.newBuilder()
                .setAppid(SteamSessionStore.APP_ID)
                .setExtendedDetails(true)
                .setCount(100)
                .setStartIndex(start)
                .build()
            val resp = cloud.enumerateUserFiles(req).toFuture().get(20, TimeUnit.SECONDS)
            if (resp.result != EResult.OK) break
            val list = resp.body.filesList
            if (list.isEmpty()) break
            out.addAll(list)
            start += list.size
            if (start >= resp.body.totalFiles) break
        }
        return out
    }

    private fun downloadCloudFile(
        cloud: `in`.dragonbra.javasteam.rpc.service.Cloud,
        remoteFilename: String,
        expectedShaHex: String
    ): ByteArray? {
        val req = CCloud_ClientFileDownload_Request.newBuilder()
            .setAppid(SteamSessionStore.APP_ID)
            .setFilename(remoteFilename)
            .build()
        val resp = cloud.clientFileDownload(req).toFuture().get(20, TimeUnit.SECONDS)
        if (resp.result != EResult.OK) {
            Log.w(TAG, "ClientFileDownload($remoteFilename) failed: ${resp.result}")
            return null
        }
        val b = resp.body
        if (b.isExplicitDelete || b.urlHost.isNullOrEmpty()) return null
        if (b.encrypted) {
            Log.w(TAG, "Cloud file '$remoteFilename' is encrypted; skipping")
            return null
        }

        val scheme = if (b.useHttps) "https" else "http"
        val path = if (b.urlPath.startsWith("/")) b.urlPath else "/${b.urlPath}"
        val conn = (URL("$scheme://${b.urlHost}$path").openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15_000
            readTimeout = 30_000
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

        val payload = if (isGzip(rawBytes) && (b.rawFileSize != b.fileSize || !isValidSqlite(rawBytes))) {
            GZIPInputStream(ByteArrayInputStream(rawBytes)).use { it.readBytes() }
        } else {
            rawBytes
        }

        val expected = if (!b.shaFile.isEmpty) bytesToHex(b.shaFile.toByteArray()) else expectedShaHex
        val actual = sha1Hex(payload)
        if (expected.isNotEmpty() && !actual.equals(expected, ignoreCase = true)) {
            Log.w(TAG, "SHA-1 mismatch on $remoteFilename: expected=$expected actual=$actual")
            return null
        }
        return payload
    }

    private fun uploadBlock(blk: ClientCloudFileUploadBlockDetails, fileBytes: ByteArray): Boolean {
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
                Log.w(TAG, "Invalid block bounds off=$off len=$len size=${fileBytes.size}")
                return false
            }
            fileBytes.copyOfRange(off, off + len)
        }

        val conn = (URL("$scheme://${blk.urlHost}$path").openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 15_000
            readTimeout = 30_000
            doOutput = true
            setFixedLengthStreamingMode(bodyBytes.size)
            for (h in blk.requestHeadersList) {
                setRequestProperty(h.name, h.value)
            }
        }
        return try {
            conn.outputStream.use { it.write(bodyBytes) }
            val code = conn.responseCode
            if (code in 200..299) {
                true
            } else {
                Log.w(TAG, "Block upload $method ${blk.urlHost} returned HTTP $code")
                false
            }
        } catch (e: Exception) {
            Log.w(TAG, "Block upload exception: ${e.message}")
            false
        } finally {
            conn.disconnect()
        }
    }

    fun createRotatingBackupZip(userDir: File, savesDir: File, reason: String): File? {
        val files = savesDir.listFiles()?.filter { it.isFile && isSaveFilename(it.name) && it.length() > 0L }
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
            // Rotate: keep only the newest MAX_BACKUPS archives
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

    private fun hasAnyLocalSaves(dir: File): Boolean =
        dir.listFiles()?.any { it.isFile && isSaveFilename(it.name) && it.length() > 0L } == true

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
