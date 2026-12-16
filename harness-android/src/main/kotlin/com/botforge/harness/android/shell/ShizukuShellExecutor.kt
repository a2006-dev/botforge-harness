package com.botforge.harness.android.shell

import com.botforge.harness.core.PermissionStatus
import com.botforge.harness.core.PrivilegeTier
import com.botforge.harness.core.ShellExecutor
import com.botforge.harness.core.ShellIdentity
import com.botforge.harness.core.ShellResult

class ShizukuShellExecutor : ShellExecutor {

    override val tier: PrivilegeTier = PrivilegeTier.SHIZUKU

    override suspend fun execute(cmd: String, identity: ShellIdentity): ShellResult =
        ShellResult(false, "", REASON, -1)

    override fun isAvailable(): Boolean = false

    override fun hasPermission(): PermissionStatus = PermissionStatus(false, REASON)

    private companion object {
        const val REASON = "Shizuku 未接入（缺少 Shizuku API 依赖）"
    }
}
