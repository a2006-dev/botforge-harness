package com.botforge.harness.tools.shell

import com.botforge.harness.core.JsonSchema
import com.botforge.harness.core.PermissionStatus
import com.botforge.harness.core.PrivilegeTier
import com.botforge.harness.core.ShellExecutor
import com.botforge.harness.core.ShellIdentity
import com.botforge.harness.core.ShellResult
import com.botforge.harness.core.ToolSpec
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ShellExecutorFactoryImplTest {

    private class FakeShellExecutor(
        override val tier: PrivilegeTier,
        private val available: Boolean,
        private val permission: PermissionStatus = PermissionStatus(true, "ok"),
    ) : ShellExecutor {
        override suspend fun execute(cmd: String, identity: ShellIdentity): ShellResult =
            ShellResult(success = available, stdout = cmd, stderr = "", exitCode = if (available) 0 else -1)

        override fun isAvailable(): Boolean = available

        override fun hasPermission(): PermissionStatus = permission
    }

    private fun tool(name: String, tier: PrivilegeTier) = ToolSpec(
        name = name,
        description = name,
        parameters = JsonSchema.empty,
        tier = tier,
    )

    @Test
    fun normalTierReturnsTheInjectedExecutor() {
        val normal = FakeShellExecutor(PrivilegeTier.NORMAL, available = true)
        val factory = ShellExecutorFactoryImpl(normal = normal)
        assertSame(normal, factory.executorFor(PrivilegeTier.NORMAL))
        assertEquals(setOf(PrivilegeTier.NORMAL), factory.availableTiers())
    }

    @Test
    fun missingPrivilegedExecutorsFallBackToUnavailablePlaceholders() {
        val normal = FakeShellExecutor(PrivilegeTier.NORMAL, available = true)
        val factory = ShellExecutorFactoryImpl(normal = normal)
        val shizuku = factory.executorFor(PrivilegeTier.SHIZUKU)
        val root = factory.executorFor(PrivilegeTier.ROOT)
        assertTrue(shizuku is UnavailableShellExecutor)
        assertTrue(root is UnavailableShellExecutor)
        assertEquals(PrivilegeTier.SHIZUKU, shizuku.tier)
        assertEquals(PrivilegeTier.ROOT, root.tier)
        assertFalse(shizuku.isAvailable())
        assertFalse(root.isAvailable())
        assertEquals(PermissionStatus(granted = false, reason = "Shizuku 不可用"), shizuku.hasPermission())
        assertEquals(PermissionStatus(granted = false, reason = "Root 不可用"), root.hasPermission())
    }

    @Test
    fun injectedPrivilegedExecutorsAreReturnedAndCountAsAvailable() {
        val normal = FakeShellExecutor(PrivilegeTier.NORMAL, available = true)
        val shizuku = FakeShellExecutor(PrivilegeTier.SHIZUKU, available = true)
        val root = FakeShellExecutor(PrivilegeTier.ROOT, available = false)
        val factory = ShellExecutorFactoryImpl(normal = normal, shizuku = shizuku, root = root)
        assertSame(shizuku, factory.executorFor(PrivilegeTier.SHIZUKU))
        assertSame(root, factory.executorFor(PrivilegeTier.ROOT))
        assertEquals(setOf(PrivilegeTier.NORMAL, PrivilegeTier.SHIZUKU), factory.availableTiers())
    }

    @Test
    fun unavailableNormalExecutorIsExcludedFromAvailableTiers() {
        val normal = FakeShellExecutor(PrivilegeTier.NORMAL, available = false)
        val root = FakeShellExecutor(PrivilegeTier.ROOT, available = true)
        val factory = ShellExecutorFactoryImpl(normal = normal, root = root)
        assertEquals(setOf(PrivilegeTier.ROOT), factory.availableTiers())
    }

    @Test
    fun filterToolsKeepsOnlyToolsWhoseTierIsAvailable() {
        val normal = FakeShellExecutor(PrivilegeTier.NORMAL, available = true)
        val shizuku = FakeShellExecutor(PrivilegeTier.SHIZUKU, available = false)
        val factory = ShellExecutorFactoryImpl(normal = normal, shizuku = shizuku)
        val tools = listOf(
            tool("alpha", PrivilegeTier.NORMAL),
            tool("beta", PrivilegeTier.SHIZUKU),
            tool("gamma", PrivilegeTier.ROOT),
            tool("delta", PrivilegeTier.NORMAL),
        )
        assertEquals(listOf("alpha", "delta"), factory.filterTools(tools).map { it.name })
        assertEquals(0, factory.filterTools(emptyList()).size)
    }
}

class UnavailableShellExecutorTest {

    private val executor = UnavailableShellExecutor(PrivilegeTier.ROOT, "Root 不可用")
    private val permission = PermissionStatus(granted = false, reason = "Root 不可用")

    @Test
    fun executeReturnsFailureCarryingTheReason() {
        val result = runBlocking {
            executor.execute("id", ShellIdentity.DEFAULT)
        }
        assertEquals(ShellResult(success = false, stdout = "", stderr = "Root 不可用", exitCode = -1), result)
        assertFalse(result.success)
        assertEquals("", result.stdout)
        assertEquals(-1, result.exitCode)
    }

    @Test
    fun reportsItselfUnavailableAndDeniesPermissionWithTheSameReason() {
        assertEquals(PrivilegeTier.ROOT, executor.tier)
        assertFalse(executor.isAvailable())
        assertEquals(permission, executor.hasPermission())
        assertFalse(executor.hasPermission().granted)
        assertEquals("Root 不可用", executor.hasPermission().reason)
    }
}
