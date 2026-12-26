package ch.plum.mewgenics.steam

import android.content.Context
import android.os.StatFs
import android.util.Log
import ch.plum.mewgenics.GameProfile
import `in`.dragonbra.javasteam.enums.EDepotFileFlag
import `in`.dragonbra.javasteam.enums.EResult
import `in`.dragonbra.javasteam.steam.cdn.Client as CdnClient
import `in`.dragonbra.javasteam.steam.cdn.Server
import `in`.dragonbra.javasteam.steam.handlers.steamapps.PICSRequest
import `in`.dragonbra.javasteam.steam.handlers.steamapps.SteamApps
import `in`.dragonbra.javasteam.steam.handlers.steamcontent.SteamContent
import `in`.dragonbra.javasteam.types.ChunkData
import `in`.dragonbra.javasteam.types.DepotManifest
import `in`.dragonbra.javasteam.types.FileData
import `in`.dragonbra.javasteam.types.KeyValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

data class SteamBranchInfo(
    val name: String,
    val buildId: String,
    val description: String,
    val timeUpdated: Long,
    val pwdRequired: Boolean
)

data class DepotDownloadProgress(
    val stage: String,
    val currentFile: String,
    val doneBytes: Long,
    val totalBytes: Long,
    val bytesPerSec: Long,
    val skippedChunks: Int,
    val downloadedChunks: Int
)

data class DepotDownloadResult(
    val ok: Boolean,
    val message: String,
    val branch: String = "",
    val buildId: String = "",
    val targetDir: File? = null
)

/**
 * High-speed Steam Depot Downloader & Branch Updater for Mewgenics (AppID 686060) reusing the
 * authenticated JavaSteam CM3 session.
 *
 * Key features:
 * - Lists available Steam branches (`public` and any public/passworded Beta branches) via PICS.
 * - Verifies ownership automatically through Steam's `GetDepotDecryptionKey`.
 * - Performs **chunk-level delta patching & resume** using fast blocked Steam Adler32 (`a=0, b=0`)
 *   so updating `resources.gpak` (5.1 GB) or resuming an interrupted download only fetches
 *   changed/missing ~1 MB chunks.
 * - **16 fixed parallel workers** across **4 independent CDN clients** hitting the top-4 lowest-load
 *   Steam CDNs (with automatic failover to backup CDNs), lock-free positional `FileChannel` pread/pwrite,
 *   and per-worker reusable buffers (eliminates ~5 GB of GC churn and disk lock contention).
 * - Installs `public` into `files/game` (Default profile) and Beta branches into `files/game_beta`.
 */
object SteamDepotDownloader {
    private const val TAG = "MewSteamDepot"
    private const val PARALLEL_WORKERS = 16
    private const val CDN_CLIENT_POOL = 4
    private const val PRIMARY_CDN_COUNT = 4
    private const val MAX_CHUNK_RETRIES = 5
    private const val DEPOT_META_FILE = ".steam_depot.json"

    private val activeCancel = AtomicBoolean(false)

    fun cancelCurrentDownload() {
        activeCancel.set(true)
    }

    /** Reads installed depot metadata (`branch`, `buildId`) for the given game directory, if any. */
    @JvmStatic
    fun installedMeta(gameDir: File): String? {
        val f = File(gameDir, DEPOT_META_FILE)
        if (!f.isFile) return null
        return try {
            val j = JSONObject(f.readText(StandardCharsets.UTF_8))
            val br = j.optString("branch", "")
            val bid = j.optString("buildId", "")
            if (br.isNotEmpty() && bid.isNotEmpty()) "$br (build $bid)" else null
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Queries Steam PICS for all branches of AppID 686060 (`public` + beta branches).
     */
    suspend fun fetchBranches(ctx: Context): Pair<List<SteamBranchInfo>, String?> = withContext(Dispatchers.IO) {
        if (!SteamSessionStore.isLoggedIn(ctx)) {
            return@withContext emptyList<SteamBranchInfo>() to "Sign in to Steam first."
        }
        if (!SteamClientService.ensureLoggedIn(ctx)) {
            return@withContext emptyList<SteamBranchInfo>() to "Could not connect to Steam."
        }
        val sc = SteamClientService.rawClient()
            ?: return@withContext emptyList<SteamBranchInfo>() to "Steam client unavailable."
        val apps = sc.getHandler(SteamApps::class.java)
            ?: return@withContext emptyList<SteamBranchInfo>() to "SteamApps handler unavailable."

        try {
            val kv = fetchAppProductInfo(apps)
                ?: return@withContext emptyList<SteamBranchInfo>() to "Could not fetch app info for Mewgenics (686060)."
            val depotsNode = findChild(kv, "depots")
                ?: return@withContext emptyList<SteamBranchInfo>() to "No depots section in Steam app info."
            val branchesNode = findChild(depotsNode, "branches")
                ?: return@withContext emptyList<SteamBranchInfo>() to "No branches found."

            val list = mutableListOf<SteamBranchInfo>()
            for (ch in branchesNode.children) {
                val name = ch.name ?: continue
                val buildId = findChild(ch, "buildid")?.value ?: ""
                val desc = findChild(ch, "description")?.value ?: ""
                val time = findChild(ch, "timeupdated")?.asLong(0L) ?: 0L
                val pwd = (findChild(ch, "pwdrequired")?.asInteger(0) ?: 0) != 0
                list += SteamBranchInfo(name, buildId, desc, time, pwd)
            }
            // Keep "public" first, then sort beta branches by update time descending
            val sorted = list.sortedWith(
                compareBy<SteamBranchInfo> { if (it.name.equals("public", ignoreCase = true)) 0 else 1 }
                    .thenByDescending { it.timeUpdated }
                    .thenBy { it.name }
            )
            sorted to null
        } catch (e: Exception) {
            Log.w(TAG, "fetchBranches error: ${e.message}", e)
            emptyList<SteamBranchInfo>() to (e.message ?: "Failed querying branches")
        }
    }

    /**
     * Downloads or delta-updates Mewgenics from Steam CDN into the active branch folder
     * (`files/game` for `public`, `files/game_beta` for any Beta branch).
     */
    suspend fun downloadOrUpdate(
        ctx: Context,
        branchName: String,
        branchPassword: String? = null,
        onProgress: (DepotDownloadProgress) -> Unit
    ): DepotDownloadResult = withContext(Dispatchers.IO) {
        activeCancel.set(false)
        val isBetaBranch = !branchName.equals("public", ignoreCase = true)
        val targetBranchProfile = if (isBetaBranch) GameProfile.BRANCH_BETA else GameProfile.BRANCH_DEFAULT
        GameProfile.setBranch(ctx, targetBranchProfile)
        val targetDir = GameProfile.importDir(ctx)
        if (!targetDir.isDirectory) targetDir.mkdirs()

        if (!SteamSessionStore.isLoggedIn(ctx)) {
            return@withContext DepotDownloadResult(false, "Sign in to Steam first.")
        }
        onProgress(DepotDownloadProgress("Connecting to Steam…", "", 0, 0, 0, 0, 0))
        if (!SteamClientService.ensureLoggedIn(ctx)) {
            return@withContext DepotDownloadResult(false, "Could not connect to Steam.")
        }
        val sc = SteamClientService.rawClient()
            ?: return@withContext DepotDownloadResult(false, "Steam client unavailable.")
        val apps = sc.getHandler(SteamApps::class.java)
            ?: return@withContext DepotDownloadResult(false, "SteamApps handler missing.")
        val content = sc.getHandler(SteamContent::class.java)
            ?: return@withContext DepotDownloadResult(false, "SteamContent handler missing.")

        val cdnClients = Array(CDN_CLIENT_POOL) { CdnClient(sc) }
        try {
            onProgress(DepotDownloadProgress("Fetching depot info ($branchName)…", "", 0, 0, 0, 0, 0))
            val appKv = fetchAppProductInfo(apps)
                ?: return@withContext DepotDownloadResult(false, "Failed to retrieve app info for 686060.")
            val depotsNode = findChild(appKv, "depots")
                ?: return@withContext DepotDownloadResult(false, "Missing depots metadata.")

            // Optional password verification for private beta branches
            var betaKey: ByteArray? = null
            if (!branchPassword.isNullOrEmpty()) {
                val pwdCb = apps.checkAppBetaPassword(SteamSessionStore.APP_ID, branchPassword)
                    .toFuture().get(20, TimeUnit.SECONDS)
                if (pwdCb.result != EResult.OK) {
                    return@withContext DepotDownloadResult(false, "Invalid beta password (${pwdCb.result}).")
                }
                betaKey = pwdCb.betaPasswords[branchName]
                    ?: pwdCb.betaPasswords.entries.firstOrNull { it.key.equals(branchName, ignoreCase = true) }?.value
            }

            val branchNode = findChild(findChild(depotsNode, "branches"), branchName)
            val buildId = findChild(branchNode, "buildid")?.value ?: "unknown"

            // Resolve Windows x64 depots for AppID 686060
            data class DepotTarget(val depotId: Int, val manifestGid: Long)
            val targets = mutableListOf<DepotTarget>()

            for (depotEntry in depotsNode.children) {
                val depotId = depotEntry.name?.toIntOrNull() ?: continue
                val cfg = findChild(depotEntry, "config")
                val osList = findChild(cfg, "oslist")?.value?.lowercase(Locale.ROOT)
                if (osList != null && !osList.contains("windows")) continue
                val osArch = findChild(cfg, "osarch")?.value
                if (osArch != null && osArch != "64") continue

                val manifests = findChild(depotEntry, "manifests")
                val branchManifest = findChild(manifests, branchName)
                    ?: if (!isBetaBranch) findChild(manifests, "public") else null
                val gidStr = findChild(branchManifest, "gid")?.value ?: branchManifest?.value
                val gid = gidStr?.toULongOrNull()?.toLong() ?: continue
                if (gid != 0L) targets += DepotTarget(depotId, gid)
            }

            if (targets.isEmpty()) {
                return@withContext DepotDownloadResult(
                    false,
                    "No downloadable Windows depot found for branch '$branchName'." +
                        (if (betaKey != null) " (Encrypted private manifest requires DepotKey/Beta decryption.)" else "")
                )
            }

            // Get CDN servers sorted by lowest weighted load
            onProgress(DepotDownloadProgress("Selecting Steam CDN servers…", "", 0, 0, 0, 0, 0))
            val allServers = content.getServersForSteamPipe(SteamClientService.currentCellId(), 20, this)
                .await()
            val cdnServers = allServers
                .filter { !it.steamChinaOnly && (it.type == "SteamCache" || it.type == "CDN") }
                .sortedBy { it.weightedLoad }
                .ifEmpty { allServers }
            if (cdnServers.isEmpty()) {
                return@withContext DepotDownloadResult(false, "No Steam CDN servers available.")
            }
            val primaryCount = cdnServers.size.coerceAtMost(PRIMARY_CDN_COUNT)
            Log.i(TAG, "Using $PARALLEL_WORKERS workers / $CDN_CLIENT_POOL CDN pools across top $primaryCount of ${cdnServers.size} CDNs (${cdnServers.take(primaryCount).joinToString { it.host ?: "?" }})")

            // Download manifests and compute total size
            data class PreparedDepot(
                val depotId: Int,
                val depotKey: ByteArray,
                val manifest: DepotManifest,
                val files: List<FileData>
            )
            val prepared = mutableListOf<PreparedDepot>()
            var totalUncompressedBytes = 0L

            for (t in targets) {
                if (activeCancel.get()) throw CancellationException("Cancelled")
                onProgress(DepotDownloadProgress("Requesting depot ${t.depotId} key…", "", 0, 0, 0, 0, 0))

                val keyCb = apps.getDepotDecryptionKey(t.depotId, SteamSessionStore.APP_ID)
                    .toFuture().get(20, TimeUnit.SECONDS)
                if (keyCb.result != EResult.OK || keyCb.depotKey.isEmpty()) {
                    return@withContext DepotDownloadResult(
                        false,
                        "Depot ${t.depotId} access denied (${keyCb.result}). Make sure this Steam account owns Mewgenics."
                    )
                }

                val reqCode = content.getManifestRequestCode(
                    t.depotId,
                    SteamSessionStore.APP_ID,
                    t.manifestGid,
                    branchName,
                    branchPassword,
                    this
                ).await()

                onProgress(DepotDownloadProgress("Downloading manifest (${t.depotId})…", "", 0, 0, 0, 0, 0))
                val manifest = downloadManifestWithFailover(
                    cdnClients[0], t.depotId, t.manifestGid, reqCode, keyCb.depotKey, cdnServers
                ) ?: return@withContext DepotDownloadResult(false, "Failed downloading manifest for depot ${t.depotId}.")

                val files = manifest.files.filter { fd ->
                    val flags = fd.flags
                    !flags.contains(EDepotFileFlag.Directory) && !flags.contains(EDepotFileFlag.Symlink)
                }
                totalUncompressedBytes += files.sumOf { it.totalSize }
                prepared += PreparedDepot(t.depotId, keyCb.depotKey, manifest, files)
            }

            // Check free disk space (accounting for existing files we will patch in-place)
            var existingBytes = 0L
            for (pd in prepared) {
                for (fd in pd.files) {
                    val dst = safeTargetFile(targetDir, fd.fileName) ?: continue
                    if (dst.isFile) existingBytes += dst.length()
                }
            }
            val neededExtra = (totalUncompressedBytes - existingBytes).coerceAtLeast(0L) + (256L shl 20)
            val avail = StatFs(targetDir.absolutePath).availableBytes
            if (avail < neededExtra) {
                return@withContext DepotDownloadResult(
                    false,
                    String.format(
                        Locale.US,
                        "Not enough free space: need %.2f GB more, only %.2f GB available.",
                        neededExtra / 1e9,
                        avail / 1e9
                    )
                )
            }

            // Mark folder as actively downloading so Launcher never enables Play on a partial sparse file
            val marker = File(targetDir, ".downloading")
            marker.writeText(branchName, StandardCharsets.UTF_8)

            // Execute chunk-level delta download with fixed 16-worker pool & lock-free FileChannel I/O
            val doneBytes = AtomicLong(0L)
            val downloadedNetBytes = AtomicLong(0L)
            val skippedChunks = AtomicInteger(0)
            val downloadedChunks = AtomicInteger(0)
            val startMs = System.currentTimeMillis()
            val lastUiMs = AtomicLong(0L)
            val serverIdx = AtomicInteger(0)

            for (pd in prepared) {
                for (fd in pd.files) {
                    if (activeCancel.get()) throw CancellationException("Cancelled")
                    val dst = safeTargetFile(targetDir, fd.fileName) ?: continue
                    dst.parentFile?.let { if (!it.isDirectory) it.mkdirs() }

                    val fileNameShort = File(fd.fileName.replace('\\', '/')).name
                    val raf = RandomAccessFile(dst, "rw")
                    val ch: FileChannel = raf.channel
                    try {
                        val existingLen = raf.length()
                        if (existingLen < fd.totalSize) {
                            raf.setLength(fd.totalSize)
                        }

                        val chunkCount = fd.chunks.size
                        val workerCount = chunkCount.coerceIn(1, PARALLEL_WORKERS)
                        val queue = Channel<ChunkData>(capacity = workerCount * 4)

                        coroutineScope {
                            val producer = launch(Dispatchers.IO) {
                                for (chunk in fd.chunks) {
                                    if (activeCancel.get()) throw CancellationException("Cancelled")
                                    queue.send(chunk)
                                }
                                queue.close()
                            }

                            val workers = List(workerCount) { wid ->
                                launch(Dispatchers.IO) {
                                    val client = cdnClients[wid % CDN_CLIENT_POOL]
                                    var buf = ByteArray(1 shl 20) // 1 MB reusable per-worker buffer
                                    for (chunk in queue) {
                                        if (activeCancel.get()) throw CancellationException("Cancelled")
                                        val chunkLen = chunk.uncompressedLength
                                        val needCap = maxOf(chunkLen, chunk.compressedLength)
                                        if (buf.size < needCap) buf = ByteArray(needCap)
                                        val off = chunk.offset

                                        // Lock-free delta check via positional FileChannel.read (pread)
                                        var alreadyValid = false
                                        if (existingLen >= off + chunkLen && chunkLen > 0) {
                                            val readN = readFullyAt(ch, buf, chunkLen, off)
                                            if (readN == chunkLen && steamAdler32Fast(buf, chunkLen) == chunk.checksum) {
                                                alreadyValid = true
                                            }
                                        }

                                        if (alreadyValid) {
                                            skippedChunks.incrementAndGet()
                                            doneBytes.addAndGet(chunkLen.toLong())
                                        } else {
                                            downloadChunkIntoWithFailover(
                                                client,
                                                pd.depotId,
                                                chunk,
                                                pd.depotKey,
                                                cdnServers,
                                                primaryCount,
                                                serverIdx,
                                                buf
                                            )
                                            // Lock-free positional write (pwrite)
                                            writeFullyAt(ch, buf, chunkLen, off)
                                            downloadedChunks.incrementAndGet()
                                            doneBytes.addAndGet(chunkLen.toLong())
                                            downloadedNetBytes.addAndGet(chunk.compressedLength.toLong())
                                        }

                                        val now = System.currentTimeMillis()
                                        val prev = lastUiMs.get()
                                        if (now - prev >= 200L && lastUiMs.compareAndSet(prev, now)) {
                                            val elapsed = (now - startMs).coerceAtLeast(1L)
                                            val bps = downloadedNetBytes.get() * 1000L / elapsed
                                            onProgress(
                                                DepotDownloadProgress(
                                                    stage = "Downloading ($branchName)…",
                                                    currentFile = fileNameShort,
                                                    doneBytes = doneBytes.get(),
                                                    totalBytes = totalUncompressedBytes,
                                                    bytesPerSec = bps,
                                                    skippedChunks = skippedChunks.get(),
                                                    downloadedChunks = downloadedChunks.get()
                                                )
                                            )
                                        }
                                    }
                                }
                            }

                            producer.join()
                            workers.forEach { it.join() }
                        }

                        if (raf.length() != fd.totalSize) {
                            raf.setLength(fd.totalSize)
                        }
                    } finally {
                        try { ch.close() } catch (_: Exception) {}
                        try { raf.close() } catch (_: Exception) {}
                    }
                }
            }

            // Persist installed depot metadata and clear .downloading marker only after all files finish
            val meta = JSONObject().apply {
                put("appId", SteamSessionStore.APP_ID)
                put("branch", branchName)
                put("buildId", buildId)
                put("updatedMs", System.currentTimeMillis())
            }
            File(targetDir, DEPOT_META_FILE).writeText(meta.toString(2), StandardCharsets.UTF_8)
            marker.delete()

            val summary = String.format(
                Locale.US,
                "Installed %s (build %s): %d chunks downloaded, %d unchanged chunks reused.",
                branchName, buildId, downloadedChunks.get(), skippedChunks.get()
            )
            Log.i(TAG, summary)
            DepotDownloadResult(true, summary, branchName, buildId, targetDir)
        } catch (e: CancellationException) {
            DepotDownloadResult(false, "Download cancelled. Progress was kept for resume.")
        } catch (t: Throwable) {
            val msg = t.cause?.message ?: t.message ?: "Depot download failed (${t.javaClass.simpleName})"
            Log.w(TAG, "downloadOrUpdate failed: $msg", t)
            DepotDownloadResult(false, msg)
        } finally {
            for (c in cdnClients) {
                try { c.close() } catch (_: Exception) {}
            }
        }
    }

    private fun fetchAppProductInfo(apps: SteamApps): KeyValue? {
        val tokCb = apps.picsGetAccessTokens(SteamSessionStore.APP_ID, null)
            .toFuture().get(20, TimeUnit.SECONDS)
        val token = tokCb.appTokens[SteamSessionStore.APP_ID] ?: 0L
        val req = PICSRequest(SteamSessionStore.APP_ID, token)
        val resSet = apps.picsGetProductInfo(req, null, false)
            .toFuture().get(25, TimeUnit.SECONDS)
        for (cb in resSet.results) {
            val info = cb.apps[SteamSessionStore.APP_ID]
            if (info != null) return info.keyValues
        }
        return null
    }

    private fun downloadManifestWithFailover(
        cdnClient: CdnClient,
        depotId: Int,
        manifestGid: Long,
        requestCode: Long,
        depotKey: ByteArray,
        servers: List<Server>
    ): DepotManifest? {
        var lastErr: Exception? = null
        val tries = servers.size.coerceAtMost(5)
        for (i in 0 until tries) {
            val srv = servers[i]
            try {
                return cdnClient.downloadManifestFuture(depotId, manifestGid, requestCode, srv, depotKey)
                    .get(45, TimeUnit.SECONDS)
            } catch (e: Exception) {
                lastErr = e
                Log.w(TAG, "Manifest download failed on ${srv.host}: ${e.message}")
            }
        }
        Log.e(TAG, "All CDN servers failed for manifest $manifestGid: ${lastErr?.message}")
        return null
    }

    private fun downloadChunkIntoWithFailover(
        cdnClient: CdnClient,
        depotId: Int,
        chunk: ChunkData,
        depotKey: ByteArray,
        servers: List<Server>,
        primaryCount: Int,
        serverIdx: AtomicInteger,
        dest: ByteArray
    ) {
        var lastErr: Throwable? = null
        for (attempt in 0 until MAX_CHUNK_RETRIES) {
            if (activeCancel.get()) throw CancellationException("Cancelled")
            // First 2 attempts stick to the fastest top-N CDNs; subsequent retries fail over to the broader pool
            val poolSize = if (attempt < 2) primaryCount else servers.size
            val srv = servers[(serverIdx.getAndIncrement() and 0x7fffffff) % poolSize]
            try {
                val n = cdnClient.downloadDepotChunkFuture(depotId, chunk, srv, dest, depotKey)
                    .get(30, TimeUnit.SECONDS)
                if (n == chunk.uncompressedLength) {
                    return
                }
                lastErr = IllegalStateException("Short chunk read: $n != ${chunk.uncompressedLength}")
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                lastErr = t
            }
        }
        throw IllegalStateException("Chunk download failed after $MAX_CHUNK_RETRIES retries: ${lastErr?.message}", lastErr)
    }

    /**
     * Fast blocked Steam Adler32 (starts with a = 0, b = 0 instead of zlib's a = 1, b = 0).
     * Defers `% 65521` to once per 5552-byte block (~15x faster on 5.1 GB resources.gpak delta checks).
     */
    private fun steamAdler32Fast(data: ByteArray, len: Int): Int {
        var a = 0L
        var b = 0L
        var i = 0
        while (i < len) {
            val end = minOf(i + 5552, len)
            while (i < end) {
                a += data[i].toInt() and 0xFF
                b += a
                i++
            }
            a %= 65521L
            b %= 65521L
        }
        return ((b.toInt() shl 16) or a.toInt())
    }

    private fun readFullyAt(ch: FileChannel, buf: ByteArray, len: Int, offset: Long): Int {
        val bb = ByteBuffer.wrap(buf, 0, len)
        var pos = offset
        while (bb.hasRemaining()) {
            val n = ch.read(bb, pos)
            if (n <= 0) break
            pos += n
        }
        return bb.position()
    }

    private fun writeFullyAt(ch: FileChannel, buf: ByteArray, len: Int, offset: Long) {
        val bb = ByteBuffer.wrap(buf, 0, len)
        var pos = offset
        while (bb.hasRemaining()) {
            val n = ch.write(bb, pos)
            if (n <= 0) throw IllegalStateException("Short positional write at $pos")
            pos += n
        }
    }

    private fun safeTargetFile(baseDir: File, manifestRelativePath: String): File? {
        val clean = manifestRelativePath.replace('\\', '/').trimStart('/')
        if (clean.isEmpty() || clean.contains("..")) return null
        val target = File(baseDir, clean)
        val canonBase = baseDir.canonicalPath
        val canonTarget = target.canonicalPath
        if (!canonTarget.startsWith(canonBase)) return null
        return target
    }

    private fun findChild(parent: KeyValue?, key: String): KeyValue? {
        if (parent == null) return null
        for (c in parent.children) {
            if (c.name != null && c.name.equals(key, ignoreCase = true)) return c
        }
        return null
    }
}
