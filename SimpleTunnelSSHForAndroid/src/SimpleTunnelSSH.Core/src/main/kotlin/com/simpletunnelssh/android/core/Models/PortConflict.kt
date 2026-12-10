package com.simpletunnelssh.android.core.models

import java.util.UUID

class PortConflict(
    var firstGroupId: UUID? = null,
    var firstGroupName: String = "",
    var secondGroupId: UUID? = null,
    var secondGroupName: String = "",
    var localPort: Int = 0,
)
