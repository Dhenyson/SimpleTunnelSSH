package com.simpletunnelssh.android.core.services

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.simpletunnelssh.android.core.models.AppConfiguration
import com.simpletunnelssh.android.core.models.AppSettings
import com.simpletunnelssh.android.core.models.SshConnectionProfile
import com.simpletunnelssh.android.core.models.TunnelGroup
import com.simpletunnelssh.android.core.models.TunnelPort
import java.io.File
import java.util.UUID

class JsonConfigurationStore(
    private val configurationFile: File,
) {
    fun load(): AppConfiguration = loadDocument(configurationFile, tolerateInvalidContent = true)

    fun save(configuration: AppConfiguration) {
        writeDocument(configurationFile, configuration)
    }

    fun importConfiguration(file: File): AppConfiguration = loadDocument(file, tolerateInvalidContent = false)

    fun exportConfiguration(configuration: AppConfiguration, file: File) {
        writeDocument(file, configuration)
    }

    companion object {
        private val gson = GsonBuilder().setPrettyPrinting().create()

        fun parse(json: String): AppConfiguration {
            if (json.isBlank()) {
                return AppConfiguration()
            }

            val root = JsonParser.parseString(json).asJsonObject
            return normalizeConfiguration(configurationFromJson(root))
        }

        fun serialize(configuration: AppConfiguration): String {
            return gson.toJson(toJson(normalizeConfiguration(configuration)))
        }

        private fun toJson(port: TunnelPort): JsonObject = JsonObject().apply {
            addProperty("id", port.id.toString())
            addProperty("description", port.description)
            addProperty("isEnabled", port.isEnabled)
            addProperty("localPort", port.localPort)
            addProperty("remoteHost", port.remoteHost)
            addProperty("remotePort", port.remotePort)
        }

        private fun toJson(group: TunnelGroup): JsonObject = JsonObject().apply {
            addProperty("id", group.id.toString())
            addProperty("name", group.name)
            addProperty("isEnabled", group.isEnabled)
            add("ports", JsonArray().apply { group.ports.forEach { add(toJson(it)) } })
        }

        private fun toJson(connection: SshConnectionProfile): JsonObject = JsonObject().apply {
            addProperty("id", connection.id.toString())
            addProperty("name", connection.name)
            addProperty("host", connection.host)
            addProperty("port", connection.port)
            addProperty("userName", connection.userName)
            addProperty("identityFilePath", connection.identityFilePath)
            addProperty("useManagedKey", connection.useManagedKey)
            add("groups", JsonArray().apply { connection.groups.forEach { add(toJson(it)) } })
        }

        private fun toJson(settings: AppSettings): JsonObject = JsonObject().apply {
            addProperty("launchAtWindowsStartup", settings.launchAtStartup)
            addProperty("startMinimizedToTray", settings.startMinimizedToTray)
            addProperty("windowWidth", settings.windowWidth)
            addProperty("windowHeight", settings.windowHeight)
            add("groupColumnWidths", toJsonArray(settings.groupColumnWidths))
            add("portColumnWidths", toJsonArray(settings.portColumnWidths))
            add("logColumnWidths", toJsonArray(settings.logColumnWidths))
        }

        private fun toJson(configuration: AppConfiguration): JsonObject = JsonObject().apply {
            addProperty("schemaVersion", configuration.schemaVersion)
            configuration.lastSelectedConnectionId?.let { addProperty("lastSelectedConnectionId", it.toString()) }
            add("settings", toJson(configuration.settings))
            add("connections", JsonArray().apply { configuration.connections.forEach { add(toJson(it)) } })
        }

        private fun configurationFromJson(root: JsonObject): AppConfiguration {
            val configuration = AppConfiguration()
            configuration.schemaVersion = root.optionalInt("schemaVersion", 2)
            configuration.lastSelectedConnectionId = root.optionalUuid("lastSelectedConnectionId")

            root.optionalObject("settings")?.let { configuration.settings = settingsFromJson(it) }
            root.optionalArray("connections")?.forEachObject {
                configuration.connections.add(connectionFromJson(it))
            }

            return configuration
        }

        private fun settingsFromJson(objectValue: JsonObject): AppSettings {
            return AppSettings(
                launchAtStartup = objectValue.optionalBoolean(
                    "launchAtSystemStartup",
                    objectValue.optionalBoolean("launchAtWindowsStartup", false),
                ),
                startMinimizedToTray = objectValue.optionalBoolean("startMinimizedToTray", false),
                windowWidth = objectValue.optionalInt("windowWidth", AppSettings.DefaultWindowWidth),
                windowHeight = objectValue.optionalInt("windowHeight", AppSettings.DefaultWindowHeight),
                groupColumnWidths = readIntArray(
                    objectValue.optionalArray("groupColumnWidths"),
                    AppSettings.createDefaultGroupColumnWidths(),
                ).toMutableList(),
                portColumnWidths = readIntArray(
                    objectValue.optionalArray("portColumnWidths"),
                    AppSettings.createDefaultPortColumnWidths(),
                ).toMutableList(),
                logColumnWidths = readIntArray(
                    objectValue.optionalArray("logColumnWidths"),
                    AppSettings.createDefaultLogColumnWidths(),
                ).toMutableList(),
            )
        }

        private fun connectionFromJson(objectValue: JsonObject): SshConnectionProfile {
            val connection = SshConnectionProfile(
                id = objectValue.optionalUuid("id") ?: UUID.randomUUID(),
                name = objectValue.optionalString("name"),
                host = objectValue.optionalString("host"),
                port = objectValue.optionalInt("port", 22),
                userName = objectValue.optionalString("userName"),
                identityFilePath = objectValue.optionalString("identityFilePath"),
                useManagedKey = objectValue.optionalBoolean("useManagedKey", false),
            )

            objectValue.optionalArray("groups")?.forEachObject {
                connection.groups.add(groupFromJson(it))
            }

            return connection
        }

        private fun groupFromJson(objectValue: JsonObject): TunnelGroup {
            val group = TunnelGroup(
                id = objectValue.optionalUuid("id") ?: UUID.randomUUID(),
                name = objectValue.optionalString("name"),
                isEnabled = objectValue.optionalBoolean("isEnabled", true),
            )

            objectValue.optionalArray("ports")?.forEachObject {
                group.ports.add(portFromJson(it))
            }

            return group
        }

        private fun portFromJson(objectValue: JsonObject): TunnelPort {
            return TunnelPort(
                id = objectValue.optionalUuid("id") ?: UUID.randomUUID(),
                description = objectValue.optionalString("description"),
                isEnabled = objectValue.optionalBoolean("isEnabled", true),
                localPort = objectValue.optionalInt("localPort", 0),
                remoteHost = objectValue.optionalString("remoteHost").ifBlank { "localhost" },
                remotePort = objectValue.optionalInt("remotePort", 0),
            )
        }

        private fun normalizeConfiguration(original: AppConfiguration): AppConfiguration {
            val configuration = original.deepClone()
            configuration.schemaVersion = 2

            if (configuration.settings.windowWidth < 760) {
                configuration.settings.windowWidth = AppSettings.DefaultWindowWidth
            }

            if (configuration.settings.windowHeight < 520) {
                configuration.settings.windowHeight = AppSettings.DefaultWindowHeight
            }

            configuration.settings.groupColumnWidths = normalizeColumnWidths(
                configuration.settings.groupColumnWidths,
                AppSettings.createDefaultGroupColumnWidths(),
            ).toMutableList()
            configuration.settings.portColumnWidths = normalizeColumnWidths(
                configuration.settings.portColumnWidths,
                AppSettings.createDefaultPortColumnWidths(),
            ).toMutableList()
            configuration.settings.logColumnWidths = normalizeColumnWidths(
                configuration.settings.logColumnWidths,
                AppSettings.createDefaultLogColumnWidths(),
            ).toMutableList()

            configuration.connections.forEach { connection ->
                if (connection.host.isBlank()) {
                    connection.host = connection.host.trim()
                }

                connection.host = connection.host.trim()
                connection.userName = connection.userName.trim()
                connection.identityFilePath = connection.identityFilePath.trim()

                if (connection.port <= 0) {
                    connection.port = 22
                }

                connection.name = if (connection.name.trim().isEmpty()) {
                    connection.getEndpointLabel()
                } else {
                    connection.name.trim()
                }

                connection.groups.forEach { group ->
                    group.name = group.name.trim().ifEmpty { "Group" }

                    var hasEnabledPort = false
                    group.ports.forEach { port ->
                        port.description = port.description.trim()
                        port.remoteHost = port.remoteHost.trim().ifEmpty { "localhost" }

                        if (port.remotePort <= 0) {
                            port.remotePort = port.localPort
                        }

                        if (port.isEnabled) {
                            hasEnabledPort = true
                        }
                    }

                    if (!hasEnabledPort) {
                        group.isEnabled = false
                    }
                }
            }

            if (configuration.connections.none { it.id == configuration.lastSelectedConnectionId }) {
                configuration.lastSelectedConnectionId = configuration.connections.firstOrNull()?.id
            }

            return configuration
        }

        private fun normalizeColumnWidths(widths: List<Int>, defaults: List<Int>): List<Int> {
            if (widths.size != defaults.size) {
                return defaults
            }

            return widths.mapIndexed { index, value ->
                if (value < 24) defaults[index] else value
            }
        }

        private fun readIntArray(array: JsonArray?, fallback: List<Int>): List<Int> {
            if (array == null) {
                return fallback
            }

            return array.mapNotNull { element ->
                if (element.isJsonPrimitive && element.asJsonPrimitive.isNumber) {
                    element.asInt
                } else {
                    null
                }
            }
        }

        private fun toJsonArray(values: List<Int>): JsonArray = JsonArray().apply {
            values.forEach { add(it) }
        }

        private fun loadDocument(file: File, tolerateInvalidContent: Boolean): AppConfiguration {
            if (!file.exists()) {
                return AppConfiguration()
            }

            return if (tolerateInvalidContent) {
                runCatching {
                    parse(file.readText(Charsets.UTF_8))
                }.getOrElse {
                    quarantineInvalidFile(file)
                    AppConfiguration()
                }
            } else {
                parse(file.readText(Charsets.UTF_8))
            }
        }

        private fun quarantineInvalidFile(file: File) {
            runCatching {
                val quarantinedFile = File(file.parentFile ?: file.absoluteFile.parentFile, "${file.name}.invalid.${System.currentTimeMillis()}")
                if (!file.renameTo(quarantinedFile)) {
                    file.delete()
                }
            }
        }

        private fun writeDocument(file: File, configuration: AppConfiguration) {
            file.parentFile?.mkdirs()
            val tempFile = File(file.parentFile ?: file.absoluteFile.parentFile, "${file.name}.tmp")
            tempFile.writeText(serialize(configuration), Charsets.UTF_8)

            if (file.exists() && !file.delete()) {
                throw IllegalStateException("Unable to replace ${file.absolutePath}.")
            }

            if (!tempFile.renameTo(file)) {
                throw IllegalStateException("Unable to commit ${file.absolutePath}.")
            }
        }

        private fun JsonObject.optionalObject(name: String): JsonObject? {
            return takeIf { has(name) && get(name).isJsonObject }?.getAsJsonObject(name)
        }

        private fun JsonObject.optionalArray(name: String): JsonArray? {
            return takeIf { has(name) && get(name).isJsonArray }?.getAsJsonArray(name)
        }

        private fun JsonObject.optionalString(name: String): String {
            return takeIf { has(name) && get(name).isJsonPrimitive }?.get(name)?.asString ?: ""
        }

        private fun JsonObject.optionalInt(name: String, fallback: Int): Int {
            return takeIf { has(name) && get(name).isJsonPrimitive }?.get(name)?.asInt ?: fallback
        }

        private fun JsonObject.optionalBoolean(name: String, fallback: Boolean): Boolean {
            return takeIf { has(name) && get(name).isJsonPrimitive }?.get(name)?.asBoolean ?: fallback
        }

        private fun JsonObject.optionalUuid(name: String): UUID? {
            val rawValue = optionalString(name).trim()
            return runCatching { if (rawValue.isEmpty()) null else UUID.fromString(rawValue) }.getOrNull()
        }

        private inline fun JsonArray.forEachObject(action: (JsonObject) -> Unit) {
            forEach { element: JsonElement ->
                if (element.isJsonObject) {
                    action(element.asJsonObject)
                }
            }
        }
    }
}
