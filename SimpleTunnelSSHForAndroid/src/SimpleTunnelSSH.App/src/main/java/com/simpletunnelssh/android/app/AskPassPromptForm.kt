package com.simpletunnelssh.android.app

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.textfield.TextInputLayout
import com.simpletunnelssh.android.core.services.AuthenticationPromptType

class AskPassPromptForm : AppCompatActivity() {
    companion object {
        const val ExtraRequestId = "requestId"
        const val ExtraTitle = "title"
        const val ExtraMessage = "message"
        const val ExtraPromptType = "promptType"
        const val ExtraMessageOnly = "messageOnly"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_ask_pass_prompt)
        bindRequest()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // A new request reuses this (single top) activity. Prompts are serialized by AskPassPromptHost, so a new
        // prompt only arrives here once the previous one timed out; an informational message never replaces a prompt.
        val previousIsMessageOnly = this.intent.getBooleanExtra(ExtraMessageOnly, false)
        if (intent.getBooleanExtra(ExtraMessageOnly, false) && !previousIsMessageOnly) {
            return
        }

        val previousRequestId = this.intent.getStringExtra(ExtraRequestId).orEmpty()
        val nextRequestId = intent.getStringExtra(ExtraRequestId).orEmpty()
        if (!previousIsMessageOnly && previousRequestId.isNotEmpty() && previousRequestId != nextRequestId) {
            AskPassPromptHost.cancel(previousRequestId)
        }
        setIntent(intent)
        bindRequest()
    }

    private fun bindRequest() {
        val requestId = intent.getStringExtra(ExtraRequestId).orEmpty()
        val title = intent.getStringExtra(ExtraTitle).orEmpty().ifBlank { getString(R.string.ask_pass_title) }
        val message = intent.getStringExtra(ExtraMessage).orEmpty().ifBlank { getString(R.string.ask_pass_message) }
        val isMessageOnly = intent.getBooleanExtra(ExtraMessageOnly, false)
        val promptType = runCatching {
            AuthenticationPromptType.valueOf(intent.getStringExtra(ExtraPromptType).orEmpty())
        }.getOrDefault(AuthenticationPromptType.Password)

        findViewById<TextView>(R.id.askPassTitleTextView).text = title
        findViewById<TextView>(R.id.askPassMessageTextView).text = message

        val inputLayout = findViewById<TextInputLayout>(R.id.askPassSecretLayout)
        val inputEditText = findViewById<EditText>(R.id.askPassSecretEditText)
        val confirmButton = findViewById<Button>(R.id.askPassConfirmButton)
        val cancelButton = findViewById<Button>(R.id.askPassCancelButton)

        val isConfirmation = promptType == AuthenticationPromptType.Confirmation

        inputEditText.setText("")
        inputLayout.error = null
        inputLayout.visibility = View.VISIBLE
        confirmButton.text = getString(R.string.ask_pass_continue)
        cancelButton.text = getString(R.string.ask_pass_cancel)

        if (isMessageOnly || isConfirmation) {
            inputLayout.visibility = View.GONE
            confirmButton.text = if (isMessageOnly) getString(R.string.ask_pass_ok) else getString(R.string.ask_pass_allow)
            cancelButton.text = if (isConfirmation) getString(R.string.ask_pass_deny) else getString(R.string.ask_pass_cancel)
        }

        confirmButton.setOnClickListener {
            if (isMessageOnly) {
                finish()
                return@setOnClickListener
            }

             if (isConfirmation) {
                AskPassPromptHost.completeConfirmation(requestId, true)
                finish()
                return@setOnClickListener
            }

            val secret = inputEditText.text?.toString().orEmpty()
            if (secret.isBlank()) {
                inputLayout.error = getString(R.string.ask_pass_required)
                return@setOnClickListener
            }

            AskPassPromptHost.completeSecret(requestId, secret)
            finish()
        }

        cancelButton.setOnClickListener {
            if (isConfirmation) {
                AskPassPromptHost.completeConfirmation(requestId, false)
            } else {
                AskPassPromptHost.cancel(requestId)
            }
            finish()
        }
    }

    override fun onBackPressed() {
        AskPassPromptHost.cancel(intent.getStringExtra(ExtraRequestId).orEmpty())
        super.onBackPressed()
    }
}
