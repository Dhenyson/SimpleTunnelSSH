package com.simpletunnelssh.android.app

import android.view.LayoutInflater
import android.view.View
import android.widget.CompoundButton
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.switchmaterial.SwitchMaterial
import com.google.android.material.textfield.TextInputLayout
import com.simpletunnelssh.android.core.models.SshConnectionProfile
import com.simpletunnelssh.android.core.models.TunnelGroup
import com.simpletunnelssh.android.core.models.TunnelPort
import com.simpletunnelssh.android.core.services.ManagedKeyStore
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

object ConnectionEditorForm {
    fun show(
        activity: AppCompatActivity,
        connection: SshConnectionProfile?,
        managedKeyStore: ManagedKeyStore,
        requestIdentityFile: (onPicked: (String) -> Unit) -> Unit,
        onSaved: (SshConnectionProfile) -> Unit,
    ) {
        val view = LayoutInflater.from(activity).inflate(R.layout.dialog_connection_editor, null, false)
        val nameLayout = view.findViewById<TextInputLayout>(R.id.connectionNameLayout)
        val hostLayout = view.findViewById<TextInputLayout>(R.id.connectionHostLayout)
        val portLayout = view.findViewById<TextInputLayout>(R.id.connectionPortLayout)
        val userLayout = view.findViewById<TextInputLayout>(R.id.connectionUserLayout)
        val nameEditText = view.findViewById<EditText>(R.id.connectionNameEditText)
        val hostEditText = view.findViewById<EditText>(R.id.connectionHostEditText)
        val portEditText = view.findViewById<EditText>(R.id.connectionPortEditText)
        val userEditText = view.findViewById<EditText>(R.id.connectionUserEditText)
        val identityLayout = view.findViewById<TextInputLayout>(R.id.connectionIdentityLayout)
        val identityEditText = view.findViewById<EditText>(R.id.connectionIdentityEditText)
        val browseButton = view.findViewById<Button>(R.id.connectionBrowseButton)
        val scrollView = view.findViewById<ScrollView>(R.id.connectionEditorScrollView)
        val authenticationSection = view.findViewById<View>(R.id.authenticationSection)
        val authenticationRadioGroup = view.findViewById<RadioGroup>(R.id.authenticationRadioGroup)
        val managedKeyPanel = view.findViewById<View>(R.id.managedKeyPanel)
        val customKeyPanel = view.findViewById<View>(R.id.customKeyPanel)
        val managedKeyGenerateHintTextView = view.findViewById<TextView>(R.id.managedKeyGenerateHintTextView)
        val managedKeyGenerateButton = view.findViewById<Button>(R.id.managedKeyGenerateButton)
        val managedKeyDetailsPanel = view.findViewById<View>(R.id.managedKeyDetailsPanel)
        val managedKeyPublicKeyTextView = view.findViewById<TextView>(R.id.managedKeyPublicKeyTextView)
        val managedKeyFingerprintTextView = view.findViewById<TextView>(R.id.managedKeyFingerprintTextView)
        val managedKeyCopyPublicKeyButton = view.findViewById<Button>(R.id.managedKeyCopyPublicKeyButton)
        val managedKeyCopySetupCommandButton = view.findViewById<Button>(R.id.managedKeyCopySetupCommandButton)
        val managedKeyRegenerateButton = view.findViewById<Button>(R.id.managedKeyRegenerateButton)
        val managedKeyErrorTextView = view.findViewById<TextView>(R.id.managedKeyErrorTextView)
        val addGroupButton = view.findViewById<Button>(R.id.addGroupButton)
        val groupsEmptyTextView = view.findViewById<TextView>(R.id.groupsEmptyTextView)
        val groupsContainer = view.findViewById<LinearLayout>(R.id.groupsContainer)

        val draft = connection?.deepClone() ?: SshConnectionProfile()
        nameEditText.setText(draft.name)
        hostEditText.setText(draft.host)
        portEditText.setText(if (draft.port <= 0) "22" else draft.port.toString())
        userEditText.setText(draft.userName)
        identityEditText.setText(draft.identityFilePath)

        val hadManagedKeyBefore = connection != null && managedKeyStore.hasKey(draft.id)
        var managedKeyGenerated = false
        var saved = false
        var publicKey: String? = managedKeyStore.readPublicKey(draft.id)

        authenticationRadioGroup.check(
            when {
                draft.useManagedKey -> R.id.authManagedKeyRadioButton
                draft.identityFilePath.trim().isNotEmpty() -> R.id.authCustomKeyRadioButton
                else -> R.id.authPasswordRadioButton
            },
        )

        fun showMessage(title: String, message: String) {
            MaterialAlertDialogBuilder(activity)
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton(android.R.string.ok, null)
                .show()
        }

        fun normalizeGroup(group: TunnelGroup): TunnelGroup {
            return group.deepClone().apply {
                if (ports.none { it.isEnabled }) {
                    isEnabled = false
                }
            }
        }

        fun hasDuplicateLocalPort(group: TunnelGroup, localPort: Int, editingPortId: UUID?): Boolean {
            return group.ports.any { it.id != editingPortId && it.localPort == localPort }
        }

        fun showDuplicatePortMessage(group: TunnelGroup, localPort: Int) {
            showMessage(
                activity.getString(R.string.dialog_duplicate_local_port_title),
                activity.getString(R.string.dialog_duplicate_local_port_message, group.name, localPort),
            )
        }

        fun renderGroups() {
            groupsContainer.removeAllViews()
            groupsEmptyTextView.visibility = if (draft.groups.isEmpty()) View.VISIBLE else View.GONE

            draft.groups.forEach { group ->
                val groupView = LayoutInflater.from(activity)
                    .inflate(R.layout.item_connection_editor_group, groupsContainer, false)
                val groupEnabledSwitch = groupView.findViewById<SwitchMaterial>(R.id.groupEnabledSwitch)
                val groupNameTextView = groupView.findViewById<TextView>(R.id.groupNameTextView)
                val groupSummaryTextView = groupView.findViewById<TextView>(R.id.groupSummaryTextView)
                val groupPortsEmptyTextView = groupView.findViewById<TextView>(R.id.groupPortsEmptyTextView)
                val groupPortsContainer = groupView.findViewById<LinearLayout>(R.id.groupPortsContainer)
                val groupAddPortButton = groupView.findViewById<Button>(R.id.groupAddPortButton)
                val groupEditButton = groupView.findViewById<Button>(R.id.groupEditButton)
                val groupDeleteButton = groupView.findViewById<Button>(R.id.groupDeleteButton)

                groupNameTextView.text = group.name
                groupSummaryTextView.text = activity.getString(
                    R.string.group_summary,
                    group.ports.size,
                    group.ports.count { it.isEnabled },
                )

                val hasEnabledPorts = group.ports.any { it.isEnabled }
                if (!hasEnabledPorts) {
                    group.isEnabled = false
                }

                groupEnabledSwitch.setOnCheckedChangeListener(null)
                groupEnabledSwitch.isChecked = group.isEnabled
                groupEnabledSwitch.isEnabled = hasEnabledPorts
                groupEnabledSwitch.setOnCheckedChangeListener { _: CompoundButton, isChecked: Boolean ->
                    group.isEnabled = isChecked
                }

                groupAddPortButton.setOnClickListener {
                    PortEditorForm.show(activity, null) { port ->
                        if (hasDuplicateLocalPort(group, port.localPort, null)) {
                            showDuplicatePortMessage(group, port.localPort)
                            return@show
                        }

                        group.ports.add(port.deepClone())
                        renderGroups()
                    }
                }

                groupEditButton.setOnClickListener {
                    GroupEditorForm.show(activity, group) { editedGroup ->
                        group.name = editedGroup.name
                        renderGroups()
                    }
                }

                groupDeleteButton.setOnClickListener {
                    MaterialAlertDialogBuilder(activity)
                        .setTitle(R.string.dialog_delete_group_title)
                        .setMessage(activity.getString(R.string.dialog_delete_group_message, group.name))
                        .setPositiveButton(android.R.string.ok) { _, _ ->
                            draft.groups.removeAll { it.id == group.id }
                            renderGroups()
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                }

                groupPortsContainer.removeAllViews()
                groupPortsEmptyTextView.visibility = if (group.ports.isEmpty()) View.VISIBLE else View.GONE
                groupPortsContainer.visibility = if (group.ports.isEmpty()) View.GONE else View.VISIBLE

                group.ports.forEach { port ->
                    val portView = LayoutInflater.from(activity)
                        .inflate(R.layout.item_connection_editor_port, groupPortsContainer, false)
                    val portEnabledSwitch = portView.findViewById<SwitchMaterial>(R.id.portEnabledSwitch)
                    val portNameTextView = portView.findViewById<TextView>(R.id.portNameTextView)
                    val portSummaryTextView = portView.findViewById<TextView>(R.id.portSummaryTextView)
                    val portEditButton = portView.findViewById<Button>(R.id.portEditButton)
                    val portDeleteButton = portView.findViewById<Button>(R.id.portDeleteButton)

                    portNameTextView.text = port.description.ifBlank {
                        activity.getString(R.string.port_description_fallback, port.localPort)
                    }
                    portSummaryTextView.text = activity.getString(
                        R.string.port_summary,
                        port.localPort,
                        port.remoteHost,
                        port.remotePort,
                    )

                    portEnabledSwitch.setOnCheckedChangeListener(null)
                    portEnabledSwitch.isChecked = port.isEnabled
                    portEnabledSwitch.setOnCheckedChangeListener { _: CompoundButton, isChecked: Boolean ->
                        port.isEnabled = isChecked
                        if (group.ports.none { it.isEnabled }) {
                            group.isEnabled = false
                        }
                        renderGroups()
                    }

                    portEditButton.setOnClickListener {
                        PortEditorForm.show(activity, port) { editedPort ->
                            if (hasDuplicateLocalPort(group, editedPort.localPort, port.id)) {
                                showDuplicatePortMessage(group, editedPort.localPort)
                                return@show
                            }

                            val portIndex = group.ports.indexOfFirst { it.id == port.id }
                            if (portIndex >= 0) {
                                group.ports[portIndex] = editedPort.deepClone()
                                if (group.ports.none { it.isEnabled }) {
                                    group.isEnabled = false
                                }
                                renderGroups()
                            }
                        }
                    }

                    portDeleteButton.setOnClickListener {
                        MaterialAlertDialogBuilder(activity)
                            .setTitle(R.string.dialog_delete_port_title)
                            .setMessage(
                                activity.getString(
                                    R.string.dialog_delete_port_message,
                                    port.localPort,
                                    port.remoteHost,
                                    port.remotePort,
                                ),
                            )
                            .setPositiveButton(android.R.string.ok) { _, _ ->
                                group.ports.removeAll { it.id == port.id }
                                if (group.ports.none { it.isEnabled }) {
                                    group.isEnabled = false
                                }
                                renderGroups()
                            }
                            .setNegativeButton(android.R.string.cancel, null)
                            .show()
                    }

                    groupPortsContainer.addView(portView)
                }

                groupsContainer.addView(groupView)
            }
        }

        fun renderAuthentication() {
            val selectedOption = authenticationRadioGroup.checkedRadioButtonId
            val hasManagedKey = publicKey != null && managedKeyStore.hasKey(draft.id)

            managedKeyPanel.visibility = if (selectedOption == R.id.authManagedKeyRadioButton) View.VISIBLE else View.GONE
            customKeyPanel.visibility = if (selectedOption == R.id.authCustomKeyRadioButton) View.VISIBLE else View.GONE
            managedKeyGenerateHintTextView.visibility = if (hasManagedKey) View.GONE else View.VISIBLE
            managedKeyGenerateButton.visibility = if (hasManagedKey) View.GONE else View.VISIBLE
            managedKeyDetailsPanel.visibility = if (hasManagedKey) View.VISIBLE else View.GONE

            if (hasManagedKey) {
                val currentPublicKey = publicKey.orEmpty()
                managedKeyErrorTextView.visibility = View.GONE
                managedKeyPublicKeyTextView.text = currentPublicKey
                val fingerprint = ManagedKeyStore.fingerprintOf(currentPublicKey)
                managedKeyFingerprintTextView.visibility = if (fingerprint == null) View.GONE else View.VISIBLE
                managedKeyFingerprintTextView.text = fingerprint?.let { activity.getString(R.string.managed_key_fingerprint, it) }.orEmpty()
            }
        }

        fun generateManagedKey() {
            val keyName = nameEditText.text?.toString().orEmpty().trim()
                .ifEmpty { hostEditText.text?.toString().orEmpty().trim() }
                .ifEmpty { "connection" }
            managedKeyGenerateButton.isEnabled = false
            managedKeyRegenerateButton.isEnabled = false

            activity.lifecycleScope.launch {
                val result = runCatching {
                    withContext(Dispatchers.IO) {
                        managedKeyStore.generate(draft.id, ManagedKeyStore.buildComment(keyName))
                    }
                }

                managedKeyGenerateButton.isEnabled = true
                managedKeyRegenerateButton.isEnabled = true
                result.onSuccess { generatedPublicKey ->
                    managedKeyGenerated = true
                    publicKey = generatedPublicKey
                }.onFailure { error ->
                    showMessage(
                        activity.getString(R.string.managed_key_generate),
                        activity.getString(R.string.managed_key_generation_failed, error.message ?: error.javaClass.simpleName),
                    )
                }
                renderAuthentication()
            }
        }

        authenticationRadioGroup.setOnCheckedChangeListener { _, _ ->
            managedKeyErrorTextView.visibility = View.GONE
            identityLayout.error = null
            renderAuthentication()
        }

        managedKeyGenerateButton.setOnClickListener { generateManagedKey() }

        managedKeyRegenerateButton.setOnClickListener {
            MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.dialog_regenerate_key_title)
                .setMessage(R.string.dialog_regenerate_key_message)
                .setPositiveButton(android.R.string.ok) { _, _ -> generateManagedKey() }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }

        managedKeyCopyPublicKeyButton.setOnClickListener {
            publicKey?.let { ManagedKeyActions.copyPublicKey(activity, it) }
        }

        managedKeyCopySetupCommandButton.setOnClickListener {
            publicKey?.let { ManagedKeyActions.copySetupCommand(activity, it) }
        }

        renderAuthentication()

        browseButton.setOnClickListener {
            requestIdentityFile { path ->
                identityEditText.setText(path)
            }
        }

        addGroupButton.setOnClickListener {
            GroupEditorForm.show(activity, null) { group ->
                draft.groups.add(group.deepClone())
                renderGroups()
            }
        }

        renderGroups()

        MaterialAlertDialogBuilder(activity)
            .setTitle(if (connection == null) R.string.dialog_add_connection_title else R.string.dialog_edit_connection_title)
            .setView(view)
            .setPositiveButton(R.string.dialog_save, null)
            .setNegativeButton(android.R.string.cancel, null)
            .setOnDismissListener {
                // A key generated for a connection that is never saved (or that had no key before) is discarded.
                if (!saved && managedKeyGenerated && !hadManagedKeyBefore) {
                    activity.lifecycleScope.launch(Dispatchers.IO) {
                        managedKeyStore.delete(draft.id)
                    }
                }
            }
            .show()
            .also { dialog ->
                dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                    val name = nameEditText.text?.toString().orEmpty().trim()
                    val host = hostEditText.text?.toString().orEmpty().trim()
                    val user = userEditText.text?.toString().orEmpty().trim()
                    val port = portEditText.text?.toString().orEmpty().trim().toIntOrNull()

                    nameLayout.error = null
                    hostLayout.error = null
                    portLayout.error = null
                    userLayout.error = null
                    identityLayout.error = null
                    managedKeyErrorTextView.visibility = View.GONE

                    val authenticationOption = authenticationRadioGroup.checkedRadioButtonId
                    val identityFilePath = identityEditText.text?.toString().orEmpty().trim()

                    var valid = true
                    if (name.isEmpty()) {
                        nameLayout.error = activity.getString(R.string.validation_required)
                        valid = false
                    }
                    if (host.isEmpty()) {
                        hostLayout.error = activity.getString(R.string.validation_required)
                        valid = false
                    }
                    if (user.isEmpty()) {
                        userLayout.error = activity.getString(R.string.validation_required)
                        valid = false
                    }
                    if (port == null || port !in 1..65535) {
                        portLayout.error = activity.getString(R.string.validation_port)
                        valid = false
                    }
                    if (authenticationOption == R.id.authCustomKeyRadioButton && identityFilePath.isEmpty()) {
                        identityLayout.error = activity.getString(R.string.validation_required)
                        valid = false
                    }
                    if (authenticationOption == R.id.authManagedKeyRadioButton && !managedKeyStore.hasKey(draft.id)) {
                        managedKeyErrorTextView.visibility = View.VISIBLE
                        scrollView.post { scrollView.smoothScrollTo(0, authenticationSection.top + managedKeyPanel.top) }
                        valid = false
                    }

                    if (!valid) {
                        return@setOnClickListener
                    }

                    val validatedPort = port ?: return@setOnClickListener

                    draft.name = name
                    draft.host = host
                    draft.port = validatedPort
                    draft.userName = user
                    draft.useManagedKey = authenticationOption == R.id.authManagedKeyRadioButton
                    // The custom identity path is kept while the managed key is used, so switching back works.
                    draft.identityFilePath = if (authenticationOption == R.id.authPasswordRadioButton) "" else identityFilePath
                    draft.groups = draft.groups.map { normalizeGroup(it) }.toMutableList()
                    saved = true
                    onSaved(draft.deepClone())
                    dialog.dismiss()
                }
            }
    }
}
