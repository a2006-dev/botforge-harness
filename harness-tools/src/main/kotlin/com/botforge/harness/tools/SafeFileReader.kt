package com.botforge.harness.tools

import java.io.File
import java.io.IOException

class SafeFileReader(
    private val baseDir: File,
) {

    constructor(basePath: String) : this(File(basePath))

    fun read(path: String): Result {
        if (path.isBlank()) return Result.Invalid("path 不能为空")
        if (path.indexOf('\u0000') >= 0) return Result.Invalid("path 非法")
        val base = try {
            baseDir.canonicalFile
        } catch (error: IOException) {
            return Result.Error(error.message ?: "基目录不可用")
        }
        val target = resolve(base, path) ?: return Result.Invalid("path 越出允许的目录")
        if (!target.exists()) return Result.Missing("文件不存在: $path")
        if (target.isDirectory) return Result.Invalid("path 是目录: $path")
        return try {
            Result.Content(target.readText(Charsets.UTF_8))
        } catch (error: IOException) {
            Result.Error(error.message ?: "读取失败")
        } catch (error: SecurityException) {
            Result.Error(error.message ?: "读取失败")
        }
    }

    sealed interface Result {
        data class Content(val text: String) : Result
        data class Missing(val message: String) : Result
        data class Invalid(val message: String) : Result
        data class Error(val message: String) : Result
    }

    private fun resolve(base: File, path: String): File? {
        val candidate = File(base, path)
        return try {
            val canonical = candidate.canonicalFile
            val basePath = base.path + File.separator
            val canonicalPath = canonical.path
            if (canonicalPath == base.path || canonicalPath.startsWith(basePath)) canonical else null
        } catch (_: IOException) {
            null
        }
    }
}
