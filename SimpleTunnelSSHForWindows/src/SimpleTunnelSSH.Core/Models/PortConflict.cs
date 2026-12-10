namespace SimpleTunnelSSH.Core.Models;

public enum PortConflictKind
{
    SameConnection,
    OtherConnection,
    System
}

public sealed record PortConflict(
    int LocalPort,
    Guid FirstGroupId,
    string FirstGroupName,
    Guid SecondGroupId,
    string SecondGroupName,
    PortConflictKind Kind = PortConflictKind.SameConnection,
    Guid? OtherConnectionId = null,
    string? OtherConnectionName = null);