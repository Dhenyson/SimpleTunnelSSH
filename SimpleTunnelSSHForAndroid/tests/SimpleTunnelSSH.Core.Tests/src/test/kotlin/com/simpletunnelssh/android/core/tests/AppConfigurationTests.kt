package com.simpletunnelssh.android.core.tests

import com.simpletunnelssh.android.core.models.AppConfiguration
import com.simpletunnelssh.android.core.models.SshConnectionProfile
import com.simpletunnelssh.android.core.models.TunnelGroup
import com.simpletunnelssh.android.core.models.TunnelPort
import com.simpletunnelssh.android.core.services.JsonConfigurationStore
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class AppConfigurationTests {

    @Test
    fun `default schema version stays compatible with desktop builds`() {
        assertEquals(2, AppConfiguration().schemaVersion)
    }

    @Test
    fun `json serialization keeps desktop compatible field names`() {
        val configuration = AppConfiguration().apply {
            val connection = SshConnectionProfile().apply {
                name = "Development"
                host = "dev.example.com"
                userName = "root"
                groups += TunnelGroup().apply {
                    name = "Web"
                    ports += TunnelPort().apply {
                        localPort = 3000
                        remoteHost = "localhost"
                        remotePort = 3000
                    }
                }
            }

            connections += connection
            lastSelectedConnectionId = connection.id
        }

        val json = JsonConfigurationStore.serialize(configuration)

        assertTrue(json.contains("\"schemaVersion\""))
        assertTrue(json.contains("\"launchAtWindowsStartup\""))
        assertTrue(json.contains("\"identityFilePath\""))
        assertTrue(json.contains("\"groups\""))
        assertTrue(json.contains("\"ports\""))
    }

    @Test
    fun `loading malformed local configuration falls back to defaults and quarantines file`() {
        val tempDirectory = createTempDir(prefix = "simpletunnelssh-config-test-")
        try {
            val configFile = File(tempDirectory, "config.json")
            configFile.writeText("{ invalid json", Charsets.UTF_8)

            val loaded = JsonConfigurationStore(configFile).load()

            assertEquals(2, loaded.schemaVersion)
            assertTrue(loaded.connections.isEmpty())
            assertFalse(configFile.exists())
            assertNotNull(tempDirectory.listFiles()?.firstOrNull { it.name.startsWith("config.json.invalid.") })
        } finally {
            tempDirectory.deleteRecursively()
        }
    }

    @Test
    fun `useManagedKey round trips through json`() {
        val configuration = AppConfiguration().apply {
            connections += SshConnectionProfile().apply {
                name = "Managed"
                host = "dev.example.com"
                userName = "root"
                identityFilePath = "/keep/this/path"
                useManagedKey = true
            }
        }

        val json = JsonConfigurationStore.serialize(configuration)
        val parsed = JsonConfigurationStore.parse(json)

        assertTrue(json.contains("\"useManagedKey\": true"))
        assertTrue(parsed.connections.single().useManagedKey)
        assertEquals("/keep/this/path", parsed.connections.single().identityFilePath)
        assertTrue(parsed.connections.single().deepClone().useManagedKey)
    }

    @Test
    fun `missing useManagedKey defaults to false`() {
        val json = """
            {
              "schemaVersion": 2,
              "connections": [
                { "id": "6f1c3d1e-9a52-4f0e-8a51-2b0f3b7c9d10", "name": "Old", "host": "old.example.com", "userName": "root", "identityFilePath": "" }
              ]
            }
        """.trimIndent()

        val parsed = JsonConfigurationStore.parse(json)

        assertFalse(parsed.connections.single().useManagedKey)
    }
}
