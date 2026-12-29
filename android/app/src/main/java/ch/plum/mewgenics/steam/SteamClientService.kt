package ch.plum.mewgenics.steam

import android.content.Context
import android.os.Build
import android.util.Log
import `in`.dragonbra.javasteam.base.ClientMsgProtobuf
import `in`.dragonbra.javasteam.base.IPacketMsg
import `in`.dragonbra.javasteam.enums.EMsg
import `in`.dragonbra.javasteam.enums.EOSType
import `in`.dragonbra.javasteam.enums.EResult
import `in`.dragonbra.javasteam.protobufs.steamclient.SteammessagesAuthSteamclient.EAuthTokenPlatformType
import `in`.dragonbra.javasteam.protobufs.steamclient.SteammessagesClientserver
import `in`.dragonbra.javasteam.protobufs.steamclient.SteammessagesClientserverUserstats
import `in`.dragonbra.javasteam.rpc.service.Cloud
import `in`.dragonbra.javasteam.steam.authentication.AuthSessionDetails
import `in`.dragonbra.javasteam.steam.authentication.IAuthenticator
import `in`.dragonbra.javasteam.steam.authentication.IChallengeUrlChanged
import `in`.dragonbra.javasteam.steam.handlers.ClientMsgHandler
import `in`.dragonbra.javasteam.steam.handlers.steamfriends.SteamFriends
import `in`.dragonbra.javasteam.steam.handlers.steamunifiedmessages.SteamUnifiedMessages
import `in`.dragonbra.javasteam.steam.handlers.steamuser.LogOnDetails
import `in`.dragonbra.javasteam.steam.handlers.steamuser.SteamUser
import `in`.dragonbra.javasteam.steam.handlers.steamuser.callback.LoggedOnCallback
import `in`.dragonbra.javasteam.steam.handlers.steamuserstats.SteamUserStats
import `in`.dragonbra.javasteam.steam.steamclient.SteamClient
import `in`.dragonbra.javasteam.steam.steamclient.callbackmgr.CallbackManager
import `in`.dragonbra.javasteam.steam.steamclient.callbacks.ConnectedCallback
import `in`.dragonbra.javasteam.steam.steamclient.callbacks.DisconnectedCallback
import `in`.dragonbra.javasteam.types.SteamID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.io.Closeable
import java.security.Security
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

data class SteamAuthResult(
    val ok: Boolean,
    val message: String,
    val session: SteamSession? = null
)

data class SteamAchievementEntry(
    val apiName: String,
    val displayName: String,
    val description: String,
    val unlocked: Boolean,
    val unlockTime: Int,
    val hidden: Boolean,
    val progressCur: Int,
    val progressMax: Int,
    val icon: String,
    val iconGray: String
)

/**
 * Manages the JavaSteam CM3 connection, interactive & token-based authentication,
 * `CMsgClientGamesPlayed` presence (AppID 686060), schema-validated achievement bitmask merging,
 * and offline SQLite stat/achievement queue flushing.
 *
 * Strictly executes all network & crypto I/O on [Dispatchers.IO] — never blocks the UI or SDL thread.
 */
object SteamClientService {
    private const val TAG = "MewSteam"

    private data class StoreUserStatsReply(
        val eresult: EResult,
        val crcStats: Int,
        val statsOutOfDate: Boolean,
        val failedValidationCount: Int
    )

    /**
     * JavaSteam's built-in `SteamUserStats` handler does not listen for `ClientStoreUserStatsResponse`
     * or `ClientStatsUpdated`. Registering this lightweight handler lets us await server confirmation,
     * track the updated `crc_stats` across multiple unlocks in a session, and retry on `stats_out_of_date`.
     */
    private class StoreUserStatsHandler : ClientMsgHandler() {
        override fun handleMsg(packetMsg: IPacketMsg) {
            when (packetMsg.msgType) {
                EMsg.ClientStoreUserStatsResponse -> {
                    try {
                        val msg = ClientMsgProtobuf<SteammessagesClientserverUserstats.CMsgClientStoreUserStatsResponse.Builder>(
                            SteammessagesClientserverUserstats.CMsgClientStoreUserStatsResponse::class.java,
                            packetMsg
                        )
                        val body = msg.body
                        if (body.gameId == 0L || body.gameId == SteamSessionStore.APP_ID.toLong()) {
                            val res = EResult.from(body.eresult) ?: EResult.Fail
                            if (body.hasCrcStats() || body.crcStats != 0) {
                                lastCrcStats = body.crcStats
                            }
                            Log.i(
                                TAG,
                                "ClientStoreUserStatsResponse: eresult=$res crc=${body.crcStats} outOfDate=${body.statsOutOfDate} failedVal=${body.statsFailedValidationCount}"
                            )
                            storeStatsWaiter?.complete(
                                StoreUserStatsReply(
                                    eresult = res,
                                    crcStats = body.crcStats,
                                    statsOutOfDate = body.statsOutOfDate,
                                    failedValidationCount = body.statsFailedValidationCount
                                )
                            )
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "Error decoding ClientStoreUserStatsResponse: ${e.message}")
                    }
                }
                EMsg.ClientStatsUpdated -> {
                    try {
                        val msg = ClientMsgProtobuf<SteammessagesClientserverUserstats.CMsgClientStatsUpdated.Builder>(
                            SteammessagesClientserverUserstats.CMsgClientStatsUpdated::class.java,
                            packetMsg
                        )
                        val body = msg.body
                        if (body.gameId == SteamSessionStore.APP_ID.toLong()) {
                            if (body.crcStats != 0) {
                                lastCrcStats = body.crcStats
                            }
                            for (st in body.updatedStatsList) {
                                if (schema.achievementsByStatId.containsKey(st.statId)) {
                                    remoteStatMasks[st.statId] = st.statValue
                                } else {
                                    remoteStatValues[st.statId] = st.statValue
                                }
                            }
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "Error decoding ClientStatsUpdated: ${e.message}")
                    }
                }
                else -> Unit
            }
        }
    }

    private val bcReady = AtomicBoolean(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val connectMutex = Mutex()
    private val statsMutex = Mutex()

    @Volatile private var client: SteamClient? = null
    @Volatile private var callbackMgr: CallbackManager? = null
    @Volatile private var pumpJob: Job? = null
    private val subs = mutableListOf<Closeable>()

    @Volatile private var connected = false
    @Volatile private var loggedOn = false
    @Volatile private var playingAnnounced = false
    @Volatile private var currentSteamId: Long = 0L
    @Volatile private var currentPersona: String = ""
    @Volatile private var lastCrcStats: Int = 0
    @Volatile private var schema: SteamStatsSchema = SteamStatsSchema.EMPTY
    private val cellId = AtomicInteger(0)

    // In-memory remote bitmasks keyed by statId (used to merge local unlocks via bitwise OR without wiping prior bits)
    private val remoteStatMasks = LinkedHashMap<Int, Int>()
    private val remoteStatValues = LinkedHashMap<Int, Int>()

    @Volatile private var connectWaiter: CompletableDeferred<Boolean>? = null
    @Volatile private var logonWaiter: CompletableDeferred<LoggedOnCallback>? = null
    @Volatile private var storeStatsWaiter: CompletableDeferred<StoreUserStatsReply>? = null

    private fun ensureBouncyCastle() {
        if (bcReady.compareAndSet(false, true)) {
            try {
                // Android ships a stripped BC provider; register full bcprov-jdk15to18 at highest priority for Steam RSA/AES.
                Security.removeProvider("BC")
                Security.insertProviderAt(BouncyCastleProvider(), 1)
            } catch (e: Exception) {
                Log.w(TAG, "BouncyCastle registration warning: ${e.message}")
            }
        }
    }

    fun isLoggedOn(): Boolean = loggedOn && connected && client != null

    internal fun rawClient(): SteamClient? = if (loggedOn && connected) client else null

    fun currentCellId(): Int = cellId.get()

    fun getCloudService(): Cloud? {
        val c = client ?: return null
        if (!loggedOn) return null
        val unified = c.getHandler(SteamUnifiedMessages::class.java) ?: return null
        return unified.createService(Cloud::class.java)
    }

    private suspend fun ensureConnectedLocked(): Boolean {
        ensureBouncyCastle()
        if (connected && client != null) return true
        teardownLocked()

        val sc = SteamClient()
        sc.addHandler(StoreUserStatsHandler())
        val mgr = CallbackManager(sc)
        client = sc
        callbackMgr = mgr

        val connDef = CompletableDeferred<Boolean>()
        connectWaiter = connDef

        subs += mgr.subscribe(ConnectedCallback::class.java) {
            connected = true
            Log.i(TAG, "Connected to Steam CM3")
            connectWaiter?.complete(true)
        }
        subs += mgr.subscribe(DisconnectedCallback::class.java) { cb ->
            val wasLogged = loggedOn
            connected = false
            loggedOn = false
            playingAnnounced = false
            Log.i(TAG, "Disconnected from Steam CM3 (userInitiated=${cb.isUserInitiated})")
            connectWaiter?.complete(false)
            logonWaiter?.complete(LoggedOnCallback(EResult.NoConnection))
            storeStatsWaiter?.complete(StoreUserStatsReply(EResult.NoConnection, 0, false, 0))
            if (wasLogged) {
                SteamNativeBridge.pushIdentityFromState(currentSteamId, currentPersona, loggedOn = true)
            }
        }
        subs += mgr.subscribe(LoggedOnCallback::class.java) { cb ->
            if (cb.result == EResult.OK) {
                loggedOn = true
                cb.clientSteamID?.let { currentSteamId = it.convertToUInt64() }
                cellId.set(cb.cellID)
                Log.i(TAG, "Logged on to Steam as $currentSteamId (cell=${cb.cellID})")
            } else {
                loggedOn = false
                Log.w(TAG, "Steam LogOn failed: ${cb.result} (${cb.extendedResult})")
            }
            logonWaiter?.complete(cb)
        }

        pumpJob = scope.launch {
            while (isActive && client === sc) {
                try {
                    // 15s wait cuts idle CM3 wakeup overhead 3x while waking immediately on incoming packets.
                    mgr.runWaitCallbacks(15_000L)
                } catch (e: Exception) {
                    if (isActive) Log.w(TAG, "Callback loop exception: ${e.message}")
                    delay(250L)
                }
            }
        }

        sc.connect()
        return try {
            withTimeout(15_000L) { connDef.await() }
        } catch (e: Exception) {
            Log.w(TAG, "Steam CM connect timeout: ${e.message}")
            false
        }
    }

    private fun teardownLocked() {
        connected = false
        loggedOn = false
        playingAnnounced = false
        storeStatsWaiter?.complete(StoreUserStatsReply(EResult.NoConnection, 0, false, 0))
        storeStatsWaiter = null
        pumpJob?.cancel()
        pumpJob = null
        subs.forEach { runCatching { it.close() } }
        subs.clear()
        runCatching { client?.disconnect() }
        client = null
        callbackMgr = null
    }

    /**
     * Silently connects and logs on using the persisted refresh token in [SteamSessionStore].
     */
    suspend fun ensureLoggedIn(ctx: Context): Boolean = withContext(Dispatchers.IO) {
        val session = SteamSessionStore.load(ctx)
        if (!session.isValid) return@withContext false

        connectMutex.withLock {
            if (loggedOn && connected && currentSteamId == session.steamId64) {
                return@withLock true
            }
            if (!ensureConnectedLocked()) return@withLock false
            val sc = client ?: return@withLock false
            val user = sc.getHandler(SteamUser::class.java) ?: return@withLock false

            val def = CompletableDeferred<LoggedOnCallback>()
            logonWaiter = def

            val details = LogOnDetails().apply {
                username = session.accountName
                accessToken = session.refreshToken
                shouldRememberPassword = true
                machineName = "${Build.MANUFACTURER} ${Build.MODEL}"
                clientOSType = EOSType.AndroidUnknown
            }
            user.logOn(details)

            val cb = try {
                withTimeout(20_000L) { def.await() }
            } catch (e: Exception) {
                Log.w(TAG, "Token logon timeout: ${e.message}")
                return@withLock false
            }

            if (cb.result != EResult.OK) {
                Log.w(TAG, "Token logon rejected: ${cb.result}")
                return@withLock false
            }

            val friends = sc.getHandler(SteamFriends::class.java)
            // Brief wait for PersonaName to arrive from friends cache if empty
            var persona = session.personaName
            for (i in 0 until 10) {
                val p: String? = friends?.getPersonaName()
                if (!p.isNullOrBlank() && p != "[unknown]") {
                    persona = p
                    break
                }
                delay(150L)
            }
            currentPersona = persona.ifBlank { session.accountName }
            if (currentSteamId != 0L && (currentSteamId != session.steamId64 || currentPersona != session.personaName)) {
                SteamSessionStore.save(ctx, session.copy(steamId64 = currentSteamId, personaName = currentPersona))
            }
            SteamNativeBridge.pushIdentityFromState(currentSteamId, currentPersona, loggedOn = true)
            true
        }
    }

    /**
     * Interactive Credentials + Steam Guard authentication (device 2FA, email code, or Steam Mobile approval).
     */
    suspend fun loginWithCredentials(
        ctx: Context,
        usernameInput: String,
        passwordInput: String,
        authenticator: IAuthenticator
    ): SteamAuthResult = withContext(Dispatchers.IO) {
        connectMutex.withLock {
            try {
                teardownLocked()
                if (!ensureConnectedLocked()) {
                    return@withLock SteamAuthResult(false, "Could not connect to Steam servers.")
                }
                val sc = client ?: return@withLock SteamAuthResult(false, "Steam client unavailable.")
                val prevGuard = SteamSessionStore.load(ctx).guardData

                val authDetails = AuthSessionDetails().apply {
                    username = usernameInput.trim()
                    password = passwordInput
                    deviceFriendlyName = "MewDroid DS (${Build.MODEL})"
                    platformType = EAuthTokenPlatformType.k_EAuthTokenPlatformType_SteamClient
                    clientOSType = EOSType.AndroidUnknown
                    persistentSession = true
                    if (prevGuard.isNotEmpty()) guardData = prevGuard
                    this.authenticator = authenticator
                }

                val session = sc.authentication.beginAuthSessionViaCredentials(authDetails).get(30, TimeUnit.SECONDS)
                val pollResult = session.pollingWaitForResult().get(180, TimeUnit.SECONDS)

                completeLogOnAndPersistLocked(
                    ctx = ctx,
                    accountName = pollResult.accountName,
                    refreshToken = pollResult.refreshToken,
                    guardData = pollResult.newGuardData ?: prevGuard
                )
            } catch (e: Exception) {
                val msg = e.cause?.message ?: e.message ?: "Authentication failed"
                Log.w(TAG, "Credentials login failed: $msg", e)
                SteamAuthResult(false, msg)
            }
        }
    }

    /**
     * Interactive QR Code authentication via Steam Mobile App.
     */
    suspend fun loginWithQr(
        ctx: Context,
        onChallengeUrl: (String) -> Unit
    ): SteamAuthResult = withContext(Dispatchers.IO) {
        connectMutex.withLock {
            try {
                teardownLocked()
                if (!ensureConnectedLocked()) {
                    return@withLock SteamAuthResult(false, "Could not connect to Steam servers.")
                }
                val sc = client ?: return@withLock SteamAuthResult(false, "Steam client unavailable.")

                val authDetails = AuthSessionDetails().apply {
                    deviceFriendlyName = "MewDroid DS (${Build.MODEL})"
                    platformType = EAuthTokenPlatformType.k_EAuthTokenPlatformType_SteamClient
                    clientOSType = EOSType.AndroidUnknown
                    persistentSession = true
                }

                val qrSession = sc.authentication.beginAuthSessionViaQR(authDetails).get(30, TimeUnit.SECONDS)
                onChallengeUrl(qrSession.challengeUrl)
                qrSession.challengeUrlChanged = IChallengeUrlChanged { changed ->
                    changed?.challengeUrl?.let { onChallengeUrl(it) }
                }

                val pollResult = qrSession.pollingWaitForResult().get(180, TimeUnit.SECONDS)
                completeLogOnAndPersistLocked(
                    ctx = ctx,
                    accountName = pollResult.accountName,
                    refreshToken = pollResult.refreshToken,
                    guardData = pollResult.newGuardData ?: ""
                )
            } catch (e: Exception) {
                val msg = e.cause?.message ?: e.message ?: "QR login cancelled or timed out"
                Log.w(TAG, "QR login failed: $msg", e)
                SteamAuthResult(false, msg)
            }
        }
    }

    private suspend fun completeLogOnAndPersistLocked(
        ctx: Context,
        accountName: String,
        refreshToken: String,
        guardData: String
    ): SteamAuthResult {
        val sc = client ?: return SteamAuthResult(false, "Disconnected before logon.")
        val user = sc.getHandler(SteamUser::class.java) ?: return SteamAuthResult(false, "SteamUser handler missing.")

        val def = CompletableDeferred<LoggedOnCallback>()
        logonWaiter = def

        user.logOn(LogOnDetails().apply {
            username = accountName
            accessToken = refreshToken
            shouldRememberPassword = true
            machineName = "${Build.MANUFACTURER} ${Build.MODEL}"
            clientOSType = EOSType.AndroidUnknown
        })

        val cb = try {
            withTimeout(20_000L) { def.await() }
        } catch (e: Exception) {
            return SteamAuthResult(false, "LogOn timed out.")
        }

        if (cb.result != EResult.OK) {
            return SteamAuthResult(false, "Steam LogOn failed: ${cb.result}")
        }

        val sid = cb.clientSteamID?.convertToUInt64() ?: 0L
        val friends = sc.getHandler(SteamFriends::class.java)
        var persona = accountName
        for (i in 0 until 12) {
            val p: String? = friends?.getPersonaName()
            if (!p.isNullOrBlank() && p != "[unknown]") {
                persona = p
                break
            }
            delay(150L)
        }
        currentSteamId = sid
        currentPersona = persona

        val prev = SteamSessionStore.load(ctx)
        val saved = SteamSession(
            steamId64 = sid,
            accountName = accountName,
            personaName = persona,
            refreshToken = refreshToken,
            guardData = guardData,
            autoCloudEnabled = prev.autoCloudEnabled,
            cloudConflictPolicy = prev.cloudConflictPolicy,
            lastCloudSyncMs = prev.lastCloudSyncMs,
            lastCloudSummary = prev.lastCloudSummary,
            clientId = prev.clientId,
            initialCloudPullSteamId = if (prev.steamId64 == sid) prev.initialCloudPullSteamId else 0L
        )
        SteamSessionStore.save(ctx, saved)
        val appCtx = ctx.applicationContext
        scope.launch { runCatching { requestAndMergeUserStats(appCtx) } }
        return SteamAuthResult(true, "Signed in as $persona ($sid)", saved)
    }

    suspend fun signOut(ctx: Context) = withContext(Dispatchers.IO) {
        connectMutex.withLock {
            runCatching { client?.getHandler(SteamUser::class.java)?.logOff() }
            teardownLocked()
            currentSteamId = 0L
            currentPersona = ""
            remoteStatMasks.clear()
            remoteStatValues.clear()
            SteamSessionStore.clear(ctx)
            SteamSyncDb.get(ctx).clearAll()
        }
    }

    /**
     * Announces `CMsgClientGamesPlayed` for Mewgenics (AppID 686060) so Steam accepts
     * live achievement/stat updates and displays rich in-game presence.
     */
    fun announcePlaying(playing: Boolean) {
        val sc = client ?: return
        if (!loggedOn) return
        try {
            val msg = ClientMsgProtobuf<SteammessagesClientserver.CMsgClientGamesPlayed.Builder>(
                SteammessagesClientserver.CMsgClientGamesPlayed::class.java,
                EMsg.ClientGamesPlayed
            )
            if (playing) {
                msg.body.addGamesPlayed(
                    SteammessagesClientserver.CMsgClientGamesPlayed.GamePlayed.newBuilder()
                        .setGameId(SteamSessionStore.APP_ID.toLong())
                        .build()
                )
            }
            sc.send(msg)
            playingAnnounced = playing
            Log.i(TAG, "Sent CMsgClientGamesPlayed(playing=$playing, appId=${SteamSessionStore.APP_ID})")
        } catch (e: Exception) {
            Log.w(TAG, "Failed sending CMsgClientGamesPlayed: ${e.message}")
        }
    }

    /**
     * Fetches user stats + schema from Steam3 CM, parses `UserGameStatsSchema_686060.bin`,
     * merges any offline queued achievements via bitwise OR (never clobbering existing remote unlocks),
     * populates the C RAM cache, and pushes dirty bitmasks back to Steam.
     */
    suspend fun requestAndMergeUserStats(ctx: Context): Boolean = withContext(Dispatchers.IO) {
        statsMutex.withLock {
            if (!ensureLoggedIn(ctx)) {
                Log.i(TAG, "Offline: serving cached achievements from SQLite.")
                SteamNativeBridge.pushCachedStatsToNative(ctx)
                return@withLock false
            }
            val sc = client ?: return@withLock false
            val userStats = sc.getHandler(SteamUserStats::class.java) ?: return@withLock false
            val sid = currentSteamId
            if (sid == 0L) return@withLock false

            try {
                val cb = userStats.getUserStats(SteamSessionStore.APP_ID, SteamID(sid))
                    .toFuture()
                    .get(20, TimeUnit.SECONDS)

                if (cb.result != EResult.OK) {
                    Log.w(TAG, "GetUserStats returned ${cb.result}")
                    SteamNativeBridge.pushCachedStatsToNative(ctx)
                    return@withLock false
                }

                lastCrcStats = cb.crcStats

                val rawSchema = cb.schema?.toByteArray() ?: ByteArray(0)
                if (rawSchema.isNotEmpty()) {
                    SteamStatsSchema.saveRaw(ctx, rawSchema)
                    schema = SteamStatsSchema.parseBinary(rawSchema)
                } else if (cb.schemaKeyValues != null) {
                    schema = SteamStatsSchema.parseKeyValue(cb.schemaKeyValues)
                } else if (schema.isEmpty) {
                    schema = SteamStatsSchema.loadCached(ctx)
                }

                // 1. Capture authoritative remote bitmasks and stat values
                remoteStatMasks.clear()
                remoteStatValues.clear()
                for (st in cb.stats) {
                    if (schema.achievementsByStatId.containsKey(st.statId)) {
                        remoteStatMasks[st.statId] = st.statValue
                    } else {
                        remoteStatValues[st.statId] = st.statValue
                    }
                }

                // Build unlock-time map per (statId, bitIndex)
                val unlockTimes = HashMap<Long, Int>()
                for (blk in cb.achievementBlocks) {
                    val times = blk.unlockTime
                    for (bit in times.indices) {
                        val t = times[bit]
                        if (t != 0) unlockTimes[(blk.achievementId.toLong() shl 8) or bit.toLong()] = t
                    }
                }

                // 2. Read local offline pending queue
                val db = SteamSyncDb.get(ctx)
                val pendingAchs = db.getPendingAchievements().associateBy { it.apiName }
                val pendingStats = db.getPendingStats().associateBy { it.apiName }

                // 3. Monotonic merge (OR) into C RAM cache + local SQLite cache
                val cachedAchs = mutableListOf<CachedAchievement>()
                for ((apiName, def) in schema.achievementsByName) {
                    val mask = remoteStatMasks[def.statId] ?: 0
                    val remoteUnlocked = ((mask ushr def.bitIndex) and 1) != 0
                    val remoteTime = unlockTimes[(def.statId.toLong() shl 8) or def.bitIndex.toLong()] ?: 0
                    val pending = pendingAchs[apiName]
                    // Never clear an already-unlocked achievement during offline merge!
                    val mergedUnlocked = remoteUnlocked || (pending?.unlocked == true)
                    val mergedTime = if (remoteTime != 0) remoteTime else (pending?.unlockTime ?: 0)

                    cachedAchs += CachedAchievement(
                        apiName = apiName,
                        unlocked = mergedUnlocked,
                        unlockTime = mergedTime,
                        statId = def.statId,
                        bitId = def.bitIndex,
                        displayName = def.displayName,
                        description = def.description,
                        hidden = def.hidden,
                        progressStat = def.progressStat,
                        progressMin = def.progressMin,
                        progressMax = def.progressMax,
                        icon = def.icon,
                        iconGray = def.iconGray
                    )
                    SteamNativeBridge.pushAchievementToNative(apiName, mergedUnlocked, mergedTime)
                }

                val cachedStats = mutableListOf<CachedStat>()
                for ((apiName, def) in schema.statsByName) {
                    val rawVal = remoteStatValues[def.statId]
                    val pending = pendingStats[apiName]
                    val intVal = when {
                        pending != null && !pending.isFloat -> pending.intVal
                        rawVal != null && !def.isFloat -> rawVal
                        else -> def.defaultInt
                    }
                    val floatVal = when {
                        pending != null && pending.isFloat -> pending.floatVal
                        rawVal != null && def.isFloat -> java.lang.Float.intBitsToFloat(rawVal)
                        else -> def.defaultFloat
                    }
                    cachedStats += CachedStat(apiName, def.isFloat, intVal, floatVal, def.statId)
                    if (def.isFloat) SteamNativeBridge.pushStatFloatToNative(apiName, floatVal)
                    else SteamNativeBridge.pushStatIntToNative(apiName, intVal)
                }

                db.replaceCachedAchievements(cachedAchs)
                db.replaceCachedStats(cachedStats)
                val iconsToWarm = ArrayList<String>(cachedAchs.size)
                for (a in cachedAchs) {
                    val ic = if (a.unlocked) a.icon else a.iconGray.ifEmpty { a.icon }
                    if (ic.isNotEmpty()) iconsToWarm += ic
                }
                if (iconsToWarm.isNotEmpty()) {
                    SteamIconCache.prefetchIconsAsync(ctx, iconsToWarm, null)
                }
                SteamNativeBridge.notifyStatsReady(ok = true, steamId64 = sid)

                // 4. Flush any pending offline unlocks/stats immediately
                if (pendingAchs.isNotEmpty() || pendingStats.isNotEmpty()) {
                    flushPendingLocked(ctx)
                }
                true
            } catch (e: Exception) {
                Log.w(TAG, "requestAndMergeUserStats failed: ${e.message}")
                SteamNativeBridge.pushCachedStatsToNative(ctx)
                false
            }
        }
    }

    /**
     * Looks up a localized display title and description for an achievement API name from the
     * live schema, cached schema file, or SQLite cache, with a clean humanized fallback.
     */
    fun getAchievementMeta(ctx: Context, apiName: String): Pair<String, String> {
        val live = schema.achievementsByName[apiName]
        if (live != null) return live.displayName.ifBlank { prettyAchName(apiName) } to live.description
        if (schema.isEmpty) {
            val loaded = SteamStatsSchema.loadCached(ctx)
            if (!loaded.isEmpty) {
                schema = loaded
                loaded.achievementsByName[apiName]?.let { def ->
                    return def.displayName.ifBlank { prettyAchName(apiName) } to def.description
                }
            }
        }
        val cached = runCatching { SteamSyncDb.get(ctx).getCachedAchievement(apiName) }.getOrNull()
        if (cached != null && cached.displayName.isNotBlank()) {
            return cached.displayName to cached.description
        }
        return prettyAchName(apiName) to ""
    }

    /**
     * Returns `(unlockedCount, totalCount)` from the local SQLite cache merged with pending unlocks.
     */
    fun achievementCounts(ctx: Context): Pair<Int, Int> {
        return try {
            val db = SteamSyncDb.get(ctx)
            val cached = db.getCachedAchievements()
            if (cached.isEmpty()) return 0 to 0
            val pendingUnlocked = db.getPendingAchievements().filter { it.unlocked }.mapTo(HashSet()) { it.apiName }
            var unlocked = 0
            for (a in cached) {
                if (a.unlocked || pendingUnlocked.contains(a.apiName)) unlocked++
            }
            unlocked to cached.size
        } catch (_: Exception) {
            0 to 0
        }
    }

    /**
     * Returns the full official Steam achievement catalog (unlocked + locked + hidden) enriched with
     * localized titles/descriptions from `UserGameStatsSchema_686060.bin` and official Steam stat
     * progress bars (`progressCur / progressMax`), ordered naturally like Steam:
     * unlocked (most recent first) -> locked with progress -> locked visible -> locked hidden.
     */
    @JvmStatic
    fun getAchievementsList(ctx: Context): List<SteamAchievementEntry> {
        return try {
            val db = SteamSyncDb.get(ctx)
            val cached = db.getCachedAchievements()
            val pendingAchs = db.getPendingAchievements().associateBy { it.apiName }
            val cachedStats = db.getCachedStats().associateBy { it.apiName }
            val pendingStats = db.getPendingStats().associateBy { it.apiName }

            // Load schema in current locale so upgrades from DB v2 and language switches stay localized & complete
            val activeSchema = if (!schema.isEmpty) schema else SteamStatsSchema.loadCached(ctx).also {
                if (!it.isEmpty) schema = it
            }

            fun resolveStatVal(statName: String): Int {
                if (statName.isEmpty()) return 0
                pendingStats[statName]?.let { return if (it.isFloat) it.floatVal.toInt() else it.intVal }
                cachedStats[statName]?.let { return if (it.isFloat) it.floatVal.toInt() else it.intVal }
                return 0
            }

            val byApi = LinkedHashMap<String, SteamAchievementEntry>()
            for (a in cached) {
                val def = activeSchema.achievementsByName[a.apiName]
                val pend = pendingAchs[a.apiName]
                val isUnlocked = a.unlocked || (pend?.unlocked == true)
                val uTime = if (a.unlockTime != 0) a.unlockTime else (pend?.unlockTime ?: 0)
                val pStat = a.progressStat.ifEmpty { def?.progressStat ?: "" }
                val pMax = if (a.progressMax > 0) a.progressMax else (def?.progressMax ?: 0)
                val pCur = if (pStat.isNotEmpty() && pMax > 0) {
                    val raw = resolveStatVal(pStat)
                    if (isUnlocked) pMax else raw.coerceIn(0, pMax)
                } else 0
                val title = (def?.displayName?.takeIf { it.isNotBlank() }
                    ?: a.displayName.takeIf { it.isNotBlank() }
                    ?: prettyAchName(a.apiName))
                val desc = def?.description?.takeIf { it.isNotBlank() } ?: a.description
                byApi[a.apiName] = SteamAchievementEntry(
                    apiName = a.apiName,
                    displayName = title,
                    description = desc,
                    unlocked = isUnlocked,
                    unlockTime = uTime,
                    hidden = a.hidden || (def?.hidden == true),
                    progressCur = pCur,
                    progressMax = pMax,
                    icon = a.icon.ifEmpty { def?.icon ?: "" },
                    iconGray = a.iconGray.ifEmpty { def?.iconGray ?: "" }
                )
            }
            // Include schema entries if DB was empty (e.g. schema file already on disk)
            if (byApi.isEmpty() && !activeSchema.isEmpty) {
                for ((apiName, def) in activeSchema.achievementsByName) {
                    val pend = pendingAchs[apiName]
                    val isUnlocked = pend?.unlocked == true
                    val pCur = if (def.progressStat.isNotEmpty() && def.progressMax > 0) {
                        if (isUnlocked) def.progressMax else resolveStatVal(def.progressStat).coerceIn(0, def.progressMax)
                    } else 0
                    byApi[apiName] = SteamAchievementEntry(
                        apiName = apiName,
                        displayName = def.displayName.ifBlank { prettyAchName(apiName) },
                        description = def.description,
                        unlocked = isUnlocked,
                        unlockTime = pend?.unlockTime ?: 0,
                        hidden = def.hidden,
                        progressCur = pCur,
                        progressMax = def.progressMax,
                        icon = def.icon,
                        iconGray = def.iconGray
                    )
                }
            }

            byApi.values.sortedWith(
                compareBy<SteamAchievementEntry>(
                    {
                        when {
                            it.unlocked -> 0
                            !it.hidden && it.progressMax > 0 && it.progressCur > 0 -> 1
                            !it.hidden -> 2
                            else -> 3
                        }
                    },
                    { if (it.unlocked) -it.unlockTime else 0 },
                    {
                        if (!it.unlocked && it.progressMax > 0) -(it.progressCur * 1000 / it.progressMax) else 0
                    },
                    { it.displayName.lowercase(java.util.Locale.ROOT) }
                )
            )
        } catch (e: Exception) {
            Log.w(TAG, "getAchievementsList failed: ${e.message}")
            emptyList()
        }
    }

    @JvmStatic
    fun getAchievementIcon(ctx: Context, apiName: String): String {
        val activeSchema = if (!schema.isEmpty) schema else SteamStatsSchema.loadCached(ctx).also {
            if (!it.isEmpty) schema = it
        }
        activeSchema.achievementsByName[apiName]?.icon?.takeIf { it.isNotBlank() }?.let { return it }
        return runCatching { SteamSyncDb.get(ctx).getCachedAchievement(apiName)?.icon ?: "" }.getOrDefault("")
    }

    private fun prettyAchName(apiName: String): String =
        apiName.removePrefix("ACH_").removePrefix("ACHIEVEMENT_")
            .replace('_', ' ')
            .trim()
            .lowercase(java.util.Locale.ROOT)
            .split(' ')
            .filter { it.isNotEmpty() }
            .joinToString(" ") { w -> w.replaceFirstChar { it.uppercaseChar() } }
            .ifEmpty { apiName }

    /**
     * Merges pending achievements & stats from SQLite with the last known remote bitmasks
     * (bitwise OR for unlocks, filtering out unknown Beta achievements), sends
     * `CMsgClientStoreUserStats2` over Steam3 CM, and awaits `CMsgClientStoreUserStatsResponse`.
     */
    suspend fun flushPendingStats(ctx: Context): Boolean = withContext(Dispatchers.IO) {
        statsMutex.withLock {
            flushPendingLocked(ctx)
        }
    }

    private fun refreshAuthoritativeStatsLocked(ctx: Context, sc: SteamClient, sid: Long): Boolean {
        return try {
            val userStats = sc.getHandler(SteamUserStats::class.java) ?: return false
            val cb = userStats.getUserStats(SteamSessionStore.APP_ID, SteamID(sid))
                .toFuture()
                .get(20, TimeUnit.SECONDS)
            if (cb.result != EResult.OK) {
                Log.w(TAG, "GetUserStats before store returned ${cb.result}")
                return false
            }
            lastCrcStats = cb.crcStats
            val rawSchema = cb.schema?.toByteArray() ?: ByteArray(0)
            if (rawSchema.isNotEmpty()) {
                SteamStatsSchema.saveRaw(ctx, rawSchema)
                schema = SteamStatsSchema.parseBinary(rawSchema)
            } else if (cb.schemaKeyValues != null) {
                schema = SteamStatsSchema.parseKeyValue(cb.schemaKeyValues)
            }
            remoteStatMasks.clear()
            remoteStatValues.clear()
            for (st in cb.stats) {
                if (schema.achievementsByStatId.containsKey(st.statId)) remoteStatMasks[st.statId] = st.statValue
                else remoteStatValues[st.statId] = st.statValue
            }
            true
        } catch (e: Exception) {
            Log.w(TAG, "Failed fetching bitmasks before store: ${e.message}")
            false
        }
    }

    private suspend fun flushPendingLocked(ctx: Context): Boolean {
        val db = SteamSyncDb.get(ctx)
        val pendingAchs = db.getPendingAchievements()
        val pendingStats = db.getPendingStats()
        if (pendingAchs.isEmpty() && pendingStats.isEmpty()) return true

        if (schema.isEmpty) schema = SteamStatsSchema.loadCached(ctx)
        if (!isLoggedOn()) {
            if (!ensureLoggedIn(ctx)) {
                Log.i(TAG, "Offline: keeping ${pendingAchs.size} ach / ${pendingStats.size} stats queued in SQLite.")
                return false
            }
        }
        val sc = client ?: return false
        val sid = currentSteamId
        if (sid == 0L) return false

        // Steam may reject StoreUserStats2 if the session has not announced playing AppID 686060
        // (for instance, when flushing offline achievements from SteamCloudWorker after exit).
        val tempAnnounce = !playingAnnounced
        if (tempAnnounce) {
            announcePlaying(true)
            delay(200L)
        }

        try {
            for (attempt in 0 until 2) {
                val needRefresh = attempt > 0 || schema.isEmpty ||
                    (pendingAchs.isNotEmpty() && schema.achievementsByName.isEmpty()) ||
                    (remoteStatMasks.isEmpty() && schema.achievementsByStatId.isNotEmpty())
                if (needRefresh) {
                    Log.i(TAG, "Fetching authoritative remote bitmasks (attempt=${attempt + 1})...")
                    if (!refreshAuthoritativeStatsLocked(ctx, sc, sid)) return false
                }

                // Never drop queued achievements if the schema failed to load — keep them for next retry.
                if (pendingAchs.isNotEmpty() && schema.achievementsByName.isEmpty()) {
                    Log.w(TAG, "Schema has 0 achievements after refresh — keeping ${pendingAchs.size} pending unlocks queued.")
                    return false
                }

                val updatedMasks = LinkedHashMap<Int, Int>()
                val flushedAchNames = mutableListOf<String>()
                val alreadyUnlockedNames = mutableListOf<String>()
                val skippedBetaNames = mutableListOf<String>()

                for (p in pendingAchs) {
                    // Unlock-only contract: never clear an achievement bit on Steam.
                    if (!p.unlocked) {
                        alreadyUnlockedNames += p.apiName
                        continue
                    }
                    val def = schema.achievementsByName[p.apiName]
                    if (def == null) {
                        // Unknown achievement (e.g. Beta-only achievement not yet in public Steam schema):
                        // DO NOT send to Steam; drop from pending queue with warning.
                        Log.w(TAG, "Filtering unknown/beta achievement '${p.apiName}' (not in schema)")
                        skippedBetaNames += p.apiName
                        continue
                    }
                    val curMask = updatedMasks[def.statId] ?: remoteStatMasks[def.statId] ?: 0
                    val bit = 1 shl def.bitIndex
                    if ((curMask and bit) != 0) {
                        // Already unlocked on Steam — no remote write needed.
                        alreadyUnlockedNames += p.apiName
                        continue
                    }
                    updatedMasks[def.statId] = curMask or bit
                    flushedAchNames += p.apiName
                }

                val updatedStats = LinkedHashMap<Int, Int>()
                val flushedStatNames = mutableListOf<String>()
                for (p in pendingStats) {
                    val def = schema.statsByName[p.apiName]
                    if (def == null) {
                        Log.w(TAG, "Filtering unknown/beta stat '${p.apiName}' (not in schema)")
                        flushedStatNames += p.apiName
                        continue
                    }
                    val encoded = if (def.isFloat) java.lang.Float.floatToRawIntBits(p.floatVal) else p.intVal
                    updatedStats[def.statId] = encoded
                    flushedStatNames += p.apiName
                }

                if (updatedMasks.isEmpty() && updatedStats.isEmpty()) {
                    db.clearPendingAchievements(alreadyUnlockedNames + skippedBetaNames)
                    db.clearPendingStats(flushedStatNames)
                    return true
                }

                val msg = ClientMsgProtobuf<SteammessagesClientserverUserstats.CMsgClientStoreUserStats2.Builder>(
                    SteammessagesClientserverUserstats.CMsgClientStoreUserStats2::class.java,
                    EMsg.ClientStoreUserStats2
                ).apply {
                    sourceJobID = sc.getNextJobID()
                    protoHeader.routingAppid = SteamSessionStore.APP_ID
                    body.gameId = SteamSessionStore.APP_ID.toLong()
                    body.settorSteamId = sid
                    body.setteeSteamId = sid
                    body.crcStats = lastCrcStats
                    body.explicitReset = false
                }

                for ((statId, mask) in updatedMasks) {
                    msg.body.addStats(
                        SteammessagesClientserverUserstats.CMsgClientStoreUserStats2.Stats.newBuilder()
                            .setStatId(statId)
                            .setStatValue(mask)
                            .build()
                    )
                }
                for ((statId, value) in updatedStats) {
                    msg.body.addStats(
                        SteammessagesClientserverUserstats.CMsgClientStoreUserStats2.Stats.newBuilder()
                            .setStatId(statId)
                            .setStatValue(value)
                            .build()
                    )
                }

                val waiter = CompletableDeferred<StoreUserStatsReply>()
                storeStatsWaiter = waiter
                sc.send(msg)
                Log.i(TAG, "Sent CMsgClientStoreUserStats2 (crc=$lastCrcStats): ${updatedMasks.size} ach bitfields, ${updatedStats.size} stats (already=${alreadyUnlockedNames.size}, filtered=${skippedBetaNames.size})")

                val reply = try {
                    withTimeout(15_000L) { waiter.await() }
                } catch (e: Exception) {
                    Log.w(TAG, "Timed out waiting for ClientStoreUserStatsResponse — keeping queue for retry")
                    SteamSessionStore.appendCloudLog(ctx, "Achievements store timed out (kept queued for retry)")
                    return false
                } finally {
                    if (storeStatsWaiter === waiter) storeStatsWaiter = null
                }

                if (reply.eresult == EResult.OK && !reply.statsOutOfDate) {
                    if (reply.crcStats != 0) lastCrcStats = reply.crcStats
                    for ((statId, mask) in updatedMasks) remoteStatMasks[statId] = mask
                    for ((statId, value) in updatedStats) remoteStatValues[statId] = value
                    val nowSec = (System.currentTimeMillis() / 1000L).toInt()
                    for (name in flushedAchNames) {
                        val (title, desc) = getAchievementMeta(ctx, name)
                        db.markCachedAchievementUnlocked(name, nowSec, title, desc)
                    }
                    db.clearPendingAchievements(flushedAchNames + alreadyUnlockedNames + skippedBetaNames)
                    db.clearPendingStats(flushedStatNames)
                    SteamNativeBridge.notifyStatsStored(ok = true)
                    for (name in flushedAchNames) {
                        SteamNativeBridge.notifyAchievementStored(name)
                    }
                    SteamSessionStore.appendCloudLog(
                        ctx,
                        "Achievements/stats synced to Steam OK (${flushedAchNames.size} ach, ${flushedStatNames.size} stats, crc=$lastCrcStats)"
                    )
                    return true
                }

                if (reply.statsOutOfDate && attempt == 0) {
                    Log.w(TAG, "ClientStoreUserStatsResponse returned stats_out_of_date — refreshing remote bitmasks & retrying")
                    SteamSessionStore.appendCloudLog(ctx, "Achievements stats_out_of_date — refreshing & retrying")
                    continue
                }

                Log.w(TAG, "ClientStoreUserStatsResponse failed: ${reply.eresult} (outOfDate=${reply.statsOutOfDate}, failedVal=${reply.failedValidationCount}) — keeping pending queue")
                SteamSessionStore.appendCloudLog(ctx, "Achievements store failed: ${reply.eresult} (kept queued for retry)")
                SteamNativeBridge.notifyStatsStored(ok = false)
                return false
            }
            return false
        } catch (e: Exception) {
            Log.w(TAG, "Failed sending CMsgClientStoreUserStats2: ${e.message}")
            return false
        } finally {
            if (tempAnnounce) {
                announcePlaying(false)
            }
        }
    }
}
