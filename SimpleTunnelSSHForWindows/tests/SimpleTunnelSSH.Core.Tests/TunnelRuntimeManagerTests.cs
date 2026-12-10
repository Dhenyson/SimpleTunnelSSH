using SimpleTunnelSSH.Core.Models;
using SimpleTunnelSSH.Core.Services;

namespace SimpleTunnelSSH.Core.Tests;

public sealed class TunnelRuntimeManagerTests
{
    // A missing ssh executable keeps each session in its connecting/retrying state without touching the network.
    private static readonly string MissingSshExecutablePath = Path.Combine(Path.GetTempPath(), Guid.NewGuid().ToString("N"), "ssh.exe");

    [Fact]
    public async Task ActivatingTwoConnections_KeepsBoth_AndDeactivatingOneLeavesTheOther()
    {
        using var manager = new TunnelRuntimeManager(static () => new TunnelRuntimeService(MissingSshExecutablePath));
        var first = CreateConnection("First", 3000);
        var second = CreateConnection("Second", 4000);

        await manager.ActivateAsync(first, first.Groups);
        await manager.ActivateAsync(second, second.Groups);

        var snapshots = manager.GetAllSnapshots();
        Assert.Equal(2, snapshots.Count);
        Assert.True(manager.IsSessionDesired(first.Id));
        Assert.True(manager.IsSessionDesired(second.Id));
        Assert.Equal(
            [(first.Id, 3000), (second.Id, 4000)],
            manager.GetActiveForwards().Select(static forward => (forward.ConnectionId, forward.LocalPort)).OrderBy(static item => item.LocalPort));
        Assert.Contains(manager.GetRecentLogs(), static entry => entry.Message.StartsWith("[First] ", StringComparison.Ordinal));
        Assert.Contains(manager.GetRecentLogs(), static entry => entry.Message.StartsWith("[Second] ", StringComparison.Ordinal));

        await manager.DeactivateAsync(first.Id);

        Assert.False(manager.IsSessionDesired(first.Id));
        Assert.False(manager.HasSession(first.Id));
        Assert.Same(TunnelRuntimeSnapshot.Idle, manager.GetSnapshot(first.Id));
        Assert.True(manager.IsSessionDesired(second.Id));
        Assert.Equal([second.Id], manager.GetAllSnapshots().Keys);

        await manager.DeactivateAllAsync();

        Assert.Empty(manager.GetAllSnapshots());
        Assert.Empty(manager.GetActiveForwards());
    }

    private static SshConnectionProfile CreateConnection(string name, int localPort)
    {
        return new SshConnectionProfile
        {
            Name = name,
            Host = "example.invalid",
            UserName = "root",
            Groups =
            [
                new TunnelGroup
                {
                    Name = "Web",
                    Ports = [new TunnelPort { LocalPort = localPort, RemoteHost = "localhost", RemotePort = localPort }]
                }
            ]
        };
    }
}
