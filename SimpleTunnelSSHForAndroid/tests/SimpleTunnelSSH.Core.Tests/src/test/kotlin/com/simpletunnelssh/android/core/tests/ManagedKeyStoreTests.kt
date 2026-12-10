package com.simpletunnelssh.android.core.tests

import com.jcraft.jsch.JSch
import com.jcraft.jsch.KeyPair
import com.simpletunnelssh.android.core.services.ManagedKeyStore
import java.io.File
import java.nio.file.Files
import java.util.Base64
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ManagedKeyStoreTests {

    private fun withTempDirectory(block: (File) -> Unit) {
        val directory = Files.createTempDirectory("simpletunnelssh-keys-test-").toFile()
        try {
            block(directory)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `comment is sanitized`() {
        assertEquals("simpletunnelssh-My-Server--01_a.b", ManagedKeyStore.buildComment("My Server #01_a.b"))
    }

    @Test
    fun `server setup command appends the public key`() {
        assertEquals(
            "mkdir -p ~/.ssh && chmod 700 ~/.ssh && echo 'ssh-ed25519 AAAA test' >> ~/.ssh/authorized_keys && chmod 600 ~/.ssh/authorized_keys",
            ManagedKeyStore.buildServerSetupCommand("ssh-ed25519 AAAA test"),
        )
    }

    @Test
    fun `generate writes key files under keys directory and delete removes them`() = withTempDirectory { appDirectory ->
        val store = ManagedKeyStore(appDirectory)
        val connectionId = UUID.randomUUID()
        assertFalse(store.hasKey(connectionId))
        assertNull(store.readPublicKey(connectionId))

        val publicKey = store.generate(connectionId, ManagedKeyStore.buildComment("Prod DB"))

        val expectedDirectory = File(File(appDirectory, "keys"), connectionId.toString().lowercase())
        assertEquals(expectedDirectory, store.keyDirectory(connectionId))
        assertTrue(store.hasKey(connectionId))
        assertEquals(File(expectedDirectory, "id_ed25519"), store.privateKeyPath(connectionId))
        assertEquals(File(expectedDirectory, "id_ed25519.pub"), store.publicKeyPath(connectionId))
        assertTrue(publicKey.startsWith("ssh-ed25519 "))
        assertTrue(publicKey.endsWith(" simpletunnelssh-Prod-DB"))
        assertEquals(publicKey, store.readPublicKey(connectionId))
        assertTrue(store.privateKeyPath(connectionId).readText().startsWith("-----BEGIN OPENSSH PRIVATE KEY-----"))
        assertTrue(store.fingerprint(connectionId)!!.startsWith("SHA256:"))

        store.delete(connectionId)

        assertFalse(store.hasKey(connectionId))
        assertFalse(expectedDirectory.exists())
    }

    @Test
    fun `regenerate overwrites the previous key`() = withTempDirectory { appDirectory ->
        val store = ManagedKeyStore(appDirectory)
        val connectionId = UUID.randomUUID()

        val first = store.generate(connectionId, "first")
        val second = store.generate(connectionId, "second")

        assertTrue(first != second)
        assertEquals(second, store.readPublicKey(connectionId))
    }

    @Test
    fun `jsch loads the generated private key and its public key blob matches`() = withTempDirectory { appDirectory ->
        val store = ManagedKeyStore(appDirectory)
        val connectionId = UUID.randomUUID()
        val publicKey = store.generate(connectionId, ManagedKeyStore.buildComment("JSch check"))
        val expectedBlob = Base64.getDecoder().decode(publicKey.split(" ")[1])
        val privateKeyPath = store.privateKeyPath(connectionId).absolutePath

        val jsch = JSch()
        jsch.addIdentity(privateKeyPath)
        val identity = jsch.identityRepository.identities.single()
        assertContentEquals(expectedBlob, identity.publicKeyBlob)
        assertFalse(identity.isEncrypted)

        val keyPair = KeyPair.load(jsch, privateKeyPath)
        assertNotNull(keyPair)
        assertFalse(keyPair.isEncrypted)
        assertContentEquals(expectedBlob, keyPair.publicKeyBlob)
        assertEquals("simpletunnelssh-JSch-check", keyPair.publicKeyComment)

        val data = "challenge".toByteArray()
        val signature = keyPair.getSignature(data)
        assertTrue(signature.isNotEmpty())
        keyPair.dispose()
    }
}
