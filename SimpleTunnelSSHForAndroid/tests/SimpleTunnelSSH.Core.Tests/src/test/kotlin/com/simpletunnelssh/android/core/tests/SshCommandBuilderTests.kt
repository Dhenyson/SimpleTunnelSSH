package com.simpletunnelssh.android.core.tests

import com.simpletunnelssh.android.core.models.SshConnectionProfile
import com.simpletunnelssh.android.core.models.TunnelGroup
import com.simpletunnelssh.android.core.models.TunnelPort
import com.simpletunnelssh.android.core.services.SshCommandBuilder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SshCommandBuilderTests {

    @Test
    fun `builder includes enabled forwards and ssh options`() {
        val connection = SshConnectionProfile().apply {
            host = "dev.dhenyson.com"
            userName = "root"
        }
        val group = TunnelGroup().apply {
            name = "Web"
            ports += TunnelPort(localPort = 3000, remoteHost = "localhost", remotePort = 3000)
            ports += TunnelPort(localPort = 5432, remoteHost = "localhost", remotePort = 5432)
        }

        val arguments = SshCommandBuilder.buildArguments(connection, listOf(group))

        assertTrue(arguments.contains("-N"))
        assertTrue(arguments.contains("-T"))
        assertTrue(arguments.contains("3000:localhost:3000"))
        assertTrue(arguments.contains("5432:localhost:5432"))
        assertTrue(arguments.contains("ServerAliveInterval=60"))
        assertTrue(arguments.contains("ServerAliveCountMax=3"))
        assertEquals("root@dev.dhenyson.com", arguments.last())
    }

    @Test
    fun `builder skips disabled ports`() {
        val connection = SshConnectionProfile().apply {
            host = "dev.dhenyson.com"
            userName = "root"
        }
        val group = TunnelGroup().apply {
            name = "Web"
            ports += TunnelPort(localPort = 3000, remoteHost = "localhost", remotePort = 3000)
            ports += TunnelPort(isEnabled = false, localPort = 4017, remoteHost = "localhost", remotePort = 4017)
        }

        val arguments = SshCommandBuilder.buildArguments(connection, listOf(group))

        assertTrue(arguments.contains("3000:localhost:3000"))
        assertFalse(arguments.contains("4017:localhost:4017"))
    }

    @Test
    fun `managed key adds identity and IdentitiesOnly`() {
        val connection = SshConnectionProfile().apply {
            host = "dev.dhenyson.com"
            userName = "root"
            identityFilePath = "/home/user/.ssh/custom_key"
            useManagedKey = true
        }
        val group = TunnelGroup().apply { ports += TunnelPort(localPort = 3000, remoteHost = "localhost", remotePort = 3000) }

        val arguments = SshCommandBuilder.buildArguments(connection, listOf(group), "/data/keys/abc/id_ed25519")

        val identityIndex = arguments.indexOf("-i")
        assertTrue(identityIndex >= 0)
        assertEquals("/data/keys/abc/id_ed25519", arguments[identityIndex + 1])
        assertTrue(arguments.contains("IdentitiesOnly=yes"))
        assertFalse(arguments.contains("/home/user/.ssh/custom_key"))
        assertEquals("root@dev.dhenyson.com", arguments.last())
    }

    @Test
    fun `custom identity file is unchanged`() {
        val connection = SshConnectionProfile().apply {
            host = "dev.dhenyson.com"
            userName = "root"
            identityFilePath = " /home/user/.ssh/custom_key "
        }
        val group = TunnelGroup().apply { ports += TunnelPort(localPort = 3000, remoteHost = "localhost", remotePort = 3000) }

        val arguments = SshCommandBuilder.buildArguments(connection, listOf(group), "/data/keys/abc/id_ed25519")

        assertEquals("/home/user/.ssh/custom_key", arguments[arguments.indexOf("-i") + 1])
        assertFalse(arguments.contains("IdentitiesOnly=yes"))
        assertFalse(arguments.contains("/data/keys/abc/id_ed25519"))
    }

    @Test
    fun `no key adds no identity option`() {
        val connection = SshConnectionProfile().apply {
            host = "dev.dhenyson.com"
            userName = "root"
        }
        val group = TunnelGroup().apply { ports += TunnelPort(localPort = 3000, remoteHost = "localhost", remotePort = 3000) }

        val arguments = SshCommandBuilder.buildArguments(connection, listOf(group))

        assertFalse(arguments.contains("-i"))
        assertFalse(arguments.contains("IdentitiesOnly=yes"))
    }
}
