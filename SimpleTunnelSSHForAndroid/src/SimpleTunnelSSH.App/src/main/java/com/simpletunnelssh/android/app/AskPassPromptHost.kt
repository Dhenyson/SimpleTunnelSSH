package com.simpletunnelssh.android.app

import android.content.Context
import android.content.Intent
import com.simpletunnelssh.android.core.services.AuthenticationPromptHost
import com.simpletunnelssh.android.core.services.AuthenticationPromptRequest
import com.simpletunnelssh.android.core.services.AuthenticationPromptType
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

object AskPassPromptHost : AuthenticationPromptHost {
    private const val TimeoutMillis = 120_000L

    private lateinit var applicationContext: Context
    private val secretRequests = ConcurrentHashMap<String, CompletableDeferred<String?>>()
    private val confirmationRequests = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()

    // Several connections may ask for a secret at the same time: show one prompt activity at a time.
    private val promptMutex = Mutex()

    fun initialize(context: Context) {
        applicationContext = context.applicationContext
    }

    override suspend fun requestSecret(request: AuthenticationPromptRequest): String? = promptMutex.withLock {
        val requestId = UUID.randomUUID().toString()
        val deferred = CompletableDeferred<String?>()
        secretRequests[requestId] = deferred
        launchPrompt(requestId, request)
        withTimeoutOrNull(TimeoutMillis) {
            deferred.await()
        }.also {
            secretRequests.remove(requestId)
        }
    }

    override suspend fun requestConfirmation(request: AuthenticationPromptRequest): Boolean = promptMutex.withLock {
        val requestId = UUID.randomUUID().toString()
        val deferred = CompletableDeferred<Boolean>()
        confirmationRequests[requestId] = deferred
        launchPrompt(requestId, request)
        withTimeoutOrNull(TimeoutMillis) {
            deferred.await()
        }.also {
            confirmationRequests.remove(requestId)
        } ?: false
    }

    override fun showMessage(request: AuthenticationPromptRequest) {
        val requestId = UUID.randomUUID().toString()
        launchPrompt(requestId, request, isMessageOnly = true)
    }

    fun completeSecret(requestId: String, value: String?) {
        secretRequests.remove(requestId)?.complete(value)
    }

    fun completeConfirmation(requestId: String, value: Boolean) {
        confirmationRequests.remove(requestId)?.complete(value)
    }

    fun cancel(requestId: String) {
        secretRequests.remove(requestId)?.complete(null)
        confirmationRequests.remove(requestId)?.complete(false)
    }

    private fun launchPrompt(requestId: String, request: AuthenticationPromptRequest, isMessageOnly: Boolean = false) {
        if (!::applicationContext.isInitialized) {
            return
        }

        val intent = Intent(applicationContext, AskPassPromptForm::class.java).apply {
            putExtra(AskPassPromptForm.ExtraRequestId, requestId)
            putExtra(AskPassPromptForm.ExtraTitle, request.title)
            putExtra(AskPassPromptForm.ExtraMessage, request.message)
            putExtra(AskPassPromptForm.ExtraPromptType, request.type.name)
            putExtra(AskPassPromptForm.ExtraMessageOnly, isMessageOnly)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }

        runCatching {
            applicationContext.startActivity(intent)
        }.onFailure {
            if (isMessageOnly) {
                return@onFailure
            }

            cancel(requestId)
        }
    }
}
