package com.gamecore.core.shizuku

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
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
    private lateinit var appContext: Context
    private var initialized = false
    private var remoteService: IGameCoreShizukuService? = null
    private val mutableStatus = MutableStateFlow(ShizukuStatus.NOT_RUNNING)
    val status: StateFlow<ShizukuStatus> = mutableStatus.asStateFlow()

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener { refreshStatus() }
    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        remoteService = null
        mutableStatus.value = if (isShizukuInstalled()) ShizukuStatus.NOT_RUNNING else ShizukuStatus.NOT_INSTALLED
    }
    private val permissionListener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
        if (requestCode == REQUEST_CODE) {
            if (grantResult == PackageManager.PERMISSION_GRANTED) bindUserService()
            else mutableStatus.value = ShizukuStatus.PERMISSION_REQUIRED
        }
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
            mutableStatus.value = ShizukuStatus.CONNECTING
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

    /** Call after a user-initiated action explaining why Shizuku access is needed. */
    fun requestAccess() {
        if (!initialized) return
        try {
            if (!Shizuku.pingBinder()) { refreshStatus(); return }
            if (Shizuku.isPreV11()) { mutableStatus.value = ShizukuStatus.UNSUPPORTED; return }
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) bindUserService()
            else Shizuku.requestPermission(REQUEST_CODE)
        } catch (_: Throwable) { mutableStatus.value = ShizukuStatus.ERROR }
    }

    fun refreshStatus() {
        if (!initialized) return
        try {
            mutableStatus.value = when {
                Shizuku.isPreV11() -> ShizukuStatus.UNSUPPORTED
                !Shizuku.pingBinder() -> if (isShizukuInstalled()) ShizukuStatus.NOT_RUNNING else ShizukuStatus.NOT_INSTALLED
                Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED -> ShizukuStatus.PERMISSION_REQUIRED
                remoteService == null -> ShizukuStatus.CONNECTING
                else -> ShizukuStatus.READY
            }
        } catch (_: Throwable) { mutableStatus.value = ShizukuStatus.ERROR }
    }

    private fun bindUserService() {
        try {
            if (Shizuku.getVersion() < 10) { mutableStatus.value = ShizukuStatus.UNSUPPORTED; return }
            mutableStatus.value = ShizukuStatus.CONNECTING
            Shizuku.bindUserService(userServiceArgs, userServiceConnection)
        } catch (_: Throwable) { mutableStatus.value = ShizukuStatus.ERROR }
    }

    /** Blocking binder call: invoke from a worker thread, never the UI thread. */
    fun runDiagnostic(commandId: String): String {
        val service = remoteService ?: return "Shizuku service is not connected."
        return try { service.runDiagnostic(commandId) }
        catch (error: Exception) {
            remoteService = null
            mutableStatus.value = ShizukuStatus.CONNECTING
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
            // Keep the connection: if the service really died, onServiceDisconnected says so. Dropping
            // it here would switch the readouts off until the app restarts, after one bad call.
            PerfCommands.Result(false, "Shizuku call failed: ${error.javaClass.simpleName} ${error.message.orEmpty()}".trim())
        }
    }

    private fun callGameMode(call: (IGameCoreShizukuService) -> String): Pair<Boolean, String> {
        val service = remoteService ?: return Pair(false, "Shizuku service is not connected.")
        return try {
            val reply = call(service)
            Pair(reply.startsWith("ok:"), reply.substringAfter(':').trim())
        } catch (error: Exception) {
            remoteService = null
            mutableStatus.value = ShizukuStatus.CONNECTING
            Pair(false, "Shizuku call failed: ${error.message.orEmpty()}")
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
