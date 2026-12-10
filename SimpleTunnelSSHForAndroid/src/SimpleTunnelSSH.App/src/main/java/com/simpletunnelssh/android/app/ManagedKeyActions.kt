package com.simpletunnelssh.android.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import com.simpletunnelssh.android.core.services.ManagedKeyStore

object ManagedKeyActions {
    fun copyPublicKey(context: Context, publicKey: String) {
        copy(context, context.getString(R.string.clipboard_public_key_label), publicKey.trim())
        Toast.makeText(context, R.string.toast_public_key_copied, Toast.LENGTH_SHORT).show()
    }

    fun copySetupCommand(context: Context, publicKey: String) {
        copy(context, context.getString(R.string.clipboard_setup_command_label), ManagedKeyStore.buildServerSetupCommand(publicKey))
        Toast.makeText(context, R.string.toast_setup_command_copied, Toast.LENGTH_SHORT).show()
    }

    private fun copy(context: Context, label: String, text: String) {
        val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
        clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
    }
}
