package com.simpletunnelssh.android.app

import android.app.Application
import android.content.Context
import com.simpletunnelssh.android.core.models.AppConfiguration
import com.simpletunnelssh.android.core.models.AppSettings
import com.simpletunnelssh.android.core.models.PortConflict
import com.simpletunnelssh.android.core.models.RuntimeLogEntry
import com.simpletunnelssh.android.core.models.SshConnectionProfile
import com.simpletunnelssh.android.core.models.TunnelGroup
import com.simpletunnelssh.android.core.models.TunnelPort
import com.simpletunnelssh.android.core.models.TunnelRuntimeSnapshot
import com.simpletunnelssh.android.core.services.JsonConfigurationStore
import com.simpletunnelssh.android.core.services.PortConflictDetector
import com.simpletunnelssh.android.core.services.TunnelRuntimeService
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collect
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
	private lateinit var runtimeService: TunnelRuntimeService

	val configuration: StateFlow<AppConfiguration> = configurationFlow.asStateFlow()
	val runtimeSnapshot: StateFlow<TunnelRuntimeSnapshot>
		get() = runtimeService.snapshot
	val runtimeLogs: StateFlow<List<RuntimeLogEntry>>
		get() = runtimeService.logs

	override fun onCreate() {
		super.onCreate()

		AppCrashReporter.install(this)
		AskPassPromptHost.initialize(this)
		configurationStore = JsonConfigurationStore(AndroidStartupManager.getConfigurationFile(this))
		runtimeSessionStore = RuntimeSessionStore(AndroidStartupManager.getRuntimeStateFile(this))
		runtimeService = TunnelRuntimeService(AskPassPromptHost)

		applicationScope.launch {
			configurationFlow.value = withContext(Dispatchers.IO) {
				configurationStore.load()
			}
		}

		applicationScope.launch {
			runtimeSnapshot.collect { snapshot ->
				withContext(Dispatchers.IO) {
					if (snapshot.connectionId != null && (snapshot.isConnecting || snapshot.isActive || snapshot.isAwaitingAuthentication || snapshot.isFaulted)) {
						runtimeSessionStore.save(
							RuntimeSessionState(
								connectionId = snapshot.connectionId,
								activeGroupIds = snapshot.activeGroupIds.toMutableList(),
								shouldRestore = true,
							),
						)
					} else {
						runtimeSessionStore.clear()
					}
				}
			}
		}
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
			reapplyMessage = if (runtimeSnapshot.value.connectionId == connection.id) reapplyRuntimeInternal() else null
		}

		return reapplyMessage
	}

	suspend fun deleteConnection(connectionId: UUID): OperationMessage? {
		val activeConnectionId = runtimeSnapshot.value.connectionId

		if (activeConnectionId == connectionId) {
			runtimeService.deactivate()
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
			reapplyMessage = if (runtimeSnapshot.value.connectionId == connectionId) reapplyRuntimeInternal() else null
		}

		return reapplyMessage
	}

	suspend fun deleteGroup(connectionId: UUID, groupId: UUID): OperationMessage? {
		val shouldReapply = runtimeSnapshot.value.connectionId == connectionId && runtimeSnapshot.value.activeGroupIds.contains(groupId)
		val reapplyMessage: OperationMessage?

		configurationMutex.withLock {
			val updated = configurationFlow.value.deepClone()
			val connection = updated.connections.firstOrNull { it.id == connectionId } ?: return null
			connection.groups.removeAll { it.id == groupId }
			persistConfiguration(updated)
			reapplyMessage = if (shouldReapply) reapplyRuntimeInternal(showConflictMessage = false) else null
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
		configurationMutex.withLock {
			persistConfiguration(updated)
		}

		return if (runtimeSnapshot.value.connectionId == connectionId && group.isEnabled) {
			reapplyRuntimeInternal()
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

		configurationMutex.withLock {
			persistConfiguration(updated)
		}

		return if (runtimeSnapshot.value.connectionId == connectionId && group.isEnabled) {
			reapplyRuntimeInternal()
		} else {
			null
		}
	}

	suspend fun deletePort(connectionId: UUID, groupId: UUID, portId: UUID): OperationMessage? {
		val updated = configurationFlow.value.deepClone()
		val group = updated.connections.firstOrNull { it.id == connectionId }?.groups?.firstOrNull { it.id == groupId }
			?: return null
		val shouldReapply = runtimeSnapshot.value.connectionId == connectionId && runtimeSnapshot.value.activeGroupIds.contains(groupId)

		group.ports.removeAll { it.id == portId }
		if (group.ports.none { it.isEnabled }) {
			group.isEnabled = false
		}

		configurationMutex.withLock {
			persistConfiguration(updated)
		}

		return if (shouldReapply) reapplyRuntimeInternal(showConflictMessage = false) else null
	}

	suspend fun activateConnection(
		connectionId: UUID,
		groupIds: List<UUID>,
		confirmSwitchConnection: suspend () -> Boolean,
	): OperationMessage? {
		val snapshot = runtimeSnapshot.value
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

		val conflicts = PortConflictDetector.detect(runnableGroups)

		if (conflicts.isNotEmpty()) {
			return OperationMessage("Port conflict detected", buildConflictMessage(conflicts), true)
		}

		if (snapshot.connectionId != null && snapshot.connectionId != connectionId && !confirmSwitchConnection()) {
			return null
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
		runtimeService.activate(connection.deepClone(), runnableGroups)
		return null
	}

	suspend fun deactivateConnection() {
		runtimeService.deactivate()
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
			if (runtimeSnapshot.value.connectionId == connectionId) {
				deactivateConnection()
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
			if (runtimeSnapshot.value.connectionId == connectionId) {
				deactivateConnection()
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
			return OperationMessage("Port conflict detected", buildConflictMessage(conflicts), true)
		}

		applyGroupSelection(connection, runnableGroups.mapTo(mutableSetOf()) { it.id })
		configurationMutex.withLock { persistConfiguration(updated) }

		if (runtimeSnapshot.value.connectionId == connectionId) {
			TunnelForegroundService.ensureRunning(this)
			runtimeService.activate(connection.deepClone(), runnableGroups)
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
				return OperationMessage("Port conflict detected", buildConflictMessage(conflicts), true)
			}
		}

		configurationMutex.withLock { persistConfiguration(updated) }

		if (runtimeSnapshot.value.connectionId == connectionId && runtimeSnapshot.value.activeGroupIds.contains(groupId)) {
			return reapplyRuntimeInternal(showConflictMessage = false)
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
		runtimeService.deactivate()
		configurationMutex.withLock {
			persistConfiguration(configuration)
		}
	}

	suspend fun restoreOnBootIfNeeded() {
		val snapshot = runtimeSnapshot.value
		if (snapshot.connectionId != null || !configurationFlow.value.settings.launchAtStartup) {
			return
		}

		val runtimeState = withContext(Dispatchers.IO) {
			runtimeSessionStore.load()
		}

		if (!runtimeState.shouldRestore || runtimeState.connectionId == null) {
			return
		}

		val feedback = activateConnection(runtimeState.connectionId!!, runtimeState.activeGroupIds, confirmSwitchConnection = { true })

		if (feedback != null) {
			withContext(Dispatchers.IO) {
				runtimeSessionStore.clear()
			}
		}
	}

	fun recentLogsText(): String = runtimeService.recentLogsText()

	fun clearRuntimeLogs() {
		runtimeService.clearLogs()
	}

	fun configurationFilePath(): String = AndroidStartupManager.getConfigurationFile(this).absolutePath

	private suspend fun reapplyRuntimeInternal(showConflictMessage: Boolean = true): OperationMessage? {
		val snapshot = runtimeSnapshot.value
		val connectionId = snapshot.connectionId ?: return null
		val connection = configurationFlow.value.connections.firstOrNull { it.id == connectionId }
			?: run {
				runtimeService.deactivate()
				return null
			}

		val enabledGroups = connection.groups.filter { it.isEnabled }.map { it.deepClone() }
		val runnableGroups = getRunnableGroups(enabledGroups)

		if (runnableGroups.isEmpty()) {
			runtimeService.deactivate()
			return null
		}

		val conflicts = PortConflictDetector.detect(runnableGroups)
		if (conflicts.isNotEmpty()) {
			runtimeService.deactivate()
			return if (showConflictMessage) {
				OperationMessage(
					"Active tunnel stopped",
					"The active tunnel was stopped because the updated configuration created a port conflict. Review the active groups and ports, then activate the connection again.",
					true,
				)
			} else {
				null
			}
		}

		TunnelForegroundService.ensureRunning(this)
		runtimeService.activate(connection.deepClone(), runnableGroups)
		return null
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

	private fun buildConflictMessage(conflicts: List<PortConflict>): String {
		return conflicts.joinToString(separator = "\n") { conflict ->
			"Local port ${conflict.localPort} is used by '${conflict.firstGroupName}' and '${conflict.secondGroupName}'."
		}
	}
}

class OperationMessage(
	val title: String,
	val message: String,
	val warning: Boolean = false,
)

