#include "Services/PortConflictDetector.h"

#include <QSet>
#include <QStringList>

#include <arpa/inet.h>
#include <netinet/in.h>
#include <sys/socket.h>
#include <unistd.h>

namespace SimpleTunnelSSH::Core::Services
{

QList<Models::PortConflict> PortConflictDetector::detect(const QList<Models::TunnelGroup>& groups)
{
    QList<Models::PortConflict> conflicts;

    for (int firstIndex = 0; firstIndex < groups.size(); ++firstIndex)
    {
        const auto& firstGroup = groups[firstIndex];

        if (!firstGroup.isEnabled)
        {
            continue;
        }

        for (int secondIndex = firstIndex + 1; secondIndex < groups.size(); ++secondIndex)
        {
            const auto& secondGroup = groups[secondIndex];

            if (!secondGroup.isEnabled)
            {
                continue;
            }

            for (const auto& firstPort : firstGroup.ports)
            {
                if (!firstPort.isEnabled)
                {
                    continue;
                }

                for (const auto& secondPort : secondGroup.ports)
                {
                    if (!secondPort.isEnabled || firstPort.localPort != secondPort.localPort)
                    {
                        continue;
                    }

                    Models::PortConflict conflict;
                    conflict.kind = Models::PortConflictKind::SameConnection;
                    conflict.firstGroupId = firstGroup.id;
                    conflict.firstGroupName = firstGroup.name;
                    conflict.secondGroupId = secondGroup.id;
                    conflict.secondGroupName = secondGroup.name;
                    conflict.localPort = firstPort.localPort;
                    conflicts.append(conflict);
                }
            }
        }
    }

    return conflicts;
}

QList<Models::PortConflict> PortConflictDetector::detectForActivation(
    const QUuid& connectionId,
    const QList<Models::TunnelGroup>& groups,
    const QList<Models::ActiveForward>& activeForwards,
    const PortAvailabilityProbe& isPortAvailable)
{
    auto conflicts = detect(groups);
    QSet<int> reportedPorts;
    QSet<int> ownPorts;

    for (const auto& conflict : conflicts)
    {
        reportedPorts.insert(conflict.localPort);
    }

    for (const auto& forward : activeForwards)
    {
        if (forward.connectionId == connectionId)
        {
            ownPorts.insert(forward.localPort);
        }
    }

    for (const auto& group : groups)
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

            auto usedByOtherConnection = false;

            for (const auto& forward : activeForwards)
            {
                if (forward.connectionId == connectionId || forward.localPort != port.localPort)
                {
                    continue;
                }

                Models::PortConflict conflict;
                conflict.kind = Models::PortConflictKind::OtherConnection;
                conflict.firstGroupId = group.id;
                conflict.firstGroupName = group.name;
                conflict.secondGroupId = forward.groupId;
                conflict.secondGroupName = forward.groupName;
                conflict.otherConnectionId = forward.connectionId;
                conflict.otherConnectionName = forward.connectionName;
                conflict.localPort = port.localPort;
                conflicts.append(conflict);
                usedByOtherConnection = true;
            }

            if (usedByOtherConnection)
            {
                reportedPorts.insert(port.localPort);
                continue;
            }

            if (reportedPorts.contains(port.localPort) || ownPorts.contains(port.localPort))
            {
                continue;
            }

            reportedPorts.insert(port.localPort);

            if (isPortAvailable && !isPortAvailable(port.localPort))
            {
                Models::PortConflict conflict;
                conflict.kind = Models::PortConflictKind::System;
                conflict.firstGroupId = group.id;
                conflict.firstGroupName = group.name;
                conflict.localPort = port.localPort;
                conflicts.append(conflict);
            }
        }
    }

    return conflicts;
}

bool PortConflictDetector::isLocalPortAvailable(int localPort)
{
    if (localPort <= 0 || localPort > 65535)
    {
        return false;
    }

    const auto socketDescriptor = ::socket(AF_INET, SOCK_STREAM, 0);

    if (socketDescriptor < 0)
    {
        return true;
    }

    // OpenSSH sets SO_REUSEADDR on its listeners, so mirror it to avoid
    // reporting sockets that are only lingering in TIME_WAIT.
    const int reuse = 1;
    ::setsockopt(socketDescriptor, SOL_SOCKET, SO_REUSEADDR, &reuse, sizeof(reuse));

    sockaddr_in address {};
    address.sin_family = AF_INET;
    address.sin_port = htons(static_cast<uint16_t>(localPort));
    address.sin_addr.s_addr = htonl(INADDR_LOOPBACK);

    const auto bound = ::bind(socketDescriptor, reinterpret_cast<sockaddr*>(&address), sizeof(address)) == 0;
    ::close(socketDescriptor);
    return bound;
}

QString PortConflictDetector::buildMessage(const QList<Models::PortConflict>& conflicts)
{
    QStringList lines;

    for (const auto& conflict : conflicts)
    {
        switch (conflict.kind)
        {
        case Models::PortConflictKind::SameConnection:
            lines.append(QStringLiteral("Local port %1 is used by both groups '%2' and '%3' of this connection.")
                             .arg(conflict.localPort)
                             .arg(conflict.firstGroupName, conflict.secondGroupName));
            break;
        case Models::PortConflictKind::OtherConnection:
            lines.append(QStringLiteral("Local port %1 is already used by connection '%2' (group '%3').")
                             .arg(conflict.localPort)
                             .arg(conflict.otherConnectionName, conflict.secondGroupName));
            break;
        case Models::PortConflictKind::System:
            lines.append(QStringLiteral("Local port %1 is already in use by another program on this device.")
                             .arg(conflict.localPort));
            break;
        }
    }

    if (!lines.isEmpty())
    {
        lines.append(QString {});
        lines.append(QStringLiteral("Disconnect the other connection, stop the program using the port, or change the local port, then try again."));
    }

    return lines.join('\n');
}

} // namespace SimpleTunnelSSH::Core::Services
