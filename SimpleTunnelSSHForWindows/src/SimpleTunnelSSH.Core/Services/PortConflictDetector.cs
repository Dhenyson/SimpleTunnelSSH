using System.Net;
using System.Net.NetworkInformation;
using SimpleTunnelSSH.Core.Models;

namespace SimpleTunnelSSH.Core.Services;

public static class PortConflictDetector
{
    public static IReadOnlyList<PortConflict> Detect(IEnumerable<TunnelGroup> groups)
    {
        var conflicts = new List<PortConflict>();
        var seenPorts = new Dictionary<int, (Guid GroupId, string GroupName)>();

        foreach (var group in groups.Where(static currentGroup => currentGroup.IsEnabled))
        {
            foreach (var port in group.Ports.Where(static currentPort => currentPort.IsEnabled))
            {
                if (seenPorts.TryGetValue(port.LocalPort, out var previous))
                {
                    if (previous.GroupId != group.Id)
                    {
                        conflicts.Add(new PortConflict(
                            port.LocalPort,
                            previous.GroupId,
                            previous.GroupName,
                            group.Id,
                            group.Name));
                    }

                    continue;
                }

                seenPorts[port.LocalPort] = (group.Id, group.Name);
            }
        }

        return conflicts;
    }

    /// <summary>
    /// Detects every conflict that would prevent <paramref name="connectionId"/> from binding the enabled
    /// ports of <paramref name="groups"/>: duplicated ports inside the connection, ports already forwarded by
    /// another running connection and ports used by another program on this device.
    /// </summary>
    /// <param name="connectionId">The connection being activated or re-applied.</param>
    /// <param name="groups">The groups that would be passed to the runtime.</param>
    /// <param name="activeForwards">Everything currently forwarded (or being forwarded) by running sessions.</param>
    /// <param name="isPortAvailable">Probe returning false when a local port is already in use; null skips the probe.</param>
    public static IReadOnlyList<PortConflict> Detect(
        Guid connectionId,
        IEnumerable<TunnelGroup> groups,
        IEnumerable<ActiveForward> activeForwards,
        Func<int, bool>? isPortAvailable)
    {
        var groupList = groups.Where(static group => group.IsEnabled).ToList();
        var forwards = activeForwards.ToList();
        var conflicts = new List<PortConflict>(Detect(groupList));

        var ownPorts = forwards
            .Where(forward => forward.ConnectionId == connectionId)
            .Select(static forward => forward.LocalPort)
            .ToHashSet();
        var otherForwards = forwards
            .Where(forward => forward.ConnectionId != connectionId)
            .GroupBy(static forward => forward.LocalPort)
            .ToDictionary(static grouping => grouping.Key, static grouping => grouping.First());

        var requestedPorts = new List<(int LocalPort, TunnelGroup Group)>();
        var seenPorts = new HashSet<int>();

        foreach (var group in groupList)
        {
            foreach (var port in group.Ports.Where(static currentPort => currentPort.IsEnabled))
            {
                if (seenPorts.Add(port.LocalPort))
                {
                    requestedPorts.Add((port.LocalPort, group));
                }
            }
        }

        var portsUsedByOtherConnections = new HashSet<int>();

        foreach (var (localPort, group) in requestedPorts)
        {
            if (!otherForwards.TryGetValue(localPort, out var otherForward))
            {
                continue;
            }

            portsUsedByOtherConnections.Add(localPort);
            conflicts.Add(new PortConflict(
                localPort,
                group.Id,
                group.Name,
                otherForward.GroupId,
                otherForward.GroupName,
                PortConflictKind.OtherConnection,
                otherForward.ConnectionId,
                otherForward.ConnectionName));
        }

        if (isPortAvailable is null)
        {
            return conflicts;
        }

        foreach (var (localPort, group) in requestedPorts)
        {
            if (ownPorts.Contains(localPort) || portsUsedByOtherConnections.Contains(localPort))
            {
                continue;
            }

            if (isPortAvailable(localPort))
            {
                continue;
            }

            conflicts.Add(new PortConflict(
                localPort,
                group.Id,
                group.Name,
                Guid.Empty,
                string.Empty,
                PortConflictKind.System));
        }

        return conflicts;
    }

    /// <summary>
    /// Creates a probe that reports whether a local port is free, based on a snapshot of the TCP listeners
    /// active on this device (loopback or wildcard endpoints).
    /// </summary>
    public static Func<int, bool> CreateSystemPortProbe()
    {
        HashSet<int> listeningPorts;

        try
        {
            listeningPorts = IPGlobalProperties.GetIPGlobalProperties()
                .GetActiveTcpListeners()
                .Where(static endpoint =>
                    IPAddress.IsLoopback(endpoint.Address)
                    || endpoint.Address.Equals(IPAddress.Any)
                    || endpoint.Address.Equals(IPAddress.IPv6Any))
                .Select(static endpoint => endpoint.Port)
                .ToHashSet();
        }
        catch (Exception)
        {
            listeningPorts = [];
        }

        return port => !listeningPorts.Contains(port);
    }

    public static string BuildMessage(IEnumerable<PortConflict> conflicts)
    {
        var conflictList = conflicts.ToList();
        var lines = conflictList.Select(static conflict => conflict.Kind switch
        {
            PortConflictKind.OtherConnection =>
                $"Local port {conflict.LocalPort} is already used by connection '{conflict.OtherConnectionName}' (group '{conflict.SecondGroupName}').",
            PortConflictKind.System =>
                $"Local port {conflict.LocalPort} is already in use by another program on this device.",
            _ =>
                $"Local port {conflict.LocalPort} is used by both groups '{conflict.FirstGroupName}' and '{conflict.SecondGroupName}' of this connection."
        }).ToList();

        var hintParts = new List<string>();

        if (conflictList.Any(static conflict => conflict.Kind == PortConflictKind.OtherConnection))
        {
            hintParts.Add("disconnect the other connection");
        }

        if (conflictList.Any(static conflict => conflict.Kind == PortConflictKind.System))
        {
            hintParts.Add("stop the program using the port");
        }

        hintParts.Add("change the local port");

        var hint = hintParts.Count switch
        {
            1 => hintParts[0],
            2 => $"{hintParts[0]} or {hintParts[1]}",
            _ => $"{string.Join(", ", hintParts.Take(hintParts.Count - 1))}, or {hintParts[^1]}"
        };
        hint = char.ToUpperInvariant(hint[0]) + hint[1..] + ", then try again.";

        return string.Join(Environment.NewLine, lines) + Environment.NewLine + Environment.NewLine + hint;
    }
}
