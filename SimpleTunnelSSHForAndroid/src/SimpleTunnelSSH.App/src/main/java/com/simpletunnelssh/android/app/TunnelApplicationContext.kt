package com.simpletunnelssh.android.app

import android.app.Application
import android.content.Context
import com.simpletunnelssh.android.core.models.AppConfiguration
import com.simpletunnelssh.android.core.models.AppSettings
import com.simpletunnelssh.android.core.models.PortConflict
import com.simpletunnelssh.android.core.models.PortConflictKind
import com.simpletunnelssh.android.core.models.RuntimeLogEntry
import com.simpletunnelssh.android.core.models.SshConnectionProfile
import com.simpletunnelssh.android.core.models.TunnelGroup
import com.simpletunnelssh.android.core.models.TunnelPort
import com.simpletunnelssh.android.core.models.TunnelRuntimeSnapshot
import com.simpletunnelssh.android.core.services.JsonConfigurationStore
import com.simpletunnelssh.android.core.services.ManagedKeyStore
import com.simpletunnelssh.android.core.services.PortConflictDetector
import com.simpletunnelssh.android.core.services.TunnelRuntimeManager
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class TunnelApplicationContext : Application() {
	companion object {
		fun from(context: Context): TunnelApplicationContext {
			return context.applicationContext as TunnelApplicationContext
		}
	}

	private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
	private val configurationMutex = Mutex()
	private val configurationFlow = MutableStateFlow(AppConfiguration())

	private lateinit var configurationStore: JsonConfigurationStore
	private lateinit var runtimeSessionStore: RuntimeSessionStore
	private val configurationLoaded = CompletableDeferred<Unit>()
	private lateinit var runtimeManager: TunnelRuntimeManager

	lateinit var managedKeyStore: ManagedKeyStore
		private set

	val configuration: StateFlow<AppConfiguration> = configurationFlow.asStateFlow()
	val runtimeSnapshots: StateFlow<Map<UUID, TunnelRuntimeSnapshot>>
		get() = runtimeManager.snapshots
	val runtimeLogs: StateFlow<List<RuntimeLogEntry>>
		get() = runtimeManager.logs

	override fun onCreate() {
		super.onCreate()

		AppCrashReporter.install(this)
		AskPassPromptHost.initialize(this)
		configurationStore = JsonConfigurationStore(AndroidStartupManager.getConfigurationFile(this))
		runtimeSessionStore = RuntimeSessionStore(AndroidStartupManager.getRuntimeStateFile(this))
		managedKeyStore = ManagedKeyStore(AndroidStartupManager.getAppDirectory(this))
		runtimeManager = TunnelRuntimeManager(
			authenticationPromptHost = AskPassPromptHost,
			managedKeyPathResolver = { connectionId -> managedKeyStore.privateKeyPath(connectionId).absolutePath },
		)

		applicationScope.launch {
			try {
				configurationFlow.value = withContext(Dispatchers.IO) {
					configurationStore.load()
				}
			} finally {
				configurationLoaded.complete(Unit)
			}
		}

		applicationScope.launch {
			// Skip the initial (empty) value so a pending boot restore state is not wiped before it is read.
			runtimeSnapshots.drop(1).collect { snapshots ->
				val states = snapshots.mapNotNull { (connectionId, snapshot) ->
					if (snapshot.isConnecting || snapshot.isActive || snapshot.isAwaitingAuthentication || snapshot.isFaulted) {
						RuntimeSessionState(
							connectionId = connectionId,
							activeGroupIds = snapshot.activeGroupIds.toMutableList(),
							shouldRestore = true,
						)
					} else {
						null
					}
				}

				withContext(Dispatchers.IO) {
					runtimeSessionStore.save(states)
				}
			}
		}
	}

	fun snapshotFor(connectionId: UUID): TunnelRuntimeSnapshot = runtimeManager.snapshot(connectionId)

	/** Running (connecting, connected, awaiting authentication) or faulted. */
	fun isConnectionRunning(connectionId: UUID): Boolean = runtimeManager.hasSession(connectionId)

	fun hasAnyActiveSession(): Boolean = runtimeManager.hasAnySession()

	fun runningConnectionCount(): Int = runtimeManager.runningCount()

	fun hasExistingManagedKey(connection: SshConnectionProfile): Boolean {
		return connection.useManagedKey && managedKeyStore.hasKey(connection.id)
	}

	suspend fun rememberLastSelectedConnection(connectionId: UUID?) {
		configurationMutex.withLock {
			val updated = configurationFlow.value.deepClone().apply {
				lastSelectedConnectionId = connectionId
			}
			persistConfiguration(updated)
		}
	}

	suspend fun addConnection(connection: SshConnectionProfile) {
		configurationMutex.withLock {
			val updated = configurationFlow.value.deepClone().apply {
				connections.add(connection.deepClone())
				lastSelectedConnectionId = connection.id
			}
			persistConfiguration(updated)
		}
	}

	suspend fun updateConnection(connection: SshConnectionProfile): OperationMessage? {
		val reapplyMessage: OperationMessage?

		configurationMutex.withLock {
			val updated = configurationFlow.value.deepClone()
			val index = updated.connections.indexOfFirst { it.id == connection.id }

			if (index < 0) {
				return null
			}

			updated.connections[index] = connection.deepClone()
			persistConfiguration(updated)
			reapplyMessage = if (isConnectionRunning(connection.id)) reapplyRuntimeInternal(connection.id) else null
		}

		return reapplyMessage
	}

	suspend fun deleteConnection(connectionId: UUID): OperationMessage? {
		if (isConnectionRunning(connectionId)) {
			runtimeManager.deactivate(connectionId)
		}

		configurationMutex.withLock {
			val updated = configurationFlow.value.deepClone().apply {
				connections.removeAll { it.id == connectionId }
				if (lastSelectedConnectionId == connectionId) {
					lastSelectedConnectionId = connections.firstOrNull()?.id
				}
			}
			persistConfiguration(updated)
		}

		withContext(Dispatchers.IO) {
			managedKeyStore.delete(connectionId)
		}

		return null
	}

	suspend fun addGroup(connectionId: UUID, group: TunnelGroup) {
		configurationMutex.withLock {
			val updated = configurationFlow.value.deepClone()
			val connection = updated.connections.firstOrNull { it.id == connectionId } ?: return
			val createdGroup = group.deepClone()
			createdGroup.isEnabled = createdGroup.ports.any { it.isEnabled }
			connection.groups.add(createdGroup)
			persistConfiguration(updated)
		}
	}

	suspend fun updateGroup(connectionId: UUID, group: TunnelGroup): OperationMessage? {
		val reapplyMessage: OperationMessage?

		configurationMutex.withLock {
			val updated = configurationFlow.value.deepClone()
			val connection = updated.connections.firstOrNull { it.id == connectionId } ?: return null
			val index = connection.groups.indexOfFirst { it.id == group.id }

			if (index < 0) {
				return null
			}

			connection.groups[index] = group.deepClone().apply {
				isEnabled = ports.any { it.isEnabled } && isEnabled
			}
			persistConfiguration(updated)
			reapplyMessage = if (isConnectionRunning(connectionId)) reapplyRuntimeInternal(connectionId) else null
		}

		return reapplyMessage
	}

	suspend fun deleteGroup(connectionId: UUID, groupId: UUID): OperationMessage? {
		val shouldReapply = isConnectionRunning(connectionId) && snapshotFor(connectionId).activeGroupIds.contains(groupId)
		val reapplyMessage: OperationMessage?

		configurationMutex.withLock {
			val updated = configurationFlow.value.deepClone()
			val connection = updated.connections.firstOrNull { it.id == connectionId } ?: return null
			connection.groups.removeAll { it.id == groupId }
			persistConfiguration(updated)
			reapplyMessage = if (shouldReapply) reapplyRuntimeInternal(connectionId, showConflictMessage = false) else null
		}

		return reapplyMessage
	}

	suspend fun addPort(connectionId: UUID, groupId: UUID, port: TunnelPort): OperationMessage? {
		val updated = configurationFlow.value.deepClone()
		val group = updated.connections.firstOrNull { it.id == connectionId }?.groups?.firstOrNull { it.id == groupId }
			?: return null

		if (group.ports.any { it.id != port.id && it.localPort == port.localPort }) {
			return OperationMessage("Duplicate local port", "The group '${group.name}' already contains a forward for local port ${port.localPort}.", true)
		}

		group.ports.add(port.deepClone())

		if (isConnectionRunning(connectionId) && group.isEnabled) {
			blockingConflictMessage(updated.connections.first { it.id == connectionId })?.let { return it }
		}

		configurationMutex.withLock {
			persistConfiguration(updated)
		}

		return if (isConnectionRunning(connectionId) && group.isEnabled) {
			reapplyRuntimeInternal(connectionId)
		} else {
			null
		}
	}

	suspend fun updatePort(connectionId: UUID, groupId: UUID, port: TunnelPort): OperationMessage? {
		val updated = configurationFlow.value.deepClone()
		val group = updated.connections.firstOrNull { it.id == connectionId }?.groups?.firstOrNull { it.id == groupId }
			?: return null

		if (group.ports.any { it.id != port.id && it.localPort == port.localPort }) {
			return OperationMessage("Duplicate local port", "The group '${group.name}' already contains a forward for local port ${port.localPort}.", true)
		}

		val index = group.ports.indexOfFirst { it.id == port.id }

		if (index < 0) {
			return null
		}

		group.ports[index] = port.deepClone()
		if (group.ports.none { it.isEnabled }) {
			group.isEnabled = false
		}

		if (isConnectionRunning(connectionId) && group.isEnabled) {
			blockingConflictMessage(updated.connections.first { it.id == connectionId })?.let { return it }
		}

		configurationMutex.withLock {
			persistConfiguration(updated)
		}

		return if (isConnectionRunning(connectionId) && group.isEnabled) {
			reapplyRuntimeInternal(connectionId)
		} else {
			null
		}
	}

	suspend fun deletePort(connectionId: UUID, groupId: UUID, portId: UUID): OperationMessage? {
		val updated = configurationFlow.value.deepClone()
		val group = updated.connections.firstOrNull { it.id == connectionId }?.groups?.firstOrNull { it.id == groupId }
			?: return null
		val shouldReapply = isConnectionRunning(connectionId) && snapshotFor(connectionId).activeGroupIds.contains(groupId)

		group.ports.removeAll { it.id == portId }
		if (group.ports.none { it.isEnabled }) {
			group.isEnabled = false
		}

		configurationMutex.withLock {
			persistConfiguration(updated)
		}

		return if (shouldReapply) reapplyRuntimeInternal(connectionId, showConflictMessage = false) else null
	}

	suspend fun activateConnection(
		connectionId: UUID,
		groupIds: List<UUID>,
	): OperationMessage? {
		val configuration = configurationFlow.value.deepClone()
		val connection = configuration.connections.firstOrNull { it.id == connectionId }
			?: return null
		val desiredGroupIds = normalizeGroupSelection(connection, groupIds)
		val selectedGroups = connection.groups.filter { desiredGroupIds.contains(it.id) }.map { it.deepClone() }
		val runnableGroups = getRunnableGroups(selectedGroups)

		if (selectedGroups.isEmpty()) {
			return OperationMessage("No group selected", "Activate at least one group before activating the connection.")
		}

		if (runnableGroups.isEmpty()) {
			return OperationMessage("No active port", "Activate at least one port before activating the connection.")
		}

		managedKeyMissingMessage(connection)?.let { return it }

		val conflicts = detectConflicts(connection, runnableGroups)

		if (conflicts.isNotEmpty()) {
			return OperationMessage(PortConflictDetector.ConflictTitle, PortConflictDetector.buildMessage(conflicts), true)
		}

		configurationMutex.withLock {
			val updated = configurationFlow.value.deepClone()
			val mutableConnection = updated.connections.firstOrNull { it.id == connectionId } ?: return null
			mutableConnection.groups.forEach { group ->
				group.isEnabled = runnableGroups.any { it.id == group.id }
			}
			updated.lastSelectedConnectionId = connectionId
			persistConfiguration(updated)
		}

		TunnelForegroundService.ensureRunning(this)
		runtimeManager.activate(connection.deepClone(), runnableGroups)
		return null
	}

	suspend fun deactivateConnection(connectionId: UUID) {
		runtimeManager.deactivate(connectionId)
	}

	suspend fun deactivateAllConnections() {
		runtimeManager.deactivateAll()
		withContext(Dispatchers.IO) {
			runtimeSessionStore.clear()
		}
	}

	suspend fun toggleActiveGroup(
		connectionId: UUID,
		groupId: UUID,
		shouldBeActive: Boolean,
		confirmReplaceConflictingGroups: suspend (List<String>) -> Boolean,
	): OperationMessage? {
		val updated = configurationFlow.value.deepClone()
		val connection = updated.connections.firstOrNull { it.id == connectionId } ?: return null
		val group = connection.groups.firstOrNull { it.id == groupId } ?: return null

		if (shouldBeActive && group.ports.none { it.isEnabled }) {
			return OperationMessage("No active port", "Activate at least one port in '${group.name}' before activating the group.")
		}

		val activeSelection = connection.groups.filter { it.isEnabled }.mapTo(mutableSetOf()) { it.id }
		if (shouldBeActive) {
			activeSelection += groupId
		} else {
			activeSelection -= groupId
		}

		if (activeSelection.isEmpty()) {
			applyGroupSelection(connection, emptySet())
			configurationMutex.withLock { persistConfiguration(updated) }
			if (isConnectionRunning(connectionId)) {
				deactivateConnection(connectionId)
			}
			return null
		}

		fun buildSelectedGroups(): List<TunnelGroup> = connection.groups
			.filter { activeSelection.contains(it.id) }
			.map { it.deepClone().apply { isEnabled = true } }

		var selectedGroups = buildSelectedGroups()
		var runnableGroups = getRunnableGroups(selectedGroups)

		if (runnableGroups.isEmpty()) {
			applyGroupSelection(connection, emptySet())
			configurationMutex.withLock { persistConfiguration(updated) }
			if (isConnectionRunning(connectionId)) {
				deactivateConnection(connectionId)
			}
			return null
		}

		var conflicts = PortConflictDetector.detect(runnableGroups)
		if (conflicts.isNotEmpty() && shouldBeActive) {
			val conflictingGroupIds = conflicts.mapNotNull { conflict ->
				when (groupId) {
					conflict.firstGroupId -> conflict.secondGroupId
					conflict.secondGroupId -> conflict.firstGroupId
					else -> null
				}
			}.toSet()

			if (conflictingGroupIds.isNotEmpty()) {
				val conflictingNames = connection.groups.filter { conflictingGroupIds.contains(it.id) }.map { it.name }
				val accepted = confirmReplaceConflictingGroups(conflictingNames)

				if (accepted) {
					activeSelection.removeAll(conflictingGroupIds)
					selectedGroups = buildSelectedGroups()
					runnableGroups = getRunnableGroups(selectedGroups)
					conflicts = PortConflictDetector.detect(runnableGroups)
				} else {
					return null
				}
			}
		}

		if (conflicts.isNotEmpty()) {
			return OperationMessage(PortConflictDetector.ConflictTitle, PortConflictDetector.buildMessage(conflicts), true)
		}

		if (isConnectionRunning(connectionId)) {
			val externalConflicts = detectConflicts(connection, runnableGroups).filter { it.kind != PortConflictKind.SameConnection }
			if (externalConflicts.isNotEmpty()) {
				return OperationMessage(PortConflictDetector.ConflictTitle, PortConflictDetector.buildMessage(externalConflicts), true)
			}
		}

		applyGroupSelection(connection, runnableGroups.mapTo(mutableSetOf()) { it.id })
		configurationMutex.withLock { persistConfiguration(updated) }

		if (isConnectionRunning(connectionId)) {
			managedKeyMissingMessage(connection)?.let {
				deactivateConnection(connectionId)
				return it
			}
			TunnelForegroundService.ensureRunning(this)
			runtimeManager.activate(connection.deepClone(), runnableGroups)
		}

		return null
	}

	suspend fun toggleActivePort(
		connectionId: UUID,
		groupId: UUID,
		portId: UUID,
		shouldBeActive: Boolean,
	): OperationMessage? {
		val updated = configurationFlow.value.deepClone()
		val connection = updated.connections.firstOrNull { it.id == connectionId } ?: return null
		val group = connection.groups.firstOrNull { it.id == groupId } ?: return null
		val port = group.ports.firstOrNull { it.id == portId } ?: return null
		val previousPortState = port.isEnabled
		val previousGroupState = group.isEnabled

		port.isEnabled = shouldBeActive
		if (group.ports.none { it.isEnabled }) {
			group.isEnabled = false
		}

		if (shouldBeActive && group.isEnabled) {
			val conflicts = PortConflictDetector.detect(connection.groups.filter { it.isEnabled }.map { it.deepClone() })
			if (conflicts.isNotEmpty()) {
				port.isEnabled = previousPortState
				group.isEnabled = previousGroupState
				return OperationMessage(PortConflictDetector.ConflictTitle, PortConflictDetector.buildMessage(conflicts), true)
			}

			if (isConnectionRunning(connectionId)) {
				val blockingMessage = blockingConflictMessage(connection)
				if (blockingMessage != null) {
					port.isEnabled = previousPortState
					group.isEnabled = previousGroupState
					return blockingMessage
				}
			}
		}

		configurationMutex.withLock { persistConfiguration(updated) }

		if (isConnectionRunning(connectionId) && snapshotFor(connectionId).activeGroupIds.contains(groupId)) {
			return reapplyRuntimeInternal(connectionId, showConflictMessage = false)
		}

		return null
	}

	suspend fun updateSettings(settings: AppSettings) {
		configurationMutex.withLock {
			val updated = configurationFlow.value.deepClone().apply {
				this.settings = settings.deepClone()
			}
			persistConfiguration(updated)
		}
	}

	suspend fun replaceConfiguration(configuration: AppConfiguration) {
		runtimeManager.deactivateAll()
		configurationMutex.withLock {
			persistConfiguration(configuration)
		}
	}

	fun launchBootRestore() {
		applicationScope.launch {
			restoreOnBootIfNeeded()
		}
	}

	suspend fun restoreOnBootIfNeeded() {
		configurationLoaded.await()

		if (runtimeManager.hasAnySession() || !configurationFlow.value.settings.launchAtStartup) {
			return
		}

		val runtimeStates = withContext(Dispatchers.IO) {
			runtimeSessionStore.load()
		}

		runtimeStates.forEach { runtimeState ->
			val connectionId = runtimeState.connectionId ?: return@forEach
			activateConnection(connectionId, runtimeState.activeGroupIds)
		}

		if (!runtimeManager.hasAnySession()) {
			withContext(Dispatchers.IO) {
				runtimeSessionStore.clear()
			}
		}
	}

	fun recentLogsText(): String = runtimeManager.recentLogsText()

	fun clearRuntimeLogs() {
		runtimeManager.clearLogs()
	}

	fun configurationFilePath(): String = AndroidStartupManager.getConfigurationFile(this).absolutePath

	private suspend fun reapplyRuntimeInternal(connectionId: UUID, showConflictMessage: Boolean = true): OperationMessage? {
		val connection = configurationFlow.value.connections.firstOrNull { it.id == connectionId }
			?: run {
				runtimeManager.deactivate(connectionId)
				return null
			}

		val enabledGroups = connection.groups.filter { it.isEnabled }.map { it.deepClone() }
		val runnableGroups = getRunnableGroups(enabledGroups)

		if (runnableGroups.isEmpty()) {
			runtimeManager.deactivate(connectionId)
			return null
		}

		managedKeyMissingMessage(connection)?.let {
			runtimeManager.deactivate(connectionId)
			return it
		}

		val conflicts = detectConflicts(connection, runnableGroups)
		if (conflicts.isNotEmpty()) {
			runtimeManager.deactivate(connectionId)
			return if (showConflictMessage) {
				OperationMessage(
					PortConflictDetector.ConflictTitle,
					"The tunnel for '${connection.name}' was stopped because the updated configuration created a port conflict:\n" +
						PortConflictDetector.buildMessage(conflicts),
					true,
				)
			} else {
				null
			}
		}

		TunnelForegroundService.ensureRunning(this)
		runtimeManager.activate(connection.deepClone(), runnableGroups)
		return null
	}

	/** Same-connection, other-connection and system conflicts for [runnableGroups] of [connection]. */
	private suspend fun detectConflicts(connection: SshConnectionProfile, runnableGroups: List<TunnelGroup>): List<PortConflict> {
		val activeForwards = runtimeManager.activeForwards()
		return withContext(Dispatchers.IO) {
			PortConflictDetector.detect(connection.id, runnableGroups, activeForwards, PortConflictDetector::isLocalPortBindable)
		}
	}

	/** For changes on a running connection: block when the new selection collides with another connection or program. */
	private suspend fun blockingConflictMessage(connection: SshConnectionProfile): OperationMessage? {
		val runnableGroups = getRunnableGroups(connection.groups.filter { it.isEnabled }.map { it.deepClone() })
		val conflicts = detectConflicts(connection, runnableGroups).filter { it.kind != PortConflictKind.SameConnection }

		return if (conflicts.isEmpty()) {
			null
		} else {
			OperationMessage(PortConflictDetector.ConflictTitle, PortConflictDetector.buildMessage(conflicts), true)
		}
	}

	private fun managedKeyMissingMessage(connection: SshConnectionProfile): OperationMessage? {
		if (!connection.useManagedKey || managedKeyStore.hasKey(connection.id)) {
			return null
		}

		return OperationMessage(
			getString(R.string.dialog_managed_key_missing_title),
			getString(R.string.dialog_managed_key_missing_message, connection.name),
			true,
		)
	}

	private suspend fun persistConfiguration(configuration: AppConfiguration) {
		val normalized = JsonConfigurationStore.parse(JsonConfigurationStore.serialize(configuration))
		withContext(Dispatchers.IO) {
			configurationStore.save(normalized)
		}
		configurationFlow.value = normalized
	}

	private fun normalizeGroupSelection(connection: SshConnectionProfile, groupIds: List<UUID>): Set<UUID> {
		val validGroupIds = connection.groups.mapTo(mutableSetOf()) { it.id }
		val selection = groupIds.filter { validGroupIds.contains(it) }.toMutableSet()

		if (selection.isEmpty()) {
			connection.groups.filter { it.isEnabled }.forEach { selection += it.id }
		}

		return selection
	}

	private fun getRunnableGroups(groups: List<TunnelGroup>): List<TunnelGroup> {
		return groups.mapNotNull { group ->
			if (!group.isEnabled) {
				return@mapNotNull null
			}

			val enabledPorts = group.ports.filter { it.isEnabled }.map { it.deepClone() }.toMutableList()
			if (enabledPorts.isEmpty()) {
				return@mapNotNull null
			}

			group.deepClone().apply {
				ports = enabledPorts
				isEnabled = true
			}
		}
	}

	private fun applyGroupSelection(connection: SshConnectionProfile, activeGroupIds: Set<UUID>) {
		connection.groups.forEach { group ->
			group.isEnabled = activeGroupIds.contains(group.id)
		}
	}
}

class OperationMessage(
	val title: String,
	val message: String,
	val warning: Boolean = false,
)

