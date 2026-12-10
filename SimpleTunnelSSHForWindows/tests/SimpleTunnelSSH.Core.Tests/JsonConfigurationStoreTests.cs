using SimpleTunnelSSH.Core.Models;
using SimpleTunnelSSH.Core.Services;

namespace SimpleTunnelSSH.Core.Tests;

public sealed class JsonConfigurationStoreTests : IDisposable
{
    private readonly string _directoryPath = Path.Combine(Path.GetTempPath(), "SimpleTunnelSSH.Tests", Guid.NewGuid().ToString("N"));

    [Fact]
    public async Task SaveAndLoad_RoundTripsUseManagedKey()
    {
        var filePath = Path.Combine(_directoryPath, "config.json");
        var store = new JsonConfigurationStore(filePath);
        var connection = new SshConnectionProfile
        {
            Name = "Development",
            Host = "dev.dhenyson.com",
            UserName = "root",
            IdentityFilePath = @"C:\Users\me\.ssh\id_rsa",
            UseManagedKey = true
        };

        await store.SaveAsync(new AppConfiguration { Connections = [connection] });
        var json = await File.ReadAllTextAsync(filePath);
        var loaded = await store.LoadAsync();

        Assert.Contains("\"useManagedKey\": true", json);
        var loadedConnection = Assert.Single(loaded.Connections);
        Assert.True(loadedConnection.UseManagedKey);
        Assert.Equal(@"C:\Users\me\.ssh\id_rsa", loadedConnection.IdentityFilePath);
    }

    [Fact]
    public async Task Load_DefaultsUseManagedKeyToFalse_WhenFieldIsMissing()
    {
        Directory.CreateDirectory(_directoryPath);
        var filePath = Path.Combine(_directoryPath, "config.json");
        await File.WriteAllTextAsync(filePath, """
            {
              "schemaVersion": 2,
              "connections": [
                { "id": "5b0d3c8e-2a52-4b7c-9d0a-0f6f2f9e1a11", "name": "Old", "host": "example.com", "port": 22, "userName": "root", "identityFilePath": "", "groups": [] }
              ]
            }
            """);

        var loaded = await new JsonConfigurationStore(filePath).LoadAsync();

        Assert.False(Assert.Single(loaded.Connections).UseManagedKey);
    }

    public void Dispose()
    {
        if (Directory.Exists(_directoryPath))
        {
            Directory.Delete(_directoryPath, recursive: true);
        }
    }
}
