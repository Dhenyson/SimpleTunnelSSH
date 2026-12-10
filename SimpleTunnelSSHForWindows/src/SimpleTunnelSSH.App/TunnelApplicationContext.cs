using System.Drawing;
using System.Linq;
using System.Threading;
using SimpleTunnelSSH.Core.Infrastructure;
using SimpleTunnelSSH.Core.Models;
using SimpleTunnelSSH.Core.Services;

namespace SimpleTunnelSSH.App;

public sealed class TunnelApplicationContext : ApplicationContext
{
    private const int CurrentSchemaVersion = 2;

    private readonly SynchronizationContext _synchronizationContext;
    private readonly JsonConfigurationStore _configurationStore;
    private readonly TunnelRuntimeManager _runtimeManager;
    private readonly ManagedKeyStore _managedKeyStore;
    private readonly NotifyIcon _notifyIcon;
    private readonly ContextMenuStrip _trayMenu;

    private readonly Dictionary<Guid, int> _transitionDepths = [];

    private AppConfiguration _configuration = new();
    private MainForm? _mainForm;
    private LogViewerForm? _logViewerForm;
    private bool _exitRequested;
    private bool _minimizeHintShown;

    public TunnelApplicationContext()
    {
        _synchronizationContext = SynchronizationContext.Current ?? new WindowsFormsSynchronizationContext();
        _configurationStore = new JsonConfigurationStore(AppPaths.GetConfigurationFilePath());
        _managedKeyStore = new ManagedKeyStore();
        _runtimeManager = new TunnelRuntimeManager();
        _runtimeManager.StateChanged += OnRuntimeStateChanged;
        _runtimeManager.LogsChanged += OnRuntimeLogsChanged;

        _trayMenu = new ContextMenuStrip();
        AppTheme.ApplyToolStripTheme(_trayMenu);
        _notifyIcon = new NotifyIcon
        {
            Icon = AppIconFactory.InactiveTrayIcon,
            Visible = true,
            Text = "Simple Tunnel SSH",
            ContextMenuStrip = _trayMenu
        };
        _notifyIcon.DoubleClick += (_, _) => ShowMainWindow();

        LoadConfiguration();
        _ = TryApplyWindowsStartupPreference(_configuration.Settings.LaunchAtWindowsStartup, showError: false);
        UpdateTrayMenu();

        if (!_configuration.Settings.StartMinimizedToTray)
        {
            ShowMainWindow();
        }
    }

    public AppConfiguration Configuration => _configuration;

    public IReadOnlyDictionary<Guid, TunnelRuntimeSnapshot> RuntimeSnapshots => _runtimeManager.GetAllSnapshots();

    public TunnelRuntimeSnapshot GetRuntimeSnapshot(Guid connectionId)
    {
        return _runtimeManager.GetSnapshot(connectionId);
    }

    /// <summary>
    /// True when the connection is connecting, connected or awaiting authentication.
    /// </summary>
    public bool IsConnectionRunning(Guid connectionId)
    {
        return _runtimeManager.IsSessionDesired(connectionId);
    }

    /// <summary>
    /// True when the connection is running or faulted (it can be disconnected).
    /// </summary>
    public bool HasRuntimeSession(Guid connectionId)
    {
        return _runtimeManager.HasSession(connectionId);
    }

    public bool HasManagedKeyToCopy(Guid connectionId)
    {
        return FindConnection(connectionId)?.UseManagedKey == true && _managedKeyStore.HasKey(connectionId);
    }

    public string? GetManagedPublicKey(Guid connectionId)
    {
        return HasManagedKeyToCopy(connectionId) ? _managedKeyStore.ReadPublicKey(connectionId) : null;
    }

    public string? GetManagedServerSetupCommand(Guid connectionId)
    {
        var publicKey = GetManagedPublicKey(connectionId);
        return publicKey is null ? null : ManagedKeyStore.BuildServerSetupCommand(publicKey);
    }

    public IReadOnlyCollection<Guid> GetDraftSelection(Guid connectionId)
    {
        return FindConnection(connectionId)?.Groups
            .Where(static group => group.IsEnabled)
            .Select(static group => group.Id)
            .ToArray() ?? Array.Empty<Guid>();
    }

    public bool IsConnectionTransitioning(Guid connectionId)
    {
        if (_transitionDepths.ContainsKey(connectionId))
        {
            return true;
        }

        var snapshot = _runtimeManager.GetSnapshot(connectionId);
        return snapshot.IsConnecting && !snapshot.IsAwaitingAuthentication;
    }

    public void SetLastSelectedConnection(Guid? connectionId)
    {
        _configuration.LastSelectedConnectionId = connectionId;
    }

    public void UpdateDraftSelection(Guid connectionId, IEnumerable<Guid> groupIds)
    {
        var connection = FindConnection(connectionId);

        if (connection is null)
        {
            return;
        }

        ApplyGroupSelection(connection, groupIds.ToHashSet());
        RefreshUi();
    }

    public void ShowMainWindow()
    {
        if (_mainForm is null || _mainForm.IsDisposed)
        {
            _mainForm = new MainForm(this, _configuration.Settings.DeepClone());
        }

        _mainForm.Render(_configuration, _runtimeManager.GetAllSnapshots());
        _mainForm.Show();
        _mainForm.WindowState = FormWindowState.Normal;
        _mainForm.Activate();
    }

    public void ShowLogViewer()
    {
        if (_logViewerForm is null || _logViewerForm.IsDisposed)
        {
            _logViewerForm = new LogViewerForm(this);
            _logViewerForm.FormClosed += (_, _) => _logViewerForm = null;
        }

        _logViewerForm.Render(_runtimeManager.GetRecentLogs(), _configuration.Settings.LogColumnWidths);
        _logViewerForm.Show();
        _logViewerForm.WindowState = FormWindowState.Normal;
        _logViewerForm.Activate();
    }

    public void HandleMainFormClosing(FormClosingEventArgs eventArgs)
    {
        if (_exitRequested)
        {
            return;
        }

        eventArgs.Cancel = true;
        _mainForm?.Hide();

        if (_minimizeHintShown)
        {
            return;
        }

        _notifyIcon.ShowBalloonTip(
            2500,
            "Simple Tunnel SSH",
            "The window was hidden to the tray and the tunnel service is still running.",
            ToolTipIcon.Info);
        _minimizeHintShown = true;
    }

    public async Task EditSettingsAsync(IWin32Window owner)
    {
        var editedSettings = SettingsForm.ShowDialog(owner, _configuration.Settings);

        if (editedSettings is null)
        {
            return;
        }

        NormalizeSettings(editedSettings);

        if (!TryApplyWindowsStartupPreference(editedSettings.LaunchAtWindowsStartup, owner))
        {
            return;
        }

        _configuration.Settings = editedSettings;
        await PersistConfigurationAsync().ConfigureAwait(true);
        ApplyWindowSettingsToOpenForms();
        RefreshUi();
    }

    public async Task SaveGroupColumnWidthsAsync(IReadOnlyList<int> widths)
    {
        if (!UpdateColumnWidths(_configuration.Settings.GroupColumnWidths, widths))
        {
            return;
        }

        await PersistConfigurationAsync().ConfigureAwait(true);
    }

    public async Task SavePortColumnWidthsAsync(IReadOnlyList<int> widths)
    {
        if (!UpdateColumnWidths(_configuration.Settings.PortColumnWidths, widths))
        {
            return;
        }

        await PersistConfigurationAsync().ConfigureAwait(true);
    }

    public async Task SaveLogColumnWidthsAsync(IReadOnlyList<int> widths)
    {
        if (!UpdateColumnWidths(_configuration.Settings.LogColumnWidths, widths))
        {
            return;
        }

        await PersistConfigurationAsync().ConfigureAwait(true);
    }

    public void ClearRuntimeLogs()
    {
        _runtimeManager.ClearLogs();
    }

    public string GetRuntimeLogsText()
    {
        return _runtimeManager.GetRecentLogsText();
    }

    public async Task AddConnectionAsync(IWin32Window owner)
    {
        var connection = ConnectionEditorForm.ShowDialog(owner, null, _managedKeyStore);

        if (connection is null)
        {
            return;
        }

        _configuration.Connections.Add(connection);
        _configuration.LastSelectedConnectionId = connection.Id;

        await PersistConfigurationAsync().ConfigureAwait(true);
        RefreshUi();
    }

    public async Task EditConnectionAsync(Guid connectionId, IWin32Window owner)
    {
        var index = _configuration.Connections.FindIndex(connection => connection.Id == connectionId);

        if (index < 0)
        {
            return;
        }

        var editedConnection = ConnectionEditorForm.ShowDialog(owner, _configuration.Connections[index], _managedKeyStore);

        if (editedConnection is null)
        {
            return;
        }

        _configuration.Connections[index] = editedConnection;
        await PersistConfigurationAsync().ConfigureAwait(true);

        if (IsConnectionRunning(editedConnection.Id))
        {
            await ReapplyRuntimeAsync(editedConnection.Id, owner).ConfigureAwait(true);
        }

        RefreshUi();
    }

    public async Task DeleteConnectionAsync(Guid connectionId, IWin32Window owner)
    {
        var connection = FindConnection(connectionId);

        if (connection is null)
        {
            return;
        }

        var result = MessageBox.Show(
            owner,
            $"Delete the connection '{connection.Name}' and all of its groups?",
            "Delete connection",
            MessageBoxButtons.YesNo,
            MessageBoxIcon.Warning);

        if (result != DialogResult.Yes)
        {
            return;
        }

        if (HasRuntimeSession(connectionId))
        {
            await RunConnectionTransitionAsync(connectionId, () => _runtimeManager.DeactivateAsync(connectionId)).ConfigureAwait(true);
        }

        _configuration.Connections.RemoveAll(currentConnection => currentConnection.Id == connectionId);

        try
        {
            _managedKeyStore.Delete(connectionId);
        }
        catch (Exception exception)
        {
            MessageBox.Show(
                owner,
                $"The connection was deleted, but its key could not be removed: {exception.Message}",
                "Delete connection",
                MessageBoxButtons.OK,
                MessageBoxIcon.Warning);
        }

        if (_configuration.LastSelectedConnectionId == connectionId)
        {
            _configuration.LastSelectedConnectionId = _configuration.Connections.FirstOrDefault()?.Id;
        }

        await PersistConfigurationAsync().ConfigureAwait(true);
        RefreshUi();
    }

    public async Task AddGroupAsync(Guid connectionId, IWin32Window owner)
    {
        var connection = FindConnection(connectionId);

        if (connection is null)
        {
            return;
        }

        var group = GroupEditorForm.ShowDialog(owner, null);

        if (group is null)
        {
            return;
        }

        group.IsEnabled = group.Ports.Any(static port => port.IsEnabled);
        connection.Groups.Add(group);

        await PersistConfigurationAsync().ConfigureAwait(true);
        RefreshUi();
    }

    public async Task EditGroupAsync(Guid connectionId, Guid groupId, IWin32Window owner)
    {
        var group = FindGroup(connectionId, groupId);

        if (group is null)
        {
            return;
        }

        var editedGroup = GroupEditorForm.ShowDialog(owner, group);

        if (editedGroup is null)
        {
            return;
        }

        group.Name = editedGroup.Name;
        await PersistConfigurationAsync().ConfigureAwait(true);
        RefreshUi();
    }

    public async Task DeleteGroupAsync(Guid connectionId, Guid groupId, IWin32Window owner)
    {
        var connection = FindConnection(connectionId);
        var group = FindGroup(connectionId, groupId);

        if (connection is null || group is null)
        {
            return;
        }

        var result = MessageBox.Show(
            owner,
            $"Delete the group '{group.Name}' and all of its ports?",
            "Delete group",
            MessageBoxButtons.YesNo,
            MessageBoxIcon.Warning);

        if (result != DialogResult.Yes)
        {
            return;
        }

        var shouldReapply = IsConnectionRunning(connection.Id) && group.IsEnabled;
        connection.Groups.RemoveAll(currentGroup => currentGroup.Id == groupId);

        await PersistConfigurationAsync().ConfigureAwait(true);

        if (shouldReapply)
        {
            await ReapplyRuntimeAsync(connection.Id, owner, showConflictMessage: false).ConfigureAwait(true);
        }

        RefreshUi();
    }

    public async Task AddPortAsync(Guid connectionId, Guid groupId, IWin32Window owner)
    {
        var connection = FindConnection(connectionId);
        var group = FindGroup(connectionId, groupId);

        if (connection is null || group is null)
        {
            return;
        }

        var port = PortEditorForm.ShowDialog(owner, null);

        if (port is null || !ValidatePort(group, port, owner))
        {
            return;
        }

        group.Ports.Add(port);

        if (group.IsEnabled && BlockOnExternalConflicts(connection, owner))
        {
            group.Ports.Remove(port);
            RefreshUi();
            return;
        }

        await PersistConfigurationAsync().ConfigureAwait(true);

        if (IsConnectionRunning(connectionId) && group.IsEnabled)
        {
            await ReapplyRuntimeAsync(connectionId, owner).ConfigureAwait(true);
        }

        RefreshUi();
    }

    public async Task EditPortAsync(Guid connectionId, Guid groupId, Guid portId, IWin32Window owner)
    {
        var connection = FindConnection(connectionId);
        var group = FindGroup(connectionId, groupId);

        if (connection is null || group is null)
        {
            return;
        }

        var currentPort = group.Ports.FirstOrDefault(port => port.Id == portId);

        if (currentPort is null)
        {
            return;
        }

        var editedPort = PortEditorForm.ShowDialog(owner, currentPort);

        if (editedPort is null || !ValidatePort(group, editedPort, owner))
        {
            return;
        }

        var previousPort = currentPort.DeepClone();
        var previousGroupState = group.IsEnabled;
        CopyPortValues(editedPort, currentPort);

        if (!group.Ports.Any(static port => port.IsEnabled))
        {
            group.IsEnabled = false;
        }

        if (group.IsEnabled && BlockOnExternalConflicts(connection, owner))
        {
            CopyPortValues(previousPort, currentPort);
            group.IsEnabled = previousGroupState;
            RefreshUi();
            return;
        }

        await PersistConfigurationAsync().ConfigureAwait(true);

        if (IsConnectionRunning(connectionId) && group.IsEnabled)
        {
            await ReapplyRuntimeAsync(connectionId, owner).ConfigureAwait(true);
        }

        RefreshUi();
    }

    public async Task DeletePortAsync(Guid connectionId, Guid groupId, Guid portId, IWin32Window owner)
    {
        var group = FindGroup(connectionId, groupId);
        var port = group?.Ports.FirstOrDefault(currentPort => currentPort.Id == portId);

        if (group is null || port is null)
        {
            return;
        }

        var result = MessageBox.Show(
            owner,
            $"Delete port {port.LocalPort}:{port.RemoteHost}:{port.RemotePort}?",
            "Delete port",
            MessageBoxButtons.YesNo,
            MessageBoxIcon.Warning);

        if (result != DialogResult.Yes)
        {
            return;
        }

        var shouldReapply = IsRunningWithGroup(connectionId, groupId);
        group.Ports.RemoveAll(currentPort => currentPort.Id == portId);

        if (!group.Ports.Any(static currentPort => currentPort.IsEnabled))
        {
            group.IsEnabled = false;
        }

        await PersistConfigurationAsync().ConfigureAwait(true);

        if (shouldReapply)
        {
            await ReapplyRuntimeAsync(connectionId, owner, showConflictMessage: false).ConfigureAwait(true);
        }

        RefreshUi();
    }

    public async Task ActivateConnectionAsync(Guid connectionId, IEnumerable<Guid> groupIds, IWin32Window? owner = null)
    {
        var connection = FindConnection(connectionId);

        if (connection is null)
        {
            return;
        }

        var desiredGroupIds = NormalizeGroupSelection(connection, groupIds);
        var selectedGroups = connection.Groups
            .Where(group => desiredGroupIds.Contains(group.Id))
            .ToList();
        var runnableGroups = GetRunnableGroups(selectedGroups);

        if (selectedGroups.Count == 0)
        {
            MessageBox.Show(
                owner,
                "Activate at least one group before activating the connection.",
                "No group selected",
                MessageBoxButtons.OK,
                MessageBoxIcon.Information);
            RefreshUi();
            return;
        }

        if (runnableGroups.Count == 0)
        {
            MessageBox.Show(
                owner,
                "Activate at least one port before activating the connection.",
                "No active port",
                MessageBoxButtons.OK,
                MessageBoxIcon.Information);
            RefreshUi();
            return;
        }

        if (connection.UseManagedKey && !_managedKeyStore.HasKey(connection.Id))
        {
            ShowManagedKeyMissingMessage(connection, owner);
            RefreshUi();
            return;
        }

        var conflicts = DetectConflicts(connection, runnableGroups);

        if (conflicts.Count > 0)
        {
            ShowConflictMessage(owner, conflicts);
            RefreshUi();
            return;
        }

        _configuration.LastSelectedConnectionId = connectionId;
        ApplyGroupSelection(connection, runnableGroups.Select(static group => group.Id).ToHashSet());
        await PersistConfigurationAsync().ConfigureAwait(true);
        await StartRuntimeAsync(connection, runnableGroups, owner).ConfigureAwait(true);
        RefreshUi();
    }

    public async Task DeactivateConnectionAsync(Guid connectionId)
    {
        await RunConnectionTransitionAsync(connectionId, () => _runtimeManager.DeactivateAsync(connectionId)).ConfigureAwait(true);
        RefreshUi();
    }

    public async Task DisconnectAllAsync()
    {
        await _runtimeManager.DeactivateAllAsync().ConfigureAwait(true);
        RefreshUi();
    }

    public async Task ToggleActiveGroupAsync(Guid connectionId, Guid groupId, bool shouldBeActive, IWin32Window? owner = null)
    {
        var connection = FindConnection(connectionId);
        var group = FindGroup(connectionId, groupId);

        if (connection is null || group is null)
        {
            return;
        }

        if (shouldBeActive && !group.Ports.Any(static port => port.IsEnabled))
        {
            MessageBox.Show(
                owner,
                $"Activate at least one port in '{group.Name}' before activating the group.",
                "No active port",
                MessageBoxButtons.OK,
                MessageBoxIcon.Information);
            RefreshUi();
            return;
        }

        var activeSelection = connection.Groups
            .Where(static currentGroup => currentGroup.IsEnabled)
            .Select(static currentGroup => currentGroup.Id)
            .ToHashSet();

        if (shouldBeActive)
        {
            activeSelection.Add(groupId);
        }
        else
        {
            activeSelection.Remove(groupId);
        }

        if (activeSelection.Count == 0)
        {
            ApplyGroupSelection(connection, new HashSet<Guid>());
            await PersistConfigurationAsync().ConfigureAwait(true);

            if (IsConnectionRunning(connectionId))
            {
                await DeactivateConnectionAsync(connectionId).ConfigureAwait(true);
            }
            else
            {
                RefreshUi();
            }

            return;
        }

        var selectedGroups = connection.Groups
            .Where(currentGroup => activeSelection.Contains(currentGroup.Id))
            .ToList();
        var runnableGroups = selectedGroups
            .Where(static currentGroup => currentGroup.Ports.Any(static currentPort => currentPort.IsEnabled))
            .ToList();

        if (runnableGroups.Count == 0)
        {
            ApplyGroupSelection(connection, new HashSet<Guid>());
            await PersistConfigurationAsync().ConfigureAwait(true);

            if (IsConnectionRunning(connectionId))
            {
                await DeactivateConnectionAsync(connectionId).ConfigureAwait(true);
            }
            else
            {
                RefreshUi();
            }

            return;
        }

        // The group being activated is not enabled yet, so evaluate the selection as it would be applied.
        var conflicts = PortConflictDetector.Detect(AsEnabledGroups(runnableGroups));

        if (conflicts.Count > 0 && shouldBeActive)
        {
            var conflictingGroupIds = conflicts
                .Where(conflict => conflict.FirstGroupId == groupId || conflict.SecondGroupId == groupId)
                .Select(conflict => conflict.FirstGroupId == groupId ? conflict.SecondGroupId : conflict.FirstGroupId)
                .Distinct()
                .ToList();

            if (conflictingGroupIds.Count > 0)
            {
                var conflictingGroups = connection.Groups
                    .Where(currentGroup => conflictingGroupIds.Contains(currentGroup.Id))
                    .Select(static currentGroup => currentGroup.Name)
                    .ToList();

                var result = MessageBox.Show(
                    owner,
                    $"Activating this group requires disabling: {string.Join(", ", conflictingGroups)}. Continue?",
                    "Replace conflicting groups",
                    MessageBoxButtons.YesNo,
                    MessageBoxIcon.Question);

                if (result == DialogResult.Yes)
                {
                    activeSelection.ExceptWith(conflictingGroupIds);
                    selectedGroups = connection.Groups.Where(currentGroup => activeSelection.Contains(currentGroup.Id)).ToList();
                    runnableGroups = selectedGroups
                        .Where(static currentGroup => currentGroup.Ports.Any(static currentPort => currentPort.IsEnabled))
                        .ToList();
                    conflicts = PortConflictDetector.Detect(AsEnabledGroups(runnableGroups));
                }
            }
        }

        if (conflicts.Count > 0)
        {
            ShowConflictMessage(owner, conflicts);
            RefreshUi();
            return;
        }

        var isRunning = IsConnectionRunning(connectionId);

        if (isRunning && shouldBeActive)
        {
            var externalConflicts = DetectConflicts(connection, AsEnabledGroups(runnableGroups))
                .Where(static conflict => conflict.Kind != PortConflictKind.SameConnection)
                .ToList();

            if (externalConflicts.Count > 0)
            {
                ShowConflictMessage(owner, externalConflicts);
                RefreshUi();
                return;
            }
        }

        ApplyGroupSelection(connection, runnableGroups.Select(static currentGroup => currentGroup.Id).ToHashSet());
        await PersistConfigurationAsync().ConfigureAwait(true);

        if (isRunning)
        {
            await StartRuntimeAsync(connection, runnableGroups, owner).ConfigureAwait(true);
        }

        RefreshUi();
    }

    public async Task ToggleActivePortAsync(Guid connectionId, Guid groupId, Guid portId, bool shouldBeActive, IWin32Window? owner = null)
    {
        var connection = FindConnection(connectionId);
        var group = FindGroup(connectionId, groupId);
        var port = group?.Ports.FirstOrDefault(currentPort => currentPort.Id == portId);

        if (connection is null || group is null || port is null)
        {
            return;
        }

        var previousPortState = port.IsEnabled;
        var previousGroupState = group.IsEnabled;

        port.IsEnabled = shouldBeActive;

        if (!group.Ports.Any(static currentPort => currentPort.IsEnabled))
        {
            group.IsEnabled = false;
        }

        var shouldReapply = IsRunningWithGroup(connectionId, groupId);

        if (shouldBeActive && group.IsEnabled)
        {
            var conflicts = PortConflictDetector.Detect(connection.Groups.Where(static currentGroup => currentGroup.IsEnabled));

            if (conflicts.Count == 0 && shouldReapply)
            {
                conflicts = DetectConflicts(connection, GetRunnableGroups(connection.Groups))
                    .Where(static conflict => conflict.Kind != PortConflictKind.SameConnection)
                    .ToList();
            }

            if (conflicts.Count > 0)
            {
                port.IsEnabled = previousPortState;
                group.IsEnabled = previousGroupState;
                ShowConflictMessage(owner, conflicts);
                RefreshUi();
                return;
            }
        }

        await PersistConfigurationAsync().ConfigureAwait(true);

        if (shouldReapply)
        {
            await ReapplyRuntimeAsync(connectionId, owner, showConflictMessage: false).ConfigureAwait(true);
        }

        RefreshUi();
    }

    public async Task ExportConfigurationAsync(IWin32Window owner)
    {
        using var dialog = new SaveFileDialog
        {
            Filter = "JSON files (*.json)|*.json",
            FileName = "simple-tunnel-ssh-config.json",
            RestoreDirectory = true
        };

        if (dialog.ShowDialog(owner) != DialogResult.OK)
        {
            return;
        }

        await _configurationStore.ExportAsync(_configuration, dialog.FileName).ConfigureAwait(true);
    }

    public async Task ImportConfigurationAsync(IWin32Window owner)
    {
        using var dialog = new OpenFileDialog
        {
            Filter = "JSON files (*.json)|*.json",
            RestoreDirectory = true,
            CheckFileExists = true
        };

        if (dialog.ShowDialog(owner) != DialogResult.OK)
        {
            return;
        }

        var result = MessageBox.Show(
            owner,
            "Importing a configuration replaces the current connections, groups, ports and settings. Continue?",
            "Import configuration",
            MessageBoxButtons.YesNo,
            MessageBoxIcon.Warning);

        if (result != DialogResult.Yes)
        {
            return;
        }

        await _runtimeManager.DeactivateAllAsync().ConfigureAwait(true);

        _configuration = await _configurationStore.ImportAsync(dialog.FileName).ConfigureAwait(true);
        NormalizeConfiguration();
        _ = TryApplyWindowsStartupPreference(_configuration.Settings.LaunchAtWindowsStartup, owner);
        await PersistConfigurationAsync().ConfigureAwait(true);
        ApplyWindowSettingsToOpenForms();
        RefreshUi();
    }

    public async Task ExitApplicationAsync()
    {
        _exitRequested = true;
        await _runtimeManager.DeactivateAllAsync().ConfigureAwait(true);
        _notifyIcon.Visible = false;

        if (_mainForm is not null && !_mainForm.IsDisposed)
        {
            _mainForm.Close();
        }

        ExitThread();
    }

    protected override void ExitThreadCore()
    {
        if (_logViewerForm is not null && !_logViewerForm.IsDisposed)
        {
            _logViewerForm.Close();
            _logViewerForm.Dispose();
        }

        _notifyIcon.Visible = false;
        _notifyIcon.Dispose();
        _trayMenu.Dispose();
        _runtimeManager.Dispose();
        base.ExitThreadCore();
    }

    private void LoadConfiguration()
    {
        _configuration = _configurationStore.LoadAsync().GetAwaiter().GetResult();
        NormalizeConfiguration();
    }

    private async Task ReapplyRuntimeAsync(Guid connectionId, IWin32Window? owner, bool showConflictMessage = true)
    {
        if (!IsConnectionRunning(connectionId))
        {
            return;
        }

        var connection = FindConnection(connectionId);

        if (connection is null)
        {
            await RunConnectionTransitionAsync(connectionId, () => _runtimeManager.DeactivateAsync(connectionId)).ConfigureAwait(true);
            return;
        }

        var runnableGroups = GetRunnableGroups(connection.Groups.Where(static group => group.IsEnabled));

        if (runnableGroups.Count == 0)
        {
            await RunConnectionTransitionAsync(connectionId, () => _runtimeManager.DeactivateAsync(connectionId)).ConfigureAwait(true);
            return;
        }

        var conflicts = DetectConflicts(connection, runnableGroups);

        if (conflicts.Count > 0)
        {
            await RunConnectionTransitionAsync(connectionId, () => _runtimeManager.DeactivateAsync(connectionId)).ConfigureAwait(true);

            if (showConflictMessage)
            {
                MessageBox.Show(
                    owner,
                    $"The tunnel for '{connection.Name}' was stopped because the updated configuration created a port conflict:"
                        + Environment.NewLine + Environment.NewLine
                        + PortConflictDetector.BuildMessage(conflicts),
                    "Port conflict detected",
                    MessageBoxButtons.OK,
                    MessageBoxIcon.Warning);
            }

            return;
        }

        await StartRuntimeAsync(connection, runnableGroups, owner).ConfigureAwait(true);
    }

    /// <summary>
    /// Starts (or restarts) the connection's session, resolving the managed key path when the connection uses one.
    /// </summary>
    private async Task StartRuntimeAsync(SshConnectionProfile connection, IReadOnlyList<TunnelGroup> runnableGroups, IWin32Window? owner)
    {
        string? managedIdentityFilePath = null;

        if (connection.UseManagedKey)
        {
            if (!_managedKeyStore.HasKey(connection.Id))
            {
                if (HasRuntimeSession(connection.Id))
                {
                    await RunConnectionTransitionAsync(connection.Id, () => _runtimeManager.DeactivateAsync(connection.Id)).ConfigureAwait(true);
                }

                ShowManagedKeyMissingMessage(connection, owner);
                return;
            }

            managedIdentityFilePath = _managedKeyStore.GetPrivateKeyPath(connection.Id);
        }

        await RunConnectionTransitionAsync(
            connection.Id,
            () => _runtimeManager.ActivateAsync(connection, runnableGroups, managedIdentityFilePath)).ConfigureAwait(true);
    }

    private IReadOnlyList<PortConflict> DetectConflicts(SshConnectionProfile connection, IEnumerable<TunnelGroup> runnableGroups)
    {
        return PortConflictDetector.Detect(
            connection.Id,
            runnableGroups,
            _runtimeManager.GetActiveForwards(),
            PortConflictDetector.CreateSystemPortProbe());
    }

    /// <summary>
    /// For a running connection, blocks a change that would make its forwards collide with another connection
    /// or another program. Returns true when the change must be reverted.
    /// </summary>
    private bool BlockOnExternalConflicts(SshConnectionProfile connection, IWin32Window? owner)
    {
        if (!IsConnectionRunning(connection.Id))
        {
            return false;
        }

        var externalConflicts = DetectConflicts(connection, GetRunnableGroups(connection.Groups))
            .Where(static conflict => conflict.Kind != PortConflictKind.SameConnection)
            .ToList();

        if (externalConflicts.Count == 0)
        {
            return false;
        }

        ShowConflictMessage(owner, externalConflicts);
        return true;
    }

    private bool IsRunningWithGroup(Guid connectionId, Guid groupId)
    {
        return IsConnectionRunning(connectionId) && _runtimeManager.GetSnapshot(connectionId).ActiveGroupIds.Contains(groupId);
    }

    private static void ShowConflictMessage(IWin32Window? owner, IEnumerable<PortConflict> conflicts)
    {
        MessageBox.Show(
            owner,
            PortConflictDetector.BuildMessage(conflicts),
            "Port conflict detected",
            MessageBoxButtons.OK,
            MessageBoxIcon.Warning);
    }

    private static void ShowManagedKeyMissingMessage(SshConnectionProfile connection, IWin32Window? owner)
    {
        MessageBox.Show(
            owner,
            $"The connection '{connection.Name}' is set to use a key generated by the app, but that key does not exist on this device. Edit the connection and generate a new key, then add the new public key to the server.",
            "Managed key missing",
            MessageBoxButtons.OK,
            MessageBoxIcon.Warning);
    }

    private void NormalizeConfiguration()
    {
        _configuration.SchemaVersion = CurrentSchemaVersion;
        _configuration.Settings ??= new AppSettings();
        NormalizeSettings(_configuration.Settings);
        _configuration.Connections ??= [];

        foreach (var connection in _configuration.Connections)
        {
            if (connection.Id == Guid.Empty)
            {
                connection.Id = Guid.NewGuid();
            }

            connection.Groups ??= [];
            connection.Host = connection.Host?.Trim() ?? string.Empty;
            connection.UserName = connection.UserName?.Trim() ?? string.Empty;
            connection.IdentityFilePath = connection.IdentityFilePath?.Trim() ?? string.Empty;
            connection.Name = string.IsNullOrWhiteSpace(connection.Name)
                ? connection.GetEndpointLabel()
                : connection.Name.Trim();

            if (connection.Port <= 0)
            {
                connection.Port = 22;
            }

            foreach (var group in connection.Groups)
            {
                if (group.Id == Guid.Empty)
                {
                    group.Id = Guid.NewGuid();
                }

                group.Ports ??= [];
                group.Name = string.IsNullOrWhiteSpace(group.Name) ? "Group" : group.Name.Trim();

                foreach (var port in group.Ports)
                {
                    if (port.Id == Guid.Empty)
                    {
                        port.Id = Guid.NewGuid();
                    }

                    port.Description = port.Description?.Trim() ?? string.Empty;
                    port.RemoteHost = string.IsNullOrWhiteSpace(port.RemoteHost) ? "localhost" : port.RemoteHost.Trim();

                    if (port.RemotePort <= 0)
                    {
                        port.RemotePort = port.LocalPort;
                    }
                }

                if (!group.Ports.Any(static port => port.IsEnabled))
                {
                    group.IsEnabled = false;
                }
            }
        }

        var validConnectionIds = _configuration.Connections.Select(static connection => connection.Id).ToHashSet();

        if (_configuration.LastSelectedConnectionId is Guid lastSelectedConnectionId && !validConnectionIds.Contains(lastSelectedConnectionId))
        {
            _configuration.LastSelectedConnectionId = _configuration.Connections.FirstOrDefault()?.Id;
        }
    }

    private static void NormalizeSettings(AppSettings settings)
    {
        settings.WindowWidth = settings.WindowWidth < 760 ? AppSettings.DefaultWindowWidth : settings.WindowWidth;
        settings.WindowHeight = settings.WindowHeight < 520 ? AppSettings.DefaultWindowHeight : settings.WindowHeight;
        settings.GroupColumnWidths = NormalizeColumnWidths(settings.GroupColumnWidths, AppSettings.CreateDefaultGroupColumnWidths());
        settings.PortColumnWidths = NormalizeColumnWidths(settings.PortColumnWidths, AppSettings.CreateDefaultPortColumnWidths());
        settings.LogColumnWidths = NormalizeColumnWidths(settings.LogColumnWidths, AppSettings.CreateDefaultLogColumnWidths());
    }

    private static List<int> NormalizeColumnWidths(List<int>? widths, List<int> defaultWidths)
    {
        if (widths is null || widths.Count != defaultWidths.Count)
        {
            return defaultWidths;
        }

        for (var index = 0; index < widths.Count; index++)
        {
            if (widths[index] < 24)
            {
                widths[index] = defaultWidths[index];
            }
        }

        return widths;
    }

    private HashSet<Guid> NormalizeGroupSelection(SshConnectionProfile connection, IEnumerable<Guid> groupIds)
    {
        var validGroupIds = connection.Groups.Select(static group => group.Id).ToHashSet();
        var selection = groupIds.Where(validGroupIds.Contains).ToHashSet();

        if (selection.Count == 0)
        {
            selection = GetDraftSelection(connection.Id).Where(validGroupIds.Contains).ToHashSet();
        }

        return selection;
    }

    private bool ValidatePort(TunnelGroup group, TunnelPort candidatePort, IWin32Window owner)
    {
        var hasDuplicateLocalPort = group.Ports.Any(port =>
            port.Id != candidatePort.Id &&
            port.LocalPort == candidatePort.LocalPort);

        if (!hasDuplicateLocalPort)
        {
            return true;
        }

        MessageBox.Show(
            owner,
            $"The group '{group.Name}' already contains a forward for local port {candidatePort.LocalPort}.",
            "Duplicate local port",
            MessageBoxButtons.OK,
            MessageBoxIcon.Warning);
        return false;
    }

    private async Task PersistConfigurationAsync()
    {
        await _configurationStore.SaveAsync(_configuration).ConfigureAwait(true);
    }

    private bool TryApplyWindowsStartupPreference(bool enabled, IWin32Window? owner = null, bool showError = true)
    {
        try
        {
            WindowsStartupManager.SetEnabled(enabled);
            return true;
        }
        catch (Exception exception)
        {
            if (showError)
            {
                MessageBox.Show(
                    owner,
                    $"Unable to update Windows startup: {exception.Message}",
                    "Startup setting",
                    MessageBoxButtons.OK,
                    MessageBoxIcon.Warning);
            }

            return false;
        }
    }

    private static bool UpdateColumnWidths(List<int> currentWidths, IReadOnlyList<int> newWidths)
    {
        if (newWidths.Count == 0)
        {
            return false;
        }

        var changed = false;

        if (currentWidths.Count != newWidths.Count)
        {
            currentWidths.Clear();

            foreach (var width in newWidths)
            {
                currentWidths.Add(Math.Max(24, width));
            }

            return true;
        }

        for (var index = 0; index < newWidths.Count; index++)
        {
            var normalizedWidth = Math.Max(24, newWidths[index]);

            if (currentWidths[index] == normalizedWidth)
            {
                continue;
            }

            currentWidths[index] = normalizedWidth;
            changed = true;
        }

        return changed;
    }

    private async Task RunConnectionTransitionAsync(Guid? connectionId, Func<Task> action)
    {
        BeginConnectionTransition(connectionId);

        try
        {
            await action().ConfigureAwait(true);
        }
        finally
        {
            EndConnectionTransition(connectionId);
        }
    }

    private void BeginConnectionTransition(Guid? connectionId)
    {
        if (connectionId is null)
        {
            return;
        }

        _transitionDepths[connectionId.Value] = _transitionDepths.GetValueOrDefault(connectionId.Value) + 1;
        RefreshUi();
    }

    private void EndConnectionTransition(Guid? connectionId)
    {
        if (connectionId is null)
        {
            return;
        }

        if (_transitionDepths.TryGetValue(connectionId.Value, out var depth))
        {
            if (depth <= 1)
            {
                _transitionDepths.Remove(connectionId.Value);
            }
            else
            {
                _transitionDepths[connectionId.Value] = depth - 1;
            }
        }

        RefreshUi();
    }

    private void OnRuntimeStateChanged(object? sender, EventArgs eventArgs)
    {
        _synchronizationContext.Post(_ => RefreshUi(), null);
    }

    private void OnRuntimeLogsChanged(object? sender, EventArgs eventArgs)
    {
        _synchronizationContext.Post(_ => RefreshLogViewer(), null);
    }

    private void RefreshUi()
    {
        UpdateTrayMenu();

        if (_mainForm is not null && !_mainForm.IsDisposed)
        {
            _mainForm.Render(_configuration, _runtimeManager.GetAllSnapshots());
        }

        RefreshLogViewer();
    }

    private void RefreshLogViewer()
    {
        if (_logViewerForm is null || _logViewerForm.IsDisposed)
        {
            return;
        }

        _logViewerForm.Render(_runtimeManager.GetRecentLogs(), _configuration.Settings.LogColumnWidths);
    }

    private void ApplyWindowSettingsToOpenForms()
    {
        if (_mainForm is not null && !_mainForm.IsDisposed)
        {
            _mainForm.ApplyDefaultWindowSize(_configuration.Settings);
        }
    }

    private void UpdateTrayMenu()
    {
        var snapshots = _runtimeManager.GetAllSnapshots();
        var runningConnections = _configuration.Connections
            .Where(connection => snapshots.TryGetValue(connection.Id, out var snapshot) && TunnelRuntimeManager.IsRunning(snapshot))
            .OrderBy(static connection => connection.Name, StringComparer.OrdinalIgnoreCase)
            .ToList();

        _trayMenu.SuspendLayout();
        _trayMenu.Items.Clear();

        _trayMenu.Items.Add(new ToolStripMenuItem("Open", null, (_, _) => ShowMainWindow()));

        if (_configuration.Connections.Count > 0)
        {
            var connectionsMenuItem = new ToolStripMenuItem("Connections");

            foreach (var connection in _configuration.Connections.OrderBy(static connection => connection.Name, StringComparer.OrdinalIgnoreCase))
            {
                var currentConnectionId = connection.Id;
                var menuItem = new ToolStripMenuItem(connection.Name)
                {
                    Checked = runningConnections.Contains(connection)
                };
                menuItem.Click += async (_, _) =>
                {
                    if (IsConnectionRunning(currentConnectionId))
                    {
                        await DeactivateConnectionAsync(currentConnectionId).ConfigureAwait(true);
                    }
                    else
                    {
                        await ActivateConnectionAsync(currentConnectionId, GetDraftSelection(currentConnectionId)).ConfigureAwait(true);
                    }
                };
                connectionsMenuItem.DropDownItems.Add(menuItem);
            }

            _trayMenu.Items.Add(connectionsMenuItem);
        }

        foreach (var runningConnection in runningConnections)
        {
            var currentConnectionId = runningConnection.Id;
            var groupsMenuItem = new ToolStripMenuItem($"Groups – {runningConnection.Name}");

            foreach (var group in runningConnection.Groups.OrderBy(static group => group.Name, StringComparer.OrdinalIgnoreCase))
            {
                var currentGroupId = group.Id;
                var menuItem = new ToolStripMenuItem(group.Name)
                {
                    Checked = group.IsEnabled,
                    CheckOnClick = true
                };
                menuItem.CheckedChanged += async (_, _) =>
                {
                    await ToggleActiveGroupAsync(currentConnectionId, currentGroupId, menuItem.Checked).ConfigureAwait(true);
                };
                groupsMenuItem.DropDownItems.Add(menuItem);
            }

            _trayMenu.Items.Add(groupsMenuItem);
        }

        _trayMenu.Items.Add(new ToolStripSeparator());
        _trayMenu.Items.Add(new ToolStripMenuItem("Disconnect all", null, async (_, _) => await DisconnectAllAsync().ConfigureAwait(true))
        {
            Enabled = snapshots.Count > 0
        });
        _trayMenu.Items.Add(new ToolStripMenuItem("Exit", null, async (_, _) => await ExitApplicationAsync().ConfigureAwait(true)));
        _trayMenu.ResumeLayout();

        _notifyIcon.Icon = snapshots.Values.Any(static snapshot => snapshot.IsAwaitingAuthentication || snapshot.IsFaulted)
            ? AppIconFactory.AttentionTrayIcon
            : snapshots.Values.Any(static snapshot => snapshot.IsActive)
                ? AppIconFactory.ActiveTrayIcon
                : AppIconFactory.InactiveTrayIcon;

        var runningCount = snapshots.Values.Count(TunnelRuntimeManager.IsRunning);
        var tooltip = snapshots.Count == 1
            ? $"Simple Tunnel SSH - {snapshots.Values.First().StatusText}"
            : runningCount > 0
                ? $"Simple Tunnel SSH - {runningCount} active tunnel{(runningCount == 1 ? string.Empty : "s")}"
                : "Simple Tunnel SSH";
        _notifyIcon.Text = tooltip.Length > 63 ? tooltip[..63] : tooltip;
    }

    private SshConnectionProfile? FindConnection(Guid connectionId)
    {
        return _configuration.Connections.FirstOrDefault(connection => connection.Id == connectionId);
    }

    private TunnelGroup? FindGroup(Guid connectionId, Guid groupId)
    {
        return FindConnection(connectionId)?.Groups.FirstOrDefault(group => group.Id == groupId);
    }

    private static void ApplyGroupSelection(SshConnectionProfile connection, IReadOnlySet<Guid> activeGroupIds)
    {
        foreach (var group in connection.Groups)
        {
            group.IsEnabled = activeGroupIds.Contains(group.Id);
        }
    }

    private static List<TunnelGroup> AsEnabledGroups(IEnumerable<TunnelGroup> groups)
    {
        return groups
            .Select(static group =>
            {
                var groupCopy = group.DeepClone();
                groupCopy.IsEnabled = true;
                return groupCopy;
            })
            .ToList();
    }

    private static void CopyPortValues(TunnelPort source, TunnelPort target)
    {
        target.Description = source.Description;
        target.IsEnabled = source.IsEnabled;
        target.LocalPort = source.LocalPort;
        target.RemoteHost = source.RemoteHost;
        target.RemotePort = source.RemotePort;
    }

    private static List<TunnelGroup> GetRunnableGroups(IEnumerable<TunnelGroup> groups)
    {
        return groups
            .Where(static group => group.IsEnabled && group.Ports.Any(static port => port.IsEnabled))
            .ToList();
    }
}
