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
        val betaLock = if (GameProfile.isBetaOrCustomBuild(activity)) {
            " · " + activity.getString(R.string.steam_beta_cloud_locked)
        } else ""
        val cloud = if (s.lastCloudSyncMs > 0L) {
            val fmt = SimpleDateFormat("dd.MM HH:mm", Locale.getDefault())
            " · Cloud ${fmt.format(Date(s.lastCloudSyncMs))}"
        } else ""
        return "$name (${s.steamId64})$cloud$betaLock"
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
     * Runs a quick pre-launch Steam Cloud pull if logged in and auto-cloud is enabled,
     * then invokes [onReady] on the UI thread even if offline.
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
            val res = withContext(Dispatchers.IO) {
                SteamCloudManager.pullSaves(activity.applicationContext)
            }
            onStatus(res.summary)
            onReady.run()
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
        val isBeta = GameProfile.isBetaOrCustomBuild(activity)
        val msg = StringBuilder()
            .append(session.personaName.ifBlank { session.accountName })
            .append(" (").append(session.accountName).append(")\n")
            .append("SteamID64: ").append(session.steamId64).append("\n")
            .append(activity.getString(R.string.steam_auto_cloud_state,
                if (session.autoCloudEnabled) "ON" else "OFF"))
        if (session.lastCloudSummary.isNotEmpty()) {
            msg.append("\n").append(session.lastCloudSummary)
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
        val progress = AlertDialog.Builder(activity)
            .setTitle(R.string.steam_dialog_title)
            .setMessage(R.string.steam_cloud_syncing)
            .setCancelable(false)
            .show()

        scope.launch {
            val res = withContext(Dispatchers.IO) {
                SteamCloudManager.syncBidirectional(activity.applicationContext)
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

    private fun dp(activity: Activity, v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), activity.resources.displayMetrics).toInt()
}
