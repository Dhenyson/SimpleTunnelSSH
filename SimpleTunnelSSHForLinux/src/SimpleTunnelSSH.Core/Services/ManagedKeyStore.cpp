#include "Services/ManagedKeyStore.h"

#include <stdexcept>

#include <QDir>
#include <QFile>
#include <QFileInfo>
#include <QProcess>
#include <QRegularExpression>
#include <QStandardPaths>

#include "Infrastructure/AppPaths.h"

namespace SimpleTunnelSSH::Core::Services
{

namespace
{

constexpr auto PrivateKeyFileName = "id_ed25519";
constexpr auto PublicKeyFileName = "id_ed25519.pub";
constexpr int SshKeygenTimeoutMilliseconds = 15000;

QString connectionFolderName(const QUuid& connectionId)
{
    return connectionId.toString(QUuid::WithoutBraces).toLower();
}

} // namespace

ManagedKeyStore::ManagedKeyStore(QString keysDirectory, QString sshKeygenPath)
    : _keysDirectory(std::move(keysDirectory))
    , _sshKeygenPath(std::move(sshKeygenPath))
{
}

QString ManagedKeyStore::defaultKeysDirectory()
{
    return QDir(Infrastructure::AppPaths::getAppDirectory()).filePath(QStringLiteral("keys"));
}

QString ManagedKeyStore::buildComment(const QString& connectionName)
{
    static const QRegularExpression invalidCharacters(QStringLiteral("[^A-Za-z0-9._-]"));
    auto sanitized = connectionName.trimmed();
    sanitized.replace(invalidCharacters, QStringLiteral("-"));
    return sanitized.isEmpty()
        ? QStringLiteral("simpletunnelssh")
        : QStringLiteral("simpletunnelssh-%1").arg(sanitized);
}

QString ManagedKeyStore::buildServerSetupCommand(const QString& publicKey)
{
    return QStringLiteral("mkdir -p ~/.ssh && chmod 700 ~/.ssh && echo '%1' >> ~/.ssh/authorized_keys && chmod 600 ~/.ssh/authorized_keys")
        .arg(publicKey.trimmed());
}

QString ManagedKeyStore::keyDirectory(const QUuid& connectionId) const
{
    return QDir(_keysDirectory).filePath(connectionFolderName(connectionId));
}

QString ManagedKeyStore::privateKeyPath(const QUuid& connectionId) const
{
    return QDir(keyDirectory(connectionId)).filePath(QString::fromLatin1(PrivateKeyFileName));
}

QString ManagedKeyStore::publicKeyPath(const QUuid& connectionId) const
{
    return QDir(keyDirectory(connectionId)).filePath(QString::fromLatin1(PublicKeyFileName));
}

bool ManagedKeyStore::hasKey(const QUuid& connectionId) const
{
    return !connectionId.isNull()
        && QFileInfo::exists(privateKeyPath(connectionId))
        && QFileInfo::exists(publicKeyPath(connectionId));
}

QString ManagedKeyStore::readPublicKey(const QUuid& connectionId) const
{
    QFile file(publicKeyPath(connectionId));

    if (!file.open(QIODevice::ReadOnly | QIODevice::Text))
    {
        return {};
    }

    return QString::fromUtf8(file.readAll()).trimmed();
}

QString ManagedKeyStore::fingerprint(const QUuid& connectionId) const
{
    if (!hasKey(connectionId))
    {
        return {};
    }

    QProcess process;
    process.start(resolveSshKeygenPath(), { QStringLiteral("-l"), QStringLiteral("-f"), publicKeyPath(connectionId) });

    if (!process.waitForFinished(SshKeygenTimeoutMilliseconds) || process.exitCode() != 0)
    {
        return {};
    }

    // Output: "256 SHA256:xxxx comment (ED25519)"
    const auto parts = QString::fromUtf8(process.readAllStandardOutput()).trimmed().split(QLatin1Char(' '), Qt::SkipEmptyParts);
    return parts.size() >= 2 ? parts[1] : QString {};
}

void ManagedKeyStore::generate(const QUuid& connectionId, const QString& comment) const
{
    if (connectionId.isNull())
    {
        throw std::runtime_error("The connection does not have an id yet.");
    }

    const auto directoryPath = keyDirectory(connectionId);

    if (!QDir().mkpath(directoryPath))
    {
        throw std::runtime_error(QStringLiteral("Unable to create the key folder '%1'.").arg(directoryPath).toStdString());
    }

    QFile::setPermissions(directoryPath, QFileDevice::ReadOwner | QFileDevice::WriteOwner | QFileDevice::ExeOwner);

    const auto privatePath = privateKeyPath(connectionId);
    const auto publicPath = publicKeyPath(connectionId);
    QFile::remove(privatePath);
    QFile::remove(publicPath);

    QProcess process;
    process.setProcessChannelMode(QProcess::MergedChannels);
    process.start(resolveSshKeygenPath(), {
        QStringLiteral("-q"),
        QStringLiteral("-t"), QStringLiteral("ed25519"),
        QStringLiteral("-N"), QString {},
        QStringLiteral("-C"), comment,
        QStringLiteral("-f"), privatePath,
    });

    if (!process.waitForStarted(5000))
    {
        throw std::runtime_error("Unable to run ssh-keygen. Make sure the OpenSSH client is installed.");
    }

    if (!process.waitForFinished(SshKeygenTimeoutMilliseconds))
    {
        process.kill();
        process.waitForFinished(2000);
        throw std::runtime_error("ssh-keygen did not finish in time.");
    }

    const auto output = QString::fromUtf8(process.readAll()).trimmed();

    if (process.exitStatus() != QProcess::NormalExit || process.exitCode() != 0 || !hasKey(connectionId))
    {
        QFile::remove(privatePath);
        QFile::remove(publicPath);
        throw std::runtime_error((output.isEmpty()
            ? QStringLiteral("ssh-keygen failed with exit code %1.").arg(process.exitCode())
            : QStringLiteral("ssh-keygen failed: %1").arg(output)).toStdString());
    }

    QFile::setPermissions(privatePath, QFileDevice::ReadOwner | QFileDevice::WriteOwner);
}

void ManagedKeyStore::remove(const QUuid& connectionId) const
{
    if (connectionId.isNull())
    {
        return;
    }

    QDir(keyDirectory(connectionId)).removeRecursively();
}

QString ManagedKeyStore::resolveSshKeygenPath() const
{
    if (!_sshKeygenPath.trimmed().isEmpty())
    {
        return _sshKeygenPath;
    }

    const auto executable = QStandardPaths::findExecutable(QStringLiteral("ssh-keygen"));
    return executable.trimmed().isEmpty() ? QStringLiteral("ssh-keygen") : executable;
}

} // namespace SimpleTunnelSSH::Core::Services
