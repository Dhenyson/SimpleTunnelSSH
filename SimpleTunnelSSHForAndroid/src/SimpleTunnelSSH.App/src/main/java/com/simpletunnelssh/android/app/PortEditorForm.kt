package com.simpletunnelssh.android.app

import android.app.Activity
import android.view.LayoutInflater
import android.widget.EditText
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputLayout
import com.simpletunnelssh.android.core.models.TunnelPort

object PortEditorForm {
    fun show(activity: Activity, port: TunnelPort?, onSaved: (TunnelPort) -> Unit) {
        val view = LayoutInflater.from(activity).inflate(R.layout.dialog_port_editor, null, false)
        val descriptionEditText = view.findViewById<EditText>(R.id.portDescriptionEditText)
        val localPortLayout = view.findViewById<TextInputLayout>(R.id.portLocalPortLayout)
        val localPortEditText = view.findViewById<EditText>(R.id.portLocalPortEditText)
        val remoteHostLayout = view.findViewById<TextInputLayout>(R.id.portRemoteHostLayout)
        val remoteHostEditText = view.findViewById<EditText>(R.id.portRemoteHostEditText)
        val remotePortLayout = view.findViewById<TextInputLayout>(R.id.portRemotePortLayout)
        val remotePortEditText = view.findViewById<EditText>(R.id.portRemotePortEditText)
        val draft = port?.deepClone() ?: TunnelPort()

        descriptionEditText.setText(draft.description)
        localPortEditText.setText(if (draft.localPort <= 0) "3000" else draft.localPort.toString())
        remoteHostEditText.setText(draft.remoteHost.ifBlank { "localhost" })
        remotePortEditText.setText(
            if (draft.remotePort <= 0) {
                if (draft.localPort <= 0) "3000" else draft.localPort.toString()
            } else {
                draft.remotePort.toString()
            },
        )

        MaterialAlertDialogBuilder(activity)
            .setTitle(if (port == null) R.string.dialog_add_port_title else R.string.dialog_edit_port_title)
            .setView(view)
            .setPositiveButton(R.string.dialog_save, null)
            .setNegativeButton(android.R.string.cancel, null)
            .show()
            .also { dialog ->
                dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                    val localPort = localPortEditText.text?.toString().orEmpty().trim().toIntOrNull()
                    val remotePort = remotePortEditText.text?.toString().orEmpty().trim().toIntOrNull()
                    val remoteHost = remoteHostEditText.text?.toString().orEmpty().trim()

                    localPortLayout.error = null
                    remoteHostLayout.error = null
                    remotePortLayout.error = null

                    var valid = true
                    if (localPort == null || localPort !in 1..65535) {
                        localPortLayout.error = activity.getString(R.string.validation_port)
                        valid = false
                    }
                    if (remoteHost.isEmpty()) {
                        remoteHostLayout.error = activity.getString(R.string.validation_required)
                        valid = false
                    }
                    if (remotePort == null || remotePort !in 1..65535) {
                        remotePortLayout.error = activity.getString(R.string.validation_port)
                        valid = false
                    }

                    if (!valid) {
                        return@setOnClickListener
                    }

                    val validatedLocalPort = localPort ?: return@setOnClickListener
                    val validatedRemotePort = remotePort ?: return@setOnClickListener

                    draft.description = descriptionEditText.text?.toString().orEmpty().trim()
                    draft.localPort = validatedLocalPort
                    draft.remoteHost = remoteHost
                    draft.remotePort = validatedRemotePort
                    onSaved(draft)
                    dialog.dismiss()
                }
            }
    }
}
