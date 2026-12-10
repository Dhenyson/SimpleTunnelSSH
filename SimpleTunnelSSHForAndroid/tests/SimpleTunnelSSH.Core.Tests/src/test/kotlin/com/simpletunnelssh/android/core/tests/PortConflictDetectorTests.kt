package com.simpletunnelssh.android.core.tests

import com.simpletunnelssh.android.core.models.TunnelGroup
import com.simpletunnelssh.android.core.models.TunnelPort
import com.simpletunnelssh.android.core.services.PortConflictDetector
import kotlin.test.Test
import kotlin.test.assertEquals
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
}
