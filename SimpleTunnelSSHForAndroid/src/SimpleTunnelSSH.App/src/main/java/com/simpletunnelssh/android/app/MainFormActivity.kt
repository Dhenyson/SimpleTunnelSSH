package com.simpletunnelssh.android.app

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Build
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.Button
import android.widget.PopupMenu
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.simpletunnelssh.android.core.models.AppConfiguration
import com.simpletunnelssh.android.core.models.SshConnectionProfile
import com.simpletunnelssh.android.core.models.TunnelRuntimeSnapshot
import com.simpletunnelssh.android.core.services.JsonConfigurationStore
import com.simpletunnelssh.android.core.services.TunnelRuntimeManager
import java.io.File
import java.util.UUID
import kotlin.coroutines.resume
import kotlinx.coroutines.launch

class MainFormActivity : AppCompatActivity() {
    private lateinit var applicationContextRef: TunnelApplicationContext

    private lateinit var statusMessageTextView: TextView
    private lateinit var configPathTextView: TextView

    private lateinit var connectionRecyclerView: RecyclerView

    private lateinit var connectionEmptyTextView: TextView

    private lateinit var addConnectionButton: Button
    private lateinit var editConnectionButton: Button
    private lateinit var deleteConnectionButton: Button
    private lateinit var connectButton: Button

    private lateinit var connectionAdapter: ConnectionListAdapter

    private var latestConfiguration: AppConfiguration = AppConfiguration()
    private var latestRuntimeSnapshots: Map<UUID, TunnelRuntimeSnapshot> = emptyMap()
    private var selectedConnectionId: UUID? = null
    private var pendingIdentityPathCallback: ((String) -> Unit)? = null
    private var hasShownCrashReport = false
    private var hasShownRenderFailure = false

    private val importConfigurationLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            lifecycleScope.launch {
                importConfiguration(uri)
            }
        }
    }

    private val exportConfigurationLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri != null) {
            lifecycleScope.launch {
                exportConfiguration(uri)
            }
        }
    }

    private val identityFileLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument(),
    ) { uri ->
        val callback = pendingIdentityPathCallback
        pendingIdentityPathCallback = null

        if (uri == null || callback == null) {
            return@registerForActivityResult
        }

        lifecycleScope.launch {
            val copiedPath = copyIdentityFile(uri)
            if (copiedPath != null) {
                callback(copiedPath)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main_form)

        applicationContextRef = TunnelApplicationContext.from(this)

        setSupportActionBar(findViewById(R.id.mainToolbar))

        statusMessageTextView = findViewById(R.id.statusMessageTextView)
        configPathTextView = findViewById(R.id.configPathTextView)

        connectionRecyclerView = findViewById(R.id.connectionRecyclerView)

        connectionEmptyTextView = findViewById(R.id.connectionEmptyTextView)

        addConnectionButton = findViewById(R.id.addConnectionButton)
        editConnectionButton = findViewById(R.id.editConnectionButton)
        deleteConnectionButton = findViewById(R.id.deleteConnectionButton)
        connectButton = findViewById(R.id.connectButton)

        connectionAdapter = ConnectionListAdapter(
            onConnectionSelected = { connection -> selectConnection(connection.id) },
            onConnectionLongPressed = { connection, anchor -> showConnectionMenu(connection, anchor) },
        )

        connectionRecyclerView.layoutManager = LinearLayoutManager(this)
        connectionRecyclerView.adapter = connectionAdapter

        addConnectionButton.setOnClickListener { openAddConnection() }
        editConnectionButton.setOnClickListener { openEditConnection() }
        deleteConnectionButton.setOnClickListener { deleteSelectedConnection() }
        connectButton.setOnClickListener { handleConnectAction() }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1001)
        }

        showLastCrashReportIfPresent()

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    applicationContextRef.configuration.collect { configuration ->
                        latestConfiguration = configuration.deepClone()
                        normalizeSelections()
                        renderSafely()
                    }
                }
                launch {
                    applicationContextRef.runtimeSnapshots.collect { snapshots ->
                        val hadSessions = latestRuntimeSnapshots.isNotEmpty()
                        latestRuntimeSnapshots = snapshots.mapValues { it.value.deepClone() }
                        if (hadSessions != latestRuntimeSnapshots.isNotEmpty()) {
                            invalidateOptionsMenu()
                        }
                        renderSafely()
                    }
                }
            }
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.main_form_menu, menu)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        val hasSessions = latestRuntimeSnapshots.isNotEmpty()
        menu.findItem(R.id.menuDisconnectAll)?.let { item ->
            item.isVisible = hasSessions
            item.isEnabled = hasSessions
        }
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.menuDisconnectAll -> lifecycleScope.launch { applicationContextRef.deactivateAllConnections() }
            R.id.menuImport -> importConfigurationLauncher.launch(arrayOf("application/json", "text/*"))
            R.id.menuExport -> exportConfigurationLauncher.launch("simple-tunnel-ssh-config.json")
            R.id.menuLogs -> openLogs()
            R.id.menuSettings -> openSettings()
            else -> return super.onOptionsItemSelected(item)
        }

        return true
    }

    private fun normalizeSelections() {
        if (latestConfiguration.connections.none { it.id == selectedConnectionId }) {
            selectedConnectionId = latestConfiguration.lastSelectedConnectionId ?: latestConfiguration.connections.firstOrNull()?.id
        }
    }

    private fun render() {
        val selectedConnection = currentSelectedConnection()

        val selectedStatus = selectedConnectionId?.let { latestRuntimeSnapshots[it]?.statusText }
            ?: TunnelRuntimeSnapshot.idle().statusText
        val runningCount = latestRuntimeSnapshots.values.count { TunnelRuntimeManager.isRunning(it) }
        statusMessageTextView.text = if (runningCount > 0) {
            getString(R.string.status_with_summary, selectedStatus, runningCount, latestConfiguration.connections.size)
        } else {
            selectedStatus
        }
        configPathTextView.text = applicationContextRef.configurationFilePath()

        val connections = latestConfiguration.connections.sortedBy { it.name.lowercase() }
        connectionAdapter.submit(connections, selectedConnectionId, latestRuntimeSnapshots)

        connectionEmptyTextView.visibility = if (connections.isEmpty()) View.VISIBLE else View.GONE

        editConnectionButton.isEnabled = selectedConnection != null
        deleteConnectionButton.isEnabled = selectedConnection != null
        connectButton.isEnabled = selectedConnection != null

        val connectionIsManaged = selectedConnection != null && isConnectionManaged(selectedConnection.id)
        connectButton.text = if (connectionIsManaged) getString(R.string.button_disconnect) else getString(R.string.button_connect)
    }

    /** Running (connecting, connected, awaiting authentication) or faulted. */
    private fun isConnectionManaged(connectionId: UUID): Boolean = latestRuntimeSnapshots.containsKey(connectionId)

    private fun showConnectionMenu(connection: SshConnectionProfile, anchor: View) {
        selectConnection(connection.id)

        val isManaged = isConnectionManaged(connection.id)
        val publicKey = if (applicationContextRef.hasExistingManagedKey(connection)) {
            applicationContextRef.managedKeyStore.readPublicKey(connection.id)
        } else {
            null
        }
        val popupMenu = PopupMenu(this, anchor)
        val connectItemId = 1
        val editItemId = 2
        val copyPublicKeyItemId = 3
        val copySetupCommandItemId = 4
        val deleteItemId = 5

        popupMenu.menu.add(0, connectItemId, 0, if (isManaged) R.string.button_disconnect else R.string.button_connect)
        popupMenu.menu.add(0, editItemId, 1, R.string.button_edit)
        if (publicKey != null) {
            popupMenu.menu.add(0, copyPublicKeyItemId, 2, R.string.managed_key_copy_public_key)
            popupMenu.menu.add(0, copySetupCommandItemId, 3, R.string.managed_key_copy_setup_command)
        }
        popupMenu.menu.add(0, deleteItemId, 4, R.string.button_delete)
        popupMenu.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                connectItemId -> handleConnectAction(connection)
                editItemId -> openEditConnection(connection)
                copyPublicKeyItemId -> publicKey?.let { ManagedKeyActions.copyPublicKey(this, it) }
                copySetupCommandItemId -> publicKey?.let { ManagedKeyActions.copySetupCommand(this, it) }
                deleteItemId -> deleteConnection(connection)
                else -> return@setOnMenuItemClickListener false
            }
            true
        }
        popupMenu.show()
    }

    private fun selectConnection(connectionId: UUID) {
        selectedConnectionId = connectionId
        lifecycleScope.launch {
            applicationContextRef.rememberLastSelectedConnection(connectionId)
        }
        renderSafely()
    }

    private fun handleConnectAction() {
        val connection = currentSelectedConnection() ?: run {
            showMessage(getString(R.string.dialog_select_connection_title), getString(R.string.dialog_select_connection_message))
            return
        }

        handleConnectAction(connection)
    }

    private fun handleConnectAction(connection: SshConnectionProfile) {
        val isManagedConnection = isConnectionManaged(connection.id)

        lifecycleScope.launch {
            if (isManagedConnection) {
                applicationContextRef.deactivateConnection(connection.id)
            } else {
                showOperation(applicationContextRef.activateConnection(connection.id, emptyList()))
            }
        }
    }

    private fun openAddConnection() {
        ConnectionEditorForm.show(
            activity = this,
            connection = null,
            managedKeyStore = applicationContextRef.managedKeyStore,
            requestIdentityFile = { callback -> requestIdentityFile(callback) },
        ) { connection ->
            lifecycleScope.launch {
                applicationContextRef.addConnection(connection)
            }
        }
    }

    private fun openEditConnection() {
        val connection = currentSelectedConnection() ?: run {
            showMessage(getString(R.string.dialog_select_connection_title), getString(R.string.dialog_select_connection_message))
            return
        }

        openEditConnection(connection)
    }

    private fun openEditConnection(connection: SshConnectionProfile) {
        ConnectionEditorForm.show(
            activity = this,
            connection = connection,
            managedKeyStore = applicationContextRef.managedKeyStore,
            requestIdentityFile = { callback -> requestIdentityFile(callback) },
        ) { editedConnection ->
            lifecycleScope.launch {
                showOperation(applicationContextRef.updateConnection(editedConnection))
            }
        }
    }

    private fun deleteSelectedConnection() {
        val connection = currentSelectedConnection() ?: run {
            showMessage(getString(R.string.dialog_select_connection_title), getString(R.string.dialog_select_connection_message))
            return
        }

        deleteConnection(connection)
    }

    private fun deleteConnection(connection: SshConnectionProfile) {
        lifecycleScope.launch {
            if (confirm(getString(R.string.dialog_delete_connection_title), getString(R.string.dialog_delete_connection_message, connection.name))) {
                applicationContextRef.deleteConnection(connection.id)
            }
        }
    }

    private fun openSettings() {
        SettingsForm.show(this, latestConfiguration.settings.deepClone()) { settings ->
            lifecycleScope.launch {
                applicationContextRef.updateSettings(settings)
            }
        }
    }

    private fun openLogs() {
        LogViewerForm.show(this, applicationContextRef.recentLogsText()) {
            applicationContextRef.clearRuntimeLogs()
        }
    }

    private suspend fun importConfiguration(uri: Uri) {
        if (!confirm(getString(R.string.dialog_import_configuration_title), getString(R.string.dialog_import_configuration_message))) {
            return
        }

        val json = contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
            ?: return
        applicationContextRef.replaceConfiguration(JsonConfigurationStore.parse(json))
        showMessage(getString(R.string.dialog_import_configuration_title), getString(R.string.dialog_import_configuration_success))
    }

    private suspend fun exportConfiguration(uri: Uri) {
        val json = JsonConfigurationStore.serialize(latestConfiguration)
        contentResolver.openOutputStream(uri)?.bufferedWriter(Charsets.UTF_8)?.use { writer ->
            writer.write(json)
        }
        showMessage(getString(R.string.dialog_export_configuration_title), getString(R.string.dialog_export_configuration_success))
    }

    private fun requestIdentityFile(callback: (String) -> Unit) {
        pendingIdentityPathCallback = callback
        identityFileLauncher.launch(arrayOf("*/*"))
    }

    private suspend fun copyIdentityFile(uri: Uri): String? {
        val fileName = queryFileName(uri)
            ?.replace(Regex("[^A-Za-z0-9._-]"), "_")
            ?.ifBlank { "identity_${System.currentTimeMillis()}.key" }
            ?: "identity_${System.currentTimeMillis()}.key"
        val targetDirectory = AndroidStartupManager.getIdentityDirectory(this)
        val targetFile = File(targetDirectory, fileName)
        targetDirectory.mkdirs()

        contentResolver.openInputStream(uri)?.use { input ->
            targetFile.outputStream().use { output ->
                input.copyTo(output)
            }
        } ?: return null

        return targetFile.absolutePath
    }

    private fun queryFileName(uri: Uri): String? {
        contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                if (index >= 0) {
                    return cursor.getString(index)
                }
            }
        }

        return null
    }

    private fun currentSelectedConnection(): SshConnectionProfile? {
        return latestConfiguration.connections.firstOrNull { it.id == selectedConnectionId }
    }

    private fun showOperation(feedback: OperationMessage?) {
        if (feedback == null) {
            return
        }

        showMessage(feedback.title, feedback.message)
    }

    private fun renderSafely() {
        runCatching {
            render()
        }.onFailure { error ->
            AppCrashReporter.recordHandled(this, "UI render failure", error)

            if (!hasShownRenderFailure) {
                hasShownRenderFailure = true
                showMessage("UI render failure", error.stackTraceToString().take(4000))
            }
        }
    }

    private fun launchGuarded(operationName: String, block: suspend () -> Unit) {
        lifecycleScope.launch {
            runCatching {
                block()
            }.onFailure { error ->
                AppCrashReporter.recordHandled(this@MainFormActivity, operationName, error)
                showMessage(operationName, error.stackTraceToString().take(4000))
            }
        }
    }

    private fun showLastCrashReportIfPresent() {
        if (hasShownCrashReport) {
            return
        }

        val report = AppCrashReporter.consumeLastReport(this) ?: return
        hasShownCrashReport = true
        showMessage("Last crash report", report.take(4000))
    }

    private fun showMessage(title: String, message: String) {
        MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private suspend fun confirm(title: String, message: String): Boolean {
        return kotlinx.coroutines.suspendCancellableCoroutine { continuation ->
            val dialog = MaterialAlertDialogBuilder(this)
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    if (continuation.isActive) {
                        continuation.resume(true)
                    }
                }
                .setNegativeButton(android.R.string.cancel) { _, _ ->
                    if (continuation.isActive) {
                        continuation.resume(false)
                    }
                }
                .setOnCancelListener {
                    if (continuation.isActive) {
                        continuation.resume(false)
                    }
                }
                .show()

            continuation.invokeOnCancellation {
                dialog.dismiss()
            }
        }
    }

}
