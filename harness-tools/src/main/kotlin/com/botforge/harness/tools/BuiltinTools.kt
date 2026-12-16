package com.botforge.harness.tools

import com.botforge.harness.core.ToolRegistry
import java.io.File

object BuiltinTools {

    fun readFile(baseDir: File): ReadFileTool = ReadFileTool(baseDir)

    fun readFile(baseDir: String): ReadFileTool = ReadFileTool(File(baseDir))

    fun registry(registry: ToolRegistry, baseDir: File): ToolRegistry {
        val tool = readFile(baseDir)
        registry.register(tool.spec, tool)
        return registry
    }

    fun defaultRegistry(baseDir: File): ToolRegistry = registry(DefaultToolRegistry(), baseDir)
}
