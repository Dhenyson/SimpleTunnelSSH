package com.simpletunnelssh.android.core.tests

import com.simpletunnelssh.android.core.models.SshConnectionProfile
import com.simpletunnelssh.android.core.models.TunnelGroup
import com.simpletunnelssh.android.core.models.TunnelPort
import com.simpletunnelssh.android.core.services.AuthenticationPromptHost
import com.simpletunnelssh.android.core.services.AuthenticationPromptRequest
import com.simpletunnelssh.android.core.services.TunnelRuntimeManager
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class TunnelRuntimeManagerTests {

    private object NoPromptHost : AuthenticationPromptHost {
        override suspend fun requestSecret(request: AuthenticationPromptRequest): String? = null

        override suspend fun requestConfirmation(request: AuthenticationPromptRequest): Boolean = false
    }

    private fun closedLoopbackPort(): Int {
        return ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
    }

    private fun connection(name: String, sshPort: Int, localPort: Int): Pair<SshConnectionProfile, List<TunnelGroup>> {
        val group = TunnelGroup(name = "$name group").apply {
            ports += TunnelPort(localPort = localPort, remoteHost = "localhost", remotePort = 80)
            ports += TunnelPort(isEnabled = false, localPort = localPort + 1, remoteHost = "localhost", remotePort = 81)
        }
        val profile = SshConnectionProfile(name = name, host = "127.0.0.1", port = sshPort, userName = "nobody").apply {
            groups += group
        }
        return profile to listOf(group)
    }

    @Test
    fun `identity resolution prefers the managed key only when enabled`() {
        val profile = SshConnectionProfile(identityFilePath = " /custom/key ")
        assertEquals("/custom/key", TunnelRuntimeManager.resolveIdentityFilePath(profile, "/managed/key"))
        profile.useManagedKey = true
        assertEquals("/managed/key", TunnelRuntimeManager.resolveIdentityFilePath(profile, "/managed/key"))
    }

    @Test
    fun `two activated connections stay registered and deactivating one keeps the other`() = runBlocking {
        val manager = TunnelRuntimeManager(NoPromptHost)
        val sshPort = closedLoopbackPort()
        val (first, firstGroups) = connection("First", sshPort, 41001)
        val (second, secondGroups) = connection("Second", sshPort, 41002)

        try {
            manager.activate(first, firstGroups)
            manager.activate(second, secondGroups)

            assertEquals(setOf(first.id, second.id), manager.snapshots.value.keys)
            assertTrue(manager.hasSession(first.id))
            assertTrue(manager.hasSession(second.id))
            assertEquals(first.id, manager.snapshot(first.id).connectionId)
            assertEquals(second.id, manager.snapshot(second.id).connectionId)

            val forwards = manager.activeForwards()
                .filter { manager.isSessionDesired(it.connectionId) }
                .map { it.connectionName to it.localPort }
                .toSet()
            if (manager.isSessionDesired(first.id) && manager.isSessionDesired(second.id)) {
                assertEquals(setOf("First" to 41001, "Second" to 41002), forwards)
            }

            manager.deactivate(first.id)

            assertFalse(manager.hasSession(first.id))
            assertTrue(manager.hasSession(second.id))
            assertEquals(setOf(second.id), manager.snapshots.value.keys)
            assertEquals("Idle", manager.snapshot(first.id).statusText)
            assertTrue(manager.activeForwards().none { it.connectionId == first.id })
            assertTrue(manager.recentLogs().any { it.message.startsWith("[First] ") })
            assertTrue(manager.recentLogs().any { it.message.startsWith("[Second] ") })
        } finally {
            manager.deactivateAll()
        }

        assertTrue(manager.snapshots.value.isEmpty())
        assertFalse(manager.hasAnySession())
    }
}
