package com.simpletunnelssh.android.core.tests

import com.simpletunnelssh.android.core.services.TunnelRuntimeService
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TunnelRuntimeServiceTests {

    @Test
    fun `identity file connections use publickey authentication only`() {
        assertEquals("publickey", TunnelRuntimeService.preferredAuthenticationsFor(" /tmp/id_ed25519 "))
    }

    @Test
    fun `connections without identity file keep password fallbacks`() {
        assertEquals("password,keyboard-interactive", TunnelRuntimeService.preferredAuthenticationsFor("  "))
    }

    @Test
    fun `connections that already succeeded keep reconnecting automatically`() {
        assertTrue(
            TunnelRuntimeService.shouldReconnectAutomatically(
                nextReconnectAttempt = 48,
                hasConnectedSuccessfully = true,
                failureMessage = "The SSH session closed.",
                authenticationPromptShown = false,
            ),
        )
    }

    @Test
    fun `initial connection failures still stop after the retry budget`() {
        assertFalse(
            TunnelRuntimeService.shouldReconnectAutomatically(
                nextReconnectAttempt = TunnelRuntimeService.MaxReconnectAttempts,
                hasConnectedSuccessfully = false,
                failureMessage = "Connection refused",
                authenticationPromptShown = false,
            ),
        )
    }

    @Test
    fun `authentication failures still require manual retry`() {
        assertFalse(
            TunnelRuntimeService.shouldReconnectAutomatically(
                nextReconnectAttempt = 1,
                hasConnectedSuccessfully = true,
                failureMessage = "Auth fail",
                authenticationPromptShown = true,
            ),
        )
    }
}