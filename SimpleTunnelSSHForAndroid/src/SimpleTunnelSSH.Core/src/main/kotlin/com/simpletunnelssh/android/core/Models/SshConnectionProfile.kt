package com.simpletunnelssh.android.core.models

import java.util.UUID

class SshConnectionProfile(
    var id: UUID = UUID.randomUUID(),
    var name: String = "",
    var host: String = "",
    var port: Int = 22,
    var userName: String = "",
    var identityFilePath: String = "",
    var useManagedKey: Boolean = false,
    var groups: MutableList<TunnelGroup> = mutableListOf(),
) {
    fun deepClone(): SshConnectionProfile = SshConnectionProfile(
        id = id,
        name = name,
        host = host,
        port = port,
        userName = userName,
        identityFilePath = identityFilePath,
        useManagedKey = useManagedKey,
        groups = groups.map { it.deepClone() }.toMutableList(),
    )

    fun getEndpointLabel(): String = if (userName.trim().isEmpty()) {
        "${host.trim()}:$port"
    } else {
        "${userName.trim()}@${host.trim()}:$port"
    }
}
