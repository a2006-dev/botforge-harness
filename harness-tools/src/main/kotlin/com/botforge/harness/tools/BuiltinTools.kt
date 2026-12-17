package com.botforge.harness.tools

import com.botforge.harness.core.PrivilegeTier
import com.botforge.harness.core.SubagentManager
import com.botforge.harness.core.ToolRegistry
import com.botforge.harness.tools.shell.ShellGateway
import com.botforge.harness.tools.shell.ShellTool
import java.io.File

object BuiltinTools {

    fun readFile(baseDir: File): ReadFileTool = ReadFileTool(baseDir)

    fun readFile(baseDir: String): ReadFileTool = ReadFileTool(File(baseDir))

    fun writeFile(baseDir: File): WriteFileTool = WriteFileTool(baseDir)

    fun http(): HttpTool = HttpTool()

    fun subagent(manager: SubagentManager, delivery: SubagentDelivery? = null): SubagentTool =
        SubagentTool(manager, delivery)

    fun subagentList(manager: SubagentManager): SubagentListTool = SubagentListTool(manager)

    fun subagentCancel(manager: SubagentManager): SubagentCancelTool = SubagentCancelTool(manager)

    fun shell(gateway: ShellGateway, tier: PrivilegeTier): ShellTool = ShellTool(gateway, tier)

    fun registry(registry: ToolRegistry, baseDir: File): ToolRegistry {
        val tool = readFile(baseDir)
        registry.register(tool.spec, tool)
        val writer = writeFile(baseDir)
        registry.register(writer.spec, writer)
        val httpTool = http()
        registry.register(httpTool.spec, httpTool)
        return registry
    }

    fun registryWith(
        registry: ToolRegistry,
        baseDir: File,
        manager: SubagentManager,
        delivery: SubagentDelivery? = null,
    ): ToolRegistry {
        registry(registry, baseDir)
        val tool = subagent(manager, delivery)
        registry.register(tool.spec, tool)
        val list = subagentList(manager)
        registry.register(list.spec, list)
        val cancel = subagentCancel(manager)
        registry.register(cancel.spec, cancel)
        return registry
    }

    fun registryWith(
        registry: ToolRegistry,
        baseDir: File,
        manager: SubagentManager,
        gateway: ShellGateway,
        tier: PrivilegeTier,
        delivery: SubagentDelivery? = null,
    ): ToolRegistry {
        registryWith(registry, baseDir, manager, delivery)
        val shellTool = shell(gateway, tier)
        registry.register(shellTool.spec, shellTool)
        return registry
    }

    fun defaultRegistry(baseDir: File): ToolRegistry = registry(DefaultToolRegistry(), baseDir)

    fun defaultRegistry(baseDir: File, manager: SubagentManager): ToolRegistry =
        registryWith(DefaultToolRegistry(), baseDir, manager)
}
