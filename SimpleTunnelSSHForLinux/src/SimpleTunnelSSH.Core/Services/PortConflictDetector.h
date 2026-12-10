#pragma once

#include <functional>

#include <QList>
#include <QString>
#include <QUuid>

#include "Models/ActiveForward.h"
#include "Models/PortConflict.h"
#include "Models/TunnelGroup.h"

namespace SimpleTunnelSSH::Core::Services
{

class PortConflictDetector
{
public:
    // Returns true when the local port can be bound on 127.0.0.1.
    using PortAvailabilityProbe = std::function<bool(int localPort)>;

    // Conflicts between enabled groups of the same connection.
    static QList<Models::PortConflict> detect(const QList<Models::TunnelGroup>& groups);

    // Full check before activating a connection: same connection, other running
    // connections, and ports already taken by other programs on this device.
    static QList<Models::PortConflict> detectForActivation(
        const QUuid& connectionId,
        const QList<Models::TunnelGroup>& groups,
        const QList<Models::ActiveForward>& activeForwards,
        const PortAvailabilityProbe& isPortAvailable);

    static bool isLocalPortAvailable(int localPort);
    static QString buildMessage(const QList<Models::PortConflict>& conflicts);
};

} // namespace SimpleTunnelSSH::Core::Services
