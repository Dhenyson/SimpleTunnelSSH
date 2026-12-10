#pragma once

#include <QString>
#include <QUuid>

namespace SimpleTunnelSSH::Core::Models
{

enum class PortConflictKind
{
    SameConnection,
    OtherConnection,
    System
};

class PortConflict
{
public:
    PortConflictKind kind { PortConflictKind::SameConnection };
    QUuid firstGroupId;
    QString firstGroupName;
    QUuid secondGroupId;
    QString secondGroupName;
    QUuid otherConnectionId;
    QString otherConnectionName;
    int localPort { 0 };
};

} // namespace SimpleTunnelSSH::Core::Models
