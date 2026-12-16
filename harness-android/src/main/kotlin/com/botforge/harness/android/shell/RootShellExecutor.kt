package com.botforge.harness.android.shell

import com.botforge.harness.core.PermissionStatus
import com.botforge.harness.core.PrivilegeTier
import com.botforge.harness.core.ShellExecutor
import com.botforge.harness.core.ShellIdentity
import com.botforge.harness.core.ShellResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.util.concurrent.TimeUnit

class RootShellExecutor(
    private val timeoutMs: Long = 30_000,
) : ShellExecutor {

    override val tier: PrivilegeTier = PrivilegeTier.ROOT

    override suspend fun execute(cmd: String, identity: ShellIdentity): ShellResult {
        if (!hasSuBinary()) return ShellResult(false, "", "su 不可用", -1)
        return try {
            withContext(Dispatchers.IO) { runProcess(listOf("su", "-c", cmd), timeoutMs) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            ShellResult(false, "", error.message ?: "执行失败", -1)
        }
    }

    override fun isAvailable(): Boolean = hasSuBinary() && probeSu()

    override fun hasPermission(): PermissionStatus = when {
        !hasSuBinary() -> PermissionStatus(false, "未找到 su，设备未 root 或未安装授权管理")
        probeSu() -> PermissionStatus(true, "已获得 Root 权限")
        else -> PermissionStatus(false, "su 存在但未授权或授权被拒绝")
    }

    private fun hasSuBinary(): Boolean {
        val path = System.getenv("PATH") ?: ""
        val onPath = path.split(File.pathSeparatorChar).any { dir -> dir.isNotEmpty() && File(dir, "su").canExecute() }
        if (onPath) return true
        return listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/su/bin/su").any { File(it).canExecute() }
    }

    private fun probeSu(): Boolean {
        return try {
            val process = ProcessBuilder("su", "-c", "true").redirectErrorStream(true).start()
            val finished = process.waitFor(3, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                false
            } else {
                process.exitValue() == 0
            }
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        } catch (error: Throwable) {
            false
        }
    }

    private fun runProcess(command: List<String>, limitMs: Long): ShellResult {
        val builder = ProcessBuilder(command)
        builder.redirectErrorStream(false)
        val process = try {
            builder.start()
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
            val finished = process.waitFor(limitMs, TimeUnit.MILLISECONDS)
            if (!finished) {
                process.destroyForcibly()
                process.waitFor(2, TimeUnit.SECONDS)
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
            process.destroyForcibly()
            Thread.currentThread().interrupt()
            ShellResult(false, stdout.toString(), "interrupted", -1)
        }
    }

    private fun readInto(stream: InputStream, target: StringBuilder) {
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
}
