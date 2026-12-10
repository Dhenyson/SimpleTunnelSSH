package com.simpletunnelssh.android.app

import android.app.Activity
import android.view.LayoutInflater
import android.widget.EditText
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputLayout
import com.simpletunnelssh.android.core.models.TunnelGroup

object GroupEditorForm {
    fun show(activity: Activity, group: TunnelGroup?, onSaved: (TunnelGroup) -> Unit) {
        val view = LayoutInflater.from(activity).inflate(R.layout.dialog_group_editor, null, false)
        val nameLayout = view.findViewById<TextInputLayout>(R.id.groupNameLayout)
        val nameEditText = view.findViewById<EditText>(R.id.groupNameEditText)
        val draft = group?.deepClone() ?: TunnelGroup()
        nameEditText.setText(draft.name)

        MaterialAlertDialogBuilder(activity)
            .setTitle(if (group == null) R.string.dialog_add_group_title else R.string.dialog_edit_group_title)
            .setView(view)
            .setPositiveButton(R.string.dialog_save, null)
            .setNegativeButton(android.R.string.cancel, null)
            .show()
            .also { dialog ->
                dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                    val name = nameEditText.text?.toString().orEmpty().trim()
                    nameLayout.error = null

                    if (name.isEmpty()) {
                        nameLayout.error = activity.getString(R.string.validation_required)
                        return@setOnClickListener
                    }

                    draft.name = name
                    onSaved(draft)
                    dialog.dismiss()
                }
            }
    }
}
