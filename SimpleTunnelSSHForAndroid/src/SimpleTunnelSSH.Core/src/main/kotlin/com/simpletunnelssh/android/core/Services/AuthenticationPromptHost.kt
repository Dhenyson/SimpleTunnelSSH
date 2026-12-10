package com.simpletunnelssh.android.core.services

enum class AuthenticationPromptType {
    Password,
    Passphrase,
    Confirmation,
}

class AuthenticationPromptRequest(
    val type: AuthenticationPromptType,
    val title: String,
    val message: String,
)

interface AuthenticationPromptHost {
    suspend fun requestSecret(request: AuthenticationPromptRequest): String?

    suspend fun requestConfirmation(request: AuthenticationPromptRequest): Boolean

    fun showMessage(request: AuthenticationPromptRequest) {}
}
