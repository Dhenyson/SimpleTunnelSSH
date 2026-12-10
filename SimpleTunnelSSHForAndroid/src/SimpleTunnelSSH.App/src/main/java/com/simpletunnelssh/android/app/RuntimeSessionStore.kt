package com.simpletunnelssh.android.app

import com.google.gson.GsonBuilder
import java.io.File
import java.util.UUID

class RuntimeSessionState(
    var connectionId: UUID? = null,
    var activeGroupIds: MutableList<UUID> = mutableListOf(),
    var shouldRestore: Boolean = false,
)

class RuntimeSessionStore(
    private val file: File,
) {
    private val gson = GsonBuilder().setPrettyPrinting().create()

    fun load(): RuntimeSessionState {
        if (!file.exists()) {
            return RuntimeSessionState()
        }

        return runCatching {
            gson.fromJson(file.readText(Charsets.UTF_8), RuntimeSessionState::class.java) ?: RuntimeSessionState()
        }.getOrDefault(RuntimeSessionState())
    }

    fun save(state: RuntimeSessionState) {
        file.parentFile?.mkdirs()
        file.writeText(gson.toJson(state), Charsets.UTF_8)
    }

    fun clear() {
        if (file.exists()) {
            file.delete()
        }
    }
}
