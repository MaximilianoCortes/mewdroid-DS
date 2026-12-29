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
    fun buildAchievementsPageView(
        activity: Activity,
        displayFont: android.graphics.Typeface?,
        strongFont: android.graphics.Typeface?,
        bodyFont: android.graphics.Typeface?,
        onSummaryChanged: Runnable?,
        onReloadPage: Runnable?
    ): android.view.View {
        // Native Mewgenics sketchbook paper, thick charcoal ink, antique brass & moss green palette
        // Matches Launcher.java's matte off-white torn sheet (#ECEBE6) and Mewgenics' hand-inked icons
        val mewInk = Color.parseColor("#1A1614")
        val mewSmoke = Color.parseColor("#564B40")
        val mewPencil = Color.parseColor("#786E64")
        val mewPaperHi = Color.parseColor("#FAF8F2")
        val mewKraft = Color.parseColor("#E4E0D7")
        val mewHiddenBg = Color.parseColor("#DFDBD2")
        val mewRecessed = Color.parseColor("#D6D1C5")
        val mewBorder = Color.parseColor("#BFB7A8")
        val mewBrass = Color.parseColor("#E5B84B")
        val mewBrassDark = Color.parseColor("#C6962C")
        val mewBrassInk = Color.parseColor("#8D6210")
        val mewBrassWash = Color.parseColor("#F3E7C6")
        val mewMoss = Color.parseColor("#4F7B55")
        val mewMossLight = Color.parseColor("#6E9D74")
        val mewMossInk = Color.parseColor("#3A6140")

        fun roundedBg(fill: Int, stroke: Int, radiusDp: Int = 10, strokeDp: Int = 1, dashed: Boolean = false): android.graphics.drawable.GradientDrawable =
            android.graphics.drawable.GradientDrawable().apply {
                setColor(fill)
                cornerRadius = dp(activity, radiusDp).toFloat()
                val sw = dp(activity, strokeDp).coerceAtLeast(2)
                if (dashed) setStroke(sw, stroke, dp(activity, 5).toFloat(), dp(activity, 4).toFloat())
                else setStroke(sw, stroke)
            }

        fun focusableBg(normal: android.graphics.drawable.Drawable, focused: android.graphics.drawable.Drawable): android.graphics.drawable.StateListDrawable =
            android.graphics.drawable.StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_pressed), focused)
                addState(intArrayOf(android.R.attr.state_focused), focused)
                addState(intArrayOf(), normal)
            }

        fun makeRoundedBar(heightDp: Int): Pair<android.widget.FrameLayout, android.view.View> {
            val track = android.widget.FrameLayout(activity).apply {
                background = roundedBg(mewRecessed, mewInk, heightDp, 1)
                clipToOutline = true
                outlineProvider = object : android.view.ViewOutlineProvider() {
                    override fun getOutline(v: android.view.View, o: android.graphics.Outline) {
                        o.setRoundRect(0, 0, v.width, v.height, dp(activity, heightDp).toFloat())
                    }
                }
            }
            val fill = android.view.View(activity)
            track.addView(fill, android.widget.FrameLayout.LayoutParams(0, android.view.ViewGroup.LayoutParams.MATCH_PARENT))
            return track to fill
        }

        fun setBarFill(track: android.widget.FrameLayout, fill: android.view.View, fraction: Float, gold: Boolean) {
            val f = fraction.coerceIn(0f, 1f)
            fill.background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT,
                if (gold) intArrayOf(mewBrassDark, mewBrass)
                else intArrayOf(mewMoss, mewMossLight)
            ).apply { cornerRadius = dp(activity, 8).toFloat() }
            val applyWidth = {
                val w = track.width
                val target = if (w > 0) (w * f).toInt() else 0
                val lp = fill.layoutParams
                if (lp.width != target) {
                    lp.width = target
                    fill.layoutParams = lp
                }
            }
            if (track.width > 0) applyWidth() else track.post { applyWidth() }
        }

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(activity, 8), dp(activity, 2), dp(activity, 8), dp(activity, 14))
        }

        val session = SteamSessionStore.load(activity)
        val cachedInitial = SteamClientService.getAchievementsList(activity)

        // Signed-out empty state card styled natively on the Mewgenics sketchbook sheet
        if (!session.isValid && cachedInitial.isEmpty()) {
            val card = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                background = roundedBg(mewPaperHi, mewInk, 12, 2)
                setPadding(dp(activity, 20), dp(activity, 24), dp(activity, 20), dp(activity, 22))
            }
            val badgeWrap = android.widget.FrameLayout(activity).apply {
                background = roundedBg(mewBrassWash, mewBrassDark, 12, 2)
                val p = dp(activity, 12)
                setPadding(p, p, p, p)
            }
            badgeWrap.addView(ImageView(activity).apply {
                setImageResource(R.drawable.ic_steam_trophy)
                setColorFilter(mewBrassInk)
                scaleType = ImageView.ScaleType.FIT_CENTER
            }, android.widget.FrameLayout.LayoutParams(dp(activity, 34), dp(activity, 34)))
            card.addView(badgeWrap)

            card.addView(TextView(activity).apply {
                text = activity.getString(R.string.ach_screen_title)
                typeface = displayFont ?: strongFont
                setTextColor(mewInk)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                gravity = Gravity.CENTER
            }, LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(activity, 12) })

            card.addView(TextView(activity).apply {
                text = activity.getString(R.string.ach_need_login_msg)
                typeface = bodyFont
                setTextColor(mewSmoke)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                gravity = Gravity.CENTER
            }, LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(activity, 6); bottomMargin = dp(activity, 16) })

            val signBtn = TextView(activity).apply {
                text = activity.getString(R.string.steam_btn_sign_in)
                typeface = strongFont
                setTextColor(mewInk)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                gravity = Gravity.CENTER
                isFocusable = true
                setPadding(dp(activity, 22), dp(activity, 11), dp(activity, 22), dp(activity, 11))
                background = focusableBg(
                    roundedBg(mewBrass, mewInk, 10, 2),
                    roundedBg(mewInk, mewBrass, 10, 2)
                )
                setOnClickListener {
                    openAccountDialog(activity) {
                        onSummaryChanged?.run()
                        onReloadPage?.run()
                    }
                }
            }
            card.addView(signBtn)
            root.addView(card, LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(activity, 6) })
            return root
        }

        // ---- Hero Completion Card (Warm Mewgenics cardstock with hand-inked outline) ----
        val hero = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(mewPaperHi, mewInk, 12, 2)
            setPadding(dp(activity, 15), dp(activity, 13), dp(activity, 15), dp(activity, 13))
        }

        val heroTop = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val heroLeft = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val heroUser = TextView(activity).apply {
            text = if (session.isValid) session.personaName.ifBlank { session.accountName }
            else activity.getString(R.string.ach_screen_title)
            typeface = strongFont
            setTextColor(mewInk)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.5f)
        }
        val heroSub = TextView(activity).apply {
            typeface = bodyFont
            setTextColor(mewSmoke)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
        }
        heroLeft.addView(heroUser)
        heroLeft.addView(heroSub)
        heroTop.addView(heroLeft, LinearLayout.LayoutParams(0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val heroPct = TextView(activity).apply {
            typeface = displayFont ?: strongFont
            setTextColor(mewInk)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 21f)
            setPadding(dp(activity, 8), 0, dp(activity, 10), 0)
        }
        heroTop.addView(heroPct)

        val syncBtn = TextView(activity).apply {
            text = "↻ " + activity.getString(R.string.ach_btn_refresh)
            typeface = strongFont
            setTextColor(mewPaperHi)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            gravity = Gravity.CENTER
            isFocusable = true
            setPadding(dp(activity, 12), dp(activity, 7), dp(activity, 12), dp(activity, 7))
            background = focusableBg(
                roundedBg(mewInk, mewInk, 9, 1),
                roundedBg(mewBrass, mewInk, 9, 2)
            )
            visibility = if (session.isValid) android.view.View.VISIBLE else android.view.View.GONE
        }
        heroTop.addView(syncBtn)
        hero.addView(heroTop)

        val (overallTrack, overallFill) = makeRoundedBar(11)
        hero.addView(overallTrack, LinearLayout.LayoutParams(
            android.view.ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 11)
        ).apply { topMargin = dp(activity, 10) })
        root.addView(hero, LinearLayout.LayoutParams(
            android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(activity, 10) })

        // ---- 3 Spacious Filter Tabs (Active = Mewgenics Ink, Inactive = Kraft Paper) ----
        var filterMode = 0 // 0=all, 1=unlocked, 2=locked
        var sortMode = 0   // 0=default Steam, 1=progress, 2=recent
        val revealed = HashSet<String>()
        val dateFmt = SimpleDateFormat("dd MMM yyyy", Locale.getDefault())

        fun makeTabBtn(): TextView = TextView(activity).apply {
            typeface = strongFont
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(dp(activity, 8), dp(activity, 9), dp(activity, 8), dp(activity, 9))
            minHeight = dp(activity, 40)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            isFocusable = true
        }
        val tabAll = makeTabBtn()
        val tabUnl = makeTabBtn()
        val tabLock = makeTabBtn()

        val filterRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val tabLp = LinearLayout.LayoutParams(0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            rightMargin = dp(activity, 6)
        }
        filterRow.addView(tabAll, tabLp)
        filterRow.addView(tabUnl, LinearLayout.LayoutParams(tabLp))
        filterRow.addView(tabLock, LinearLayout.LayoutParams(0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(filterRow, LinearLayout.LayoutParams(
            android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(activity, 8) })

        // ---- Compact Sort Bar (Active = Antique Brass, Inactive = Light Sketchbook Pill) ----
        fun makeSortChip(label: String): TextView = TextView(activity).apply {
            text = label
            typeface = strongFont
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dp(activity, 12), dp(activity, 5), dp(activity, 12), dp(activity, 5))
            isFocusable = true
        }
        val sortRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        sortRow.addView(TextView(activity).apply {
            text = activity.getString(R.string.ach_sort_label)
            typeface = strongFont
            setTextColor(mewSmoke)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
        }, LinearLayout.LayoutParams(
            android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { rightMargin = dp(activity, 8) })

        val sortDefault = makeSortChip(activity.getString(R.string.ach_sort_default))
        val sortProgress = makeSortChip(activity.getString(R.string.ach_sort_progress))
        val sortRecent = makeSortChip(activity.getString(R.string.ach_sort_recent))
        val chipLp = LinearLayout.LayoutParams(
            android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { rightMargin = dp(activity, 6) }
        sortRow.addView(sortDefault, chipLp)
        sortRow.addView(sortProgress, LinearLayout.LayoutParams(chipLp))
        sortRow.addView(sortRecent)
        root.addView(sortRow, LinearLayout.LayoutParams(
            android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(activity, 9) })

        val listCol = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        root.addView(listCol, LinearLayout.LayoutParams(
            android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        var currentList: List<SteamAchievementEntry> = cachedInitial

        fun renderList() {
            val total = currentList.size
            val unlocked = currentList.count { it.unlocked }
            val locked = total - unlocked
            val pct = if (total > 0) (unlocked * 100) / total else 0
            val perfect = total > 0 && unlocked == total
            val inProgress = currentList.count { !it.unlocked && it.progressMax > 0 && it.progressCur > 0 }

            heroPct.text = if (total > 0) "$pct%" else "—"
            heroPct.setTextColor(if (perfect) mewBrassInk else mewMossInk)
            setBarFill(overallTrack, overallFill, if (total > 0) unlocked.toFloat() / total.toFloat() else 0f, perfect)
            heroSub.text = when {
                perfect -> "★ ${activity.getString(R.string.ach_perfect_game)} · $unlocked / $total"
                total > 0 && inProgress > 0 -> "$unlocked / $total · ${activity.getString(R.string.ach_in_progress_count, inProgress)}"
                total > 0 -> "$unlocked / $total"
                else -> activity.getString(R.string.ach_empty_hint)
            }
            heroSub.setTextColor(if (perfect) mewBrassInk else mewSmoke)

            tabAll.text = "${activity.getString(R.string.ach_filter_all)} ($total)"
            tabUnl.text = "${activity.getString(R.string.ach_filter_unlocked)} ($unlocked)"
            tabLock.text = "${activity.getString(R.string.ach_filter_locked)} ($locked)"
            listOf(tabAll, tabUnl, tabLock).forEachIndexed { idx, tv ->
                val active = idx == filterMode
                tv.setTextColor(if (active) mewPaperHi else Color.parseColor("#3E362F"))
                tv.background = focusableBg(
                    roundedBg(if (active) mewInk else mewKraft, if (active) mewInk else mewBorder, 10, if (active) 2 else 1),
                    roundedBg(if (active) Color.parseColor("#352E28") else mewBrassWash, mewInk, 10, 2)
                )
            }
            listOf(sortDefault, sortProgress, sortRecent).forEachIndexed { idx, tv ->
                val active = idx == sortMode
                tv.setTextColor(if (active) mewInk else mewSmoke)
                tv.background = focusableBg(
                    roundedBg(if (active) mewBrass else mewPaperHi, if (active) mewInk else mewBorder, 16, 1),
                    roundedBg(mewBrassWash, mewInk, 16, 2)
                )
            }

            listCol.removeAllViews()
            val filtered = when (filterMode) {
                1 -> currentList.filter { it.unlocked }
                2 -> currentList.filter { !it.unlocked }
                else -> currentList
            }
            val shown = when (sortMode) {
                1 -> filtered.sortedWith(
                    compareByDescending<SteamAchievementEntry> {
                        if (!it.unlocked && it.progressMax > 0) (it.progressCur * 1000) / it.progressMax else -1
                    }.thenByDescending { it.progressMax > 0 }.thenBy { it.unlocked }.thenBy { it.displayName.lowercase(Locale.ROOT) }
                )
                2 -> filtered.sortedWith(
                    compareByDescending<SteamAchievementEntry> { it.unlocked }
                        .thenByDescending { it.unlockTime }
                        .thenBy { it.displayName.lowercase(Locale.ROOT) }
                )
                else -> filtered
            }

            if (shown.isEmpty()) {
                listCol.addView(TextView(activity).apply {
                    text = activity.getString(if (total == 0) R.string.ach_empty_hint else R.string.ach_filter_empty)
                    typeface = bodyFont
                    setTextColor(mewSmoke)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                    gravity = Gravity.CENTER
                    background = roundedBg(mewKraft, mewBorder, 10, 1)
                    setPadding(dp(activity, 16), dp(activity, 20), dp(activity, 16), dp(activity, 20))
                })
                return
            }

            for (item in shown) {
                val isHiddenMasked = item.hidden && !item.unlocked && !revealed.contains(item.apiName)
                val row = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = focusableBg(
                        roundedBg(
                            when {
                                item.unlocked -> mewPaperHi
                                isHiddenMasked -> mewHiddenBg
                                else -> mewKraft
                            },
                            when {
                                item.unlocked -> mewBrassDark
                                isHiddenMasked -> Color.parseColor("#9C9486")
                                else -> mewBorder
                            },
                            11,
                            if (item.unlocked) 2 else 1,
                            dashed = isHiddenMasked
                        ),
                        roundedBg(mewBrassWash, mewInk, 11, 2)
                    )
                    setPadding(dp(activity, 11), dp(activity, 10), dp(activity, 13), dp(activity, 10))
                    isFocusable = item.hidden && !item.unlocked
                }

                // Official Steam Achievement Artwork Badge (54dp framed in brass or kraft)
                val iconWrap = android.widget.FrameLayout(activity).apply {
                    background = roundedBg(
                        if (item.unlocked) mewBrassWash else mewRecessed,
                        if (item.unlocked) mewBrassDark else Color.parseColor("#ACA496"),
                        9,
                        if (item.unlocked) 2 else 1
                    )
                    val bp = dp(activity, 2)
                    setPadding(bp, bp, bp, bp)
                }
                val iconView = ImageView(activity).apply {
                    outlineProvider = object : android.view.ViewOutlineProvider() {
                        override fun getOutline(v: android.view.View, o: android.graphics.Outline) {
                            o.setRoundRect(0, 0, v.width, v.height, dp(activity, 7).toFloat())
                        }
                    }
                    clipToOutline = true
                }
                val iconKey = if (isHiddenMasked) "" else {
                    if (item.unlocked) item.icon else item.iconGray.ifEmpty { item.icon }
                }
                val cachedBmp = if (iconKey.isNotEmpty()) SteamIconCache.getCachedBitmap(activity, iconKey) else null
                if (cachedBmp != null) {
                    iconView.scaleType = ImageView.ScaleType.CENTER_CROP
                    iconView.setImageBitmap(cachedBmp)
                    if (!item.unlocked && item.iconGray.isEmpty()) iconView.alpha = 0.55f
                } else {
                    val fp = dp(activity, 10)
                    iconView.setPadding(fp, fp, fp, fp)
                    iconView.scaleType = ImageView.ScaleType.FIT_CENTER
                    iconView.setImageResource(
                        when {
                            item.unlocked -> R.drawable.ic_steam_trophy
                            isHiddenMasked -> R.drawable.ic_steam_hidden
                            else -> R.drawable.ic_steam_lock
                        }
                    )
                    iconView.setColorFilter(
                        when {
                            item.unlocked -> mewBrassInk
                            isHiddenMasked -> mewPencil
                            else -> mewSmoke
                        }
                    )
                    if (iconKey.isNotEmpty()) {
                        iconView.tag = iconKey
                        SteamIconCache.loadBitmapAsync(activity, iconKey) { bmp ->
                            if (bmp != null && !activity.isFinishing && iconView.tag == iconKey) {
                                iconView.clearColorFilter()
                                iconView.setPadding(0, 0, 0, 0)
                                iconView.scaleType = ImageView.ScaleType.CENTER_CROP
                                iconView.setImageBitmap(bmp)
                                if (!item.unlocked && item.iconGray.isEmpty()) iconView.alpha = 0.55f
                            }
                        }
                    }
                }
                iconWrap.addView(iconView, android.widget.FrameLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT
                ))
                row.addView(iconWrap, LinearLayout.LayoutParams(dp(activity, 54), dp(activity, 54)).apply {
                    rightMargin = dp(activity, 12)
                })

                val col = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
                col.addView(TextView(activity).apply {
                    text = if (isHiddenMasked) activity.getString(R.string.ach_hidden_title) else item.displayName
                    typeface = strongFont
                    setTextColor(if (item.unlocked) mewInk else Color.parseColor("#3B342E"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                })

                val descStr = if (isHiddenMasked) activity.getString(R.string.ach_hidden_tap) else item.description
                if (descStr.isNotEmpty()) {
                    col.addView(TextView(activity).apply {
                        text = descStr
                        typeface = bodyFont
                        setTextColor(if (isHiddenMasked) mewPencil else mewSmoke)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f)
                    }, LinearLayout.LayoutParams(
                        android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(activity, 2) })
                }

                if (!isHiddenMasked && item.progressMax > 0) {
                    val pWrap = LinearLayout(activity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }
                    val (pTrack, pFill) = makeRoundedBar(8)
                    setBarFill(pTrack, pFill, item.progressCur.toFloat() / item.progressMax.toFloat(), item.unlocked)
                    val pTxt = TextView(activity).apply {
                        text = "${item.progressCur} / ${item.progressMax}"
                        typeface = strongFont
                        setTextColor(if (item.unlocked) mewBrassInk else mewMossInk)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                    }
                    pWrap.addView(pTrack, LinearLayout.LayoutParams(0, dp(activity, 8), 1f).apply {
                        rightMargin = dp(activity, 9)
                    })
                    pWrap.addView(pTxt)
                    col.addView(pWrap, LinearLayout.LayoutParams(
                        android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(activity, 6) })
                }

                if (item.unlocked && item.unlockTime > 0) {
                    col.addView(TextView(activity).apply {
                        text = activity.getString(R.string.ach_unlocked_on, dateFmt.format(Date(item.unlockTime.toLong() * 1000L)))
                        typeface = strongFont
                        setTextColor(mewMossInk)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                    }, LinearLayout.LayoutParams(
                        android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(activity, 3) })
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
                ).apply { bottomMargin = dp(activity, 7) })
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
                    onSummaryChanged?.run()
                }
            }
        }

        tabAll.setOnClickListener { filterMode = 0; renderList() }
        tabUnl.setOnClickListener { filterMode = 1; renderList() }
        tabLock.setOnClickListener { filterMode = 2; renderList() }
        sortDefault.setOnClickListener { sortMode = 0; renderList() }
        sortProgress.setOnClickListener { sortMode = 1; renderList() }
        sortRecent.setOnClickListener { sortMode = 2; renderList() }
        syncBtn.setOnClickListener { triggerLiveRefresh() }

        renderList()
        if (currentList.isEmpty() && session.isValid) {
            triggerLiveRefresh()
        }
        return root
    }

    private fun dp(activity: Activity, v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), activity.resources.displayMetrics).toInt()
}
