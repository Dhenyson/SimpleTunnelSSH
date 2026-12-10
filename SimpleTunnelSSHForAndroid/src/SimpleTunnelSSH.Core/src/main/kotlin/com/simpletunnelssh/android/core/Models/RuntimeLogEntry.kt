package com.simpletunnelssh.android.core.models

import java.time.Instant

class RuntimeLogEntry(
    var timestampUtc: Instant = Instant.now(),
    var level: String = "Info",
    var message: String = "",
)
