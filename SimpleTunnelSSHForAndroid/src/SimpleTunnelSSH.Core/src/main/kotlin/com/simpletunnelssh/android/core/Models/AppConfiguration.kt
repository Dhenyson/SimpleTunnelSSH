package com.simpletunnelssh.android.core.models

import java.util.UUID

class AppConfiguration(
    var schemaVersion: Int = 2,
    var lastSelectedConnectionId: UUID? = null,
    var settings: AppSettings = AppSettings(),
    var connections: MutableList<SshConnectionProfile> = mutableListOf(),
) {
    fun deepClone(): AppConfiguration = AppConfiguration(
        schemaVersion = schemaVersion,
        lastSelectedConnectionId = lastSelectedConnectionId,
        settings = settings.deepClone(),
        connections = connections.map { it.deepClone() }.toMutableList(),
    )
}
