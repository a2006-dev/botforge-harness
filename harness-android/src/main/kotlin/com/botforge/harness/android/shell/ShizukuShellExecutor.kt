package com.botforge.harness.android.shell

import android.content.pm.PackageManager
import com.botforge.harness.core.PermissionStatus
import com.botforge.harness.core.PrivilegeTier
import com.botforge.harness.core.ShellExecutor
import com.botforge.harness.core.ShellIdentity
import com.botforge.harness.core.ShellResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import java.io.InputStream
import java.util.concurrent.TimeUnit

class ShizukuShellExecutor(
    private val timeoutMs: Long = 30_000,
) : ShellExecutor {

    override val tier: PrivilegeTier = PrivilegeTier.SHIZUKU

    override suspend fun execute(cmd: String, identity: ShellIdentity): ShellResult {
        if (!isAvailable()) return ShellResult(false, "", REASON_UNAVAILABLE, -1)
        val permission = hasPermission()
        if (!permission.granted) return ShellResult(false, "", permission.reason, -1)
        return try {
            withContext(Dispatchers.IO) { runProcess(cmd, timeoutMs) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            ShellResult(false, "", error.message ?: "执行失败", -1)
        }
    }

    override fun isAvailable(): Boolean =
        runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    override fun hasPermission(): PermissionStatus {
        if (!isAvailable()) return PermissionStatus(false, REASON_UNAVAILABLE)
        val granted = runCatching {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        return if (granted) {
            PermissionStatus(true, REASON_GRANTED)
        } else {
            PermissionStatus(false, REASON_DENIED)
        }
    }

    private fun runProcess(cmd: String, limitMs: Long): ShellResult {
        val process = try {
            Shizuku.newProcess(arrayOf("sh", "-c", cmd), null, null)
        } catch (error: Throwable) {
            return ShellResult(false, "", error.message ?: "启动失败", -1)
        }
        val stdout = StringBuilder()
        val stderr = StringBuilder()
        val outThread = Thread { readInto(process.inputStream, stdout) }.apply {
            isDaemon = true
            start()
        }
        val errThread = Thread { readInto(process.errorStream, stderr) }.apply {
            isDaemon = true
            start()
        }
        return try {
            val finished = process.waitForTimeout(limitMs, TimeUnit.MILLISECONDS)
            if (!finished) {
                process.destroy()
                outThread.join(2_000)
                errThread.join(2_000)
                ShellResult(false, stdout.toString(), "timeout", -1)
            } else {
                outThread.join(5_000)
                errThread.join(5_000)
                val exitCode = process.exitValue()
                ShellResult(exitCode == 0, stdout.toString(), stderr.toString(), exitCode)
            }
        } catch (interrupted: InterruptedException) {
            process.destroy()
            Thread.currentThread().interrupt()
            ShellResult(false, stdout.toString(), "interrupted", -1)
        }
    }

    private fun readInto(stream: InputStream?, target: StringBuilder) {
        if (stream == null) return
        try {
            stream.bufferedReader().use { reader ->
                val buffer = CharArray(4096)
                while (true) {
                    val read = reader.read(buffer)
                    if (read < 0) break
                    target.append(buffer.concatToString(0, read))
                }
            }
        } catch (ignored: Throwable) {
        }
    }

    private companion object {
        const val REASON_UNAVAILABLE = "未安装或未启动 Shizuku"
        const val REASON_GRANTED = "已获得 Shizuku 权限"
        const val REASON_DENIED = "Shizuku 权限未授予"
    }
}
