#pragma once

#include <optional>

#include <QDialog>

#include "Models/SshConnectionProfile.h"
#include "Services/ManagedKeyStore.h"

class QLabel;
class QLineEdit;
class QPlainTextEdit;
class QPushButton;
class QRadioButton;
class QSpinBox;
class QWidget;

namespace SimpleTunnelSSH::App
{

class ConnectionEditorForm final : public QDialog
{
    Q_OBJECT

public:
    ConnectionEditorForm(
        const SimpleTunnelSSH::Core::Models::SshConnectionProfile* connection,
        const SimpleTunnelSSH::Core::Services::ManagedKeyStore& keyStore,
        QWidget* parent = nullptr);

    [[nodiscard]] SimpleTunnelSSH::Core::Models::SshConnectionProfile result() const;

    static std::optional<SimpleTunnelSSH::Core::Models::SshConnectionProfile> showDialog(
        QWidget* owner,
        const SimpleTunnelSSH::Core::Models::SshConnectionProfile* connection,
        const SimpleTunnelSSH::Core::Services::ManagedKeyStore& keyStore);

private slots:
    void browseIdentityFile();
    void accept() override;
    void reject() override;

private:
    void updateAuthenticationUi();
    void generateKey(bool confirmOverwrite);
    void copyToClipboard(const QString& text, const QString& feedback);
    void discardKeyGeneratedInDialog();

    const SimpleTunnelSSH::Core::Services::ManagedKeyStore& _keyStore;
    QLineEdit* _nameEdit;
    QLineEdit* _hostEdit;
    QSpinBox* _portSpinBox;
    QLineEdit* _userEdit;
    QRadioButton* _passwordRadio;
    QRadioButton* _managedKeyRadio;
    QRadioButton* _customKeyRadio;
    QWidget* _customKeyPanel;
    QLineEdit* _identityFileEdit;
    QWidget* _managedKeyPanel;
    QWidget* _generatePanel;
    QWidget* _publicKeyPanel;
    QPlainTextEdit* _publicKeyEdit;
    QLabel* _fingerprintLabel;
    QLabel* _feedbackLabel;
    SimpleTunnelSSH::Core::Models::SshConnectionProfile _result;
    bool _hadKeyAtOpen { false };
    bool _keyGeneratedInDialog { false };
};

} // namespace SimpleTunnelSSH::App
