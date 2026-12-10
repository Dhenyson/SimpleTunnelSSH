namespace SimpleTunnelSSH.Core.Models;

public sealed record ActiveForward(
    Guid ConnectionId,
    string ConnectionName,
    Guid GroupId,
    string GroupName,
    int LocalPort);