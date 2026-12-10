package com.simpletunnelssh.android.core.models

import java.util.UUID

class TunnelGroup(
    var id: UUID = UUID.randomUUID(),
    var name: String = "",
    var isEnabled: Boolean = true,
    var ports: MutableList<TunnelPort> = mutableListOf(),
) {
    fun deepClone(): TunnelGroup = TunnelGroup(
        id = id,
        name = name,
        isEnabled = isEnabled,
        ports = ports.map { it.deepClone() }.toMutableList(),
    )
}
