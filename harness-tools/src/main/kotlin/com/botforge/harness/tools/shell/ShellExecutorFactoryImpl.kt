package com.botforge.harness.tools.shell

import com.botforge.harness.core.PrivilegeTier
import com.botforge.harness.core.ShellExecutor
import com.botforge.harness.core.ShellExecutorFactory
import com.botforge.harness.core.ToolSpec

class ShellExecutorFactoryImpl(
    private val normal: ShellExecutor,
    private val shizuku: ShellExecutor? = null,
    private val root: ShellExecutor? = null,
) : ShellExecutorFactory {

    override fun executorFor(tier: PrivilegeTier): ShellExecutor = when (tier) {
        PrivilegeTier.NORMAL -> normal
        PrivilegeTier.SHIZUKU -> shizuku ?: UnavailableShellExecutor(PrivilegeTier.SHIZUKU, "Shizuku 不可用")
        PrivilegeTier.ROOT -> root ?: UnavailableShellExecutor(PrivilegeTier.ROOT, "Root 不可用")
    }

    fun availableTiers(): Set<PrivilegeTier> =
        PrivilegeTier.entries.filter { tier -> executorFor(tier).isAvailable() }.toSet()

    fun filterTools(tools: List<ToolSpec>): List<ToolSpec> {
        val tiers = availableTiers()
        return tools.filter { it.tier in tiers }
    }
}
