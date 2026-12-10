package com.simpletunnelssh.android.app

import android.app.Activity
import android.view.LayoutInflater
import android.widget.CheckBox
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.simpletunnelssh.android.core.models.AppSettings

object SettingsForm {
    fun show(activity: Activity, settings: AppSettings, onSaved: (AppSettings) -> Unit) {
        val view = LayoutInflater.from(activity).inflate(R.layout.dialog_settings, null, false)
        val launchAtStartupCheckBox = view.findViewById<CheckBox>(R.id.launchAtStartupCheckBox)
        val startMinimizedCheckBox = view.findViewById<CheckBox>(R.id.startMinimizedCheckBox)
        launchAtStartupCheckBox.isChecked = settings.launchAtStartup
        startMinimizedCheckBox.isChecked = settings.startMinimizedToTray

        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.dialog_settings_title)
            .setView(view)
            .setPositiveButton(R.string.dialog_save) { _, _ ->
                onSaved(
                    settings.deepClone().apply {
                        launchAtStartup = launchAtStartupCheckBox.isChecked
                        startMinimizedToTray = startMinimizedCheckBox.isChecked
                    },
                )
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }
}
