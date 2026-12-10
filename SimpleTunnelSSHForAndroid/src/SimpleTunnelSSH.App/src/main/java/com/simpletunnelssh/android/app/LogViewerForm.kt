package com.simpletunnelssh.android.app

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.view.LayoutInflater
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder

object LogViewerForm {
    fun show(activity: Activity, logsText: String, onClear: () -> Unit) {
        val view = LayoutInflater.from(activity).inflate(R.layout.dialog_log_viewer, null, false)
        val logTextView = view.findViewById<TextView>(R.id.logViewerTextView)
        var currentLogsText = logsText
        logTextView.text = currentLogsText.ifBlank { activity.getString(R.string.logs_empty) }

        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.dialog_logs_title)
            .setView(view)
            .setPositiveButton(android.R.string.ok, null)
            .setNeutralButton(R.string.dialog_clear_logs, null)
            .setNegativeButton(R.string.dialog_copy_logs, null)
            .show()

        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            onClear()
            currentLogsText = ""
            logTextView.text = activity.getString(R.string.logs_empty)
        }

        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
            val clipboardManager = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboardManager.setPrimaryClip(
                ClipData.newPlainText(activity.getString(R.string.dialog_logs_title), currentLogsText),
            )
            Toast.makeText(activity, R.string.dialog_copy_logs_success, Toast.LENGTH_SHORT).show()
        }
    }
}
