package com.example.nfcpoc.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.Closeable
import java.util.concurrent.FutureTask
import java.util.concurrent.atomic.AtomicInteger

class ReaderPresentationTest {
    @Test fun `reader role hero stays within the specified secondary bounds`() {
        assertEquals(280, MainActivity.HERO_MAX_WIDTH_DP)
        assertEquals(176, MainActivity.HERO_MAX_HEIGHT_DP)
    }

    @Test fun `hex display groups four characters and wraps after three groups`() {
        assertEquals("04A1 B2C3 D4", ReaderPresentationFactory.groupHexForDisplay("04a1b2c3d4"))
        assertEquals(
            "0011 2233 4455\n6677 8899 AABB\nCCDD EEFF",
            ReaderPresentationFactory.groupHexForDisplay("00112233445566778899aabbccddeeff"),
        )
    }

    @Test fun `operational states use exact palette and never retain a result ID`() {
        val disabled = ReaderPresentationFactory.operational(false, true, null)
        assertEquals(ReaderDemoState.NFC_DISABLED, disabled.state)
        assertEquals(ReaderPresentationFactory.FAILURE_COLOR, disabled.color)
        assertEquals(ReaderPresentationFactory.NO_VERIFIED_ID, disabled.displayId)

        val noCredential = ReaderPresentationFactory.operational(true, false, "ADB enrollment")
        assertEquals(ReaderDemoState.NO_CREDENTIAL, noCredential.state)
        assertEquals(ReaderPresentationFactory.READY_COLOR, noCredential.color)
        assertTrue(noCredential.description.contains("Physical UID reading is ready"))
        assertTrue(noCredential.description.contains("ADB enrollment"))

        val ready = ReaderPresentationFactory.operational(true, true, null)
        assertEquals(ReaderDemoState.READY, ready.state)
        assertEquals(ReaderPresentationFactory.READY_COLOR, ready.color)
        assertEquals(ReaderPresentationFactory.NO_VERIFIED_ID, ready.displayId)

        val reading = ReaderPresentationFactory.reading()
        assertEquals(ReaderDemoState.READING, reading.state)
        assertEquals(ReaderPresentationFactory.PROCESSING_COLOR, reading.color)
        assertEquals(ReaderPresentationFactory.NO_VERIFIED_ID, reading.displayId)
    }

    @Test fun `terminal mapping exposes only trustworthy IDs and distinguishes routes without color alone`() {
        val physical = ReaderPresentationFactory.terminal(ReaderResult.PhysicalUid("04A1B2C3D4"))
        assertEquals(ReaderDemoState.PHYSICAL_UID, physical.state)
        assertEquals(ReaderPresentationFactory.SUCCESS_COLOR, physical.color)
        assertEquals("04A1 B2C3 D4", physical.displayId)
        assertTrue(physical.description.contains("Physical UID route"))

        val hce = ReaderPresentationFactory.terminal(ReaderResult.HceAuthenticated("00112233445566778899AABBCCDDEEFF"))
        assertEquals(ReaderDemoState.HCE_AUTHENTICATED, hce.state)
        assertEquals(ReaderPresentationFactory.SUCCESS_COLOR, hce.color)
        assertTrue(hce.description.contains("Signature authentication succeeded"))

        val rejected = ReaderPresentationFactory.terminal(ReaderResult.HceRejected("BAD_SIGNATURE"))
        assertEquals(ReaderDemoState.FAILED, rejected.state)
        assertEquals(ReaderPresentationFactory.FAILURE_COLOR, rejected.color)
        assertEquals(ReaderPresentationFactory.NO_VERIFIED_ID, rejected.displayId)
        assertTrue(rejected.description.contains("UID fallback is blocked"))

        val error = ReaderPresentationFactory.terminal(ReaderResult.Error("SELECT_TRANSPORT"))
        assertEquals(ReaderDemoState.FAILED, error.state)
        assertEquals(ReaderPresentationFactory.NO_VERIFIED_ID, error.displayId)
        assertFalse(error.description.contains("UID: 04"))
    }

    @Test fun `terminal reset occurs at exactly ten seconds and atomically releases resources`() {
        val gate = AttemptGate()
        val attempt = gate.claim()!!
        val future = FutureTask { Unit }
        val closes = AtomicInteger()
        gate.attachFuture(attempt, future)
        gate.attachCloseable(attempt, Closeable { closes.incrementAndGet() })
        val scheduler = FakeScheduler()
        var resets = 0
        ReaderResetController(gate, scheduler) { resets++ }.schedule(attempt)

        scheduler.advanceBy(9_999)
        assertEquals(0, resets)
        assertTrue(gate.isCurrent(attempt))
        assertFalse(future.isCancelled)
        assertEquals(0, closes.get())

        scheduler.advanceBy(1)
        assertEquals(1, resets)
        assertFalse(gate.isCurrent(attempt))
        assertTrue(future.isCancelled)
        assertEquals(1, closes.get())
    }

    @Test fun `replacement cancels old deadline and uses the latest accepted render epoch`() {
        val gate = AttemptGate()
        val attempt = gate.claim()!!
        val scheduler = FakeScheduler()
        var resets = 0
        val controller = ReaderResetController(gate, scheduler) { resets++ }
        controller.schedule(attempt)
        val forcedOld = scheduler.lastCallback()
        scheduler.advanceBy(5_000)
        controller.schedule(attempt)
        forcedOld.invoke()
        assertEquals(0, resets)
        assertTrue(gate.isCurrent(attempt))
        scheduler.advanceBy(4_999)
        assertEquals(0, resets)
        scheduler.advanceBy(1)
        assertEquals(0, resets)
        scheduler.advanceBy(5_000)
        assertEquals(1, resets)
    }

    @Test fun `manual or lifecycle cancellation and forced stale callback cannot affect a newer attempt`() {
        val gate = AttemptGate()
        val oldAttempt = gate.claim()!!
        val scheduler = FakeScheduler()
        var resets = 0
        val controller = ReaderResetController(gate, scheduler) { resets++ }
        controller.schedule(oldAttempt)
        val forcedOld = scheduler.lastCallback()

        controller.cancel()
        forcedOld.invoke()
        assertEquals(0, resets)
        assertTrue(gate.isCurrent(oldAttempt))
        gate.reset() // manual Reset, pause, or resume advances the generation
        val newAttempt = gate.claim()!!
        forcedOld.invoke() // cancellation is advisory; a queued callback may still arrive

        assertEquals(0, resets)
        assertTrue(gate.isCurrent(newAttempt))
        controller.schedule(newAttempt)
        scheduler.advanceBy(10_000)
        assertEquals(1, resets)
        assertFalse(gate.isCurrent(newAttempt))
    }

    @Test fun `atomic resetIfCurrent rejects stale attempts without touching current state`() {
        val gate = AttemptGate()
        val stale = gate.claim()!!
        gate.reset()
        val current = gate.claim()!!
        assertFalse(gate.resetIfCurrent(stale))
        assertTrue(gate.isCurrent(current))
        assertTrue(gate.resetIfCurrent(current))
        assertFalse(gate.isCurrent(current))
    }

    @Test fun `reset immediately clears the attempt owned challenge`() {
        val gate = AttemptGate()
        val attempt = gate.claim()!!
        val challenge = ByteArray(32) { (it + 1).toByte() }
        assertTrue(gate.attachChallenge(attempt, challenge))
        gate.reset()
        assertTrue(challenge.all { it == 0.toByte() })

        val stale = ByteArray(32) { 7 }
        assertFalse(gate.attachChallenge(attempt, stale))
        assertTrue(stale.all { it == 0.toByte() })
    }
}

private class FakeScheduler : ResetScheduler {
    private data class Entry(val at: Long, val callback: () -> Unit, var cancelled: Boolean = false)
    private val entries = mutableListOf<Entry>()
    private var now = 0L

    override fun schedule(delayMillis: Long, callback: () -> Unit): ScheduledReset {
        val entry = Entry(now + delayMillis, callback)
        entries += entry
        return ScheduledReset { entry.cancelled = true }
    }

    fun advanceBy(milliseconds: Long) {
        now += milliseconds
        entries.filter { !it.cancelled && it.at <= now }.toList().forEach {
            it.cancelled = true
            it.callback()
        }
    }

    fun lastCallback(): () -> Unit = entries.last().callback
}
