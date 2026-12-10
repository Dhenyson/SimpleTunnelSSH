package com.simpletunnelssh.android.core.services

import com.jcraft.jsch.JSch
import com.jcraft.jsch.Logger
import com.jcraft.jsch.Session
import com.jcraft.jsch.UIKeyboardInteractive
import com.jcraft.jsch.UserInfo
import com.simpletunnelssh.android.core.models.RuntimeLogEntry
import com.simpletunnelssh.android.core.models.SshConnectionProfile
import com.simpletunnelssh.android.core.models.TunnelGroup
import com.simpletunnelssh.android.core.models.TunnelRuntimeSnapshot
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class TunnelRuntimeService(
    private val authenticationPromptHost: AuthenticationPromptHost,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val onLog: ((RuntimeLogEntry) -> Unit)? = null,
) {
    companion object {
        const val MaxReconnectAttempts: Int = 5
        private const val MaxLogEntries: Int = 300
        private const val ReconnectDelayMillis: Long = 3000L
        private val timestampFormatter: DateTimeFormatter = DateTimeFormatter
            .ofPattern("yyyy-MM-dd HH:mm:ss", Locale.US)
            .withZone(ZoneId.systemDefault())

        fun authenticationTitle(prefix: String, connection: SshConnectionProfile): String {
            val connectionName = connection.name.trim().ifEmpty { connection.getEndpointLabel() }
            return "$prefix \u2013 $connectionName"
        }

        fun preferredAuthenticationsFor(identityFilePath: String): String {
            return if (identityFilePath.trim().isNotEmpty()) {
                "publickey"
            } else {
                "password,keyboard-interactive"
            }
        }

        fun shouldReconnectAutomatically(
            nextReconnectAttempt: Int,
            hasConnectedSuccessfully: Boolean,
            failureMessage: String,
            authenticationPromptShown: Boolean,
        ): Boolean {
            if (authenticationPromptShown && isAuthenticationFailureMessageValue(failureMessage)) {
                return false
            }

            return hasConnectedSuccessfully || nextReconnectAttempt < MaxReconnectAttempts
        }

        private fun isAuthenticationFailureMessageValue(message: String): Boolean {
            val normalizedMessage = message.trim().lowercase(Locale.US)

            if (normalizedMessage.isBlank()) {
                return false
            }

            return normalizedMessage.contains("auth fail")
                || normalizedMessage.contains("userauth fail")
                || normalizedMessage.contains("auth cancel")
                || normalizedMessage.contains("authentication")
                || normalizedMessage.contains("passphrase")
                || normalizedMessage.contains("publickey")
                || normalizedMessage.contains("privatekey")
                || normalizedMessage.contains("permission denied")
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val sessionMutex = Mutex()
    private val snapshotFlow = MutableStateFlow(TunnelRuntimeSnapshot.idle())
    private val logsFlow = MutableStateFlow<List<RuntimeLogEntry>>(emptyList())

    private var connectionJob: Job? = null
    private var activeConnection: SshConnectionProfile? = null
    private var activeGroups: List<TunnelGroup> = emptyList()
    private var sshSession: Session? = null
    private var connectedAtUtc: Instant? = null
    private var reconnectAttempt: Int = 0
    private var reconnectAtUtc: Instant? = null
    private var isAwaitingAuthentication: Boolean = false
    private var isConnectionConfirmed: Boolean = false
    private var lastFailureAttemptCount: Int = 0
    private var lastError: String = ""
    private var authenticationPromptShownForCurrentAttempt: Boolean = false
    private var hasConnectedSuccessfully: Boolean = false
    private var faultedConnectionId = activeConnection?.id
    private var stopRequested: Boolean = false

    // Per-instance JSch logger: several sessions can run at the same time, so the static JSch.setLogger must not be used.
    private val jschLogger = object : Logger {
        override fun isEnabled(level: Int): Boolean = true

        override fun log(level: Int, message: String?) {
            val normalizedMessage = message?.trim().orEmpty()

            if (normalizedMessage.isNotEmpty()) {
                addLog(mapLogLevel(level), normalizedMessage)
            }
        }
    }

    val snapshot: StateFlow<TunnelRuntimeSnapshot> = snapshotFlow.asStateFlow()
    val logs: StateFlow<List<RuntimeLogEntry>> = logsFlow.asStateFlow()

    suspend fun activate(connection: SshConnectionProfile, groups: List<TunnelGroup>) {
        require(groups.isNotEmpty()) { "At least one tunnel group must be selected." }
        require(groups.any { group -> group.isEnabled && group.ports.any { it.isEnabled } }) {
            "At least one active tunnel port must be selected."
        }

        deactivateInternal(logStopMessage = false)

        activeConnection = connection.deepClone()
        activeGroups = groups.map { it.deepClone() }
        connectedAtUtc = null
        reconnectAttempt = 0
        reconnectAtUtc = null
        isAwaitingAuthentication = false
        isConnectionConfirmed = false
        lastFailureAttemptCount = 0
        lastError = ""
        authenticationPromptShownForCurrentAttempt = false
        hasConnectedSuccessfully = false
        faultedConnectionId = null
        stopRequested = false

        addLog(
            "Info",
            "Activating SSH tunnel for ${activeConnection?.getEndpointLabel().orEmpty()} with ${activeGroups.size} group(s).",
        )
        emitSnapshot()

        connectionJob = serviceScope.launch {
            runConnectionLoop()
        }
    }

    suspend fun deactivate() {
        deactivateInternal(logStopMessage = true)
    }

    fun recentLogs(): List<RuntimeLogEntry> = logsFlow.value

    fun recentLogsText(): String {
        return logsFlow.value.joinToString(separator = "\n") { entry ->
            "${timestampFormatter.format(entry.timestampUtc)}\t${entry.level}\t${entry.message}"
        }
    }

    fun clearLogs() {
        logsFlow.value = emptyList()
    }

    private suspend fun deactivateInternal(logStopMessage: Boolean) {
        val endpointLabel = activeConnection?.getEndpointLabel().orEmpty()
        stopRequested = true
        connectionJob?.cancelAndJoin()
        connectionJob = null

        sessionMutex.withLock {
            sshSession?.disconnect()
            sshSession = null
        }

        val shouldLogStop = logStopMessage && endpointLabel.isNotBlank()

        activeConnection = null
        activeGroups = emptyList()
        connectedAtUtc = null
        reconnectAttempt = 0
        reconnectAtUtc = null
        isAwaitingAuthentication = false
        isConnectionConfirmed = false
        lastFailureAttemptCount = 0
        lastError = ""
        authenticationPromptShownForCurrentAttempt = false
        hasConnectedSuccessfully = false
        faultedConnectionId = null
        emitSnapshot()

        if (shouldLogStop) {
            addLog("Info", "Stopped SSH tunnel for $endpointLabel.")
        }
    }

    private suspend fun runConnectionLoop() {
        while (!stopRequested && currentCoroutineContext().isActive) {
            val connection = activeConnection?.deepClone() ?: return
            val groups = activeGroups.map { it.deepClone() }
            authenticationPromptShownForCurrentAttempt = false

            emitSnapshot()

            try {
                val session = createAndConnectSession(connection, groups)

                sessionMutex.withLock {
                    sshSession?.disconnect()
                    sshSession = session
                }

                connectedAtUtc = Instant.now()
                reconnectAtUtc = null
                reconnectAttempt = 0
                isAwaitingAuthentication = false
                isConnectionConfirmed = true
                hasConnectedSuccessfully = true
                lastFailureAttemptCount = 0
                lastError = ""
                faultedConnectionId = null
                emitSnapshot()
                addLog("Info", "Connected to ${connection.getEndpointLabel()}.")

                while (currentCoroutineContext().isActive && !stopRequested && session.isConnected) {
                    delay(500L)
                }

                if (!stopRequested) {
                    throw IllegalStateException("The SSH session closed.")
                }
            } catch (_: CancellationException) {
                return
            } catch (exception: Exception) {
                sessionMutex.withLock {
                    sshSession?.disconnect()
                    sshSession = null
                }

                connectedAtUtc = null
                isConnectionConfirmed = false
                isAwaitingAuthentication = false
                lastFailureAttemptCount = reconnectAttempt + 1
                lastError = exception.message?.trim().orEmpty().ifBlank { "The SSH connection failed." }
                addLog("Error", lastError)

                val nextReconnectAttempt = reconnectAttempt + 1

                if (!shouldReconnectAutomatically(
                        nextReconnectAttempt = nextReconnectAttempt,
                        hasConnectedSuccessfully = hasConnectedSuccessfully,
                        failureMessage = lastError,
                        authenticationPromptShown = authenticationPromptShownForCurrentAttempt,
                    )
                ) {
                    if (authenticationPromptShownForCurrentAttempt && isAuthenticationFailureMessage(lastError)) {
                        addLog("Warning", "Authentication failed. Automatic reconnect stopped so the provided secret can be reviewed.")
                    }

                    faultedConnectionId = activeConnection?.id
                    reconnectAtUtc = null
                    emitSnapshot()
                    return
                }

                reconnectAttempt = nextReconnectAttempt

                if (stopRequested) {
                    faultedConnectionId = activeConnection?.id
                    reconnectAtUtc = null
                    emitSnapshot()
                    return
                }

                reconnectAtUtc = Instant.now().plusMillis(ReconnectDelayMillis)
                emitSnapshot()
                delay(ReconnectDelayMillis)
            }
        }
    }

    private suspend fun createAndConnectSession(
        connection: SshConnectionProfile,
        groups: List<TunnelGroup>,
    ): Session {
        val jsch = JSch()
        jsch.setInstanceLogger(jschLogger)
        val identityFilePath = connection.identityFilePath.trim()
        val promptingUserInfo = PromptingUserInfo(connection)
        val preferredAuthentications = preferredAuthenticationsFor(identityFilePath)

        if (identityFilePath.isNotEmpty()) {
            jsch.addIdentity(identityFilePath)
        }

        val session = jsch.getSession(connection.userName.trim(), connection.host.trim(), connection.port)
        session.userInfo = promptingUserInfo
        session.setConfig("PreferredAuthentications", preferredAuthentications)
        session.setConfig("StrictHostKeyChecking", "no")
        session.timeout = 10_000
        session.serverAliveInterval = 60_000
        session.serverAliveCountMax = 3

        addLog("Info", "Starting SSH for ${connection.getEndpointLabel()}.")
        session.connect(10_000)

        groups.asSequence()
            .filter { it.isEnabled }
            .flatMap { group -> group.ports.asSequence().filter { it.isEnabled } }
            .sortedWith(compareBy({ it.localPort }, { it.remoteHost.lowercase() }, { it.remotePort }))
            .forEach { port ->
                session.setPortForwardingL("127.0.0.1", port.localPort, port.remoteHost, port.remotePort)
                addLog("Info", "Forwarding ${port.localPort}:${port.remoteHost}:${port.remotePort}.")
            }

        return session
    }

    private suspend fun emitSnapshot() {
        snapshotFlow.emit(buildSnapshot())
    }

    private fun buildSnapshot(): TunnelRuntimeSnapshot {
        val connection = activeConnection
        val desiredSession = connection != null
        val faulted = faultedConnectionId != null
        val failureAttemptCount = lastFailureAttemptCount.coerceAtLeast(1)
        val statusText = when {
            faulted -> {
                if (lastError.isBlank()) {
                    if (failureAttemptCount < MaxReconnectAttempts) {
                        "Connection failed on attempt $failureAttemptCount. Tap Connect to retry."
                    } else {
                        "Connection failed after $MaxReconnectAttempts attempts. Tap Connect to retry."
                    }
                } else {
                    if (failureAttemptCount < MaxReconnectAttempts) {
                        "Connection failed on attempt $failureAttemptCount: $lastError"
                    } else {
                        "Connection failed after $MaxReconnectAttempts attempts: $lastError"
                    }
                }
            }

            !desiredSession -> {
                if (lastError.isBlank()) {
                    "Idle"
                } else {
                    "Idle: $lastError"
                }
            }

            isAwaitingAuthentication -> "Awaiting authentication for ${connection.getEndpointLabel()}"
            isConnectionConfirmed -> "Connected to ${connection.getEndpointLabel()}"
            reconnectAtUtc != null -> {
                val remainingSeconds = (reconnectAtUtc!!.epochSecond - Instant.now().epochSecond).coerceAtLeast(0)
                val nextAttempt = reconnectAttempt + 1

                if (hasConnectedSuccessfully) {
                    if (lastError.isBlank()) {
                        "Retrying in ${remainingSeconds}s (attempt $nextAttempt)"
                    } else {
                        "Retrying in ${remainingSeconds}s (attempt $nextAttempt): $lastError"
                    }
                } else {
                    val boundedAttempt = nextAttempt.coerceAtMost(MaxReconnectAttempts)

                    if (lastError.isBlank()) {
                        "Retrying in ${remainingSeconds}s (attempt $boundedAttempt of $MaxReconnectAttempts)"
                    } else {
                        "Retrying in ${remainingSeconds}s (attempt $boundedAttempt of $MaxReconnectAttempts): $lastError"
                    }
                }
            }

            else -> {
                val currentAttempt = reconnectAttempt + 1

                if (currentAttempt <= 1) {
                    "Connecting to ${connection.getEndpointLabel()}..."
                } else if (hasConnectedSuccessfully) {
                    "Connecting to ${connection.getEndpointLabel()} (attempt $currentAttempt)..."
                } else {
                    val boundedAttempt = currentAttempt.coerceIn(1, MaxReconnectAttempts)
                    "Connecting to ${connection.getEndpointLabel()} (attempt $boundedAttempt of $MaxReconnectAttempts)..."
                }
            }
        }

        return TunnelRuntimeSnapshot(
            isActive = isConnectionConfirmed,
            isConnecting = desiredSession && !isConnectionConfirmed,
            isAwaitingAuthentication = isAwaitingAuthentication,
            isFaulted = faulted,
            connectionId = connection?.id,
            faultedConnectionId = faultedConnectionId,
            activeGroupIds = activeGroups.map { it.id }.toMutableList(),
            statusText = statusText,
            connectedAtUtc = connectedAtUtc,
            lastError = lastError,
        )
    }

    private fun addLog(level: String, message: String) {
        val normalizedMessage = message.trim()

        if (normalizedMessage.isEmpty()) {
            return
        }

        val entry = RuntimeLogEntry(Instant.now(), level, normalizedMessage)
        val nextEntries = (logsFlow.value + entry)
            .takeLast(MaxLogEntries)
        logsFlow.value = nextEntries
        onLog?.invoke(entry)
    }

    private fun isAuthenticationFailureMessage(message: String): Boolean {
        return isAuthenticationFailureMessageValue(message)
    }

    private fun mapLogLevel(level: Int): String = when (level) {
        Logger.DEBUG -> "Debug"
        Logger.INFO -> "Info"
        Logger.WARN -> "Warning"
        Logger.ERROR, Logger.FATAL -> "Error"
        else -> "Info"
    }

    private inner class PromptingUserInfo(
        private val connection: SshConnectionProfile,
    ) : UserInfo, UIKeyboardInteractive {
        private var password: String? = null
        private var passphrase: String? = null

        override fun getPassphrase(): String? = passphrase

        override fun getPassword(): String? = password

        override fun promptPassword(message: String?): Boolean {
            password = requestSecret(
                AuthenticationPromptType.Password,
                authenticationTitle("SSH Authentication", connection),
                message?.ifBlank { "Enter the SSH password for ${connection.getEndpointLabel()}." }
                    ?: "Enter the SSH password for ${connection.getEndpointLabel()}.",
            )
            return !password.isNullOrBlank()
        }

        override fun promptPassphrase(message: String?): Boolean {
            passphrase = requestSecret(
                AuthenticationPromptType.Passphrase,
                authenticationTitle("SSH Passphrase", connection),
                message?.ifBlank { "Enter the SSH key passphrase for ${connection.getEndpointLabel()}." }
                    ?: "Enter the SSH key passphrase for ${connection.getEndpointLabel()}.",
            )
            return !passphrase.isNullOrBlank()
        }

        override fun promptYesNo(message: String?): Boolean {
            authenticationPromptShownForCurrentAttempt = true
            isAwaitingAuthentication = true
            emitSnapshotBlocking()

            return try {
                runBlocking(ioDispatcher) {
                    authenticationPromptHost.requestConfirmation(
                        AuthenticationPromptRequest(
                            type = AuthenticationPromptType.Confirmation,
                            title = authenticationTitle("SSH Confirmation", connection),
                            message = message?.trim().orEmpty().ifBlank {
                                "Approve the SSH request for ${connection.getEndpointLabel()}?"
                            },
                        ),
                    )
                }
            } finally {
                isAwaitingAuthentication = false
                emitSnapshotBlocking()
            }
        }

        override fun showMessage(message: String?) {
            val normalizedMessage = message?.trim().orEmpty()

            if (normalizedMessage.isNotEmpty()) {
                authenticationPromptHost.showMessage(
                    AuthenticationPromptRequest(
                        type = AuthenticationPromptType.Confirmation,
                        title = authenticationTitle("SSH Message", connection),
                        message = normalizedMessage,
                    ),
                )
            }
        }

        override fun promptKeyboardInteractive(
            destination: String?,
            name: String?,
            instruction: String?,
            prompts: Array<out String>?,
            echos: BooleanArray?,
        ): Array<String>? {
            val promptMessage = prompts?.firstOrNull()?.trim().orEmpty().ifBlank {
                listOfNotNull(name?.trim(), instruction?.trim()).firstOrNull().orEmpty().ifBlank {
                    "Enter the SSH password for ${connection.getEndpointLabel()}."
                }
            }
            val secret = requestSecret(AuthenticationPromptType.Password, authenticationTitle("SSH Authentication", connection), promptMessage)
            return if (secret.isNullOrBlank()) null else arrayOf(secret)
        }

        private fun requestSecret(type: AuthenticationPromptType, title: String, message: String): String? {
            authenticationPromptShownForCurrentAttempt = true
            isAwaitingAuthentication = true
            emitSnapshotBlocking()

            return try {
                runBlocking(ioDispatcher) {
                    authenticationPromptHost.requestSecret(
                        AuthenticationPromptRequest(
                            type = type,
                            title = title,
                            message = message,
                        ),
                    )
                }
            } finally {
                isAwaitingAuthentication = false
                emitSnapshotBlocking()
            }
        }

        private fun emitSnapshotBlocking() {
            val deferred = CompletableDeferred<Unit>()

            serviceScope.launch {
                emitSnapshot()
                deferred.complete(Unit)
            }

            runBlocking(ioDispatcher) {
                deferred.await()
            }
        }
    }
}