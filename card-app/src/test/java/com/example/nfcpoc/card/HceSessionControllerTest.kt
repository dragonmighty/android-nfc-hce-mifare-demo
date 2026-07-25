package com.example.nfcpoc.card

import com.example.nfcpoc.protocol.NfcPocProtocol
import com.example.nfcpoc.protocol.StatusWord
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class HceSessionControllerTest {
    private val responses = mutableListOf<ByteArray>()
    private val states = mutableListOf<String>()
    private val fakeSigner = FakeSigner()
    private val session = HceSessionController(responses::add, states::add).apply {
        setSigner(fakeSigner)
    }

    @Test
    fun selectThenAuthReturnsAsyncSignedResponse() {
        assertArrayEquals(StatusWord.SUCCESS.bytes, session.process(NfcPocProtocol.selectAidCommand))
        val challenge = ByteArray(32) { it.toByte() }
        assertNull(session.process(NfcPocProtocol.authCommand(challenge)))
        assertArrayEquals(challenge, fakeSigner.challenge)

        val signature = canonicalSignature()
        fakeSigner.complete(Result.success(signature))

        assertEquals(1, responses.size)
        assertArrayEquals(fakeSigner.credentialId + signature + StatusWord.SUCCESS.bytes, responses.single())
        assertEquals(listOf("SELECTED", "AUTHENTICATING", "AUTHENTICATED"), states)
    }

    @Test
    fun authBeforeSelectAndSecondPendingAuthReturn6985() {
        assertArrayEquals(
            StatusWord.CONDITIONS_NOT_SATISFIED.bytes,
            session.process(NfcPocProtocol.authCommand(ByteArray(32))),
        )

        session.process(NfcPocProtocol.selectAidCommand)
        assertNull(session.process(NfcPocProtocol.authCommand(ByteArray(32))))
        assertArrayEquals(
            StatusWord.CONDITIONS_NOT_SATISFIED.bytes,
            session.process(NfcPocProtocol.authCommand(ByteArray(32) { 1 })),
        )
    }

    @Test
    fun malformedCommandsPreserveProtocolValidationStatus() {
        assertArrayEquals(StatusWord.CLA_NOT_SUPPORTED.bytes, session.process(byteArrayOf(0x7F)))
        assertArrayEquals(
            StatusWord.INS_NOT_SUPPORTED.bytes,
            session.process(byteArrayOf(0x00, 0x7F, 0x04, 0x00)),
        )
        assertArrayEquals(
            StatusWord.INCORRECT_P1_P2.bytes,
            session.process(byteArrayOf(0x00, 0xA4.toByte(), 0x00, 0x00)),
        )
        assertArrayEquals(
            StatusWord.WRONG_LENGTH.bytes,
            session.process(byteArrayOf(0x00, 0xA4.toByte(), 0x04, 0x00)),
        )
        val otherAid = NfcPocProtocol.selectAidCommand.also { it[it.lastIndex] = 0x02 }
        assertArrayEquals(StatusWord.NOT_FOUND.bytes, session.process(otherAid))
    }

    @Test
    fun deactivationCancelsAndDiscardsStaleCompletion() {
        session.process(NfcPocProtocol.selectAidCommand)
        session.process(NfcPocProtocol.authCommand(ByteArray(32)))
        session.deactivate()

        assertTrue(fakeSigner.cancelled)
        fakeSigner.complete(Result.success(canonicalSignature()))
        assertTrue(responses.isEmpty())
        assertEquals("FAILED:SESSION_DEACTIVATED", states.last())
    }

    @Test
    fun newSelectCancelsAndDiscardsEarlierAuth() {
        session.process(NfcPocProtocol.selectAidCommand)
        session.process(NfcPocProtocol.authCommand(ByteArray(32)))
        val oldCompletion = fakeSigner.completion
        session.process(NfcPocProtocol.selectAidCommand)

        assertTrue(fakeSigner.cancelled)
        oldCompletion?.invoke(Result.success(canonicalSignature()))
        assertTrue(responses.isEmpty())
    }

    @Test
    fun currentSigningFailureSendsOnly6f00() {
        session.process(NfcPocProtocol.selectAidCommand)
        session.process(NfcPocProtocol.authCommand(ByteArray(32)))
        fakeSigner.complete(Result.failure(IllegalStateException("test")))

        assertEquals(1, responses.size)
        assertArrayEquals(StatusWord.INTERNAL_ERROR.bytes, responses.single())
        assertEquals("APDU_ERROR:INTERNAL_ERROR", states.last())
    }

    @Test
    fun deactivationAfterTerminalOutcomeDoesNotOverwriteIt() {
        session.process(NfcPocProtocol.selectAidCommand)
        session.process(NfcPocProtocol.authCommand(ByteArray(32)))
        fakeSigner.complete(Result.success(canonicalSignature()))

        session.deactivate()

        assertEquals("AUTHENTICATED", states.last())
    }

    @Test
    fun deactivationAfterApduErrorDoesNotOverwriteIt() {
        session.process(NfcPocProtocol.selectAidCommand)
        session.process(byteArrayOf(0x7F))

        session.deactivate()

        assertTrue(states.last().startsWith("APDU_ERROR:"))
    }

    @Test
    fun immediateCompletionReportsAuthenticatingBeforeAuthenticated() {
        session.setSigner(object : ChallengeSigner {
            override val credentialId = ByteArray(16)
            override fun sign(
                challenge: ByteArray,
                completion: (Result<ByteArray>) -> Unit,
            ): Cancellation {
                completion(Result.success(canonicalSignature()))
                return Cancellation { }
            }
        })

        session.process(NfcPocProtocol.selectAidCommand)
        session.process(NfcPocProtocol.authCommand(ByteArray(32)))

        assertEquals(listOf("SELECTED", "AUTHENTICATING", "AUTHENTICATED"), states)
    }

    @Test
    fun unavailableSignerRejectsAuthSynchronously() {
        session.setSigner(null)
        session.process(NfcPocProtocol.selectAidCommand)
        assertArrayEquals(
            StatusWord.CONDITIONS_NOT_SATISFIED.bytes,
            session.process(NfcPocProtocol.authCommand(ByteArray(32))),
        )
        assertFalse(responses.isNotEmpty())
    }

    @Test
    fun signerSubmissionFailureRejectsSynchronouslyAndAllowsRetry() {
        session.setSigner(object : ChallengeSigner {
            override val credentialId = ByteArray(16)
            override fun sign(
                challenge: ByteArray,
                completion: (Result<ByteArray>) -> Unit,
            ): Cancellation = throw IllegalStateException("not ready")
        })
        session.process(NfcPocProtocol.selectAidCommand)
        assertArrayEquals(
            StatusWord.CONDITIONS_NOT_SATISFIED.bytes,
            session.process(NfcPocProtocol.authCommand(ByteArray(32))),
        )

        session.setSigner(fakeSigner)
        assertNull(session.process(NfcPocProtocol.authCommand(ByteArray(32))))
    }

    @Test
    fun submissionFailureAfterDeactivationCannotPublishOverFailure() {
        val entered = CountDownLatch(1)
        val allowThrow = CountDownLatch(1)
        session.setSigner(BlockingThrowSigner(entered, allowThrow))
        session.process(NfcPocProtocol.selectAidCommand)

        val authThread = thread {
            session.process(NfcPocProtocol.authCommand(ByteArray(32)))
        }
        assertTrue(entered.await(2, TimeUnit.SECONDS))
        session.deactivate()
        allowThrow.countDown()
        authThread.join(2_000)

        assertFalse(authThread.isAlive)
        assertEquals("FAILED:SESSION_DEACTIVATED", states.last())
        assertEquals(0, states.count { it.startsWith("APDU_ERROR:") })
    }

    @Test
    fun submissionFailureFromOldAuthCannotPublishOverNewSelect() {
        val entered = CountDownLatch(1)
        val allowThrow = CountDownLatch(1)
        session.setSigner(BlockingThrowSigner(entered, allowThrow))
        session.process(NfcPocProtocol.selectAidCommand)

        val authThread = thread {
            session.process(NfcPocProtocol.authCommand(ByteArray(32)))
        }
        assertTrue(entered.await(2, TimeUnit.SECONDS))
        session.process(NfcPocProtocol.selectAidCommand)
        allowThrow.countDown()
        authThread.join(2_000)

        assertFalse(authThread.isAlive)
        assertEquals("SELECTED", states.last())
    }

    @Test
    fun immediateCompletionIsSentOnce() {
        val signature = canonicalSignature()
        session.setSigner(object : ChallengeSigner {
            override val credentialId = ByteArray(16) { it.toByte() }
            override fun sign(
                challenge: ByteArray,
                completion: (Result<ByteArray>) -> Unit,
            ): Cancellation {
                completion(Result.success(signature))
                return Cancellation { }
            }
        })
        session.process(NfcPocProtocol.selectAidCommand)
        assertNull(session.process(NfcPocProtocol.authCommand(ByteArray(32))))

        assertEquals(1, responses.size)
        assertArrayEquals(ByteArray(16) { it.toByte() } + signature + StatusWord.SUCCESS.bytes, responses.single())
    }

    @Test
    fun responseDeliveryIsAtomicWithDeactivation() {
        val deliveryEntered = CountDownLatch(1)
        val allowDelivery = CountDownLatch(1)
        val deactivateStarted = CountDownLatch(1)
        val deactivateFinished = CountDownLatch(1)
        val delivered = mutableListOf<ByteArray>()
        val controlledSigner = FakeSigner()
        val controlledSession = HceSessionController(
            responseSender = {
                deliveryEntered.countDown()
                assertTrue(allowDelivery.await(2, TimeUnit.SECONDS))
                delivered += it
            },
            stateReporter = {},
        ).apply { setSigner(controlledSigner) }

        controlledSession.process(NfcPocProtocol.selectAidCommand)
        controlledSession.process(NfcPocProtocol.authCommand(ByteArray(32)))
        val completionThread = thread {
            controlledSigner.complete(Result.success(canonicalSignature()))
        }
        assertTrue(deliveryEntered.await(2, TimeUnit.SECONDS))
        val deactivationThread = thread {
            deactivateStarted.countDown()
            controlledSession.deactivate()
            deactivateFinished.countDown()
        }
        assertTrue(deactivateStarted.await(2, TimeUnit.SECONDS))
        assertFalse(deactivateFinished.await(200, TimeUnit.MILLISECONDS))

        allowDelivery.countDown()
        completionThread.join(2_000)
        deactivationThread.join(2_000)
        assertEquals(1, delivered.size)
        assertEquals(0, deactivateFinished.count)
    }

    private fun canonicalSignature() =
        byteArrayOf(0x30, 0x06, 0x02, 0x01, 0x01, 0x02, 0x01, 0x01)

    private class FakeSigner : ChallengeSigner {
        override val credentialId = ByteArray(16) { it.toByte() }
        var challenge: ByteArray? = null
        var completion: ((Result<ByteArray>) -> Unit)? = null
        var cancelled = false

        override fun sign(challenge: ByteArray, completion: (Result<ByteArray>) -> Unit): Cancellation {
            this.challenge = challenge.copyOf()
            this.completion = completion
            return Cancellation { cancelled = true }
        }

        fun complete(result: Result<ByteArray>) {
            completion?.invoke(result)
        }
    }

    private class BlockingThrowSigner(
        private val entered: CountDownLatch,
        private val allowThrow: CountDownLatch,
    ) : ChallengeSigner {
        override val credentialId = ByteArray(16)

        override fun sign(
            challenge: ByteArray,
            completion: (Result<ByteArray>) -> Unit,
        ): Cancellation {
            entered.countDown()
            assertTrue(allowThrow.await(2, TimeUnit.SECONDS))
            throw IllegalStateException("submission failed")
        }
    }
}
