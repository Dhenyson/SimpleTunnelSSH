#pragma once

#include <QString>
#include <QUuid>

namespace SimpleTunnelSSH::Core::Models
{

class ActiveForward
{
public:
    QUuid connectionId;
    QString connectionName;
    QUuid groupId;
    QString groupName;
    int localPort { 0 };
};

} // namespace SimpleTunnelSSH::Core::Models
