package com.simpletunnelssh.android.core.services

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale
import java.util.UUID
import org.bouncycastle.crypto.generators.Ed25519KeyPairGenerator
import org.bouncycastle.crypto.params.Ed25519KeyGenerationParameters
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters

/**
 * Stores one app-generated ed25519 key pair per connection under `<app dir>/keys/<connection id>/`.
 * The private key is written in the unencrypted OpenSSH `openssh-key-v1` format and never leaves this directory.
 */
class ManagedKeyStore(
    appDirectory: File,
    private val secureRandom: SecureRandom = SecureRandom(),
) {
    companion object {
        const val PrivateKeyFileName: String = "id_ed25519"
        const val PublicKeyFileName: String = "id_ed25519.pub"
        private const val KeyType: String = "ssh-ed25519"
        private const val AuthMagic: String = "openssh-key-v1"
        private const val PemHeader: String = "-----BEGIN OPENSSH PRIVATE KEY-----"
        private const val PemFooter: String = "-----END OPENSSH PRIVATE KEY-----"

        fun buildComment(connectionName: String): String {
            return "simpletunnelssh-" + connectionName.trim().replace(Regex("[^A-Za-z0-9._-]"), "-")
        }

        fun buildServerSetupCommand(publicKey: String): String {
            return "mkdir -p ~/.ssh && chmod 700 ~/.ssh && echo '${publicKey.trim()}' >> ~/.ssh/authorized_keys && chmod 600 ~/.ssh/authorized_keys"
        }

        /** OpenSSH-style fingerprint (`SHA256:<base64 without padding>`) of a `ssh-ed25519 AAAA... comment` line. */
        fun fingerprintOf(publicKeyLine: String): String? {
            val encodedBlob = publicKeyLine.trim().split(Regex("\\s+")).getOrNull(1) ?: return null
            val blob = runCatching { Base64.getDecoder().decode(encodedBlob) }.getOrNull() ?: return null
            val digest = MessageDigest.getInstance("SHA-256").digest(blob)
            return "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(digest)
        }
    }

    val keysDirectory: File = File(appDirectory, "keys")

    fun keyDirectory(connectionId: UUID): File = File(keysDirectory, connectionId.toString().lowercase(Locale.US))

    fun privateKeyPath(connectionId: UUID): File = File(keyDirectory(connectionId), PrivateKeyFileName)

    fun publicKeyPath(connectionId: UUID): File = File(keyDirectory(connectionId), PublicKeyFileName)

    fun hasKey(connectionId: UUID): Boolean = privateKeyPath(connectionId).isFile && publicKeyPath(connectionId).isFile

    /** Generates (overwriting any existing key) a new key pair and returns the public key line. */
    fun generate(connectionId: UUID, comment: String): String {
        val generator = Ed25519KeyPairGenerator()
        generator.init(Ed25519KeyGenerationParameters(secureRandom))
        val keyPair = generator.generateKeyPair()
        val privateKey = keyPair.private as Ed25519PrivateKeyParameters
        val publicKey = keyPair.public as Ed25519PublicKeyParameters
        val publicKeyBlob = buildPublicKeyBlob(publicKey.encoded)
        val publicKeyLine = "$KeyType ${Base64.getEncoder().encodeToString(publicKeyBlob)} $comment".trim()

        val directory = keyDirectory(connectionId)
        val privateFile = privateKeyPath(connectionId)
        val publicFile = publicKeyPath(connectionId)
        privateFile.delete()
        publicFile.delete()
        directory.mkdirs()
        restrictToOwner(directory, isDirectory = true)

        privateFile.writeText(buildPrivateKeyPem(privateKey.encoded, publicKey.encoded, publicKeyBlob, comment), Charsets.US_ASCII)
        restrictToOwner(privateFile, isDirectory = false)
        publicFile.writeText(publicKeyLine + "\n", Charsets.UTF_8)

        return publicKeyLine
    }

    fun readPublicKey(connectionId: UUID): String? {
        val file = publicKeyPath(connectionId)

        if (!file.isFile) {
            return null
        }

        return runCatching {
            file.readLines(Charsets.UTF_8).map { it.trim() }.firstOrNull { it.isNotEmpty() }
        }.getOrNull()
    }

    fun fingerprint(connectionId: UUID): String? = readPublicKey(connectionId)?.let { fingerprintOf(it) }

    fun delete(connectionId: UUID) {
        keyDirectory(connectionId).deleteRecursively()
    }

    private fun buildPublicKeyBlob(publicKey: ByteArray): ByteArray {
        return sshBuffer {
            writeSshString(KeyType.toByteArray(Charsets.US_ASCII))
            writeSshString(publicKey)
        }
    }

    private fun buildPrivateKeyPem(seed: ByteArray, publicKey: ByteArray, publicKeyBlob: ByteArray, comment: String): String {
        val checkInt = secureRandom.nextInt()
        val privateSection = ByteArrayOutputStream()
        DataOutputStream(privateSection).apply {
            writeInt(checkInt)
            writeInt(checkInt)
            writeSshString(KeyType.toByteArray(Charsets.US_ASCII))
            writeSshString(publicKey)
            writeSshString(seed + publicKey)
            writeSshString(comment.toByteArray(Charsets.UTF_8))
            var padding = 1
            while (privateSection.size() % 8 != 0) {
                writeByte(padding++)
            }
            flush()
        }

        val document = sshBuffer {
            write(AuthMagic.toByteArray(Charsets.US_ASCII))
            writeByte(0)
            writeSshString("none".toByteArray(Charsets.US_ASCII))
            writeSshString("none".toByteArray(Charsets.US_ASCII))
            writeSshString(ByteArray(0))
            writeInt(1)
            writeSshString(publicKeyBlob)
            writeSshString(privateSection.toByteArray())
        }

        val body = Base64.getEncoder().encodeToString(document).chunked(70).joinToString(separator = "\n")
        return "$PemHeader\n$body\n$PemFooter\n"
    }

    private fun restrictToOwner(file: File, isDirectory: Boolean) {
        runCatching {
            file.setReadable(false, false)
            file.setWritable(false, false)
            file.setExecutable(false, false)
            file.setReadable(true, true)
            file.setWritable(true, true)
            if (isDirectory) {
                file.setExecutable(true, true)
            }
        }
    }

    private inline fun sshBuffer(block: DataOutputStream.() -> Unit): ByteArray {
        val buffer = ByteArrayOutputStream()
        DataOutputStream(buffer).apply {
            block()
            flush()
        }
        return buffer.toByteArray()
    }

    private fun DataOutputStream.writeSshString(value: ByteArray) {
        writeInt(value.size)
        write(value)
    }
}
