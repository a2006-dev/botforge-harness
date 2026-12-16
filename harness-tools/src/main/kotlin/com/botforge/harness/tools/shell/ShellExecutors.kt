package com.botforge.harness.tools.shell

import com.botforge.harness.core.ShellExecutorFactory

object ShellExecutors {
    fun jvmDefault(timeoutMs: Long = 30_000): ShellExecutorFactory =
        ShellExecutorFactoryImpl(normal = AppShellExecutor(timeoutMs))
}
