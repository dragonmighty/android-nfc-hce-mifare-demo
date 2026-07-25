package com.example.nfcpoc.card

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PreparedCredentialRegistryTest {
    @Test
    fun observerIsInstalledBeforePublishReturns() {
        val registry = PreparedCredentialRegistry<String>()
        var installed: String? = null
        registry.observe { installed = it }

        assertNull(registry.current())
        registry.publish("signer-ready")

        assertEquals("signer-ready", installed)
        assertEquals("signer-ready", registry.current())
    }

    @Test
    fun existingCredentialIsInstalledBeforeObserveReturns() {
        val registry = PreparedCredentialRegistry<String>()
        registry.publish("signer-ready")
        var callbackReturned = false

        registry.observe {
            assertEquals("signer-ready", it)
            callbackReturned = true
        }

        assertTrue(callbackReturned)
    }

    @Test
    fun cancelledObserverIsNotInstalled() {
        val registry = PreparedCredentialRegistry<String>()
        var callbackCalled = false
        val observation = registry.observe { callbackCalled = true }

        observation.cancel()
        registry.publish("signer-ready")

        assertFalse(callbackCalled)
    }
}
