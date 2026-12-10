package com.simpletunnelssh.android.core.services

import com.simpletunnelssh.android.core.models.ActiveForward
import com.simpletunnelssh.android.core.models.PortConflict
import com.simpletunnelssh.android.core.models.PortConflictKind
import com.simpletunnelssh.android.core.models.TunnelGroup
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.UUID

object PortConflictDetector {
    const val ConflictTitle: String = "Port conflict detected"
    const val ConflictHint: String =
        "Disconnect the other connection, stop the program using the port, or change the local port, then try again."

    /**
     * Full conflict detection for activating (or re-applying) [connectionId] with [groups]:
     * 1. same connection, 2. another running connection, 3. a port already bound by another program.
     * [isPortAvailable] is the "can this local port be bound" probe (injectable for tests).
     */
    fun detect(
        connectionId: UUID,
        groups: List<TunnelGroup>,
        activeForwards: List<ActiveForward>,
        isPortAvailable: (Int) -> Boolean,
    ): List<PortConflict> {
        val conflicts = detect(groups).toMutableList()
        val enabledPorts = groups
            .filter { it.isEnabled }
            .flatMap { group -> group.ports.filter { it.isEnabled }.map { port -> group to port.localPort } }
        val otherForwards = activeForwards.filter { it.connectionId != connectionId }
        val ownForwardedPorts = activeForwards
            .filter { it.connectionId == connectionId }
            .mapTo(mutableSetOf()) { it.localPort }
        val otherConnectionPorts = mutableSetOf<Int>()

        for ((group, localPort) in enabledPorts) {
            for (forward in otherForwards) {
                if (forward.localPort != localPort) {
                    continue
                }

                otherConnectionPorts += localPort
                conflicts.add(
                    PortConflict(
                        firstGroupId = group.id,
                        firstGroupName = group.name,
                        secondGroupId = forward.groupId,
                        secondGroupName = forward.groupName,
                        localPort = localPort,
                        kind = PortConflictKind.OtherConnection,
                        otherConnectionId = forward.connectionId,
                        otherConnectionName = forward.connectionName,
                    ),
                )
            }
        }

        val probedPorts = mutableSetOf<Int>()

        for ((group, localPort) in enabledPorts) {
            if (localPort in ownForwardedPorts || localPort in otherConnectionPorts || !probedPorts.add(localPort)) {
                continue
            }

            if (!isPortAvailable(localPort)) {
                conflicts.add(
                    PortConflict(
                        firstGroupId = group.id,
                        firstGroupName = group.name,
                        localPort = localPort,
                        kind = PortConflictKind.System,
                    ),
                )
            }
        }

        return conflicts
    }

    /** Returns true when 127.0.0.1:[localPort] can be bound right now by this process. */
    fun isLocalPortBindable(localPort: Int): Boolean {
        if (localPort !in 1..65535) {
            return false
        }

        return runCatching {
            ServerSocket().use { socket ->
                socket.reuseAddress = true
                socket.bind(InetSocketAddress("127.0.0.1", localPort))
            }
        }.isSuccess
    }

    fun describe(conflict: PortConflict): String = when (conflict.kind) {
        PortConflictKind.SameConnection ->
            "Local port ${conflict.localPort} is used by both groups '${conflict.firstGroupName}' and '${conflict.secondGroupName}' of this connection."

        PortConflictKind.OtherConnection ->
            "Local port ${conflict.localPort} is already used by connection '${conflict.otherConnectionName}' (group '${conflict.secondGroupName}')."

        PortConflictKind.System ->
            "Local port ${conflict.localPort} is already in use by another program on this device."
    }

    fun buildMessage(conflicts: List<PortConflict>): String {
        return conflicts.joinToString(separator = "\n") { describe(it) } + "\n\n" + ConflictHint
    }

    fun detect(groups: List<TunnelGroup>): List<PortConflict> {
        val conflicts = mutableListOf<PortConflict>()

        for (firstIndex in groups.indices) {
            val firstGroup = groups[firstIndex]

            if (!firstGroup.isEnabled) {
                continue
            }

            for (secondIndex in (firstIndex + 1) until groups.size) {
                val secondGroup = groups[secondIndex]

                if (!secondGroup.isEnabled) {
                    continue
                }

                for (firstPort in firstGroup.ports) {
                    if (!firstPort.isEnabled) {
                        continue
                    }

                    for (secondPort in secondGroup.ports) {
                        if (!secondPort.isEnabled || firstPort.localPort != secondPort.localPort) {
                            continue
                        }

                        conflicts.add(
                            PortConflict(
                                firstGroupId = firstGroup.id,
                                firstGroupName = firstGroup.name,
                                secondGroupId = secondGroup.id,
                                secondGroupName = secondGroup.name,
                                localPort = firstPort.localPort,
                            ),
                        )
                    }
                }
            }
        }

        return conflicts
    }
}
