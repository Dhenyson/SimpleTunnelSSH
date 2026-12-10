package com.simpletunnelssh.android.app

import android.content.Context
import java.io.File

object AndroidStartupManager {
    fun getAppDirectory(context: Context): File {
        return File(context.filesDir, "SimpleTunnelSSH")
    }

    fun getConfigurationFile(context: Context): File {
        return File(getAppDirectory(context), "config.json")
    }

    fun getRuntimeStateFile(context: Context): File {
        return File(getAppDirectory(context), "runtime-state.json")
    }

    fun getIdentityDirectory(context: Context): File {
        return File(getAppDirectory(context), "identities")
    }
}
