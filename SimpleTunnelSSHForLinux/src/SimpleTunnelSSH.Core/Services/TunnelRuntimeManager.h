#pragma once

#include <QHash>
#include <QList>
#include <QObject>
#include <QString>
#include <QUuid>

#include "Models/ActiveForward.h"
#include "Models/RuntimeLogEntry.h"
#include "Models/SshConnectionProfile.h"
#include "Models/TunnelGroup.h"
#include "Models/TunnelRuntimeSnapshot.h"

namespace SimpleTunnelSSH::Core::Services
{

class TunnelRuntimeService;

// Owns one TunnelRuntimeService per connection so several tunnels can run at
// the same time, and merges their logs into a single runtime log.
class TunnelRuntimeManager final : public QObject
{
    Q_OBJECT

public:
    explicit TunnelRuntimeManager(QObject* parent = nullptr);
    ~TunnelRuntimeManager() override;

    [[nodiscard]] Models::TunnelRuntimeSnapshot snapshot(const QUuid& connectionId) const;
    [[nodiscard]] QHash<QUuid, Models::TunnelRuntimeSnapshot> snapshots() const;
    [[nodiscard]] QList<QUuid> sessionConnectionIds() const;
    [[nodiscard]] bool hasSession(const QUuid& connectionId) const;
    [[nodiscard]] bool isSessionDesired(const QUuid& connectionId) const;
    [[nodiscard]] int desiredSessionCount() const;
    [[nodiscard]] int connectedSessionCount() const;
    [[nodiscard]] QList<Models::ActiveForward> activeForwards() const;

    [[nodiscard]] QList<Models::RuntimeLogEntry> recentLogs() const;
    [[nodiscard]] QString recentLogsText() const;
    void clearLogs();

    void activate(const Models::SshConnectionProfile& connection, const QList<Models::TunnelGroup>& groups);
    void deactivate(const QUuid& connectionId);
    void deactivateAll();

signals:
    void stateChanged();
    void logsChanged();

private:
    static constexpr int MaxRuntimeLogEntries = 300;

    TunnelRuntimeService* ensureSession(const QUuid& connectionId);
    void appendLog(const QUuid& connectionId, const Models::RuntimeLogEntry& entry);

    QHash<QUuid, TunnelRuntimeService*> _sessions;
    QHash<QUuid, QString> _connectionNames;
    QList<Models::RuntimeLogEntry> _logEntries;
};

} // namespace SimpleTunnelSSH::Core::Services
