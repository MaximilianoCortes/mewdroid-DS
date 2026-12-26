package ch.plum.mewgenics.steam

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters

/**
 * WorkManager background sync worker scheduled from `MewActivity.onStop()` so any pending
 * achievements and modified `.sav` files finish uploading even if the user backgrounds or closes
 * the game right after saving. Automatically no-ops when running a Beta/custom build.
 */
class SteamCloudWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        if (!SteamSessionStore.isLoggedIn(ctx)) return Result.success()

        val db = SteamSyncDb.get(ctx)
        val hasPendingStats = db.getPendingAchievements().isNotEmpty() || db.getPendingStats().isNotEmpty()
        val session = SteamSessionStore.load(ctx)
        val shouldPushSaves = session.autoCloudEnabled && !SteamCloudManager.isPushBlocked(ctx) &&
            SteamCloudManager.hasDirtyLocalSaves(ctx)

        if (!hasPendingStats && !shouldPushSaves) {
            Log.i(TAG, "Background sync worker skipped: stats and saves already synced.")
            return Result.success()
        }

        Log.i(TAG, "Starting background Steam sync worker (stats=$hasPendingStats, saves=$shouldPushSaves)")
        var ok = true
        if (hasPendingStats) {
            try {
                if (!SteamClientService.flushPendingStats(ctx)) ok = false
            } catch (e: Exception) {
                Log.w(TAG, "Background stats flush failed: ${e.message}")
                ok = false
            }
        }

        if (shouldPushSaves) {
            try {
                val res = SteamCloudManager.pushSaves(ctx)
                Log.i(TAG, "Background Cloud push: ${res.summary}")
                if (!res.ok) ok = false
            } catch (e: Exception) {
                Log.w(TAG, "Background Cloud push failed: ${e.message}")
                ok = false
            }
        }

        return if (ok || runAttemptCount >= 3) Result.success() else Result.retry()
    }

    companion object {
        private const val TAG = "MewSteamWorker"
        private const val UNIQUE_WORK = "mew_steam_cloud_push"

        @JvmStatic
        @JvmOverloads
        fun enqueue(ctx: Context, delaySeconds: Long = 12L) {
            if (!SteamSessionStore.isLoggedIn(ctx)) return
            try {
                val constraints = Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
                val reqBuilder = OneTimeWorkRequestBuilder<SteamCloudWorker>()
                    .setConstraints(constraints)
                if (delaySeconds > 0L) {
                    reqBuilder.setInitialDelay(delaySeconds, java.util.concurrent.TimeUnit.SECONDS)
                }
                WorkManager.getInstance(ctx.applicationContext)
                    .enqueueUniqueWork(UNIQUE_WORK, ExistingWorkPolicy.REPLACE, reqBuilder.build())
            } catch (e: Exception) {
                Log.w(TAG, "Could not enqueue SteamCloudWorker: ${e.message}")
            }
        }
    }
}
