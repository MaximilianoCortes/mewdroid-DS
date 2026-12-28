package ch.plum.mewgenics.steam

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Bitmap
import android.graphics.Color
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import ch.plum.mewgenics.GameProfile
import ch.plum.mewgenics.R
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import `in`.dragonbra.javasteam.steam.authentication.IAuthenticator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CompletableFuture

/**
 * Launcher UI dialogs for Steam account sign-in (QR Code or Username + Password + Steam Guard)
 * and Steam Cloud sync management.
 */
object SteamUiController {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @JvmStatic
    fun statusSummary(activity: Activity): String {
        val s = SteamSessionStore.load(activity)
        if (!s.isValid) return activity.getString(R.string.steam_signed_out)
        val name = s.personaName.ifBlank { s.accountName }
        val betaLock = if (GameProfile.isCloudPushBlocked(activity)) {
            " · " + activity.getString(R.string.steam_beta_cloud_locked)
        } else ""
        val (achUnlocked, achTotal) = SteamClientService.achievementCounts(activity)
        val achStr = if (achTotal > 0) " · \uD83C\uDFC6 $achUnlocked/$achTotal" else ""
        val cloud = if (s.lastCloudSyncMs > 0L) {
            val fmt = SimpleDateFormat("dd.MM HH:mm", Locale.getDefault())
            " · Cloud ${fmt.format(Date(s.lastCloudSyncMs))}"
        } else ""
        return "$name (${s.steamId64})$achStr$cloud$betaLock"
    }

    @JvmStatic
    fun openAccountDialog(activity: Activity, onChanged: Runnable) {
        val session = SteamSessionStore.load(activity)
        if (session.isValid) {
            showSignedInDialog(activity, session, onChanged)
        } else {
            showSignInMethodPicker(activity, onChanged)
        }
    }

    /**
     * Direct entry point for the Launcher's manual "Sync Cloud now" button.
     */
    @JvmStatic
    fun syncCloudNow(activity: Activity, onChanged: Runnable) {
        if (!SteamSessionStore.isLoggedIn(activity)) {
            openAccountDialog(activity, onChanged)
            return
        }
        runManualSync(activity, onChanged)
    }

    /**
     * Quiet background push when returning to the Launcher after a game session if local saves changed.
     */
    @JvmStatic
    fun syncAfterGameReturn(activity: Activity, onDone: (String) -> Unit) {
        val session = SteamSessionStore.load(activity)
        if (!session.isValid || !session.autoCloudEnabled || SteamCloudManager.isPushBlocked(activity)) return
        scope.launch {
            val dirty = withContext(Dispatchers.IO) {
                SteamCloudManager.hasDirtyLocalSaves(activity.applicationContext)
            }
            if (!dirty) return@launch
            val res = withContext(Dispatchers.IO) {
                SteamCloudManager.pushSaves(activity.applicationContext)
            }
            if (!activity.isFinishing) {
                onDone(res.summary)
            }
        }
    }

    /**
     * Pre-launch Steam Cloud check: pulls newer remote saves, uploads safe unconflicted local saves,
     * and prompts the user with an interactive conflict dialog whenever local & Cloud diverged.
     */
    @JvmStatic
    fun preLaunchPullIfNeeded(activity: Activity, onStatus: (String) -> Unit, onReady: Runnable) {
        val session = SteamSessionStore.load(activity)
        if (!session.isValid || !session.autoCloudEnabled) {
            onReady.run()
            return
        }
        onStatus(activity.getString(R.string.steam_cloud_pulling))
        scope.launch {
            val plan = withContext(Dispatchers.IO) {
                SteamCloudManager.inspectSyncPlan(activity.applicationContext)
            }
            if (activity.isFinishing) return@launch
            if (!plan.ok) {
                onStatus(plan.error)
                onReady.run()
                return@launch
            }
            if (plan.conflicts.isNotEmpty()) {
                showConflictResolutionDialog(
                    activity = activity,
                    plan = plan,
                    onResolved = { resolutions ->
                        onStatus(activity.getString(R.string.steam_cloud_syncing))
                        scope.launch {
                            val res = withContext(Dispatchers.IO) {
                                SteamCloudManager.executeSyncPlan(activity.applicationContext, plan, resolutions)
                            }
                            if (!activity.isFinishing) {
                                onStatus(res.summary)
                                onReady.run()
                            }
                        }
                    },
                    onCancel = {
                        onReady.run()
                    }
                )
                return@launch
            }
            if (plan.toPull.isNotEmpty()) {
                onStatus(activity.getString(R.string.steam_cloud_syncing))
                // Pre-launch NEVER pushes automatically — only pull remote saves so a fresh/unplayed
                // install can never overwrite an existing PC Cloud save before the user plays.
                val pullOnlyPlan = plan.copy(toPush = emptyList())
                val res = withContext(Dispatchers.IO) {
                    SteamCloudManager.executeSyncPlan(activity.applicationContext, pullOnlyPlan, emptyMap())
                }
                if (!activity.isFinishing) {
                    onStatus(res.summary)
                    onReady.run()
                }
            } else {
                onStatus(activity.getString(R.string.steam_cloud_up_to_date, plan.upToDateCount))
                onReady.run()
            }
        }
    }

    /**
     * Opens the Steam Depot Downloader / Branch Picker dialog. Lets the user pick `public`
     * (installed to `files/game`) or any Steam Beta branch (installed to `files/game_beta`,
     * with optional password prompt) and performs resumable chunk-level delta download/patching.
     */
    @JvmStatic
    fun openDepotDownloader(
        activity: Activity,
        onProgress: (DepotDownloadProgress) -> Unit,
        onComplete: (DepotDownloadResult) -> Unit
    ) {
        if (!SteamSessionStore.isLoggedIn(activity)) {
            AlertDialog.Builder(activity)
                .setTitle(R.string.steam_depot_title)
                .setMessage(R.string.steam_depot_need_login)
                .setPositiveButton(R.string.steam_btn_sign_in) { _, _ ->
                    openAccountDialog(activity) {
                        if (SteamSessionStore.isLoggedIn(activity)) {
                            openDepotDownloader(activity, onProgress, onComplete)
                        }
                    }
                }
                .setNegativeButton(R.string.btn_cancel, null)
                .show()
            return
        }

        val loading = AlertDialog.Builder(activity)
            .setTitle(R.string.steam_depot_title)
            .setMessage(R.string.steam_depot_fetching_branches)
            .setCancelable(false)
            .show()

        scope.launch {
            val (branches, err) = SteamDepotDownloader.fetchBranches(activity.applicationContext)
            if (activity.isFinishing) return@launch
            loading.dismiss()

            if (err != null || branches.isEmpty()) {
                AlertDialog.Builder(activity)
                    .setTitle(R.string.steam_depot_title)
                    .setMessage(err ?: activity.getString(R.string.steam_depot_no_branches))
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
                return@launch
            }

            val labels = branches.map { br ->
                val tag = if (br.name.equals("public", ignoreCase = true)) "Default" else "Beta"
                val lock = if (br.pwdRequired) " 🔒" else ""
                val desc = if (br.description.isNotBlank()) " — ${br.description}" else ""
                "${br.name} [$tag$lock] (build ${br.buildId})$desc"
            }.toTypedArray()

            AlertDialog.Builder(activity)
                .setTitle(R.string.steam_depot_pick_branch)
                .setItems(labels) { _, which ->
                    val chosen = branches[which]
                    if (chosen.pwdRequired) {
                        promptBetaPasswordAndDownload(activity, chosen, onProgress, onComplete)
                    } else {
                        startDepotDownload(activity, chosen.name, null, onProgress, onComplete)
                    }
                }
                .setNegativeButton(R.string.btn_cancel, null)
                .show()
        }
    }

    private fun promptBetaPasswordAndDownload(
        activity: Activity,
        branch: SteamBranchInfo,
        onProgress: (DepotDownloadProgress) -> Unit,
        onComplete: (DepotDownloadResult) -> Unit
    ) {
        val input = EditText(activity).apply {
            hint = activity.getString(R.string.steam_depot_beta_pwd_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        AlertDialog.Builder(activity)
            .setTitle(branch.name)
            .setMessage(R.string.steam_depot_beta_pwd_prompt)
            .setView(input)
            .setPositiveButton(R.string.btn_download_steam) { _, _ ->
                startDepotDownload(activity, branch.name, input.text.toString().trim(), onProgress, onComplete)
            }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }

    private fun startDepotDownload(
        activity: Activity,
        branchName: String,
        password: String?,
        onProgress: (DepotDownloadProgress) -> Unit,
        onComplete: (DepotDownloadResult) -> Unit
    ) {
        scope.launch {
            val res = SteamDepotDownloader.downloadOrUpdate(
                ctx = activity.applicationContext,
                branchName = branchName,
                branchPassword = password,
                onProgress = { prog -> scope.launch { onProgress(prog) } }
            )
            if (!activity.isFinishing) {
                onComplete(res)
            }
        }
    }

    private fun showSignInMethodPicker(activity: Activity, onChanged: Runnable) {
        val options = arrayOf(
            activity.getString(R.string.steam_login_qr),
            activity.getString(R.string.steam_login_credentials)
        )
        AlertDialog.Builder(activity)
            .setTitle(R.string.steam_dialog_title)
            .setItems(options) { _, which ->
                if (which == 0) showQrLoginDialog(activity, onChanged)
                else showCredentialsLoginDialog(activity, onChanged)
            }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }

    private fun showSignedInDialog(activity: Activity, session: SteamSession, onChanged: Runnable) {
        val isBeta = GameProfile.isCloudPushBlocked(activity)
        val legacySaves = SteamCloudManager.listMigratableLegacySaves(activity)
        val (achUnlocked, achTotal) = SteamClientService.achievementCounts(activity)
        val msg = StringBuilder()
            .append(session.personaName.ifBlank { session.accountName })
            .append(" (").append(session.accountName).append(")\n")
            .append("SteamID64: ").append(session.steamId64).append("\n")
            .append(activity.getString(R.string.steam_auto_cloud_state,
                if (session.autoCloudEnabled) "ON" else "OFF"))
        if (achTotal > 0) {
            msg.append("\n").append(activity.getString(R.string.steam_ach_progress, achUnlocked, achTotal))
        }
        if (session.lastCloudSummary.isNotEmpty()) {
            msg.append("\n").append(session.lastCloudSummary)
        }
        if (legacySaves.isNotEmpty()) {
            msg.append("\n\n").append(activity.getString(R.string.steam_legacy_saves_found, legacySaves.size))
        }
        if (isBeta) {
            msg.append("\n\n").append(activity.getString(R.string.steam_beta_cloud_warning))
        }

        val builder = AlertDialog.Builder(activity)
            .setTitle(R.string.steam_dialog_title)
            .setMessage(msg.toString())
            .setPositiveButton(R.string.steam_btn_sync_now) { _, _ ->
                runManualSync(activity, onChanged)
            }
            .setNeutralButton(
                if (session.autoCloudEnabled) R.string.steam_btn_disable_cloud else R.string.steam_btn_enable_cloud
            ) { _, _ ->
                SteamSessionStore.save(activity, session.copy(autoCloudEnabled = !session.autoCloudEnabled))
                onChanged.run()
            }
            .setNegativeButton(R.string.steam_btn_sign_out) { _, _ ->
                scope.launch {
                    withContext(Dispatchers.IO) { SteamClientService.signOut(activity.applicationContext) }
                    onChanged.run()
                }
            }
        builder.show()
    }

    private fun runManualSync(activity: Activity, onChanged: Runnable) {
        val legacy = SteamCloudManager.listMigratableLegacySaves(activity)
        if (legacy.isNotEmpty()) {
            AlertDialog.Builder(activity)
                .setTitle(R.string.steam_legacy_migrate_title)
                .setMessage(activity.getString(R.string.steam_legacy_migrate_msg, legacy.size))
                .setPositiveButton(R.string.steam_legacy_migrate_yes) { _, _ ->
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            SteamCloudManager.migrateLegacyOfflineSaves(activity.applicationContext)
                        }
                        if (!activity.isFinishing) {
                            onChanged.run()
                            inspectAndRunManualSync(activity, onChanged)
                        }
                    }
                }
                .setNegativeButton(R.string.steam_legacy_migrate_skip) { _, _ ->
                    inspectAndRunManualSync(activity, onChanged)
                }
                .show()
            return
        }
        inspectAndRunManualSync(activity, onChanged)
    }

    private fun inspectAndRunManualSync(activity: Activity, onChanged: Runnable) {
        val progress = AlertDialog.Builder(activity)
            .setTitle(R.string.steam_dialog_title)
            .setMessage(R.string.steam_cloud_pulling)
            .setCancelable(false)
            .show()

        scope.launch {
            val plan = withContext(Dispatchers.IO) {
                SteamCloudManager.inspectSyncPlan(activity.applicationContext)
            }
            if (activity.isFinishing) return@launch
            progress.dismiss()

            if (!plan.ok) {
                AlertDialog.Builder(activity)
                    .setTitle(R.string.steam_dialog_title)
                    .setMessage(plan.error)
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
                onChanged.run()
                return@launch
            }

            if (plan.conflicts.isNotEmpty()) {
                showConflictResolutionDialog(
                    activity = activity,
                    plan = plan,
                    onResolved = { resolutions ->
                        executeManualPlan(activity, plan, resolutions, onChanged)
                    },
                    onCancel = { onChanged.run() }
                )
            } else {
                executeManualPlan(activity, plan, emptyMap(), onChanged)
            }
        }
    }

    private fun executeManualPlan(
        activity: Activity,
        plan: CloudSyncPlan,
        resolutions: Map<String, ConflictChoice>,
        onChanged: Runnable
    ) {
        val progress = AlertDialog.Builder(activity)
            .setTitle(R.string.steam_dialog_title)
            .setMessage(R.string.steam_cloud_syncing)
            .setCancelable(false)
            .show()

        scope.launch {
            val res = withContext(Dispatchers.IO) {
                SteamCloudManager.executeSyncPlan(activity.applicationContext, plan, resolutions)
            }
            if (!activity.isFinishing) {
                progress.dismiss()
                AlertDialog.Builder(activity)
                    .setTitle(R.string.steam_dialog_title)
                    .setMessage(res.summary)
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
                onChanged.run()
            }
        }
    }

    private fun showConflictResolutionDialog(
        activity: Activity,
        plan: CloudSyncPlan,
        onResolved: (Map<String, ConflictChoice>) -> Unit,
        onCancel: () -> Unit
    ) {
        val fmt = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault())
        val sb = StringBuilder()
        sb.append(activity.getString(R.string.steam_conflict_intro, plan.conflicts.size)).append("\n\n")
        for (c in plan.conflicts) {
            val localKb = ((c.localSize + 1023L) / 1024L).coerceAtLeast(1L)
            val remoteKb = ((c.remoteSize + 1023L) / 1024L).coerceAtLeast(1L)
            val localDate = if (c.localModifiedMs > 0L) fmt.format(Date(c.localModifiedMs)) else "?"
            val remoteDate = if (c.remoteTimestampSec > 0L) fmt.format(Date(c.remoteTimestampSec * 1000L)) else "?"
            val extra = if (c.localDetails.isNotEmpty()) " (${c.localDetails})" else ""
            sb.append("• ").append(c.baseName).append("\n")
            sb.append("  ").append(activity.getString(R.string.steam_conflict_local, localKb, localDate)).append(extra).append("\n")
            sb.append("  ").append(activity.getString(R.string.steam_conflict_remote, remoteKb, remoteDate)).append("\n\n")
        }
        sb.append(activity.getString(R.string.steam_conflict_backup_note))

        val b = AlertDialog.Builder(activity)
            .setTitle(R.string.steam_conflict_title)
            .setMessage(sb.toString().trim())
            .setCancelable(false)
            .setNegativeButton(R.string.steam_conflict_use_cloud) { _, _ ->
                onResolved(plan.conflicts.associate { it.baseName to ConflictChoice.USE_REMOTE })
            }
            .setNeutralButton(R.string.btn_cancel) { _, _ ->
                onCancel()
            }
        if (!plan.blockedByBeta) {
            b.setPositiveButton(R.string.steam_conflict_use_local) { _, _ ->
                onResolved(plan.conflicts.associate { it.baseName to ConflictChoice.USE_LOCAL })
            }
        }
        b.show()
    }

    private fun showQrLoginDialog(activity: Activity, onChanged: Runnable) {
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            val pad = dp(activity, 20)
            setPadding(pad, pad, pad, pad)
        }
        val info = TextView(activity).apply {
            text = activity.getString(R.string.steam_qr_connecting)
            gravity = Gravity.CENTER
        }
        val qrView = ImageView(activity).apply {
            val sz = dp(activity, 220)
            layoutParams = LinearLayout.LayoutParams(sz, sz).apply { topMargin = dp(activity, 12) }
        }
        box.addView(info)
        box.addView(qrView)

        var loginJob: Job? = null
        val dlg = AlertDialog.Builder(activity)
            .setTitle(R.string.steam_login_qr)
            .setView(box)
            .setNegativeButton(R.string.btn_cancel) { _, _ -> loginJob?.cancel() }
            .setOnCancelListener { loginJob?.cancel() }
            .show()

        loginJob = scope.launch {
            val res = SteamClientService.loginWithQr(activity.applicationContext) { url ->
                scope.launch {
                    info.text = activity.getString(R.string.steam_qr_scan_prompt)
                    renderQr(url, 512)?.let { qrView.setImageBitmap(it) }
                }
            }
            if (!activity.isFinishing && dlg.isShowing) dlg.dismiss()
            if (!activity.isFinishing) {
                if (res.ok) {
                    onChanged.run()
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            SteamClientService.requestAndMergeUserStats(activity.applicationContext)
                        }
                        if (!activity.isFinishing) onChanged.run()
                    }
                } else {
                    AlertDialog.Builder(activity)
                        .setTitle(R.string.steam_dialog_title)
                        .setMessage(res.message)
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                }
            }
        }
    }

    private fun showCredentialsLoginDialog(activity: Activity, onChanged: Runnable) {
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val pad = dp(activity, 20)
            setPadding(pad, dp(activity, 10), pad, dp(activity, 10))
        }
        val userField = EditText(activity).apply {
            hint = activity.getString(R.string.steam_username_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        val passField = EditText(activity).apply {
            hint = activity.getString(R.string.steam_password_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        box.addView(userField)
        box.addView(passField)

        AlertDialog.Builder(activity)
            .setTitle(R.string.steam_login_credentials)
            .setView(box)
            .setPositiveButton(R.string.steam_btn_sign_in) { _, _ ->
                val u = userField.text.toString().trim()
                val p = passField.text.toString()
                if (u.isEmpty() || p.isEmpty()) return@setPositiveButton
                startCredentialsAuth(activity, u, p, onChanged)
            }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }

    private fun startCredentialsAuth(activity: Activity, user: String, pass: String, onChanged: Runnable) {
        val statusDlg = AlertDialog.Builder(activity)
            .setTitle(R.string.steam_dialog_title)
            .setMessage(R.string.steam_signing_in)
            .setCancelable(false)
            .show()

        val authenticator = object : IAuthenticator {
            override fun getDeviceCode(previousCodeWasIncorrect: Boolean): CompletableFuture<String> =
                promptCodeAsync(
                    activity,
                    activity.getString(R.string.steam_guard_2fa_title),
                    activity.getString(
                        if (previousCodeWasIncorrect) R.string.steam_guard_retry else R.string.steam_guard_2fa_prompt
                    )
                )

            override fun getEmailCode(email: String?, previousCodeWasIncorrect: Boolean): CompletableFuture<String> =
                promptCodeAsync(
                    activity,
                    activity.getString(R.string.steam_guard_email_title),
                    activity.getString(R.string.steam_guard_email_prompt, email ?: "")
                )

            override fun acceptDeviceConfirmation(): CompletableFuture<Boolean> {
                val fut = CompletableFuture<Boolean>()
                activity.runOnUiThread {
                    if (statusDlg.isShowing) {
                        statusDlg.setMessage(activity.getString(R.string.steam_guard_approve_mobile))
                    }
                    fut.complete(true)
                }
                return fut
            }
        }

        scope.launch {
            val res = SteamClientService.loginWithCredentials(activity.applicationContext, user, pass, authenticator)
            if (!activity.isFinishing && statusDlg.isShowing) statusDlg.dismiss()
            if (!activity.isFinishing) {
                if (res.ok) {
                    onChanged.run()
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            SteamClientService.requestAndMergeUserStats(activity.applicationContext)
                        }
                        if (!activity.isFinishing) onChanged.run()
                    }
                } else {
                    AlertDialog.Builder(activity)
                        .setTitle(R.string.steam_dialog_title)
                        .setMessage(res.message)
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                }
            }
        }
    }

    private fun promptCodeAsync(activity: Activity, title: String, msg: String): CompletableFuture<String> {
        val fut = CompletableFuture<String>()
        activity.runOnUiThread {
            val input = EditText(activity).apply {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
            }
            AlertDialog.Builder(activity)
                .setTitle(title)
                .setMessage(msg)
                .setView(input)
                .setCancelable(false)
                .setPositiveButton(android.R.string.ok) { _, _ -> fut.complete(input.text.toString().trim()) }
                .setNegativeButton(R.string.btn_cancel) { _, _ -> fut.cancel(true) }
                .show()
        }
        return fut
    }

    private fun renderQr(content: String, sizePx: Int): Bitmap? = try {
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx)
        val pixels = IntArray(sizePx * sizePx)
        for (y in 0 until sizePx) {
            val rowOff = y * sizePx
            for (x in 0 until sizePx) {
                pixels[rowOff + x] = if (matrix.get(x, y)) Color.BLACK else Color.WHITE
            }
        }
        Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888).apply {
            setPixels(pixels, 0, sizePx, 0, 0, sizePx, sizePx)
        }
    } catch (_: Exception) {
        null
    }

    @JvmStatic
    fun refreshAchievementsAsync(activity: Activity, onDone: Runnable) {
        scope.launch {
            withContext(Dispatchers.IO) {
                if (SteamSessionStore.isLoggedIn(activity.applicationContext)) {
                    runCatching { SteamClientService.requestAndMergeUserStats(activity.applicationContext) }
                }
            }
            if (!activity.isFinishing) {
                onDone.run()
            }
        }
    }

    @JvmStatic
    fun achievementsSummary(activity: Activity): String {
        val s = SteamSessionStore.load(activity)
        if (!s.isValid) return activity.getString(R.string.ach_need_login_short)
        val (unlocked, total) = SteamClientService.achievementCounts(activity)
        if (total <= 0) return activity.getString(R.string.ach_tap_to_sync)
        val pct = (unlocked * 100) / total
        return activity.getString(R.string.ach_summary_fmt, unlocked, total, pct)
    }

    @JvmStatic
    fun openAchievementsDialog(activity: Activity, onChanged: Runnable?) {
        val session = SteamSessionStore.load(activity)
        if (!session.isValid && SteamClientService.getAchievementsList(activity).isEmpty()) {
            AlertDialog.Builder(activity)
                .setTitle(R.string.ach_screen_title)
                .setMessage(R.string.ach_need_login_msg)
                .setPositiveButton(R.string.steam_btn_sign_in) { _, _ ->
                    openAccountDialog(activity) {
                        onChanged?.run()
                        if (SteamSessionStore.isLoggedIn(activity)) {
                            openAchievementsDialog(activity, onChanged)
                        }
                    }
                }
                .setNegativeButton(R.string.btn_cancel, null)
                .show()
            return
        }

        val steamBg = Color.parseColor("#171A21")
        val steamCard = Color.parseColor("#1B2838")
        val steamCardLocked = Color.parseColor("#121B26")
        val steamBorder = Color.parseColor("#2A475E")
        val steamBlue = Color.parseColor("#66C0F4")
        val steamGold = Color.parseColor("#F3C95B")
        val steamText = Color.parseColor("#E8EFF5")
        val steamMuted = Color.parseColor("#8F98A0")

        fun pillBg(fill: Int, stroke: Int, radiusDp: Int = 10): android.graphics.drawable.GradientDrawable =
            android.graphics.drawable.GradientDrawable().apply {
                setColor(fill)
                cornerRadius = dp(activity, radiusDp).toFloat()
                setStroke(dp(activity, 1), stroke)
            }

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(steamBg)
            setPadding(dp(activity, 14), dp(activity, 14), dp(activity, 14), dp(activity, 12))
        }

        // Steam header card with overall progress bar
        val hdrCard = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = pillBg(steamCard, steamBorder, 12)
            setPadding(dp(activity, 14), dp(activity, 12), dp(activity, 14), dp(activity, 12))
        }
        val hdrTop = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val hdrTitle = TextView(activity).apply {
            text = activity.getString(R.string.ach_screen_title)
            setTextColor(steamText)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        val hdrPct = TextView(activity).apply {
            setTextColor(steamBlue)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        hdrTop.addView(hdrTitle, LinearLayout.LayoutParams(0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        hdrTop.addView(hdrPct)
        hdrCard.addView(hdrTop)

        val overallBar = android.widget.ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(Color.parseColor("#0E141C"))
            progressTintList = android.content.res.ColorStateList.valueOf(steamBlue)
        }
        hdrCard.addView(overallBar, LinearLayout.LayoutParams(
            android.view.ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 10)
        ).apply { topMargin = dp(activity, 8) })

        val hdrSub = TextView(activity).apply {
            setTextColor(steamMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        }
        hdrCard.addView(hdrSub, LinearLayout.LayoutParams(
            android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(activity, 4) })
        root.addView(hdrCard)

        // Filter row + Sync button
        val filterRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        var filterMode = 0 // 0=all, 1=unlocked, 2=locked
        val revealed = HashSet<String>()
        val dateFmt = SimpleDateFormat("dd MMM yyyy", Locale.getDefault())

        fun makeTabBtn(label: String): TextView = TextView(activity).apply {
            text = label
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(dp(activity, 10), dp(activity, 7), dp(activity, 10), dp(activity, 7))
            isFocusable = true
        }
        val tabAll = makeTabBtn(activity.getString(R.string.ach_filter_all))
        val tabUnl = makeTabBtn(activity.getString(R.string.ach_filter_unlocked))
        val tabLock = makeTabBtn(activity.getString(R.string.ach_filter_locked))
        val syncBtn = makeTabBtn("↻ " + activity.getString(R.string.ach_btn_refresh)).apply {
            setTextColor(steamBlue)
            background = pillBg(steamCard, steamBlue, 8)
        }

        val tabLp = LinearLayout.LayoutParams(0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            rightMargin = dp(activity, 6)
        }
        filterRow.addView(tabAll, tabLp)
        filterRow.addView(tabUnl, LinearLayout.LayoutParams(tabLp))
        filterRow.addView(tabLock, LinearLayout.LayoutParams(tabLp))
        filterRow.addView(syncBtn, LinearLayout.LayoutParams(
            android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        root.addView(filterRow, LinearLayout.LayoutParams(
            android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(activity, 10); bottomMargin = dp(activity, 8) })

        val listCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }
        val scroll = android.widget.ScrollView(activity).apply {
            addView(listCol)
        }
        root.addView(scroll, LinearLayout.LayoutParams(
            android.view.ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 320)
        ))

        var currentList: List<SteamAchievementEntry> = emptyList()

        fun renderList() {
            val total = currentList.size
            val unlocked = currentList.count { it.unlocked }
            val locked = total - unlocked
            val pct = if (total > 0) (unlocked * 100) / total else 0
            val perfect = total > 0 && unlocked == total
            hdrPct.text = if (total > 0) "$unlocked / $total ($pct%)" else "—"
            hdrPct.setTextColor(if (perfect) steamGold else steamBlue)
            overallBar.progress = if (total > 0) (unlocked * 1000) / total else 0
            overallBar.progressTintList = android.content.res.ColorStateList.valueOf(if (perfect) steamGold else steamBlue)
            hdrSub.text = when {
                perfect -> "★ " + activity.getString(R.string.ach_perfect_game)
                total > 0 -> session.personaName.ifBlank { session.accountName }
                else -> activity.getString(R.string.ach_empty_hint)
            }

            tabAll.text = "${activity.getString(R.string.ach_filter_all)} ($total)"
            tabUnl.text = "${activity.getString(R.string.ach_filter_unlocked)} ($unlocked)"
            tabLock.text = "${activity.getString(R.string.ach_filter_locked)} ($locked)"
            val tabs = listOf(tabAll, tabUnl, tabLock)
            tabs.forEachIndexed { idx, tv ->
                val active = idx == filterMode
                tv.setTextColor(if (active) steamBg else steamText)
                tv.background = pillBg(if (active) steamBlue else steamCard, if (active) steamBlue else steamBorder, 8)
            }

            listCol.removeAllViews()
            val shown = when (filterMode) {
                1 -> currentList.filter { it.unlocked }
                2 -> currentList.filter { !it.unlocked }
                else -> currentList
            }
            if (shown.isEmpty()) {
                val empty = TextView(activity).apply {
                    text = activity.getString(if (total == 0) R.string.ach_empty_hint else R.string.ach_filter_empty)
                    setTextColor(steamMuted)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                    setPadding(dp(activity, 12), dp(activity, 20), dp(activity, 12), dp(activity, 20))
                    gravity = Gravity.CENTER
                }
                listCol.addView(empty)
                return
            }

            for (item in shown) {
                val isHiddenMasked = item.hidden && !item.unlocked && !revealed.contains(item.apiName)
                val row = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = pillBg(
                        if (item.unlocked) steamCard else steamCardLocked,
                        if (item.unlocked) steamGold else steamBorder,
                        10
                    )
                    setPadding(dp(activity, 10), dp(activity, 9), dp(activity, 12), dp(activity, 9))
                    alpha = if (item.unlocked) 1f else if (isHiddenMasked) 0.78f else 0.88f
                }

                val badge = TextView(activity).apply {
                    text = when {
                        item.unlocked -> "\uD83C\uDFC6"
                        isHiddenMasked -> "\uD83D\uDC41"
                        else -> "\uD83D\uDD12"
                    }
                    gravity = Gravity.CENTER
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
                    background = pillBg(
                        if (item.unlocked) Color.parseColor("#2A2312") else Color.parseColor("#0D131B"),
                        if (item.unlocked) steamGold else steamBorder,
                        8
                    )
                }
                row.addView(badge, LinearLayout.LayoutParams(dp(activity, 40), dp(activity, 40)).apply {
                    rightMargin = dp(activity, 10)
                })

                val col = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
                val titleView = TextView(activity).apply {
                    text = if (isHiddenMasked) activity.getString(R.string.ach_hidden_title) else item.displayName
                    setTextColor(if (item.unlocked) steamGold else steamText)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                }
                col.addView(titleView)

                val descStr = if (isHiddenMasked) {
                    activity.getString(R.string.ach_hidden_tap)
                } else {
                    item.description
                }
                if (descStr.isNotEmpty()) {
                    col.addView(TextView(activity).apply {
                        text = descStr
                        setTextColor(steamMuted)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    })
                }

                if (!isHiddenMasked && item.progressMax > 0) {
                    val pWrap = LinearLayout(activity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }
                    val pBar = android.widget.ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
                        max = item.progressMax
                        progress = item.progressCur
                        progressBackgroundTintList = android.content.res.ColorStateList.valueOf(Color.parseColor("#0C1219"))
                        progressTintList = android.content.res.ColorStateList.valueOf(if (item.unlocked) steamGold else steamBlue)
                    }
                    val pTxt = TextView(activity).apply {
                        text = "${item.progressCur} / ${item.progressMax}"
                        setTextColor(if (item.unlocked) steamGold else steamBlue)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                        setTypeface(typeface, android.graphics.Typeface.BOLD)
                    }
                    pWrap.addView(pBar, LinearLayout.LayoutParams(0, dp(activity, 7), 1f).apply {
                        rightMargin = dp(activity, 8)
                    })
                    pWrap.addView(pTxt)
                    col.addView(pWrap, LinearLayout.LayoutParams(
                        android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(activity, 4) })
                }

                if (item.unlocked && item.unlockTime > 0) {
                    col.addView(TextView(activity).apply {
                        text = activity.getString(R.string.ach_unlocked_on, dateFmt.format(Date(item.unlockTime.toLong() * 1000L)))
                        setTextColor(Color.parseColor("#7FA8C9"))
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                    })
                }

                row.addView(col, LinearLayout.LayoutParams(0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                if (item.hidden && !item.unlocked) {
                    row.setOnClickListener {
                        if (revealed.contains(item.apiName)) revealed.remove(item.apiName)
                        else revealed.add(item.apiName)
                        renderList()
                    }
                }
                listCol.addView(row, LinearLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(activity, 6) })
            }
        }

        fun reloadFromCache() {
            currentList = SteamClientService.getAchievementsList(activity)
            renderList()
        }

        fun triggerLiveRefresh() {
            if (!SteamSessionStore.isLoggedIn(activity)) return
            syncBtn.text = "…"
            syncBtn.isEnabled = false
            scope.launch {
                withContext(Dispatchers.IO) {
                    runCatching { SteamClientService.requestAndMergeUserStats(activity.applicationContext) }
                }
                if (!activity.isFinishing) {
                    syncBtn.text = "↻ " + activity.getString(R.string.ach_btn_refresh)
                    syncBtn.isEnabled = true
                    reloadFromCache()
                    onChanged?.run()
                }
            }
        }

        tabAll.setOnClickListener { filterMode = 0; renderList() }
        tabUnl.setOnClickListener { filterMode = 1; renderList() }
        tabLock.setOnClickListener { filterMode = 2; renderList() }
        syncBtn.setOnClickListener { triggerLiveRefresh() }

        reloadFromCache()
        if (currentList.isEmpty() && session.isValid) {
            triggerLiveRefresh()
        }

        AlertDialog.Builder(activity)
            .setView(root)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun dp(activity: Activity, v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), activity.resources.displayMetrics).toInt()
}
