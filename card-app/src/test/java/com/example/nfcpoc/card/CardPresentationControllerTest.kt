package com.example.nfcpoc.card

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CardPresentationControllerTest {
    private val scheduler = FakeScheduler()
    private val rendered = mutableListOf<CardDemoPresentation>()
    private val controller = CardPresentationController(scheduler, true, rendered::add)

    @Test
    fun cardHeroIsBoundedForPortraitHierarchy() {
        assertEquals(280, CARD_HERO_MAX_WIDTH_DP)
        assertEquals(176, CARD_HERO_MAX_HEIGHT_DP)
        assertTrue(CARD_HERO_MAX_WIDTH_DP * 2 >= CARD_HERO_MAX_HEIGHT_DP * 3)
    }

    @Test
    fun hexIsUppercaseGroupedAndWrapsAfterThreeGroups() {
        assertEquals(
            "0123 4567 89AB\nCDEF 0123 4567\n89AB CDEF",
            groupedHexForDisplay("0123456789abcdef0123456789abcdef"),
        )
        assertEquals("04A1 B2C3 D4", groupedHexForDisplay("04a1b2c3d4"))
    }

    @Test
    fun preparingHasExactProcessingPresentationAndNoTimer() {
        controller.onStart()

        assertEquals("PREPARING", rendered.last().state)
        assertEquals("Preparing credential", rendered.last().description)
        assertEquals("—", rendered.last().displayId)
        assertEquals("#075985", rendered.last().tone.backgroundHex)
        assertTrue(scheduler.pending().isEmpty())
    }

    @Test
    fun readyRetainsOwnIdAndShowsExactBundleOnlyInDebug() {
        controller.onStart()
        controller.credentialReady(ID, BUNDLE)

        assertEquals("READY", rendered.last().state)
        assertEquals(GROUPED_ID, rendered.last().displayId)
        assertEquals("#0B3A67", rendered.last().tone.backgroundHex)
        assertEquals(BUNDLE, rendered.last().enrollmentBundle)

        val releaseRendered = mutableListOf<CardDemoPresentation>()
        val release = CardPresentationController(FakeScheduler(), false, releaseRendered::add)
        release.onStart()
        release.credentialReady(ID, BUNDLE)
        assertNull(releaseRendered.last().enrollmentBundle)
    }

    @Test
    fun debugServiceReadyWaitsForEnrollmentBundleWithoutLosingGeneratedId() {
        controller.onStart()

        controller.serviceEvent("READY:$ID")

        assertEquals("PREPARING", rendered.last().state)
        assertEquals(GROUPED_ID, rendered.last().displayId)
        assertNull(rendered.last().enrollmentBundle)

        controller.credentialReady(ID, BUNDLE)
        assertEquals("READY", rendered.last().state)
        assertEquals(BUNDLE, rendered.last().enrollmentBundle)
    }

    @Test
    fun preparedCredentialRecoversPersistentUnavailablePresentation() {
        controller.onStart()
        controller.unavailable()
        assertEquals("UNAVAILABLE", rendered.last().state)

        controller.credentialReady(ID, BUNDLE)

        assertEquals("READY", rendered.last().state)
        assertEquals(GROUPED_ID, rendered.last().displayId)
    }

    @Test
    fun unavailableWithPreparedCredentialRetainsIdWithoutClaimingReady() {
        controller.onStart()

        controller.credentialUnavailable(
            ID,
            BUNDLE,
            "NFC is disabled. Enable NFC to present this credential.",
        )

        assertEquals("UNAVAILABLE", rendered.last().state)
        assertEquals(GROUPED_ID, rendered.last().displayId)
        assertEquals("#8B1E2D", rendered.last().tone.backgroundHex)
        assertTrue(rendered.last().description.contains("NFC is disabled"))
        assertNull(rendered.last().enrollmentBundle)
        assertTrue(scheduler.pending().isEmpty())
    }

    @Test
    fun nfcDisabledStillAllowsCredentialPreparationButNotRfReadiness() {
        val decision = cardCapabilityDecision(
            hasHceFeature = true,
            hasNfcAdapter = true,
            nfcEnabled = false,
        )

        assertTrue(decision.canPrepareCredential)
        assertFalse(decision.rfReady)
    }

    @Test
    fun interruptedBackgroundTransitionStartsFromActuallyRenderedColor() {
        val initial = 0xFF075985.toInt()
        val success = 0xFF0B5D3B.toInt()
        val midpoint = 0xFF096B60.toInt()
        val failure = 0xFF8B1E2D.toInt()
        val transition = CardBackgroundTransition(initial)

        assertEquals(initial, transition.begin(success))
        transition.recordRendered(midpoint)
        assertEquals(midpoint, transition.begin(failure))
        assertEquals(failure, transition.targetColor)
        assertNull(transition.begin(failure))
    }

    @Test
    fun serviceStatesMapToVisibleStatesAndRetainCredential() {
        controller.onStart()
        controller.credentialReady(ID, BUNDLE)

        controller.serviceEvent("SELECTED")
        assertEquals("AUTHENTICATING", rendered.last().state)
        assertEquals("#075985", rendered.last().tone.backgroundHex)
        assertEquals(GROUPED_ID, rendered.last().displayId)
        assertNull(rendered.last().enrollmentBundle)

        controller.serviceEvent("AUTHENTICATING")
        assertTrue(rendered.last().description.contains("Signing"))

        controller.serviceEvent("AUTHENTICATED")
        assertEquals("AUTHENTICATED", rendered.last().state)
        assertEquals("#0B5D3B", rendered.last().tone.backgroundHex)
        assertEquals(GROUPED_ID, rendered.last().displayId)
        assertTrue(rendered.last().description.contains("10 seconds"))

        controller.serviceEvent("APDU_ERROR:6985")
        assertEquals("FAILED", rendered.last().state)
        assertEquals("#8B1E2D", rendered.last().tone.backgroundHex)
        assertEquals(GROUPED_ID, rendered.last().displayId)
    }

    @Test
    fun terminalResetOccursAtExactlyTenSeconds() {
        readyThenAuthenticated()

        scheduler.advanceBy(9_999)
        assertEquals("AUTHENTICATED", rendered.last().state)

        scheduler.advanceBy(1)
        assertEquals("READY", rendered.last().state)
        assertEquals(GROUPED_ID, rendered.last().displayId)
        assertEquals(BUNDLE, rendered.last().enrollmentBundle)
    }

    @Test
    fun newerEventReplacesTimerAndForcedOldCallbackCannotResetIt() {
        readyThenAuthenticated()
        val old = scheduler.pending().single()

        controller.serviceEvent("AUTHENTICATING")
        assertTrue(old.cancelled)
        controller.serviceEvent("APDU_ERROR:6985")
        assertEquals("FAILED", rendered.last().state)

        old.forceRun()
        assertEquals("FAILED", rendered.last().state)
        scheduler.advanceBy(10_000)
        assertEquals("READY", rendered.last().state)
    }

    @Test
    fun onStopCancelsAndForcedLateCallbackCannotOverwriteNewStart() {
        readyThenAuthenticated()
        val old = scheduler.pending().single()

        controller.onStop()
        assertTrue(old.cancelled)
        controller.onStart()
        controller.serviceEvent("AUTHENTICATING")
        old.forceRun()

        assertEquals("AUTHENTICATING", rendered.last().state)
    }

    @Test
    fun persistentFailuresNeverResetButRecoverableFailureDoes() {
        controller.onStart()
        controller.keyError("KeyStoreException")
        assertEquals("FAILED", rendered.last().state)
        assertTrue(scheduler.pending().isEmpty())

        controller.unavailable()
        assertEquals("UNAVAILABLE", rendered.last().state)
        assertTrue(scheduler.pending().isEmpty())

        controller.credentialReady(ID, BUNDLE)
        controller.serviceEvent("FAILED:SESSION_DEACTIVATED")
        assertEquals("FAILED", rendered.last().state)
        assertEquals(1, scheduler.pending().count { !it.cancelled })
    }

    @Test
    fun visualResetHasNoHceSessionDependency() {
        val responses = mutableListOf<ByteArray>()
        var completion: ((Result<ByteArray>) -> Unit)? = null
        val hceSession = HceSessionController(responses::add) { }
        hceSession.setSigner(object : ChallengeSigner {
            override val credentialId = ByteArray(16)
            override fun sign(
                challenge: ByteArray,
                completionCallback: (Result<ByteArray>) -> Unit,
            ): Cancellation {
                completion = completionCallback
                return Cancellation { }
            }
        })
        hceSession.process(com.example.nfcpoc.protocol.NfcPocProtocol.selectAidCommand)
        hceSession.process(com.example.nfcpoc.protocol.NfcPocProtocol.authCommand(ByteArray(32)))
        readyThenAuthenticated()

        scheduler.advanceBy(10_000)
        completion?.invoke(Result.success(byteArrayOf(0x30, 0x06, 0x02, 0x01, 1, 0x02, 0x01, 1)))

        assertEquals("READY", rendered.last().state)
        assertEquals(1, responses.size)
    }

    private fun readyThenAuthenticated() {
        controller.onStart()
        controller.credentialReady(ID, BUNDLE)
        controller.serviceEvent("AUTHENTICATED")
    }

    private class FakeScheduler : CardPresentationScheduler {
        private var now = 0L
        private val entries = mutableListOf<Entry>()

        override fun schedule(delayMs: Long, callback: () -> Unit): Cancellation {
            val entry = Entry(now + delayMs, callback)
            entries += entry
            return Cancellation { entry.cancelled = true }
        }

        fun pending() = entries.filter { !it.ran && !it.cancelled }

        fun advanceBy(delta: Long) {
            now += delta
            entries.filter { !it.ran && !it.cancelled && it.deadline <= now }
                .sortedBy { it.deadline }
                .forEach { it.runNormally() }
        }

        class Entry(
            val deadline: Long,
            private val callback: () -> Unit,
            var cancelled: Boolean = false,
            var ran: Boolean = false,
        ) {
            fun runNormally() {
                if (cancelled || ran) return
                ran = true
                callback()
            }

            fun forceRun() {
                ran = true
                callback()
            }
        }
    }

    companion object {
        private const val ID = "0123456789ABCDEF0123456789ABCDEF"
        private const val GROUPED_ID = "0123 4567 89AB\nCDEF 0123 4567\n89AB CDEF"
        private const val BUNDLE = "NFC-HCE-POC-ENROLL-v1:0123456789ABCDEF0123456789ABCDEF:PUBLIC"
    }
}
