using SimpleTunnelSSH.Core.Models;
using SimpleTunnelSSH.Core.Services;

namespace SimpleTunnelSSH.Core.Tests;

public sealed class PortConflictDetectorTests
{
    [Fact]
    public void Detect_ReturnsConflict_WhenTwoGroupsUseTheSameLocalPort()
    {
        var development = new TunnelGroup
        {
            Name = "Development",
            Ports = [new TunnelPort { LocalPort = 3000, RemoteHost = "localhost", RemotePort = 3000 }]
        };

        var production = new TunnelGroup
        {
            Name = "Production",
            Ports = [new TunnelPort { LocalPort = 3000, RemoteHost = "localhost", RemotePort = 3000 }]
        };

        var conflicts = PortConflictDetector.Detect([development, production]);

        Assert.Single(conflicts);
        Assert.Equal(3000, conflicts[0].LocalPort);
    }

    [Fact]
    public void Detect_ReturnsEmpty_WhenPortsAreUnique()
    {
        var development = new TunnelGroup
        {
            Name = "Development",
            Ports = [new TunnelPort { LocalPort = 3000, RemoteHost = "localhost", RemotePort = 3000 }]
        };

        var database = new TunnelGroup
        {
            Name = "Database",
            Ports = [new TunnelPort { LocalPort = 5432, RemoteHost = "localhost", RemotePort = 5432 }]
        };

        var conflicts = PortConflictDetector.Detect([development, database]);

        Assert.Empty(conflicts);
    }

    [Fact]
    public void Detect_IgnoresDisabledPorts()
    {
        var development = new TunnelGroup
        {
            Name = "Development",
            IsEnabled = true,
            Ports = [new TunnelPort { LocalPort = 3000, RemoteHost = "localhost", RemotePort = 3000, IsEnabled = false }]
        };

        var production = new TunnelGroup
        {
            Name = "Production",
            IsEnabled = true,
            Ports = [new TunnelPort { LocalPort = 3000, RemoteHost = "localhost", RemotePort = 3000, IsEnabled = true }]
        };

        var conflicts = PortConflictDetector.Detect([development, production]);

        Assert.Empty(conflicts);
    }

    [Fact]
    public void Detect_ReportsOtherConnection_WhenAnotherRunningConnectionForwardsThePort()
    {
        var connectionId = Guid.NewGuid();
        var otherConnectionId = Guid.NewGuid();
        var otherGroupId = Guid.NewGuid();
        var database = new TunnelGroup
        {
            Name = "Database",
            Ports = [new TunnelPort { LocalPort = 5432, RemoteHost = "localhost", RemotePort = 5432 }]
        };
        ActiveForward[] activeForwards = [new ActiveForward(otherConnectionId, "Production", otherGroupId, "Prod DB", 5432)];

        var conflicts = PortConflictDetector.Detect(connectionId, [database], activeForwards, static _ => true);

        var conflict = Assert.Single(conflicts);
        Assert.Equal(PortConflictKind.OtherConnection, conflict.Kind);
        Assert.Equal(5432, conflict.LocalPort);
        Assert.Equal(database.Id, conflict.FirstGroupId);
        Assert.Equal("Database", conflict.FirstGroupName);
        Assert.Equal(otherGroupId, conflict.SecondGroupId);
        Assert.Equal("Prod DB", conflict.SecondGroupName);
        Assert.Equal(otherConnectionId, conflict.OtherConnectionId);
        Assert.Equal("Production", conflict.OtherConnectionName);
        Assert.Equal(
            "Local port 5432 is already used by connection 'Production' (group 'Prod DB')."
                + Environment.NewLine + Environment.NewLine
                + "Disconnect the other connection or change the local port, then try again.",
            PortConflictDetector.BuildMessage(conflicts));
    }

    [Fact]
    public void Detect_ReportsSystemConflict_WhenProbeSaysThePortIsInUse()
    {
        var web = new TunnelGroup
        {
            Name = "Web",
            Ports =
            [
                new TunnelPort { LocalPort = 3000, RemoteHost = "localhost", RemotePort = 3000 },
                new TunnelPort { LocalPort = 8080, RemoteHost = "localhost", RemotePort = 8080 }
            ]
        };

        var conflicts = PortConflictDetector.Detect(Guid.NewGuid(), [web], [], static port => port != 8080);

        var conflict = Assert.Single(conflicts);
        Assert.Equal(PortConflictKind.System, conflict.Kind);
        Assert.Equal(8080, conflict.LocalPort);
        Assert.Equal(web.Id, conflict.FirstGroupId);
        Assert.StartsWith(
            "Local port 8080 is already in use by another program on this device.",
            PortConflictDetector.BuildMessage(conflicts));
    }

    [Fact]
    public void Detect_DoesNotReportOwnRunningSessionPortsAsSystem()
    {
        var connectionId = Guid.NewGuid();
        var web = new TunnelGroup
        {
            Name = "Web",
            Ports =
            [
                new TunnelPort { LocalPort = 3000, RemoteHost = "localhost", RemotePort = 3000 },
                new TunnelPort { LocalPort = 3001, RemoteHost = "localhost", RemotePort = 3001 }
            ]
        };
        ActiveForward[] activeForwards = [new ActiveForward(connectionId, "Development", web.Id, "Web", 3000)];
        var probedPorts = new List<int>();

        var conflicts = PortConflictDetector.Detect(connectionId, [web], activeForwards, port =>
        {
            probedPorts.Add(port);
            return port != 3000;
        });

        Assert.Empty(conflicts);
        Assert.Equal([3001], probedPorts);
    }

    [Fact]
    public void Detect_ReportsSameConnectionConflictsFirst_WithTheFullHint()
    {
        var connectionId = Guid.NewGuid();
        var first = new TunnelGroup
        {
            Name = "A",
            Ports = [new TunnelPort { LocalPort = 3000, RemoteHost = "localhost", RemotePort = 3000 }]
        };
        var second = new TunnelGroup
        {
            Name = "B",
            Ports =
            [
                new TunnelPort { LocalPort = 3000, RemoteHost = "localhost", RemotePort = 3000 },
                new TunnelPort { LocalPort = 5432, RemoteHost = "localhost", RemotePort = 5432 },
                new TunnelPort { LocalPort = 6379, RemoteHost = "localhost", RemotePort = 6379 }
            ]
        };
        ActiveForward[] activeForwards = [new ActiveForward(Guid.NewGuid(), "Other", Guid.NewGuid(), "Cache", 6379)];

        var conflicts = PortConflictDetector.Detect(connectionId, [first, second], activeForwards, static port => port != 5432);

        Assert.Equal(
            [PortConflictKind.SameConnection, PortConflictKind.OtherConnection, PortConflictKind.System],
            conflicts.Select(static conflict => conflict.Kind));
        Assert.Equal(
            string.Join(
                Environment.NewLine,
                "Local port 3000 is used by both groups 'A' and 'B' of this connection.",
                "Local port 6379 is already used by connection 'Other' (group 'Cache').",
                "Local port 5432 is already in use by another program on this device.",
                string.Empty,
                "Disconnect the other connection, stop the program using the port, or change the local port, then try again."),
            PortConflictDetector.BuildMessage(conflicts));
    }
}