package com.botforge.harness.tools.shell

import com.botforge.harness.core.PermissionStatus
import com.botforge.harness.core.PrivilegeTier
import com.botforge.harness.core.ShellExecutor
import com.botforge.harness.core.ShellIdentity
import com.botforge.harness.core.ShellResult

class UnavailableShellExecutor(
    override val tier: PrivilegeTier,
    private val reason: String,
) : ShellExecutor {

    override suspend fun execute(cmd: String, identity: ShellIdentity): ShellResult =
        ShellResult(success = false, stdout = "", stderr = reason, exitCode = -1)

    override fun isAvailable(): Boolean = false

    override fun hasPermission(): PermissionStatus = PermissionStatus(granted = false, reason = reason)
}
