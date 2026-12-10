using SimpleTunnelSSH.Core.Models;
using SimpleTunnelSSH.Core.Services;

namespace SimpleTunnelSSH.Core.Tests;

public sealed class SshCommandBuilderTests
{
    [Fact]
    public void BuildArguments_IncludesExpectedPortForwardsAndKeepAliveOptions()
    {
        var connection = new SshConnectionProfile
        {
            Name = "Development",
            Host = "dev.dhenyson.com",
            Port = 22,
            UserName = "root"
        };
        var group = new TunnelGroup
        {
            Name = "Web",
            Ports =
            [
                new TunnelPort { LocalPort = 3000, RemoteHost = "localhost", RemotePort = 3000 },
                new TunnelPort { LocalPort = 5432, RemoteHost = "localhost", RemotePort = 5432 }
            ]
        };

        var arguments = SshCommandBuilder.BuildArguments(connection, [group]);

        Assert.Contains("-N", arguments);
        Assert.Contains("-T", arguments);
        Assert.Contains("3000:localhost:3000", arguments);
        Assert.Contains("5432:localhost:5432", arguments);
        Assert.Contains("ServerAliveInterval=60", arguments);
        Assert.Contains("ServerAliveCountMax=3", arguments);
        var argumentList = arguments.ToList();
        var strictHostKeyIndex = argumentList.IndexOf("StrictHostKeyChecking=accept-new");
        Assert.Equal(["-o", "ControlMaster=no", "-o", "ControlPath=none"], argumentList.GetRange(strictHostKeyIndex + 1, 4));
        Assert.Equal("root@dev.dhenyson.com", arguments[^1]);
    }

    [Fact]
    public void BuildArguments_IgnoresDisabledPorts()
    {
        var connection = new SshConnectionProfile
        {
            Name = "Development",
            Host = "dev.dhenyson.com",
            Port = 22,
            UserName = "root"
        };
        var group = new TunnelGroup
        {
            Name = "Web",
            IsEnabled = true,
            Ports =
            [
                new TunnelPort { LocalPort = 3000, RemoteHost = "localhost", RemotePort = 3000, IsEnabled = true },
                new TunnelPort { LocalPort = 4017, RemoteHost = "localhost", RemotePort = 4017, IsEnabled = false }
            ]
        };

        var arguments = SshCommandBuilder.BuildArguments(connection, [group]);

        Assert.Contains("3000:localhost:3000", arguments);
        Assert.DoesNotContain("4017:localhost:4017", arguments);
    }

    [Fact]
    public void BuildArguments_UsesManagedKeyWithIdentitiesOnly_WhenManagedKeyIsEnabled()
    {
        var connection = CreateConnection();
        connection.UseManagedKey = true;
        connection.IdentityFilePath = @"C:\Users\me\.ssh\id_rsa";

        var arguments = SshCommandBuilder.BuildArguments(connection, [CreateGroup()], @"C:\keys\abc\id_ed25519");

        var identityIndex = arguments.ToList().IndexOf("-i");
        Assert.True(identityIndex >= 0);
        Assert.Equal(@"C:\keys\abc\id_ed25519", arguments[identityIndex + 1]);
        Assert.Contains("IdentitiesOnly=yes", arguments);
        Assert.DoesNotContain(@"C:\Users\me\.ssh\id_rsa", arguments);
        Assert.Single(arguments, static argument => argument == "-i");
        Assert.Equal("root@dev.dhenyson.com", arguments[^1]);
    }

    [Fact]
    public void BuildArguments_UsesCustomIdentityFile_WithoutIdentitiesOnly()
    {
        var connection = CreateConnection();
        connection.IdentityFilePath = @"C:\Users\me\.ssh\id_rsa";

        var arguments = SshCommandBuilder.BuildArguments(connection, [CreateGroup()], @"C:\keys\abc\id_ed25519");

        var identityIndex = arguments.ToList().IndexOf("-i");
        Assert.Equal(@"C:\Users\me\.ssh\id_rsa", arguments[identityIndex + 1]);
        Assert.DoesNotContain("IdentitiesOnly=yes", arguments);
        Assert.DoesNotContain(@"C:\keys\abc\id_ed25519", arguments);
    }

    [Fact]
    public void BuildArguments_OmitsIdentityOptions_WhenNoKeyIsConfigured()
    {
        var arguments = SshCommandBuilder.BuildArguments(CreateConnection(), [CreateGroup()]);

        Assert.DoesNotContain("-i", arguments);
        Assert.DoesNotContain("IdentitiesOnly=yes", arguments);
        Assert.Contains("ControlMaster=no", arguments);
        Assert.Contains("ControlPath=none", arguments);
    }

    private static SshConnectionProfile CreateConnection()
    {
        return new SshConnectionProfile
        {
            Name = "Development",
            Host = "dev.dhenyson.com",
            Port = 22,
            UserName = "root"
        };
    }

    private static TunnelGroup CreateGroup()
    {
        return new TunnelGroup
        {
            Name = "Web",
            Ports = [new TunnelPort { LocalPort = 3000, RemoteHost = "localhost", RemotePort = 3000 }]
        };
    }
}