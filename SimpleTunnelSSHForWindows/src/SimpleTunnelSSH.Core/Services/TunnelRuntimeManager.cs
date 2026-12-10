using System.Text;
using SimpleTunnelSSH.Core.Models;

namespace SimpleTunnelSSH.Core.Services;

/// <summary>
/// Keeps one <see cref="TunnelRuntimeService"/> per connection so several SSH sessions can run at the same time,
/// and aggregates their state and logs.
/// </summary>
public sealed class TunnelRuntimeManager : IDisposable
{
    private const int MaxRuntimeLogEntries = 300;

    private readonly object _syncRoot = new();
    private readonly Func<TunnelRuntimeService> _serviceFactory;
    private readonly Dictionary<Guid, SessionEntry> _sessions = [];
    private readonly List<RuntimeLogEntry> _logEntries = [];
    private bool _disposed;

    public TunnelRuntimeManager()
        : this(static () => new TunnelRuntimeService())
    {
    }

    public TunnelRuntimeManager(Func<TunnelRuntimeService> serviceFactory)
    {
        _serviceFactory = serviceFactory;
    }

    public event EventHandler? StateChanged;

    public event EventHandler? LogsChanged;

    public TunnelRuntimeSnapshot GetSnapshot(Guid connectionId)
    {
        SessionEntry? entry;

        lock (_syncRoot)
        {
            _sessions.TryGetValue(connectionId, out entry);
        }

        return entry?.Service.Snapshot ?? TunnelRuntimeSnapshot.Idle;
    }

    public IReadOnlyDictionary<Guid, TunnelRuntimeSnapshot> GetAllSnapshots()
    {
        return GetEntries().ToDictionary(static pair => pair.Key, static pair => pair.Value.Service.Snapshot);
    }

    /// <summary>
    /// True when the connection's session is connecting, connected or awaiting authentication (not faulted, not idle).
    /// </summary>
    public bool IsSessionDesired(Guid connectionId)
    {
        return IsRunning(GetSnapshot(connectionId));
    }

    /// <summary>
    /// True when the connection has a session in the manager: running or faulted.
    /// </summary>
    public bool HasSession(Guid connectionId)
    {
        lock (_syncRoot)
        {
            return _sessions.ContainsKey(connectionId);
        }
    }

    public static bool IsRunning(TunnelRuntimeSnapshot snapshot)
    {
        return !snapshot.IsFaulted && (snapshot.IsActive || snapshot.IsConnecting || snapshot.IsAwaitingAuthentication);
    }

    public async Task ActivateAsync(
        SshConnectionProfile connection,
        IEnumerable<TunnelGroup> groups,
        string? managedIdentityFilePath = null,
        CancellationToken cancellationToken = default)
    {
        var groupsCopy = groups.Select(static group => group.DeepClone()).ToList();
        SessionEntry entry;
        bool isNew;

        lock (_syncRoot)
        {
            ObjectDisposedException.ThrowIf(_disposed, this);

            isNew = !_sessions.TryGetValue(connection.Id, out var existingEntry);
            entry = existingEntry ?? CreateEntryLocked(connection.Id);
            entry.ConnectionName = connection.Name;
            entry.Groups = groupsCopy;
        }

        try
        {
            await entry.Service.ActivateAsync(connection, groupsCopy, managedIdentityFilePath, cancellationToken).ConfigureAwait(false);
        }
        catch
        {
            if (isNew)
            {
                await RemoveAsync(connection.Id).ConfigureAwait(false);
            }

            throw;
        }

        RaiseStateChanged();
    }

    public async Task DeactivateAsync(Guid connectionId, CancellationToken cancellationToken = default)
    {
        cancellationToken.ThrowIfCancellationRequested();
        await RemoveAsync(connectionId).ConfigureAwait(false);
        RaiseStateChanged();
    }

    public async Task DeactivateAllAsync(CancellationToken cancellationToken = default)
    {
        cancellationToken.ThrowIfCancellationRequested();

        List<Guid> connectionIds;

        lock (_syncRoot)
        {
            connectionIds = [.. _sessions.Keys];
        }

        await Task.WhenAll(connectionIds.Select(RemoveAsync)).ConfigureAwait(false);
        RaiseStateChanged();
    }

    /// <summary>
    /// Every enabled port of every enabled group passed to <see cref="ActivateAsync"/> of each running session.
    /// </summary>
    public IReadOnlyList<ActiveForward> GetActiveForwards()
    {
        var forwards = new List<ActiveForward>();

        foreach (var (connectionId, entry) in GetEntries())
        {
            if (!IsRunning(entry.Service.Snapshot))
            {
                continue;
            }

            string connectionName;
            List<TunnelGroup> groups;

            lock (_syncRoot)
            {
                connectionName = entry.ConnectionName;
                groups = entry.Groups;
            }

            foreach (var group in groups.Where(static group => group.IsEnabled))
            {
                foreach (var port in group.Ports.Where(static port => port.IsEnabled))
                {
                    forwards.Add(new ActiveForward(connectionId, connectionName, group.Id, group.Name, port.LocalPort));
                }
            }
        }

        return forwards;
    }

    public IReadOnlyList<RuntimeLogEntry> GetRecentLogs()
    {
        lock (_syncRoot)
        {
            return _logEntries.ToArray();
        }
    }

    public string GetRecentLogsText()
    {
        lock (_syncRoot)
        {
            var builder = new StringBuilder();

            foreach (var entry in _logEntries)
            {
                if (builder.Length > 0)
                {
                    builder.AppendLine();
                }

                builder.Append(entry.TimestampUtc.ToLocalTime().ToString("yyyy-MM-dd HH:mm:ss"));
                builder.Append('\t');
                builder.Append(entry.Level);
                builder.Append('\t');
                builder.Append(entry.Message);
            }

            return builder.ToString();
        }
    }

    public void ClearLogs()
    {
        lock (_syncRoot)
        {
            _logEntries.Clear();
        }

        foreach (var (_, entry) in GetEntries())
        {
            entry.Service.ClearLogs();
        }

        LogsChanged?.Invoke(this, EventArgs.Empty);
    }

    public void Dispose()
    {
        List<SessionEntry> entries;

        lock (_syncRoot)
        {
            if (_disposed)
            {
                return;
            }

            _disposed = true;
            entries = [.. _sessions.Values];
            _sessions.Clear();
        }

        foreach (var entry in entries)
        {
            DetachEntry(entry);
            entry.Service.Dispose();
        }
    }

    private SessionEntry CreateEntryLocked(Guid connectionId)
    {
        var entry = new SessionEntry(_serviceFactory());
        entry.StateChangedHandler = (_, _) => RaiseStateChanged();
        entry.LogAddedHandler = (_, logEntry) => AddLog(entry, logEntry);
        entry.Service.StateChanged += entry.StateChangedHandler;
        entry.Service.LogAdded += entry.LogAddedHandler;
        _sessions[connectionId] = entry;
        return entry;
    }

    private async Task RemoveAsync(Guid connectionId)
    {
        SessionEntry? entry;

        lock (_syncRoot)
        {
            if (!_sessions.Remove(connectionId, out entry))
            {
                return;
            }
        }

        try
        {
            await entry.Service.DeactivateAsync().ConfigureAwait(false);
        }
        finally
        {
            DetachEntry(entry);
            entry.Service.Dispose();
        }
    }

    private static void DetachEntry(SessionEntry entry)
    {
        if (entry.StateChangedHandler is not null)
        {
            entry.Service.StateChanged -= entry.StateChangedHandler;
        }

        if (entry.LogAddedHandler is not null)
        {
            entry.Service.LogAdded -= entry.LogAddedHandler;
        }
    }

    private List<KeyValuePair<Guid, SessionEntry>> GetEntries()
    {
        lock (_syncRoot)
        {
            return [.. _sessions];
        }
    }

    private void AddLog(SessionEntry entry, RuntimeLogEntry logEntry)
    {
        lock (_syncRoot)
        {
            _logEntries.Add(new RuntimeLogEntry
            {
                TimestampUtc = logEntry.TimestampUtc,
                Level = logEntry.Level,
                Message = $"[{entry.ConnectionName}] {logEntry.Message}"
            });

            if (_logEntries.Count > MaxRuntimeLogEntries)
            {
                _logEntries.RemoveRange(0, _logEntries.Count - MaxRuntimeLogEntries);
            }
        }

        LogsChanged?.Invoke(this, EventArgs.Empty);
    }

    private void RaiseStateChanged()
    {
        StateChanged?.Invoke(this, EventArgs.Empty);
    }

    private sealed class SessionEntry
    {
        public SessionEntry(TunnelRuntimeService service)
        {
            Service = service;
        }

        public TunnelRuntimeService Service { get; }

        public string ConnectionName { get; set; } = string.Empty;

        public List<TunnelGroup> Groups { get; set; } = [];

        public EventHandler<TunnelRuntimeSnapshot>? StateChangedHandler { get; set; }

        public EventHandler<RuntimeLogEntry>? LogAddedHandler { get; set; }
    }
}
