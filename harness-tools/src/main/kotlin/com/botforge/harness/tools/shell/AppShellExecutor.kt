package com.botforge.harness.tools.shell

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

class AppShellExecutor(
    private val timeoutMs: Long = 30_000,
    private val workingDir: File? = null,
) : ShellExecutor {

    override val tier: PrivilegeTier = PrivilegeTier.NORMAL

    override suspend fun execute(cmd: String, identity: ShellIdentity): ShellResult {
        val shell = resolveShell() ?: return ShellResult(false, "", "sh 不可用", -1)
        return try {
            withContext(Dispatchers.IO) { runProcess(listOf(shell, "-c", cmd), workingDir, timeoutMs) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            ShellResult(false, "", error.message ?: "执行失败", -1)
        }
    }

    override fun isAvailable(): Boolean = resolveShell() != null

    override fun hasPermission(): PermissionStatus {
        val shell = resolveShell()
        return if (shell != null) PermissionStatus(true, "普通应用权限可用：$shell")
        else PermissionStatus(false, "系统 sh 不可用")
    }

    private fun resolveShell(): String? =
        listOf("/system/bin/sh", "/bin/sh", "/usr/bin/sh", "sh").firstOrNull { candidate ->
            if (candidate.contains('/')) File(candidate).canExecute() else onPath(candidate)
        }

    private fun onPath(name: String): Boolean {
        val path = System.getenv("PATH") ?: return false
        return path.split(File.pathSeparatorChar).any { dir -> dir.isNotEmpty() && File(dir, name).canExecute() }
    }

    private fun runProcess(command: List<String>, directory: File?, limitMs: Long): ShellResult {
        val builder = ProcessBuilder(command)
        builder.redirectErrorStream(false)
        if (directory != null) builder.directory(directory)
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
