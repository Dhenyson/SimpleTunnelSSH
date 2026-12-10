using SimpleTunnelSSH.Core.Services;

namespace SimpleTunnelSSH.Core.Tests;

public sealed class ManagedKeyStoreTests : IDisposable
{
    private readonly string _keysDirectory = Path.Combine(Path.GetTempPath(), "SimpleTunnelSSH.Tests", Guid.NewGuid().ToString("N"), "keys");

    [Fact]
    public void BuildKeyComment_SanitizesTheConnectionName()
    {
        Assert.Equal("simpletunnelssh-My-server_1.prod", ManagedKeyStore.BuildKeyComment("My server_1.prod"));
        Assert.Equal("simpletunnelssh-a-b-c", ManagedKeyStore.BuildKeyComment("a/b'c"));
    }

    [Fact]
    public void BuildServerSetupCommand_AppendsThePublicKeyToAuthorizedKeys()
    {
        Assert.Equal(
            "mkdir -p ~/.ssh && chmod 700 ~/.ssh && echo 'ssh-ed25519 AAAA test' >> ~/.ssh/authorized_keys && chmod 600 ~/.ssh/authorized_keys",
            ManagedKeyStore.BuildServerSetupCommand("ssh-ed25519 AAAA test"));
    }

    [Fact]
    public void GetKeyDirectory_UsesTheLowercaseConnectionId()
    {
        var store = new ManagedKeyStore(_keysDirectory, "ssh-keygen");
        var connectionId = Guid.Parse("5B0D3C8E-2A52-4B7C-9D0A-0F6F2F9E1A11");

        Assert.Equal(Path.Combine(_keysDirectory, "5b0d3c8e-2a52-4b7c-9d0a-0f6f2f9e1a11"), store.GetKeyDirectory(connectionId));
        Assert.Equal(Path.Combine(_keysDirectory, "5b0d3c8e-2a52-4b7c-9d0a-0f6f2f9e1a11", "id_ed25519"), store.GetPrivateKeyPath(connectionId));
        Assert.Equal(Path.Combine(_keysDirectory, "5b0d3c8e-2a52-4b7c-9d0a-0f6f2f9e1a11", "id_ed25519.pub"), store.GetPublicKeyPath(connectionId));
    }

    [Fact]
    public void Generate_CreatesAnEd25519KeyPair_AndDeleteRemovesIt()
    {
        // Requires the OpenSSH client (ssh-keygen), which the app itself depends on.
        var sshKeygenPath = FindSshKeygen();
        Assert.True(sshKeygenPath is not null, "ssh-keygen was not found on this machine.");

        var store = new ManagedKeyStore(_keysDirectory, sshKeygenPath!);
        var connectionId = Guid.NewGuid();

        Assert.False(store.HasKey(connectionId));
        store.Generate(connectionId, ManagedKeyStore.BuildKeyComment("My server"));

        Assert.True(store.HasKey(connectionId));
        Assert.True(File.Exists(store.GetPrivateKeyPath(connectionId)));
        Assert.True(File.Exists(store.GetPublicKeyPath(connectionId)));
        var publicKey = store.ReadPublicKey(connectionId);
        Assert.NotNull(publicKey);
        Assert.StartsWith("ssh-ed25519 ", publicKey);
        Assert.EndsWith(" simpletunnelssh-My-server", publicKey);
        Assert.Contains("OPENSSH PRIVATE KEY", File.ReadAllText(store.GetPrivateKeyPath(connectionId)));
        Assert.StartsWith("SHA256:", store.GetFingerprint(connectionId));

        store.Generate(connectionId, ManagedKeyStore.BuildKeyComment("My server"));
        Assert.NotEqual(publicKey, store.ReadPublicKey(connectionId));

        store.Delete(connectionId);

        Assert.False(store.HasKey(connectionId));
        Assert.False(Directory.Exists(store.GetKeyDirectory(connectionId)));
        Assert.Null(store.ReadPublicKey(connectionId));
    }

    public void Dispose()
    {
        var rootDirectory = Path.GetDirectoryName(_keysDirectory)!;

        if (Directory.Exists(rootDirectory))
        {
            Directory.Delete(rootDirectory, recursive: true);
        }
    }

    private static string? FindSshKeygen()
    {
        if (OperatingSystem.IsWindows())
        {
            var systemPath = ManagedKeyStore.ResolveSshKeygenExecutablePath();
            return File.Exists(systemPath) ? systemPath : null;
        }

        return new[] { "/usr/bin/ssh-keygen", "/usr/local/bin/ssh-keygen", "/opt/homebrew/bin/ssh-keygen" }
            .FirstOrDefault(File.Exists);
    }
}
