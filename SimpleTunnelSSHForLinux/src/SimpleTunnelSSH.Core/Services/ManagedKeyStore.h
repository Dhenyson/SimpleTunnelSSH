#pragma once

#include <QString>
#include <QUuid>

namespace SimpleTunnelSSH::Core::Services
{

// Stores one app-generated ed25519 key pair per connection under
// <app dir>/keys/<connection id>/. The private key is only ever handed to ssh
// by path; the UI only reads the public key.
class ManagedKeyStore
{
public:
    explicit ManagedKeyStore(QString keysDirectory = defaultKeysDirectory(), QString sshKeygenPath = {});

    static QString defaultKeysDirectory();
    static QString buildComment(const QString& connectionName);
    static QString buildServerSetupCommand(const QString& publicKey);

    [[nodiscard]] QString keyDirectory(const QUuid& connectionId) const;
    [[nodiscard]] QString privateKeyPath(const QUuid& connectionId) const;
    [[nodiscard]] QString publicKeyPath(const QUuid& connectionId) const;
    [[nodiscard]] bool hasKey(const QUuid& connectionId) const;
    [[nodiscard]] QString readPublicKey(const QUuid& connectionId) const;
    [[nodiscard]] QString fingerprint(const QUuid& connectionId) const;

    // Throws std::runtime_error with a user-facing message on failure.
    void generate(const QUuid& connectionId, const QString& comment) const;
    void remove(const QUuid& connectionId) const;

private:
    [[nodiscard]] QString resolveSshKeygenPath() const;

    QString _keysDirectory;
    QString _sshKeygenPath;
};

} // namespace SimpleTunnelSSH::Core::Services
