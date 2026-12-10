#include "TestRegistry.h"

#include <stdexcept>

#include <QDir>
#include <QFile>
#include <QJsonArray>
#include <QJsonDocument>
#include <QJsonObject>
#include <QSet>
#include <QTemporaryDir>

#include <arpa/inet.h>
#include <netinet/in.h>
#include <sys/socket.h>
#include <unistd.h>

#include "Models/ActiveForward.h"
#include "Models/AppConfiguration.h"
#include "Models/SshConnectionProfile.h"
#include "Models/TunnelGroup.h"
#include "Models/TunnelPort.h"
#include "Services/JsonConfigurationStore.h"
#include "Services/ManagedKeyStore.h"
#include "Services/PortConflictDetector.h"
#include "Services/SshCommandBuilder.h"
#include "Services/TunnelRuntimeManager.h"

namespace SimpleTunnelSSH::Core::Tests
{

namespace
{

using namespace SimpleTunnelSSH::Core::Models;
using namespace SimpleTunnelSSH::Core::Services;

void expect(bool condition, const char* message)
{
    if (!condition)
    {
        throw std::runtime_error(message);
    }
}

TunnelGroup buildGroup(const QString& name, int localPort)
{
    TunnelGroup group;
    group.name = name;
    group.ports = { TunnelPort { QUuid::createUuid(), {}, true, localPort, QStringLiteral("localhost"), localPort } };
    return group;
}

ActiveForward buildForward(const QUuid& connectionId, const QString& connectionName, const QString& groupName, int localPort)
{
    ActiveForward forward;
    forward.connectionId = connectionId;
    forward.connectionName = connectionName;
    forward.groupId = QUuid::createUuid();
    forward.groupName = groupName;
    forward.localPort = localPort;
    return forward;
}

void runConflictTests()
{
    const auto candidateId = QUuid::createUuid();
    const auto otherId = QUuid::createUuid();
    const auto alwaysAvailable = [](int) { return true; };

    {
        const auto conflicts = PortConflictDetector::detectForActivation(
            candidateId,
            { buildGroup(QStringLiteral("Web"), 8080) },
            { buildForward(otherId, QStringLiteral("Production"), QStringLiteral("Backend"), 8080) },
            alwaysAvailable);
        expect(conflicts.size() == 1, "Expected one conflict with another running connection.");
        expect(conflicts.first().kind == PortConflictKind::OtherConnection, "Expected an OtherConnection conflict.");
        expect(conflicts.first().otherConnectionName == QStringLiteral("Production"), "Expected the other connection name.");
        const auto message = PortConflictDetector::buildMessage(conflicts);
        expect(message.contains(QStringLiteral("Local port 8080 is already used by connection 'Production' (group 'Backend').")),
               "Expected a clear message naming the other connection.");
    }

    {
        const auto conflicts = PortConflictDetector::detectForActivation(
            candidateId,
            { buildGroup(QStringLiteral("Database"), 5432) },
            {},
            [](int port) { return port != 5432; });
        expect(conflicts.size() == 1 && conflicts.first().kind == PortConflictKind::System, "Expected a System conflict.");
        expect(PortConflictDetector::buildMessage(conflicts).contains(QStringLiteral("already in use by another program")),
               "Expected the system conflict message.");
    }

    {
        // Ports already forwarded by the same connection (re-apply) must not be probed.
        auto probed = false;
        const auto conflicts = PortConflictDetector::detectForActivation(
            candidateId,
            { buildGroup(QStringLiteral("Database"), 5432) },
            { buildForward(candidateId, QStringLiteral("Self"), QStringLiteral("Database"), 5432) },
            [&probed](int) { probed = true; return false; });
        expect(conflicts.isEmpty(), "Expected no conflict for the connection's own running ports.");
        expect(!probed, "Expected own running ports not to be probed.");
    }

    {
        auto first = buildGroup(QStringLiteral("A"), 3000);
        auto second = buildGroup(QStringLiteral("B"), 3000);
        const auto conflicts = PortConflictDetector::detectForActivation(candidateId, { first, second }, {}, alwaysAvailable);
        expect(conflicts.size() == 1 && conflicts.first().kind == PortConflictKind::SameConnection,
               "Expected same-connection conflicts to still be reported.");
        expect(PortConflictDetector::buildMessage(conflicts).contains(QStringLiteral("used by both groups 'A' and 'B' of this connection")),
               "Expected the same-connection message.");
    }

    {
        // Real probe: a listening socket makes the port unavailable.
        const auto socketDescriptor = ::socket(AF_INET, SOCK_STREAM, 0);
        sockaddr_in address {};
        address.sin_family = AF_INET;
        address.sin_port = 0;
        address.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
        expect(::bind(socketDescriptor, reinterpret_cast<sockaddr*>(&address), sizeof(address)) == 0, "Expected test socket to bind.");
        expect(::listen(socketDescriptor, 1) == 0, "Expected test socket to listen.");
        socklen_t length = sizeof(address);
        ::getsockname(socketDescriptor, reinterpret_cast<sockaddr*>(&address), &length);
        const int port = ntohs(address.sin_port);
        expect(!PortConflictDetector::isLocalPortAvailable(port), "Expected a listening port to be reported as unavailable.");
        ::close(socketDescriptor);
        expect(PortConflictDetector::isLocalPortAvailable(port), "Expected a released port to be available again.");
    }
}

void runCommandBuilderTests()
{
    SshConnectionProfile connection;
    connection.host = QStringLiteral("example.com");
    connection.userName = QStringLiteral("root");
    const QList<TunnelGroup> groups { buildGroup(QStringLiteral("Web"), 8080) };

    connection.identityFilePath = QStringLiteral("/keys/custom");
    auto arguments = SshCommandBuilder::buildArguments(connection, groups);
    expect(arguments.contains(QStringLiteral("/keys/custom")), "Expected the custom identity file.");
    expect(!arguments.contains(QStringLiteral("IdentitiesOnly=yes")), "Expected custom keys to keep the default identity behavior.");

    connection.useManagedKey = true;
    connection.identityFilePath = QStringLiteral("/keys/managed/id_ed25519");
    arguments = SshCommandBuilder::buildArguments(connection, groups);
    const auto identityIndex = arguments.indexOf(QStringLiteral("-i"));
    expect(identityIndex >= 0 && arguments.value(identityIndex + 1) == QStringLiteral("/keys/managed/id_ed25519"), "Expected the managed key path.");
    expect(arguments.contains(QStringLiteral("IdentitiesOnly=yes")), "Expected IdentitiesOnly for managed keys.");
    expect(arguments.contains(QStringLiteral("ControlMaster=no")) && arguments.contains(QStringLiteral("ControlPath=none")),
           "Expected connection multiplexing to be disabled so each tunnel owns its ssh process.");
}

void runConfigurationTests()
{
    QTemporaryDir directory;
    expect(directory.isValid(), "Expected a temporary directory.");
    const auto path = directory.filePath(QStringLiteral("config.json"));
    JsonConfigurationStore store(path);

    AppConfiguration configuration;
    SshConnectionProfile connection;
    connection.name = QStringLiteral("Managed");
    connection.host = QStringLiteral("example.com");
    connection.userName = QStringLiteral("root");
    connection.useManagedKey = true;
    configuration.connections.append(connection);
    store.save(configuration);

    const auto loaded = store.load();
    expect(loaded.connections.size() == 1 && loaded.connections.first().useManagedKey, "Expected useManagedKey to round-trip.");

    QFile file(path);
    expect(file.open(QIODevice::ReadOnly), "Expected to read the saved config.");
    auto root = QJsonDocument::fromJson(file.readAll()).object();
    file.close();
    expect(!QString::fromUtf8(QJsonDocument(root).toJson()).contains(QStringLiteral("PRIVATE KEY")), "Expected no private key material in the config.");

    // Old configs without the field default to false.
    auto connections = root.value(QStringLiteral("connections")).toArray();
    auto first = connections.first().toObject();
    first.remove(QStringLiteral("useManagedKey"));
    connections.replace(0, first);
    root.insert(QStringLiteral("connections"), connections);
    expect(file.open(QIODevice::WriteOnly | QIODevice::Truncate), "Expected to rewrite the config.");
    file.write(QJsonDocument(root).toJson());
    file.close();
    expect(!store.load().connections.first().useManagedKey, "Expected missing useManagedKey to default to false.");
}

void runManagedKeyStoreTests()
{
    expect(ManagedKeyStore::buildComment(QStringLiteral("My Prod (EU)")) == QStringLiteral("simpletunnelssh-My-Prod--EU-"),
           "Expected the comment to be sanitized.");

    QTemporaryDir directory;
    ManagedKeyStore store(directory.path());
    const auto connectionId = QUuid::createUuid();
    expect(!store.hasKey(connectionId), "Expected no key before generation.");

    store.generate(connectionId, ManagedKeyStore::buildComment(QStringLiteral("Test")));
    expect(store.hasKey(connectionId), "Expected key files after generation.");
    expect(store.keyDirectory(connectionId).endsWith(connectionId.toString(QUuid::WithoutBraces).toLower()), "Expected lowercase id folder.");

    const auto publicKey = store.readPublicKey(connectionId);
    expect(publicKey.startsWith(QStringLiteral("ssh-ed25519 ")), "Expected an ed25519 public key.");
    expect(publicKey.endsWith(QStringLiteral(" simpletunnelssh-Test")), "Expected the key comment.");
    expect(store.fingerprint(connectionId).startsWith(QStringLiteral("SHA256:")), "Expected a SHA256 fingerprint.");
    expect((QFile::permissions(store.privateKeyPath(connectionId)) & (QFileDevice::ReadGroup | QFileDevice::ReadOther)) == 0,
           "Expected the private key to be readable only by the owner.");
    expect(ManagedKeyStore::buildServerSetupCommand(publicKey).contains(QStringLiteral("echo '%1' >> ~/.ssh/authorized_keys").arg(publicKey)),
           "Expected the setup command to append the public key.");

    const auto firstKey = publicKey;
    store.generate(connectionId, ManagedKeyStore::buildComment(QStringLiteral("Test")));
    expect(store.readPublicKey(connectionId) != firstKey, "Expected regenerate to produce a new key.");

    store.remove(connectionId);
    expect(!QDir(store.keyDirectory(connectionId)).exists(), "Expected remove to delete the key folder.");
}

void runRuntimeManagerTests()
{
    TunnelRuntimeManager manager;

    auto buildConnection = [](const QString& name) {
        SshConnectionProfile connection;
        connection.name = name;
        connection.host = QStringLiteral("127.0.0.1");
        connection.port = 1;
        connection.userName = QStringLiteral("nobody");
        return connection;
    };

    const auto first = buildConnection(QStringLiteral("First"));
    const auto second = buildConnection(QStringLiteral("Second"));
    manager.activate(first, { buildGroup(QStringLiteral("A"), 47811) });
    manager.activate(second, { buildGroup(QStringLiteral("B"), 47812) });

    expect(manager.isSessionDesired(first.id) && manager.isSessionDesired(second.id), "Expected both connections to run together.");
    expect(manager.desiredSessionCount() == 2, "Expected two running sessions.");

    QSet<int> forwardedPorts;

    for (const auto& forward : manager.activeForwards())
    {
        forwardedPorts.insert(forward.localPort);
    }

    expect(forwardedPorts == QSet<int>({ 47811, 47812 }), "Expected active forwards from both connections.");

    manager.deactivate(first.id);
    expect(!manager.hasSession(first.id) && manager.isSessionDesired(second.id), "Expected deactivating one to keep the other.");

    bool sawPrefixedLog = false;

    for (const auto& entry : manager.recentLogs())
    {
        sawPrefixedLog = sawPrefixedLog || entry.message.startsWith(QStringLiteral("[Second] "));
    }

    expect(sawPrefixedLog, "Expected log entries prefixed with the connection name.");

    manager.deactivateAll();
    expect(manager.sessionConnectionIds().isEmpty(), "Expected no sessions after Disconnect all.");
}

} // namespace

int runMultiConnectionTests()
{
    runConflictTests();
    runCommandBuilderTests();
    runConfigurationTests();
    runManagedKeyStoreTests();
    runRuntimeManagerTests();
    return 0;
}

} // namespace SimpleTunnelSSH::Core::Tests
