package com.simpletunnelssh.android.core.tests

import com.simpletunnelssh.android.core.models.ActiveForward
import com.simpletunnelssh.android.core.models.PortConflictKind
import com.simpletunnelssh.android.core.models.TunnelGroup
import com.simpletunnelssh.android.core.models.TunnelPort
import com.simpletunnelssh.android.core.services.PortConflictDetector
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PortConflictDetectorTests {

    @Test
    fun `detect finds enabled duplicate local ports`() {
        val development = TunnelGroup().apply {
            name = "Development"
            ports += TunnelPort(localPort = 3000, remoteHost = "localhost", remotePort = 3000)
        }
        val production = TunnelGroup().apply {
            name = "Production"
            ports += TunnelPort(localPort = 3000, remoteHost = "localhost", remotePort = 3000)
        }

        val conflicts = PortConflictDetector.detect(listOf(development, production))

        assertEquals(1, conflicts.size)
        assertEquals(3000, conflicts.first().localPort)
    }

    @Test
    fun `detect ignores disabled ports`() {
        val first = TunnelGroup().apply {
            name = "Development"
            ports += TunnelPort(isEnabled = false, localPort = 3000, remoteHost = "localhost", remotePort = 3000)
        }
        val second = TunnelGroup().apply {
            name = "Production"
            ports += TunnelPort(localPort = 3000, remoteHost = "localhost", remotePort = 3000)
        }

        assertTrue(PortConflictDetector.detect(listOf(first, second)).isEmpty())
    }

    @Test
    fun `full detection reports same connection conflicts with their kind and message`() {
        val first = TunnelGroup(name = "Development").apply { ports += TunnelPort(localPort = 5432, remotePort = 5432) }
        val second = TunnelGroup(name = "Production").apply { ports += TunnelPort(localPort = 5432, remotePort = 5432) }

        val conflicts = PortConflictDetector.detect(UUID.randomUUID(), listOf(first, second), emptyList()) { true }

        assertEquals(1, conflicts.size)
        assertEquals(PortConflictKind.SameConnection, conflicts.first().kind)
        assertEquals(
            "Local port 5432 is used by both groups 'Development' and 'Production' of this connection.",
            PortConflictDetector.describe(conflicts.first()),
        )
    }

    @Test
    fun `detect reports ports used by another running connection`() {
        val connectionId = UUID.randomUUID()
        val otherConnectionId = UUID.randomUUID()
        val otherGroupId = UUID.randomUUID()
        val group = TunnelGroup(name = "Database").apply { ports += TunnelPort(localPort = 5432, remotePort = 5432) }
        val forwards = listOf(
            ActiveForward(connectionId = otherConnectionId, connectionName = "Staging", groupId = otherGroupId, groupName = "Postgres", localPort = 5432),
        )
        var probed = false

        val conflicts = PortConflictDetector.detect(connectionId, listOf(group), forwards) { probed = true; false }

        assertEquals(1, conflicts.size)
        val conflict = conflicts.first()
        assertEquals(PortConflictKind.OtherConnection, conflict.kind)
        assertEquals(otherConnectionId, conflict.otherConnectionId)
        assertEquals("Staging", conflict.otherConnectionName)
        assertEquals(group.id, conflict.firstGroupId)
        assertEquals(otherGroupId, conflict.secondGroupId)
        assertFalse(probed, "Ports covered by another connection must not be probed again.")
        assertEquals(
            "Local port 5432 is already used by connection 'Staging' (group 'Postgres').",
            PortConflictDetector.describe(conflict),
        )
    }

    @Test
    fun `detect reports ports already bound by another program`() {
        val group = TunnelGroup(name = "Web").apply {
            ports += TunnelPort(localPort = 3000, remotePort = 3000)
            ports += TunnelPort(localPort = 8080, remotePort = 8080)
        }

        val conflicts = PortConflictDetector.detect(UUID.randomUUID(), listOf(group), emptyList()) { port -> port != 8080 }

        assertEquals(1, conflicts.size)
        assertEquals(PortConflictKind.System, conflicts.first().kind)
        assertEquals(8080, conflicts.first().localPort)
        assertEquals(
            "Local port 8080 is already in use by another program on this device.",
            PortConflictDetector.describe(conflicts.first()),
        )
        assertTrue(PortConflictDetector.buildMessage(conflicts).endsWith("\n\n${PortConflictDetector.ConflictHint}"))
    }

    @Test
    fun `ports forwarded by the connection's own running session are not reported as system conflicts`() {
        val connectionId = UUID.randomUUID()
        val group = TunnelGroup(name = "Web").apply { ports += TunnelPort(localPort = 3000, remotePort = 3000) }
        val ownForwards = listOf(
            ActiveForward(connectionId = connectionId, connectionName = "Self", groupId = group.id, groupName = "Web", localPort = 3000),
        )

        val conflicts = PortConflictDetector.detect(connectionId, listOf(group), ownForwards) { false }

        assertTrue(conflicts.isEmpty())
    }

    @Test
    fun `bind probe detects a port held by a server socket`() {
        java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { socket ->
            assertFalse(PortConflictDetector.isLocalPortBindable(socket.localPort))
        }
    }
}
