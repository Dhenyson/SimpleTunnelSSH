package com.simpletunnelssh.android.core.models

import java.util.UUID

enum class PortConflictKind {
    SameConnection,
    OtherConnection,
    System,
}

class PortConflict(
    var firstGroupId: UUID? = null,
    var firstGroupName: String = "",
    var secondGroupId: UUID? = null,
    var secondGroupName: String = "",
    var localPort: Int = 0,
    var kind: PortConflictKind = PortConflictKind.SameConnection,
    var otherConnectionId: UUID? = null,
    var otherConnectionName: String = "",
)
