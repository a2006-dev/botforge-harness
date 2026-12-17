package com.botforge.harness.tools.shell

import com.botforge.harness.core.PrivilegeTier
import com.botforge.harness.core.ShellExecutorFactory
import com.botforge.harness.core.ShellIdentity
import com.botforge.harness.core.ShellResult
import com.botforge.harness.core.ToolSpec

class ShellGateway(
    private val factory: ShellExecutorFactory,
    private val preferredTier: () -> PrivilegeTier,
) {

    suspend fun run(cmd: String, identity: ShellIdentity = ShellIdentity.DEFAULT): ShellResult {
        val tier = preferredTier()
        val executor = factory.executorFor(tier)
        if (!executor.isAvailable()) {
            return ShellResult(success = false, stdout = "", stderr = "${tier.name} 不可用", exitCode = -1)
        }
        val permission = executor.hasPermission()
        if (!permission.granted) {
            return ShellResult(success = false, stdout = "", stderr = permission.reason, exitCode = -1)
        }
        return executor.execute(cmd, identity)
    }

    fun availableTiers(): Set<PrivilegeTier> {
        val impl = factory as? ShellExecutorFactoryImpl
        if (impl != null) return impl.availableTiers()
        return PrivilegeTier.entries.filter { tier -> factory.executorFor(tier).isAvailable() }.toSet()
    }

    fun filterTools(tools: List<ToolSpec>): List<ToolSpec> {
        val tiers = availableTiers()
        return tools.filter { it.tier in tiers }
    }
}
