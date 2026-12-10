package com.simpletunnelssh.android.core.models

class AppSettings(
    var launchAtStartup: Boolean = false,
    var startMinimizedToTray: Boolean = false,
    var windowWidth: Int = DefaultWindowWidth,
    var windowHeight: Int = DefaultWindowHeight,
    var groupColumnWidths: MutableList<Int> = createDefaultGroupColumnWidths().toMutableList(),
    var portColumnWidths: MutableList<Int> = createDefaultPortColumnWidths().toMutableList(),
    var logColumnWidths: MutableList<Int> = createDefaultLogColumnWidths().toMutableList(),
) {
    fun deepClone(): AppSettings = AppSettings(
        launchAtStartup = launchAtStartup,
        startMinimizedToTray = startMinimizedToTray,
        windowWidth = windowWidth,
        windowHeight = windowHeight,
        groupColumnWidths = groupColumnWidths.toMutableList(),
        portColumnWidths = portColumnWidths.toMutableList(),
        logColumnWidths = logColumnWidths.toMutableList(),
    )

    companion object {
        const val DefaultWindowWidth: Int = 1280
        const val DefaultWindowHeight: Int = 720

        fun createDefaultGroupColumnWidths(): List<Int> = listOf(220, 72, 260)

        fun createDefaultPortColumnWidths(): List<Int> = listOf(86, 180, 92, 260)

        fun createDefaultLogColumnWidths(): List<Int> = listOf(170, 90, 760)
    }
}

