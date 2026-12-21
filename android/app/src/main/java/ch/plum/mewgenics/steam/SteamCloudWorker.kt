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

        Log.i(TAG, "Starting background Steam sync worker")
        var ok = true
        try {
            // Always flush pending achievements/stats (unknown Beta achievements are filtered by schema)
            if (!SteamClientService.flushPendingStats(ctx)) ok = false
        } catch (e: Exception) {
            Log.w(TAG, "Background stats flush failed: ${e.message}")
            ok = false
        }

        // Push saves ONLY if not running a Beta/custom build and auto-cloud is enabled
        val session = SteamSessionStore.load(ctx)
        if (session.autoCloudEnabled && !SteamCloudManager.isPushBlocked(ctx)) {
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
        fun enqueue(ctx: Context) {
            if (!SteamSessionStore.isLoggedIn(ctx)) return
            try {
                val constraints = Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
                val req = OneTimeWorkRequestBuilder<SteamCloudWorker>()
                    .setConstraints(constraints)
                    .build()
                WorkManager.getInstance(ctx.applicationContext)
                    .enqueueUniqueWork(UNIQUE_WORK, ExistingWorkPolicy.REPLACE, req)
            } catch (e: Exception) {
                Log.w(TAG, "Could not enqueue SteamCloudWorker: ${e.message}")
            }
        }
    }
}
