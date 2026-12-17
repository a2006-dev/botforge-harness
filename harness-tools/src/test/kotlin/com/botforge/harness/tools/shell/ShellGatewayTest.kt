package com.botforge.harness.tools.shell

import com.botforge.harness.core.JsonSchema
import com.botforge.harness.core.PermissionStatus
import com.botforge.harness.core.PrivilegeTier
import com.botforge.harness.core.ShellExecutor
import com.botforge.harness.core.ShellExecutorFactory
import com.botforge.harness.core.ShellIdentity
import com.botforge.harness.core.ShellResult
import com.botforge.harness.core.ToolSpec
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ShellGatewayTest {

    private class RecordingExecutor(
        override val tier: PrivilegeTier,
        private val available: Boolean = true,
        private val permission: PermissionStatus = PermissionStatus(true, "ok"),
        private val result: ShellResult = ShellResult(success = true, stdout = "ok", exitCode = 0),
    ) : ShellExecutor {
        var calls: Int = 0
        var lastIdentity: ShellIdentity? = null

        override suspend fun execute(cmd: String, identity: ShellIdentity): ShellResult {
            calls += 1
            lastIdentity = identity
            return result
        }

        override fun isAvailable(): Boolean = available

        override fun hasPermission(): PermissionStatus = permission
    }

    private class MapFactory(private val executors: Map<PrivilegeTier, ShellExecutor>) : ShellExecutorFactory {
        override fun executorFor(tier: PrivilegeTier): ShellExecutor =
            executors[tier] ?: UnavailableShellExecutor(tier, "${tier.name} 不可用")
    }

    private fun spec(name: String, tier: PrivilegeTier) = ToolSpec(
        name = name,
        description = name,
        parameters = JsonSchema.empty,
        tier = tier,
    )

    @Test
    fun unavailableTierFailsWithoutExecuting() {
        val executor = RecordingExecutor(PrivilegeTier.ROOT, available = false)
        val gateway = ShellGateway(MapFactory(mapOf(PrivilegeTier.ROOT to executor))) { PrivilegeTier.ROOT }
        val result = runBlocking { gateway.run("id") }
        assertFalse(result.success)
        assertEquals(-1, result.exitCode)
        assertTrue(result.stderr.contains("ROOT"))
        assertEquals(0, executor.calls)
    }

    @Test
    fun missingPermissionReturnsTheReasonWithoutExecuting() {
        val executor = RecordingExecutor(
            PrivilegeTier.SHIZUKU,
            available = true,
            permission = PermissionStatus(granted = false, reason = "未授权 Shizuku"),
        )
        val gateway = ShellGateway(MapFactory(mapOf(PrivilegeTier.SHIZUKU to executor))) { PrivilegeTier.SHIZUKU }
        val result = runBlocking { gateway.run("id") }
        assertFalse(result.success)
        assertEquals("未授权 Shizuku", result.stderr)
        assertEquals(-1, result.exitCode)
        assertEquals(0, executor.calls)
    }

    @Test
    fun grantedAvailableTierExecutesExactlyOnce() {
        val executor = RecordingExecutor(PrivilegeTier.NORMAL)
        val gateway = ShellGateway(MapFactory(mapOf(PrivilegeTier.NORMAL to executor))) { PrivilegeTier.NORMAL }
        val result = runBlocking { gateway.run("echo hi", ShellIdentity.SHELL) }
        assertEquals(1, executor.calls)
        assertEquals(ShellIdentity.SHELL, executor.lastIdentity)
        assertTrue(result.success)
        assertEquals("ok", result.stdout)
    }

    @Test
    fun filterToolsDropsUnavailableTiers() {
        val factory = MapFactory(
            mapOf(
                PrivilegeTier.NORMAL to RecordingExecutor(PrivilegeTier.NORMAL),
                PrivilegeTier.ROOT to RecordingExecutor(PrivilegeTier.ROOT, available = false),
            )
        )
        val gateway = ShellGateway(factory) { PrivilegeTier.NORMAL }
        val tools = listOf(
            spec("alpha", PrivilegeTier.NORMAL),
            spec("beta", PrivilegeTier.ROOT),
            spec("gamma", PrivilegeTier.SHIZUKU),
        )
        assertEquals(setOf(PrivilegeTier.NORMAL), gateway.availableTiers())
        assertEquals(listOf("alpha"), gateway.filterTools(tools).map { it.name })
    }
}
