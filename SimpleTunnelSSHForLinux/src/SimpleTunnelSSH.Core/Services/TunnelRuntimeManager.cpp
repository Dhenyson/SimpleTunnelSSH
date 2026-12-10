#include "Services/TunnelRuntimeManager.h"

#include <QStringList>

#include "Services/TunnelRuntimeService.h"

namespace SimpleTunnelSSH::Core::Services
{

TunnelRuntimeManager::TunnelRuntimeManager(QObject* parent)
    : QObject(parent)
{
}

TunnelRuntimeManager::~TunnelRuntimeManager()
{
    for (auto* session : std::as_const(_sessions))
    {
        disconnect(session, nullptr, this, nullptr);
        delete session;
    }

    _sessions.clear();
}

Models::TunnelRuntimeSnapshot TunnelRuntimeManager::snapshot(const QUuid& connectionId) const
{
    const auto* session = _sessions.value(connectionId, nullptr);
    return session == nullptr ? Models::TunnelRuntimeSnapshot::idle() : session->snapshot();
}

QHash<QUuid, Models::TunnelRuntimeSnapshot> TunnelRuntimeManager::snapshots() const
{
    QHash<QUuid, Models::TunnelRuntimeSnapshot> result;

    for (auto iterator = _sessions.cbegin(); iterator != _sessions.cend(); ++iterator)
    {
        result.insert(iterator.key(), iterator.value()->snapshot());
    }

    return result;
}

QList<QUuid> TunnelRuntimeManager::sessionConnectionIds() const
{
    return _sessions.keys();
}

bool TunnelRuntimeManager::hasSession(const QUuid& connectionId) const
{
    return _sessions.contains(connectionId);
}

bool TunnelRuntimeManager::isSessionDesired(const QUuid& connectionId) const
{
    const auto* session = _sessions.value(connectionId, nullptr);
    return session != nullptr && session->isSessionDesired();
}

int TunnelRuntimeManager::desiredSessionCount() const
{
    int count = 0;

    for (const auto* session : _sessions)
    {
        if (session->isSessionDesired())
        {
            ++count;
        }
    }

    return count;
}

int TunnelRuntimeManager::connectedSessionCount() const
{
    int count = 0;

    for (const auto* session : _sessions)
    {
        if (session->snapshot().isActive)
        {
            ++count;
        }
    }

    return count;
}

QList<Models::ActiveForward> TunnelRuntimeManager::activeForwards() const
{
    QList<Models::ActiveForward> forwards;

    for (auto iterator = _sessions.cbegin(); iterator != _sessions.cend(); ++iterator)
    {
        const auto* session = iterator.value();

        if (!session->isSessionDesired())
        {
            continue;
        }

        for (const auto& group : session->activeGroups())
        {
            if (!group.isEnabled)
            {
                continue;
            }

            for (const auto& port : group.ports)
            {
                if (!port.isEnabled)
                {
                    continue;
                }

                Models::ActiveForward forward;
                forward.connectionId = iterator.key();
                forward.connectionName = session->activeConnection().name;
                forward.groupId = group.id;
                forward.groupName = group.name;
                forward.localPort = port.localPort;
                forwards.append(forward);
            }
        }
    }

    return forwards;
}

QList<Models::RuntimeLogEntry> TunnelRuntimeManager::recentLogs() const
{
    return _logEntries;
}

QString TunnelRuntimeManager::recentLogsText() const
{
    QStringList lines;

    for (const auto& entry : _logEntries)
    {
        lines.append(QStringLiteral("%1\t%2\t%3")
                         .arg(entry.timestampUtc.toLocalTime().toString(QStringLiteral("yyyy-MM-dd HH:mm:ss")), entry.level, entry.message));
    }

    return lines.join('\n');
}

void TunnelRuntimeManager::clearLogs()
{
    _logEntries.clear();

    for (auto* session : std::as_const(_sessions))
    {
        session->clearLogs();
    }

    emit logsChanged();
}

void TunnelRuntimeManager::activate(const Models::SshConnectionProfile& connection, const QList<Models::TunnelGroup>& groups)
{
    _connectionNames.insert(connection.id, connection.name);
    auto* session = ensureSession(connection.id);

    try
    {
        session->activate(connection, groups);
    }
    catch (...)
    {
        if (!session->isSessionDesired())
        {
            deactivate(connection.id);
        }

        throw;
    }
}

void TunnelRuntimeManager::deactivate(const QUuid& connectionId)
{
    auto* session = _sessions.value(connectionId, nullptr);

    if (session == nullptr)
    {
        return;
    }

    session->deactivate();
    _sessions.remove(connectionId);
    disconnect(session, nullptr, this, nullptr);
    session->deleteLater();
    emit stateChanged();
}

void TunnelRuntimeManager::deactivateAll()
{
    const auto connectionIds = _sessions.keys();

    for (const auto& connectionId : connectionIds)
    {
        deactivate(connectionId);
    }
}

TunnelRuntimeService* TunnelRuntimeManager::ensureSession(const QUuid& connectionId)
{
    if (auto* existing = _sessions.value(connectionId, nullptr))
    {
        return existing;
    }

    auto* session = new TunnelRuntimeService(this);
    _sessions.insert(connectionId, session);

    connect(session, &TunnelRuntimeService::stateChanged, this, [this]() { emit stateChanged(); });
    connect(session, &TunnelRuntimeService::logEntryAdded, this, [this, connectionId](const Models::RuntimeLogEntry& entry) {
        appendLog(connectionId, entry);
    });

    return session;
}

void TunnelRuntimeManager::appendLog(const QUuid& connectionId, const Models::RuntimeLogEntry& entry)
{
    auto prefixedEntry = entry;
    const auto connectionName = _connectionNames.value(connectionId).trimmed();

    if (!connectionName.isEmpty())
    {
        prefixedEntry.message = QStringLiteral("[%1] %2").arg(connectionName, entry.message);
    }

    _logEntries.append(prefixedEntry);

    while (_logEntries.size() > MaxRuntimeLogEntries)
    {
        _logEntries.removeFirst();
    }

    emit logsChanged();
}

} // namespace SimpleTunnelSSH::Core::Services
