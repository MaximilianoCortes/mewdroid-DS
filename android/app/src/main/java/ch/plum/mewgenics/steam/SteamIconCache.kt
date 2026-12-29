package ch.plum.mewgenics.steam

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.LruCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * Local disk + LRU memory cache for official Steam achievement icons (64x64 color & gray artwork).
 *
 * Icons are fetched once from Steam's public CDN (`cdn.fastly.steamstatic.com`, fallback
 * `steamcdn-a.akamaihd.net`) into `filesDir/steam_icons/` and served 100% offline thereafter for
 * the Launcher Achievements page, bottom-screen `#steamHud`, and top-screen unlock toast.
 */
object SteamIconCache {
    private const val TAG = "MewSteamIcons"
    private const val DIR_NAME = "steam_icons"
    private const val CDN_PRIMARY = "https://cdn.fastly.steamstatic.com/steamcommunity/public/images/apps/${SteamSessionStore.APP_ID}/"
    private const val CDN_FALLBACK = "https://steamcdn-a.akamaihd.net/steamcommunity/public/images/apps/${SteamSessionStore.APP_ID}/"

    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val dlGate = Semaphore(4)
    private val inFlight = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
    private val failedRecently = ConcurrentHashMap<String, Long>()
    private const val RETRY_COOLDOWN_MS = 60_000L

    private val memCache = object : LruCache<String, Bitmap>(192) {
        override fun sizeOf(key: String, value: Bitmap): Int = 1
    }

    @JvmStatic
    fun sanitizeName(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val trimmed = raw.trim()
        val tail = trimmed.substringAfterLast('/')
            .substringBefore('?')
            .substringBefore('#')
        if (tail.isEmpty() || tail.length > 128 || tail == "." || tail == "..") return ""
        for (ch in tail) {
            val ok = (ch in 'a'..'z') || (ch in 'A'..'Z') || (ch in '0'..'9') || ch == '.' || ch == '_' || ch == '-'
            if (!ok) return ""
        }
        return tail
    }

    @JvmStatic
    fun iconDir(ctx: Context): File = File(ctx.applicationContext.filesDir, DIR_NAME)

    @JvmStatic
    fun cachedFile(ctx: Context, rawIcon: String?): File? {
        val name = sanitizeName(rawIcon)
        if (name.isEmpty()) return null
        val f = File(iconDir(ctx), name)
        return if (f.isFile && f.length() > 64L) f else null
    }

    @JvmStatic
    fun mimeTypeFor(name: String): String =
        when {
            name.endsWith(".png", ignoreCase = true) -> "image/png"
            name.endsWith(".webp", ignoreCase = true) -> "image/webp"
            else -> "image/jpeg"
        }

    @JvmStatic
    fun getCachedBitmap(ctx: Context, rawIcon: String?): Bitmap? {
        val name = sanitizeName(rawIcon)
        if (name.isEmpty()) return null
        memCache.get(name)?.let { if (!it.isRecycled) return it }
        val f = cachedFile(ctx, name) ?: return null
        return runCatching {
            BitmapFactory.decodeFile(f.absolutePath)?.also { bmp ->
                memCache.put(name, bmp)
            }
        }.getOrNull()
    }

    @JvmStatic
    fun clearMemoryCache() {
        memCache.evictAll()
    }

    /**
     * Loads an official Steam icon bitmap asynchronously (memory -> disk -> HTTPS CDN),
     * invoking [onReady] on the UI thread when available.
     */
    @JvmStatic
    fun loadBitmapAsync(ctx: Context, rawIcon: String?, onReady: (Bitmap?) -> Unit) {
        val name = sanitizeName(rawIcon)
        if (name.isEmpty()) {
            onReady(null)
            return
        }
        memCache.get(name)?.let {
            if (!it.isRecycled) {
                onReady(it)
                return
            }
        }
        val app = ctx.applicationContext
        scope.launch {
            val existing = cachedFile(app, name)
            val file = existing ?: fetchToDisk(app, rawIcon ?: name, name)
            val bmp = if (file != null) {
                runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()?.also {
                    memCache.put(name, it)
                }
            } else null
            mainHandler.post { onReady(bmp) }
        }
    }

    /**
     * Prefetches missing achievement icons in the background (deduplicated, 4-way bounded concurrency).
     * Invokes [onAnyDownloaded] on the UI thread once new icons land on disk.
     */
    @JvmStatic
    fun prefetchIconsAsync(ctx: Context, rawIcons: Collection<String>, onAnyDownloaded: Runnable?) {
        val app = ctx.applicationContext
        val missing = ArrayList<Pair<String, String>>()
        val seen = HashSet<String>()
        val now = System.currentTimeMillis()
        for (raw in rawIcons) {
            val name = sanitizeName(raw)
            if (name.isEmpty() || !seen.add(name)) continue
            if (cachedFile(app, name) != null) continue
            val lastFail = failedRecently[name]
            if (lastFail != null && now - lastFail < RETRY_COOLDOWN_MS) continue
            missing += (raw to name)
        }
        if (missing.isEmpty()) return

        scope.launch {
            var downloaded = 0
            val jobs = missing.map { (raw, name) ->
                launch {
                    if (fetchToDisk(app, raw, name) != null) {
                        downloaded++
                    }
                }
            }
            for (j in jobs) j.join()
            if (downloaded > 0 && onAnyDownloaded != null) {
                mainHandler.post { onAnyDownloaded.run() }
            }
        }
    }

    private suspend fun fetchToDisk(app: Context, rawIcon: String, safeName: String): File? {
        cachedFile(app, safeName)?.let { return it }
        if (!inFlight.add(safeName)) return null
        return try {
            dlGate.withPermit {
                cachedFile(app, safeName)?.let { return@withPermit it }
                val dir = iconDir(app)
                if (!dir.exists()) dir.mkdirs()

                val urls = ArrayList<String>(2)
                val trimmed = rawIcon.trim()
                if (trimmed.startsWith("https://", ignoreCase = true)) {
                    urls += trimmed
                } else {
                    urls += CDN_PRIMARY + safeName
                    urls += CDN_FALLBACK + safeName
                }

                for (u in urls) {
                    val bytes = downloadBytes(u) ?: continue
                    if (bytes.size < 64) continue
                    val tmp = File(dir, "$safeName.tmp.${System.nanoTime()}")
                    val dst = File(dir, safeName)
                    try {
                        FileOutputStream(tmp).use { it.write(bytes) }
                        if (!tmp.renameTo(dst)) {
                            tmp.copyTo(dst, overwrite = true)
                            tmp.delete()
                        }
                        failedRecently.remove(safeName)
                        return@withPermit dst
                    } catch (e: Exception) {
                        tmp.delete()
                        Log.w(TAG, "Save icon $safeName failed: ${e.message}")
                    }
                }
                failedRecently[safeName] = System.currentTimeMillis()
                null
            }
        } finally {
            inFlight.remove(safeName)
        }
    }

    private fun downloadBytes(urlStr: String): ByteArray? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = 5000
                readTimeout = 7000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "MewDroid-DS")
            }
            if (conn.responseCode != HttpURLConnection.HTTP_OK) return null
            conn.inputStream.use { it.readBytes() }
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }
}
