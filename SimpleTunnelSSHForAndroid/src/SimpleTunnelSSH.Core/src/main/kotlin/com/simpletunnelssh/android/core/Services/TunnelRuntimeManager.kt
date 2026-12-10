package com.simpletunnelssh.android.core.services

import com.simpletunnelssh.android.core.models.ActiveForward
import com.simpletunnelssh.android.core.models.RuntimeLogEntry
import com.simpletunnelssh.android.core.models.SshConnectionProfile
import com.simpletunnelssh.android.core.models.TunnelGroup
import com.simpletunnelssh.android.core.models.TunnelRuntimeSnapshot
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Owns one [TunnelRuntimeService] per connection so several connections can be active at the same time.
 * A faulted session stays registered (so its state stays visible) until it is reconnected or deactivated.
 */
class TunnelRuntimeManager(
    private val authenticationPromptHost: AuthenticationPromptHost,
    private val managedKeyPathResolver: ((UUID) -> String?)? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    companion object {
        private const val MaxLogEntries: Int = 300
        private val timestampFormatter: DateTimeFormatter = DateTimeFormatter
            .ofPattern("yyyy-MM-dd HH:mm:ss", Locale.US)
            .withZone(ZoneId.systemDefault())

        fun isRunning(snapshot: TunnelRuntimeSnapshot): Boolean {
            return !snapshot.isFaulted && (snapshot.isConnecting || snapshot.isActive || snapshot.isAwaitingAuthentication)
        }

        /** Identity file the runtime must use: the managed key when enabled, otherwise the custom identity file. */
        fun resolveIdentityFilePath(connection: SshConnectionProfile, managedKeyPath: String?): String {
            return if (connection.useManagedKey) managedKeyPath?.trim().orEmpty() else connection.identityFilePath.trim()
        }
    }

    private class Session(
        val service: TunnelRuntimeService,
        var connection: SshConnectionProfile,
        var groups: List<TunnelGroup>,
    ) {
        var collectorJob: Job? = null
    }

    private val managerScope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val operationMutex = Mutex()
    private val sessionsLock = Any()
    private val logsLock = Any()
    private val sessions = LinkedHashMap<UUID, Session>()
    private val snapshotsFlow = MutableStateFlow<Map<UUID, TunnelRuntimeSnapshot>>(emptyMap())
    private val logsFlow = MutableStateFlow<List<RuntimeLogEntry>>(emptyList())

    /** Snapshot of every registered session (running or faulted), keyed by connection id. */
    val snapshots: StateFlow<Map<UUID, TunnelRuntimeSnapshot>> = snapshotsFlow.asStateFlow()
    val logs: StateFlow<List<RuntimeLogEntry>> = logsFlow.asStateFlow()

    fun snapshot(connectionId: UUID): TunnelRuntimeSnapshot {
        return snapshotsFlow.value[connectionId]?.deepClone() ?: TunnelRuntimeSnapshot.idle()
    }

    fun allSnapshots(): Map<UUID, TunnelRuntimeSnapshot> = snapshotsFlow.value.mapValues { it.value.deepClone() }

    /** True while the session is connecting, connected or awaiting authentication (not faulted, not idle). */
    fun isSessionDesired(connectionId: UUID): Boolean {
        val snapshot = snapshotsFlow.value[connectionId] ?: return false
        return isRunning(snapshot)
    }

    /** True when the connection has a registered session (running or faulted). */
    fun hasSession(connectionId: UUID): Boolean = snapshotsFlow.value.containsKey(connectionId)

    fun hasAnySession(): Boolean = snapshotsFlow.value.isNotEmpty()

    fun runningConnectionIds(): List<UUID> = snapshotsFlow.value.filterValues { isRunning(it) }.keys.toList()

    fun runningCount(): Int = snapshotsFlow.value.values.count { isRunning(it) }

    suspend fun activate(connection: SshConnectionProfile, groups: List<TunnelGroup>) {
        operationMutex.withLock {
            val connectionId = connection.id
            val session = synchronized(sessionsLock) {
                sessions.getOrPut(connectionId) {
                    val prefix = "[${connection.name.trim().ifEmpty { connection.getEndpointLabel() }}] "
                    val service = TunnelRuntimeService(authenticationPromptHost, ioDispatcher) { entry ->
                        appendLog(RuntimeLogEntry(entry.timestampUtc, entry.level, prefix + entry.message))
                    }
                    Session(service, connection.deepClone(), groups.map { it.deepClone() })
                }
            }

            session.connection = connection.deepClone()
            session.groups = groups.map { it.deepClone() }

            if (session.collectorJob == null) {
                session.collectorJob = managerScope.launch {
                    session.service.snapshot.collect { publishSnapshots() }
                }
            }

            val runtimeConnection = connection.deepClone().apply {
                identityFilePath = resolveIdentityFilePath(connection, managedKeyPathResolver?.invoke(connection.id))
                useManagedKey = false
            }

            session.service.activate(runtimeConnection, groups.map { it.deepClone() })
            publishSnapshots()
        }
    }

    suspend fun deactivate(connectionId: UUID) {
        operationMutex.withLock {
            deactivateInternal(connectionId)
        }
    }

    suspend fun deactivateAll() {
        operationMutex.withLock {
            val connectionIds = synchronized(sessionsLock) { sessions.keys.toList() }
            connectionIds.forEach { deactivateInternal(it) }
        }
    }

    /** Every enabled port of every enabled group passed to [activate] for each running session. */
    fun activeForwards(): List<ActiveForward> {
        val current = synchronized(sessionsLock) { sessions.entries.map { it.key to it.value } }

        return current.flatMap { (connectionId, session) ->
            if (!isRunning(session.service.snapshot.value)) {
                return@flatMap emptyList()
            }

            session.groups
                .filter { it.isEnabled }
                .flatMap { group ->
                    group.ports
                        .filter { it.isEnabled }
                        .map { port ->
                            ActiveForward(
                                connectionId = connectionId,
                                connectionName = session.connection.name,
                                groupId = group.id,
                                groupName = group.name,
                                localPort = port.localPort,
                            )
                        }
                }
        }
    }

    fun recentLogs(): List<RuntimeLogEntry> = logsFlow.value

    fun recentLogsText(): String {
        return logsFlow.value.joinToString(separator = "\n") { entry ->
            "${timestampFormatter.format(entry.timestampUtc)}\t${entry.level}\t${entry.message}"
        }
    }

    fun clearLogs() {
        synchronized(logsLock) {
            logsFlow.value = emptyList()
        }
    }

    private suspend fun deactivateInternal(connectionId: UUID) {
        val session = synchronized(sessionsLock) { sessions[connectionId] } ?: return
        session.collectorJob?.cancel()
        session.collectorJob = null
        session.service.deactivate()

        synchronized(sessionsLock) {
            sessions.remove(connectionId)
        }

        publishSnapshots()
    }

    private fun publishSnapshots() {
        synchronized(sessionsLock) {
            snapshotsFlow.value = sessions.mapValues { it.value.service.snapshot.value }
        }
    }

    private fun appendLog(entry: RuntimeLogEntry) {
        synchronized(logsLock) {
            logsFlow.value = (logsFlow.value + entry).takeLast(MaxLogEntries)
        }
    }
}
