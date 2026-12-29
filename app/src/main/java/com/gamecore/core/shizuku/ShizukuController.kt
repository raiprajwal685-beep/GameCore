package com.gamecore.core.shizuku

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.DeadObjectException
import android.os.IBinder
import android.os.SystemClock
import com.gamecore.BuildConfig
import com.gamecore.perf.PerfCommands
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import rikka.shizuku.Shizuku

/** Owns Shizuku binder, permission flow and the GameCore UserService connection. */
object ShizukuController {
    private const val REQUEST_CODE = 7401
    private const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
    /** A bind that has not answered in this long is tried again. */
    private const val BIND_RETRY_MS = 6_000L
    /** Callers on a timer may ask for a refresh as often as they like; it runs this often. */
    private const val REFRESH_MIN_MS = 2_500L
    private lateinit var appContext: Context
    private var initialized = false
    @Volatile private var remoteService: IGameCoreShizukuService? = null
    @Volatile private var bindStartedAt = 0L
    @Volatile private var lastRefreshAt = 0L
    private val mutableStatus = MutableStateFlow(ShizukuStatus.NOT_RUNNING)
    val status: StateFlow<ShizukuStatus> = mutableStatus.asStateFlow()

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener { refreshStatus() }
    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        remoteService = null
        bindStartedAt = 0L
        mutableStatus.value = if (isShizukuInstalled()) ShizukuStatus.NOT_RUNNING else ShizukuStatus.NOT_INSTALLED
    }
    private val permissionListener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
        // Any screen may have asked (the access screen uses its own request code), so every grant connects.
        if (grantResult == PackageManager.PERMISSION_GRANTED) ensureConnected(force = true)
        else if (requestCode == REQUEST_CODE) mutableStatus.value = ShizukuStatus.PERMISSION_REQUIRED
    }

    private val userServiceArgs by lazy {
        Shizuku.UserServiceArgs(ComponentName(appContext, GameCoreShizukuService::class.java))
            .daemon(false).processNameSuffix("gamecore").debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)
    }
    private val userServiceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            remoteService = IGameCoreShizukuService.Stub.asInterface(binder)
            mutableStatus.value = if (binder.pingBinder()) ShizukuStatus.READY else ShizukuStatus.ERROR
        }
        override fun onServiceDisconnected(name: ComponentName) {
            remoteService = null
            bindStartedAt = 0L
            mutableStatus.value = ShizukuStatus.CONNECTING
            ensureConnected(force = true)
        }
    }

    @Synchronized fun initialize(context: Context) {
        if (initialized) return
        appContext = context.applicationContext
        initialized = true
        try {
            Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
            Shizuku.addBinderDeadListener(binderDeadListener)
            Shizuku.addRequestPermissionResultListener(permissionListener)
            refreshStatus()
        } catch (_: Throwable) {
            mutableStatus.value = if (isShizukuInstalled()) ShizukuStatus.NOT_RUNNING else ShizukuStatus.NOT_INSTALLED
        }
    }

    /**
     * Asks for Shizuku access and connects. Call it from something the person did on screen (the
     * Shizuku label on the dashboard) or while GameCore is in front, because Shizuku shows its own
     * "Allow GameCore" dialog. Returns a short sentence saying where things stand.
     */
    fun requestAccess(): String {
        if (!initialized) return describe(ShizukuStatus.ERROR)
        try {
            when {
                Shizuku.isPreV11() -> mutableStatus.value = ShizukuStatus.UNSUPPORTED
                !Shizuku.pingBinder() -> refreshStatus()
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED -> ensureConnected(force = true)
                Shizuku.shouldShowRequestPermissionRationale() -> {
                    // The person chose "Deny and don't ask again" in Shizuku. Only its own list can undo that.
                    mutableStatus.value = ShizukuStatus.PERMISSION_REQUIRED
                    return "Shizuku blocks GameCore. Open the Shizuku app, tap Authorized apps and switch GameCore on."
                }
                else -> {
                    mutableStatus.value = ShizukuStatus.PERMISSION_REQUIRED
                    Shizuku.requestPermission(REQUEST_CODE)
                }
            }
        } catch (_: Throwable) { mutableStatus.value = ShizukuStatus.ERROR }
        return describe(mutableStatus.value)
    }

    /**
     * Looks at Shizuku again and, when it is running and GameCore is allowed but not connected yet,
     * connects. Cheap enough to call from a timer on any thread: real work happens at most every
     * [REFRESH_MIN_MS]. [force] skips that pause.
     */
    fun ensureConnected(force: Boolean = false) {
        if (!initialized) return
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastRefreshAt < REFRESH_MIN_MS) return
        lastRefreshAt = now
        refreshStatus()
    }

    fun refreshStatus() {
        if (!initialized) return
        try {
            val next = when {
                Shizuku.isPreV11() -> ShizukuStatus.UNSUPPORTED
                !Shizuku.pingBinder() -> if (isShizukuInstalled()) ShizukuStatus.NOT_RUNNING else ShizukuStatus.NOT_INSTALLED
                Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED -> ShizukuStatus.PERMISSION_REQUIRED
                remoteService == null -> ShizukuStatus.CONNECTING
                else -> ShizukuStatus.READY
            }
            mutableStatus.value = next
            // Allowed and running but not connected: connect now. Before 1.0.15 nothing did this, so
            // the readers stayed on "no access" until the person found some other way to connect.
            if (next == ShizukuStatus.CONNECTING) bindUserService()
        } catch (_: Throwable) { mutableStatus.value = ShizukuStatus.ERROR }
    }

    @Synchronized private fun bindUserService() {
        val now = SystemClock.elapsedRealtime()
        if (remoteService != null) return
        if (bindStartedAt != 0L && now - bindStartedAt < BIND_RETRY_MS) return
        try {
            if (Shizuku.getVersion() < 10) { mutableStatus.value = ShizukuStatus.UNSUPPORTED; return }
            bindStartedAt = now
            mutableStatus.value = ShizukuStatus.CONNECTING
            Shizuku.bindUserService(userServiceArgs, userServiceConnection)
        } catch (_: Throwable) {
            bindStartedAt = 0L
            mutableStatus.value = ShizukuStatus.ERROR
        }
    }

    /** Plain-words status for a toast or a hint. */
    fun describe(status: ShizukuStatus = mutableStatus.value): String = when (status) {
        ShizukuStatus.NOT_INSTALLED -> "Shizuku is not installed. Install it and start it."
        ShizukuStatus.NOT_RUNNING -> "Shizuku is not running. Open the Shizuku app and start it."
        ShizukuStatus.PERMISSION_REQUIRED -> "Tap Allow in the Shizuku window to let GameCore use it."
        ShizukuStatus.CONNECTING -> "Connecting to Shizuku..."
        ShizukuStatus.READY -> "Shizuku is active."
        ShizukuStatus.UNSUPPORTED -> "This Shizuku is too old. Update the Shizuku app."
        ShizukuStatus.ERROR -> "Shizuku did not answer. Check that it is running, then try again."
    }

    /** Blocking binder call: invoke from a worker thread, never the UI thread. */
    fun runDiagnostic(commandId: String): String {
        val service = remoteService ?: return "Shizuku service is not connected."
        return try { service.runDiagnostic(commandId) }
        catch (error: Exception) {
            onCallFailed(error)
            "Shizuku call failed: ${error.message.orEmpty()}"
        }
    }

    /** Sets Android's Game Mode for one package. Blocking: call from a worker thread. */
    fun setGameMode(mode: String, packageName: String): Pair<Boolean, String> =
        callGameMode { it.setGameMode(mode, packageName) }

    /** Returns one package's Game Mode to the system default. Blocking: worker thread only. */
    fun resetGameMode(packageName: String): Pair<Boolean, String> =
        callGameMode { it.resetGameMode(packageName) }

    /**
     * Runs one read-only performance probe through the Shizuku identity. Blocking: worker thread
     * only. A failed call returns ok = false with the reason, never throws.
     */
    fun probe(probeId: String, argument: String): PerfCommands.Result {
        val service = remoteService ?: return PerfCommands.Result(false, "Shizuku service is not connected.")
        return try {
            PerfCommands.decode(service.runProbe(probeId, argument))
        } catch (error: Exception) {
            onCallFailed(error)
            PerfCommands.Result(false, "Shizuku call failed: ${error.javaClass.simpleName} ${error.message.orEmpty()}".trim())
        }
    }

    private fun callGameMode(call: (IGameCoreShizukuService) -> String): Pair<Boolean, String> {
        val service = remoteService ?: return Pair(false, "Shizuku service is not connected.")
        return try {
            val reply = call(service)
            Pair(reply.startsWith("ok:"), reply.substringAfter(':').trim())
        } catch (error: Exception) {
            onCallFailed(error)
            Pair(false, "Shizuku call failed: ${error.message.orEmpty()}")
        }
    }

    /**
     * A failed call does not mean the connection is gone. Only a dead service is dropped, and then a
     * new one is started at once; anything else keeps the connection so one bad call cannot switch
     * the readouts off.
     */
    private fun onCallFailed(error: Exception) {
        val service = remoteService ?: return
        if (error is DeadObjectException || !service.asBinder().isBinderAlive) {
            remoteService = null
            bindStartedAt = 0L
            mutableStatus.value = ShizukuStatus.CONNECTING
            ensureConnected(force = true)
        }
    }

    fun isReady(): Boolean = remoteService != null && mutableStatus.value == ShizukuStatus.READY

    fun privilegeUid(): Int? = try {
        if (Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) Shizuku.getUid() else null
    } catch (_: Throwable) { null }
    fun isRootBacked(): Boolean = privilegeUid() == 0

    private fun isShizukuInstalled(): Boolean = try {
        appContext.packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0)
        true
    } catch (_: Exception) { false }
}
