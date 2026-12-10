package com.simpletunnelssh.android.core.models

import java.util.UUID

class TunnelPort(
    var id: UUID = UUID.randomUUID(),
    var description: String = "",
    var isEnabled: Boolean = true,
    var localPort: Int = 0,
    var remoteHost: String = "localhost",
    var remotePort: Int = 0,
) {
    fun deepClone(): TunnelPort = TunnelPort(
        id = id,
        description = description,
        isEnabled = isEnabled,
        localPort = localPort,
        remoteHost = remoteHost,
        remotePort = remotePort,
    )
}
