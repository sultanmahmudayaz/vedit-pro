package com.sultan.aiaagent.device

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import com.sultan.aiaagent.BuildConfig
import com.sultan.aiaagent.core.safety.ShizukuCommands
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.system.exitProcess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku

/** Runs inside the process Shizuku starts with shell rights. Accepts nothing but [ShizukuCommands]. */
class PrivilegedService : IPrivilegedService.Stub() {
    override fun destroy() { exitProcess(0) }

    override fun run(command: Array<String>): Int {
        if (!ShizukuCommands.isAllowed(command.toList())) return -1
        val p = ProcessBuilder(*command).redirectErrorStream(true).start()
        p.inputStream.bufferedReader().readText()
        return if (p.waitFor(20, TimeUnit.SECONDS)) p.exitValue() else { p.destroy(); -2 }
    }
}

enum class ShizukuState { NOT_RUNNING, NOT_AUTHORISED, READY }

class ShizukuBridge(private val context: Context) {
    val state: ShizukuState get() = runCatching {
        when {
            !Shizuku.pingBinder() || Shizuku.isPreV11() -> ShizukuState.NOT_RUNNING
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED -> ShizukuState.READY
            else -> ShizukuState.NOT_AUTHORISED
        }
    }.getOrDefault(ShizukuState.NOT_RUNNING)

    fun requestPermission() { runCatching { Shizuku.requestPermission(7) } }

    private val args = Shizuku.UserServiceArgs(ComponentName(context.packageName, PrivilegedService::class.java.name))
        .daemon(false).processNameSuffix("shizuku").debuggable(BuildConfig.DEBUG).version(BuildConfig.VERSION_CODE)

    /** Exit code of the command, or null when the service could not be started. */
    suspend fun run(command: List<String>): Int? {
        if (state != ShizukuState.READY) return null
        var connection: ServiceConnection? = null
        try {
            val service = withTimeoutOrNull(10_000) {
                suspendCancellableCoroutine<IPrivilegedService?> { c ->
                    val sc = object : ServiceConnection {
                        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                            if (c.isActive) c.resume(binder.takeIf { it.pingBinder() }?.let(IPrivilegedService.Stub::asInterface))
                        }
                        override fun onServiceDisconnected(name: ComponentName) = Unit
                    }
                    connection = sc
                    Shizuku.bindUserService(args, sc)
                }
            } ?: return null
            return withContext(Dispatchers.IO) { service.run(command.toTypedArray()) }
        } finally {
            connection?.let { runCatching { Shizuku.unbindUserService(args, it, true) } }
        }
    }
}
