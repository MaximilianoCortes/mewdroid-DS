package ch.plum.mewgenics.steam

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.io.File

data class PendingAchievement(
    val apiName: String,
    val unlocked: Boolean,
    val unlockTime: Int,
    val queuedAt: Long
)

data class PendingStat(
    val apiName: String,
    val isFloat: Boolean,
    val intVal: Int,
    val floatVal: Float,
    val queuedAt: Long
)

data class CachedAchievement(
    val apiName: String,
    val unlocked: Boolean,
    val unlockTime: Int,
    val statId: Int,
    val bitId: Int,
    val displayName: String,
    val description: String = "",
    val hidden: Boolean = false,
    val progressStat: String = "",
    val progressMin: Int = 0,
    val progressMax: Int = 0,
    val icon: String = "",
    val iconGray: String = ""
)

data class CachedStat(
    val apiName: String,
    val isFloat: Boolean,
    val intVal: Int,
    val floatVal: Float,
    val statId: Int
)

data class CloudFileState(
    val filename: String,
    val remotePath: String,
    val localSha1: String,
    val remoteSha1: String,
    val remoteTimestamp: Long,
    val syncedAt: Long
)

/**
 * WAL-mode SQLite offline queue and local cache shared across Launcher, `:game`, and WorkManager.
 * Stored in `<filesDir>/steam/steam_sync.db`.
 */
class SteamSyncDb private constructor(ctx: Context) : SQLiteOpenHelper(
    ctx.applicationContext,
    File(SteamSessionStore.steamDir(ctx), "steam_sync.db").absolutePath,
    null,
    DB_VERSION
) {
    init {
        setWriteAheadLoggingEnabled(true)
    }

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.enableWriteAheadLogging()
        db.rawQuery("PRAGMA busy_timeout = 5000", null).close()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS pending_achievements (
                api_name TEXT PRIMARY KEY,
                unlocked INTEGER NOT NULL,
                unlock_time INTEGER NOT NULL,
                queued_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS pending_stats (
                api_name TEXT PRIMARY KEY,
                is_float INTEGER NOT NULL,
                int_val INTEGER NOT NULL,
                float_val REAL NOT NULL,
                queued_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS cached_achievements (
                api_name TEXT PRIMARY KEY,
                unlocked INTEGER NOT NULL,
                unlock_time INTEGER NOT NULL,
                stat_id INTEGER NOT NULL,
                bit_id INTEGER NOT NULL,
                display_name TEXT NOT NULL DEFAULT '',
                description TEXT NOT NULL DEFAULT '',
                hidden INTEGER NOT NULL DEFAULT 0,
                progress_stat TEXT NOT NULL DEFAULT '',
                progress_min INTEGER NOT NULL DEFAULT 0,
                progress_max INTEGER NOT NULL DEFAULT 0,
                icon TEXT NOT NULL DEFAULT '',
                icon_gray TEXT NOT NULL DEFAULT ''
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS cached_stats (
                api_name TEXT PRIMARY KEY,
                is_float INTEGER NOT NULL,
                int_val INTEGER NOT NULL,
                float_val REAL NOT NULL,
                stat_id INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS cloud_files (
                filename TEXT PRIMARY KEY,
                remote_path TEXT NOT NULL,
                local_sha1 TEXT NOT NULL,
                remote_sha1 TEXT NOT NULL,
                remote_timestamp INTEGER NOT NULL,
                synced_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        onCreate(db)
        if (oldVersion < 2) {
            runCatching {
                db.execSQL("ALTER TABLE cached_achievements ADD COLUMN description TEXT NOT NULL DEFAULT ''")
            }
        }
        if (oldVersion < 3) {
            runCatching { db.execSQL("ALTER TABLE cached_achievements ADD COLUMN hidden INTEGER NOT NULL DEFAULT 0") }
            runCatching { db.execSQL("ALTER TABLE cached_achievements ADD COLUMN progress_stat TEXT NOT NULL DEFAULT ''") }
            runCatching { db.execSQL("ALTER TABLE cached_achievements ADD COLUMN progress_min INTEGER NOT NULL DEFAULT 0") }
            runCatching { db.execSQL("ALTER TABLE cached_achievements ADD COLUMN progress_max INTEGER NOT NULL DEFAULT 0") }
            runCatching { db.execSQL("ALTER TABLE cached_achievements ADD COLUMN icon TEXT NOT NULL DEFAULT ''") }
            runCatching { db.execSQL("ALTER TABLE cached_achievements ADD COLUMN icon_gray TEXT NOT NULL DEFAULT ''") }
        }
    }

    fun queueAchievement(apiName: String, unlocked: Boolean, unlockTime: Int) {
        val cv = ContentValues().apply {
            put("api_name", apiName)
            put("unlocked", if (unlocked) 1 else 0)
            put("unlock_time", unlockTime)
            put("queued_at", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict("pending_achievements", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun queueStatInt(apiName: String, value: Int) {
        val cv = ContentValues().apply {
            put("api_name", apiName)
            put("is_float", 0)
            put("int_val", value)
            put("float_val", 0.0)
            put("queued_at", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict("pending_stats", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun queueStatFloat(apiName: String, value: Float) {
        val cv = ContentValues().apply {
            put("api_name", apiName)
            put("is_float", 1)
            put("int_val", 0)
            put("float_val", value.toDouble())
            put("queued_at", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict("pending_stats", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun getPendingAchievements(): List<PendingAchievement> {
        val list = mutableListOf<PendingAchievement>()
        readableDatabase.rawQuery(
            "SELECT api_name, unlocked, unlock_time, queued_at FROM pending_achievements",
            null
        ).use { c ->
            while (c.moveToNext()) {
                list += PendingAchievement(
                    apiName = c.getString(0),
                    unlocked = c.getInt(1) != 0,
                    unlockTime = c.getInt(2),
                    queuedAt = c.getLong(3)
                )
            }
        }
        return list
    }

    fun getPendingStats(): List<PendingStat> {
        val list = mutableListOf<PendingStat>()
        readableDatabase.rawQuery(
            "SELECT api_name, is_float, int_val, float_val, queued_at FROM pending_stats",
            null
        ).use { c ->
            while (c.moveToNext()) {
                list += PendingStat(
                    apiName = c.getString(0),
                    isFloat = c.getInt(1) != 0,
                    intVal = c.getInt(2),
                    floatVal = c.getDouble(3).toFloat(),
                    queuedAt = c.getLong(4)
                )
            }
        }
        return list
    }

    fun clearPendingAchievements(names: Collection<String>) {
        if (names.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (n in names) db.delete("pending_achievements", "api_name = ?", arrayOf(n))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun clearPendingStats(names: Collection<String>) {
        if (names.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (n in names) db.delete("pending_stats", "api_name = ?", arrayOf(n))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun replaceCachedAchievements(items: List<CachedAchievement>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("cached_achievements", null, null)
            for (a in items) {
                val cv = ContentValues().apply {
                    put("api_name", a.apiName)
                    put("unlocked", if (a.unlocked) 1 else 0)
                    put("unlock_time", a.unlockTime)
                    put("stat_id", a.statId)
                    put("bit_id", a.bitId)
                    put("display_name", a.displayName)
                    put("description", a.description)
                    put("hidden", if (a.hidden) 1 else 0)
                    put("progress_stat", a.progressStat)
                    put("progress_min", a.progressMin)
                    put("progress_max", a.progressMax)
                    put("icon", a.icon)
                    put("icon_gray", a.iconGray)
                }
                db.insertWithOnConflict("cached_achievements", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun getCachedAchievements(): List<CachedAchievement> {
        val list = mutableListOf<CachedAchievement>()
        readableDatabase.rawQuery(
            "SELECT api_name, unlocked, unlock_time, stat_id, bit_id, display_name, description, " +
                "hidden, progress_stat, progress_min, progress_max, icon, icon_gray FROM cached_achievements",
            null
        ).use { c ->
            while (c.moveToNext()) {
                list += CachedAchievement(
                    apiName = c.getString(0),
                    unlocked = c.getInt(1) != 0,
                    unlockTime = c.getInt(2),
                    statId = c.getInt(3),
                    bitId = c.getInt(4),
                    displayName = c.getString(5) ?: "",
                    description = c.getString(6) ?: "",
                    hidden = c.getInt(7) != 0,
                    progressStat = c.getString(8) ?: "",
                    progressMin = c.getInt(9),
                    progressMax = c.getInt(10),
                    icon = c.getString(11) ?: "",
                    iconGray = c.getString(12) ?: ""
                )
            }
        }
        return list
    }

    fun getCachedAchievement(apiName: String): CachedAchievement? {
        readableDatabase.rawQuery(
            "SELECT api_name, unlocked, unlock_time, stat_id, bit_id, display_name, description, " +
                "hidden, progress_stat, progress_min, progress_max, icon, icon_gray FROM cached_achievements WHERE api_name = ?",
            arrayOf(apiName)
        ).use { c ->
            if (!c.moveToFirst()) return null
            return CachedAchievement(
                apiName = c.getString(0),
                unlocked = c.getInt(1) != 0,
                unlockTime = c.getInt(2),
                statId = c.getInt(3),
                bitId = c.getInt(4),
                displayName = c.getString(5) ?: "",
                description = c.getString(6) ?: "",
                hidden = c.getInt(7) != 0,
                progressStat = c.getString(8) ?: "",
                progressMin = c.getInt(9),
                progressMax = c.getInt(10),
                icon = c.getString(11) ?: "",
                iconGray = c.getString(12) ?: ""
            )
        }
    }

    fun markCachedAchievementUnlocked(
        apiName: String,
        unlockTime: Int,
        displayName: String = "",
        description: String = ""
    ) {
        val existing = getCachedAchievement(apiName)
        val cv = ContentValues().apply {
            put("api_name", apiName)
            put("unlocked", 1)
            put("unlock_time", if (existing != null && existing.unlockTime != 0) existing.unlockTime else unlockTime)
            put("stat_id", existing?.statId ?: 0)
            put("bit_id", existing?.bitId ?: 0)
            put("display_name", displayName.ifEmpty { existing?.displayName ?: apiName })
            put("description", description.ifEmpty { existing?.description ?: "" })
            put("hidden", if (existing?.hidden == true) 1 else 0)
            put("progress_stat", existing?.progressStat ?: "")
            put("progress_min", existing?.progressMin ?: 0)
            put("progress_max", existing?.progressMax ?: 0)
            put("icon", existing?.icon ?: "")
            put("icon_gray", existing?.iconGray ?: "")
        }
        writableDatabase.insertWithOnConflict("cached_achievements", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun upsertCachedStatInt(apiName: String, value: Int) {
        val db = writableDatabase
        val updated = db.update(
            "cached_stats",
            ContentValues().apply {
                put("is_float", 0)
                put("int_val", value)
                put("float_val", value.toDouble())
            },
            "api_name = ?",
            arrayOf(apiName)
        )
        if (updated == 0) {
            val cv = ContentValues().apply {
                put("api_name", apiName)
                put("is_float", 0)
                put("int_val", value)
                put("float_val", value.toDouble())
                put("stat_id", 0)
            }
            db.insertWithOnConflict("cached_stats", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        }
    }

    fun upsertCachedStatFloat(apiName: String, value: Float) {
        val db = writableDatabase
        val updated = db.update(
            "cached_stats",
            ContentValues().apply {
                put("is_float", 1)
                put("int_val", value.toInt())
                put("float_val", value.toDouble())
            },
            "api_name = ?",
            arrayOf(apiName)
        )
        if (updated == 0) {
            val cv = ContentValues().apply {
                put("api_name", apiName)
                put("is_float", 1)
                put("int_val", value.toInt())
                put("float_val", value.toDouble())
                put("stat_id", 0)
            }
            db.insertWithOnConflict("cached_stats", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        }
    }

    fun replaceCachedStats(items: List<CachedStat>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("cached_stats", null, null)
            for (s in items) {
                val cv = ContentValues().apply {
                    put("api_name", s.apiName)
                    put("is_float", if (s.isFloat) 1 else 0)
                    put("int_val", s.intVal)
                    put("float_val", s.floatVal.toDouble())
                    put("stat_id", s.statId)
                }
                db.insertWithOnConflict("cached_stats", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun getCachedStats(): List<CachedStat> {
        val list = mutableListOf<CachedStat>()
        readableDatabase.rawQuery(
            "SELECT api_name, is_float, int_val, float_val, stat_id FROM cached_stats",
            null
        ).use { c ->
            while (c.moveToNext()) {
                list += CachedStat(
                    apiName = c.getString(0),
                    isFloat = c.getInt(1) != 0,
                    intVal = c.getInt(2),
                    floatVal = c.getDouble(3).toFloat(),
                    statId = c.getInt(4)
                )
            }
        }
        return list
    }

    fun getCloudFileState(filename: String): CloudFileState? {
        readableDatabase.rawQuery(
            "SELECT filename, remote_path, local_sha1, remote_sha1, remote_timestamp, synced_at FROM cloud_files WHERE filename = ?",
            arrayOf(filename)
        ).use { c ->
            if (!c.moveToFirst()) return null
            return CloudFileState(
                filename = c.getString(0),
                remotePath = c.getString(1),
                localSha1 = c.getString(2),
                remoteSha1 = c.getString(3),
                remoteTimestamp = c.getLong(4),
                syncedAt = c.getLong(5)
            )
        }
    }

    fun putCloudFileState(state: CloudFileState) {
        val cv = ContentValues().apply {
            put("filename", state.filename)
            put("remote_path", state.remotePath)
            put("local_sha1", state.localSha1)
            put("remote_sha1", state.remoteSha1)
            put("remote_timestamp", state.remoteTimestamp)
            put("synced_at", state.syncedAt)
        }
        writableDatabase.insertWithOnConflict("cloud_files", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun clearAll() {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("pending_achievements", null, null)
            db.delete("pending_stats", null, null)
            db.delete("cached_achievements", null, null)
            db.delete("cached_stats", null, null)
            db.delete("cloud_files", null, null)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    companion object {
        private const val DB_VERSION = 3
        @Volatile
        private var instance: SteamSyncDb? = null

        @JvmStatic
        fun get(ctx: Context): SteamSyncDb =
            instance ?: synchronized(this) {
                instance ?: SteamSyncDb(ctx).also { instance = it }
            }
    }
}
