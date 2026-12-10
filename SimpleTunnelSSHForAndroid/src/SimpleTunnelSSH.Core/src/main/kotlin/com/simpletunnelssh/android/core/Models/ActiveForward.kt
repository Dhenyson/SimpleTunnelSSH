package com.simpletunnelssh.android.core.models

import java.util.UUID

class ActiveForward(
    var connectionId: UUID,
    var connectionName: String = "",
    var groupId: UUID,
    var groupName: String = "",
    var localPort: Int = 0,
)
