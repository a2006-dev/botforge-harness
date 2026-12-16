package com.botforge.harness.tools

import com.botforge.harness.core.SubagentManager
import com.botforge.harness.core.ToolRegistry
import java.io.File

object BuiltinTools {

    fun readFile(baseDir: File): ReadFileTool = ReadFileTool(baseDir)

    fun readFile(baseDir: String): ReadFileTool = ReadFileTool(File(baseDir))

    fun subagent(manager: SubagentManager): SubagentTool = SubagentTool(manager)

    fun registry(registry: ToolRegistry, baseDir: File): ToolRegistry {
        val tool = readFile(baseDir)
        registry.register(tool.spec, tool)
        return registry
    }

    fun registryWith(registry: ToolRegistry, baseDir: File, manager: SubagentManager): ToolRegistry {
        registry(registry, baseDir)
        val tool = subagent(manager)
        registry.register(tool.spec, tool)
        return registry
    }

    fun defaultRegistry(baseDir: File): ToolRegistry = registry(DefaultToolRegistry(), baseDir)

    fun defaultRegistry(baseDir: File, manager: SubagentManager): ToolRegistry =
        registryWith(DefaultToolRegistry(), baseDir, manager)
}
