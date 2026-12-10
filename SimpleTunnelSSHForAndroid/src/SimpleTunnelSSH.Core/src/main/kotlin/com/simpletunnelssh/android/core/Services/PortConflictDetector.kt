package com.simpletunnelssh.android.core.services

import com.simpletunnelssh.android.core.models.PortConflict
import com.simpletunnelssh.android.core.models.TunnelGroup

object PortConflictDetector {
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
