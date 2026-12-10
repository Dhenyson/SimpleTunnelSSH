package com.simpletunnelssh.android.app

import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File
import java.util.UUID

class RuntimeSessionState(
    var connectionId: UUID? = null,
    var activeGroupIds: MutableList<UUID> = mutableListOf(),
    var shouldRestore: Boolean = false,
)

private class RuntimeSessionsDocument(
    var sessions: MutableList<RuntimeSessionState> = mutableListOf(),
)

/**
 * Persists every running session so they can be restored on boot.
 * Format: `{ "sessions": [ { connectionId, activeGroupIds, shouldRestore } ] }`.
 * The previous single-session format (`{ connectionId, activeGroupIds, shouldRestore }`) is still read.
 */
class RuntimeSessionStore(
    private val file: File,
) {
    private val gson = GsonBuilder().setPrettyPrinting().create()

    fun load(): List<RuntimeSessionState> {
        if (!file.exists()) {
            return emptyList()
        }

        return runCatching {
            val root = JsonParser.parseString(file.readText(Charsets.UTF_8))

            if (!root.isJsonObject) {
                return@runCatching emptyList()
            }

            val rootObject: JsonObject = root.asJsonObject
            val states = if (rootObject.has("sessions") && rootObject.get("sessions").isJsonArray) {
                rootObject.getAsJsonArray("sessions").mapNotNull { element ->
                    runCatching { gson.fromJson(element, RuntimeSessionState::class.java) }.getOrNull()
                }
            } else {
                listOfNotNull(gson.fromJson(rootObject, RuntimeSessionState::class.java))
            }

            states
                .filter { it.shouldRestore && it.connectionId != null }
                .distinctBy { it.connectionId }
                .map { state ->
                    RuntimeSessionState(
                        connectionId = state.connectionId,
                        activeGroupIds = (state.activeGroupIds as List<UUID?>?).orEmpty().filterNotNull().toMutableList(),
                        shouldRestore = true,
                    )
                }
        }.getOrDefault(emptyList())
    }

    fun save(states: List<RuntimeSessionState>) {
        if (states.isEmpty()) {
            clear()
            return
        }

        file.parentFile?.mkdirs()
        file.writeText(gson.toJson(RuntimeSessionsDocument(states.toMutableList())), Charsets.UTF_8)
    }

    fun clear() {
        if (file.exists()) {
            file.delete()
        }
    }
}
