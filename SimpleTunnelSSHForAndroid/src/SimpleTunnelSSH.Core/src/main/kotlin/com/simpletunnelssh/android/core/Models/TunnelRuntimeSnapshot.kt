package com.simpletunnelssh.android.core.models

import java.time.Instant
import java.util.UUID

class TunnelRuntimeSnapshot(
    var isActive: Boolean = false,
    var isConnecting: Boolean = false,
    var isAwaitingAuthentication: Boolean = false,
    var isFaulted: Boolean = false,
    var connectionId: UUID? = null,
    var faultedConnectionId: UUID? = null,
    var activeGroupIds: MutableList<UUID> = mutableListOf(),
    var statusText: String = "Idle",
    var connectedAtUtc: Instant? = null,
    var lastError: String = "",
) {
    fun deepClone(): TunnelRuntimeSnapshot = TunnelRuntimeSnapshot(
        isActive = isActive,
        isConnecting = isConnecting,
        isAwaitingAuthentication = isAwaitingAuthentication,
        isFaulted = isFaulted,
        connectionId = connectionId,
        faultedConnectionId = faultedConnectionId,
        activeGroupIds = activeGroupIds.toMutableList(),
        statusText = statusText,
        connectedAtUtc = connectedAtUtc,
        lastError = lastError,
    )

    companion object {
        fun idle(): TunnelRuntimeSnapshot = TunnelRuntimeSnapshot(statusText = "Idle")
    }
}
