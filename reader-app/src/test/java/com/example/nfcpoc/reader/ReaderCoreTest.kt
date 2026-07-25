package com.example.nfcpoc.reader

import com.example.nfcpoc.protocol.NfcPocProtocol
import com.example.nfcpoc.protocol.StatusWord
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.Closeable
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class ReaderCoreTest {
    @Test fun `physical UID preserves byte order and supports normal lengths`() {
        listOf(
            "04A1B2C3",
            "01020304050607",
            "0102030405060708090A",
        ).forEach { value ->
            val result = ReaderEngine(MemoryStore()).process(NfcPocProtocol.hexToBytes(value), null)
            assertEquals(ReaderResult.PhysicalUid(value), result)
        }
        assertEquals(ReaderResult.Error("UID_MISSING"), ReaderEngine(MemoryStore()).process(byteArrayOf(), null))
        assertEquals(ReaderResult.Error("UID_MISSING"), ReaderEngine(MemoryStore()).process(null, null))
    }

    @Test fun `only exact data-free 6A82 permits UID fallback`() {
        val uid = byteArrayOf(4, 3, 2, 1)
        assertEquals(
            ReaderResult.PhysicalUid("04030201"),
            engine().process(uid, FakeChannel(mutableListOf(byteArrayOf(0x6A, 0x82.toByte())))),
        )
        listOf(
            byteArrayOf(0x01, 0x6A, 0x82.toByte()),
            byteArrayOf(0x6F, 0x00),
            byteArrayOf(0x6A),
            byteArrayOf(0x12, 0x34),
        ).forEach { response ->
            assertEquals(ReaderResult.Error("SELECT_PROTOCOL"), engine().process(uid, FakeChannel(mutableListOf(response))))
        }
    }

    @Test fun `every other SELECT status is an error without UID fallback`() {
        val responses = StatusWord.entries
            .filter { it != StatusWord.SUCCESS && it != StatusWord.NOT_FOUND }
            .map { NfcPocProtocol.response(statusWord = it) } + byteArrayOf(0x12, 0x34)
        responses.forEach { response ->
            assertEquals(
                ReaderResult.Error("SELECT_PROTOCOL"),
                engine().process(byteArrayOf(4, 3, 2, 1), FakeChannel(mutableListOf(response))),
            )
        }
    }

    @Test fun `select transport failures never use UID`() {
        val channel = FakeChannel(mutableListOf(), failConnect = true)
        assertEquals(ReaderResult.Error("SELECT_TRANSPORT"), engine().process(byteArrayOf(1), channel))
        val transceiveFailure = FakeChannel(mutableListOf(), failAtTransceive = 1)
        assertEquals(ReaderResult.Error("SELECT_TRANSPORT"), engine().process(byteArrayOf(1), transceiveFailure))
    }

    @Test fun `all failures after SELECT success are HCE rejected`() {
        val selected = byteArrayOf(0x90.toByte(), 0x00)
        val cases = listOf(
            FakeChannel(mutableListOf(selected), failAtTransceive = 2),
            FakeChannel(mutableListOf(selected, byteArrayOf(0x6F, 0x00))),
            FakeChannel(mutableListOf(selected, byteArrayOf(0x90.toByte()))),
        )
        cases.forEach {
            assertTrue(engine().process(byteArrayOf(9, 9, 9, 9), it) is ReaderResult.HceRejected)
        }

        val challenge = ByteArray(32)
        val key = p256KeyPair()
        val id = NfcPocProtocol.credentialId(key.public.encoded)
        val validResponse = NfcPocProtocol.response(
            id + sign(key, NfcPocProtocol.signingInput(id, challenge)),
            StatusWord.SUCCESS,
        )
        val unregistered = ReaderEngine(MemoryStore(), ChallengeSource { challenge.copyOf() }).process(
            byteArrayOf(9, 9, 9, 9),
            FakeChannel(mutableListOf(selected, validResponse)),
        )
        assertEquals(ReaderResult.HceRejected("UNREGISTERED"), unregistered)
        val altered = validResponse.copyOf().also { it[20] = (it[20].toInt() xor 1).toByte() }
        assertTrue(
            ReaderEngine(MemoryStore(CredentialMapping(id, key.public.encoded)), ChallengeSource { challenge.copyOf() })
                .process(byteArrayOf(9, 9, 9, 9), FakeChannel(mutableListOf(selected, altered))) is ReaderResult.HceRejected,
        )
    }

    @Test fun `every non-success AUTH status remains HCE rejected`() {
        val selected = NfcPocProtocol.response(statusWord = StatusWord.SUCCESS)
        val responses = StatusWord.entries
            .filter { it != StatusWord.SUCCESS }
            .map { NfcPocProtocol.response(statusWord = it) } + byteArrayOf(0x12, 0x34)
        responses.forEach { response ->
            val result = engine().process(
                byteArrayOf(4, 3, 2, 1),
                FakeChannel(mutableListOf(selected, response)),
            )
            assertTrue("AUTH response ${response.toHex()} downgraded: $result", result is ReaderResult.HceRejected)
        }
    }

    @Test fun `reader sends exact commands and sets both timeouts`() {
        val challenge = ByteArray(32) { it.toByte() }
        val key = p256KeyPair()
        val id = NfcPocProtocol.credentialId(key.public.encoded)
        val store = MemoryStore(CredentialMapping(id, key.public.encoded))
        val channel = object : IsoDepChannel {
            var count = 0
            val commands = mutableListOf<ByteArray>()
            val timeouts = mutableListOf<Int>()
            override fun connect() = Unit
            override fun setTimeout(milliseconds: Int) { timeouts += milliseconds }
            override fun transceive(command: ByteArray): ByteArray {
                commands += command.copyOf()
                count++
                if (count == 1) return NfcPocProtocol.response(statusWord = StatusWord.SUCCESS)
                val signature = sign(key, NfcPocProtocol.signingInput(id, challenge))
                return NfcPocProtocol.response(id + signature, StatusWord.SUCCESS)
            }
            override fun close() = Unit
        }
        val result = ReaderEngine(store, ChallengeSource { challenge.copyOf() }).process(byteArrayOf(4), channel)
        assertEquals(ReaderResult.HceAuthenticated(id.toHex()), result)
        assertArrayEquals(NfcPocProtocol.selectAidCommand, channel.commands[0])
        assertArrayEquals(NfcPocProtocol.authCommand(challenge), channel.commands[1])
        assertEquals(listOf(3_000, 3_000), channel.timeouts)
    }

    @Test fun `signature is pinned to registered key credential ID and exact challenge`() {
        val challenge = ByteArray(32) { (it + 1).toByte() }
        val good = p256KeyPair()
        val wrong = p256KeyPair()
        val id = NfcPocProtocol.credentialId(good.public.encoded)
        fun response(key: KeyPair, signedChallenge: ByteArray = challenge, returnedId: ByteArray = id): ByteArray {
            val signature = sign(key, NfcPocProtocol.signingInput(returnedId, signedChallenge))
            return NfcPocProtocol.response(returnedId + signature, StatusWord.SUCCESS)
        }
        assertTrue(ChallengeVerifier(MemoryStore(CredentialMapping(id, good.public.encoded)), challenge).verify(response(good)) is ReaderResult.HceAuthenticated)
        assertTrue(ChallengeVerifier(MemoryStore(CredentialMapping(id, good.public.encoded)), challenge).verify(response(wrong)) is ReaderResult.HceRejected)
        assertTrue(
            ChallengeVerifier(MemoryStore(CredentialMapping(id, good.public.encoded)), challenge)
                .verify(response(good, ByteArray(32))) is ReaderResult.HceRejected,
        )
        val alteredAid = NfcPocProtocol.attendanceAid.also { it[0] = (it[0].toInt() xor 1).toByte() }
        val wrongAidInput = NfcPocProtocol.signingDomain + alteredAid + id + challenge
        val wrongAidResponse = NfcPocProtocol.response(id + sign(good, wrongAidInput), StatusWord.SUCCESS)
        assertTrue(
            ChallengeVerifier(MemoryStore(CredentialMapping(id, good.public.encoded)), challenge)
                .verify(wrongAidResponse) is ReaderResult.HceRejected,
        )
        val changedId = id.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
        assertTrue(
            ChallengeVerifier(MemoryStore(CredentialMapping(id, good.public.encoded)), challenge)
                .verify(response(good, returnedId = changedId)) is ReaderResult.HceRejected,
        )
        assertEquals(
            ReaderResult.HceRejected("UNREGISTERED"),
            ChallengeVerifier(MemoryStore(), challenge).verify(response(good)),
        )
        assertEquals(
            ReaderResult.HceRejected("PIN_MISMATCH"),
            ChallengeVerifier(MemoryStore(CredentialMapping(id, wrong.public.encoded)), challenge).verify(response(good)),
        )
    }

    @Test fun `one verifier accepts at most one response`() {
        val challenge = ByteArray(32)
        val key = p256KeyPair()
        val id = NfcPocProtocol.credentialId(key.public.encoded)
        val response = NfcPocProtocol.response(
            id + sign(key, NfcPocProtocol.signingInput(id, challenge)),
            StatusWord.SUCCESS,
        )
        val verifier = ChallengeVerifier(MemoryStore(CredentialMapping(id, key.public.encoded)), challenge)
        assertTrue(verifier.verify(response) is ReaderResult.HceAuthenticated)
        assertEquals(ReaderResult.HceRejected("REUSED_RESPONSE"), verifier.verify(response))
    }

    @Test fun `enrollment supports all storage outcomes`() {
        val first = p256KeyPair()
        val second = p256KeyPair()
        val firstId = NfcPocProtocol.credentialId(first.public.encoded)
        val secondId = NfcPocProtocol.credentialId(second.public.encoded)
        val firstBundle = NfcPocProtocol.enrollmentBundle(firstId, first.public.encoded)
        val secondBundle = NfcPocProtocol.enrollmentBundle(secondId, second.public.encoded)
        val store = MemoryStore()
        val processor = EnrollmentProcessor(store)

        assertEquals(EnrollmentProcessor.NOT_ENROLLED, processor.process(EnrollmentOperation.CLEAR))
        assertEquals("${EnrollmentProcessor.SUCCESS_PREFIX}${firstId.toHex()}", processor.process(EnrollmentOperation.ENROLL, firstBundle))
        assertEquals("${EnrollmentProcessor.SUCCESS_PREFIX}${firstId.toHex()}", processor.process(EnrollmentOperation.ENROLL, firstBundle))
        assertEquals(
            "${EnrollmentProcessor.ALREADY_ENROLLED_PREFIX}${firstId.toHex()}",
            processor.process(EnrollmentOperation.ENROLL, secondBundle),
        )
        assertArrayEquals(firstId, store.load()!!.credentialId)
        assertEquals(
            "${EnrollmentProcessor.REPLACED_PREFIX}${secondId.toHex()}",
            processor.process(EnrollmentOperation.ENROLL, secondBundle, replace = true),
        )
        assertArrayEquals(secondId, store.load()!!.credentialId)
        assertEquals(EnrollmentProcessor.CLEARED, processor.process(EnrollmentOperation.CLEAR))
        assertNull(store.load())
    }

    @Test fun `invalid and mismatched enrollment do not mutate storage`() {
        val key = p256KeyPair()
        val id = NfcPocProtocol.credentialId(key.public.encoded)
        val store = MemoryStore()
        val processor = EnrollmentProcessor(store)
        assertEquals(EnrollmentProcessor.INVALID_BUNDLE, processor.process(EnrollmentOperation.ENROLL, null))
        assertEquals(EnrollmentProcessor.INVALID_BUNDLE, processor.process(EnrollmentOperation.ENROLL, "bad"))
        val wrongId = id.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
        assertEquals(
            EnrollmentProcessor.CREDENTIAL_ID_MISMATCH,
            processor.process(EnrollmentOperation.ENROLL, NfcPocProtocol.enrollmentBundle(wrongId, key.public.encoded)),
        )
        assertNull(store.load())
    }

    @Test fun `attempt gate serializes claims keeps terminal guard and reset cancels closes`() {
        val gate = AttemptGate()
        val first = gate.claim()!!
        assertNull(gate.claim())
        assertTrue(gate.isCurrent(first))
        val future = FutureTask { Unit }
        val closed = AtomicInteger()
        gate.attachFuture(first, future)
        gate.attachCloseable(first, Closeable { closed.incrementAndGet() })
        gate.clearResources(first)
        assertNull(gate.claim())
        gate.reset()
        assertFalse(gate.isCurrent(first))
        assertEquals(0, closed.get())
        assertTrue(gate.claim() != null)
    }

    @Test fun `reset cancels active future closes transport and rejects stale resources`() {
        val gate = AttemptGate()
        val attempt = gate.claim()!!
        val future = FutureTask { Unit }
        val closed = AtomicInteger()
        gate.attachFuture(attempt, future)
        gate.attachCloseable(attempt, Closeable { closed.incrementAndGet() })
        gate.reset()
        assertTrue(future.isCancelled)
        assertEquals(1, closed.get())
        val staleClosed = AtomicInteger()
        assertFalse(gate.attachCloseable(attempt, Closeable { staleClosed.incrementAndGet() }))
        assertEquals(1, staleClosed.get())
    }

    @Test fun `completed worker future cannot be resurrected after worker cleanup`() {
        val gate = AttemptGate()
        val attempt = gate.claim()!!
        gate.clearResources(attempt) // worker finally won the race before attachFuture
        // FutureTask marks itself done only after the callable (including its
        // finally/clearResources) returns, so isDone may still be false here.
        val completing = ObservableFuture(done = false)
        gate.attachFuture(attempt, completing)
        gate.reset()
        assertEquals(0, completing.cancelCalls.get())
    }

    @Test fun `reset or pause generation invalidation suppresses stale completion without touching newer attempt`() {
        val gate = AttemptGate()
        val staleAttempt = gate.claim()!!
        val staleFuture = FutureTask { Unit }
        val staleClosed = AtomicInteger()
        gate.attachFuture(staleAttempt, staleFuture)
        gate.attachCloseable(staleAttempt, Closeable { staleClosed.incrementAndGet() })
        gate.reset()
        assertFalse(gate.isCurrent(staleAttempt))
        assertTrue(staleFuture.isCancelled)
        assertEquals(1, staleClosed.get())

        val currentAttempt = gate.claim()!!
        val currentFuture = FutureTask { Unit }
        val currentClosed = AtomicInteger()
        gate.attachFuture(currentAttempt, currentFuture)
        gate.attachCloseable(currentAttempt, Closeable { currentClosed.incrementAndGet() })

        gate.clearResources(staleAttempt)
        val lateStaleFuture = FutureTask { Unit }
        gate.attachFuture(staleAttempt, lateStaleFuture)
        assertTrue(lateStaleFuture.isCancelled)
        assertTrue(gate.isCurrent(currentAttempt))
        assertFalse(currentFuture.isCancelled)
        assertEquals(0, currentClosed.get())

        gate.reset()
        assertTrue(currentFuture.isCancelled)
        assertEquals(1, currentClosed.get())
        assertFalse(gate.isCurrent(currentAttempt))
    }

    @Test fun `attempt claim is atomic across callbacks`() {
        val gate = AttemptGate()
        val start = CountDownLatch(1)
        val done = CountDownLatch(2)
        val wins = AtomicInteger()
        repeat(2) {
            Thread {
                start.await()
                if (gate.claim() != null) wins.incrementAndGet()
                done.countDown()
            }.start()
        }
        start.countDown()
        done.await()
        assertEquals(1, wins.get())
    }

    private fun engine() = ReaderEngine(MemoryStore(), ChallengeSource { ByteArray(32) })

    private fun p256KeyPair(): KeyPair = KeyPairGenerator.getInstance("EC").apply {
        initialize(ECGenParameterSpec("secp256r1"))
    }.generateKeyPair()

    private fun sign(key: KeyPair, input: ByteArray): ByteArray = Signature.getInstance("SHA256withECDSA").run {
        initSign(key.private)
        update(input)
        sign()
    }
}

private class MemoryStore(initial: CredentialMapping? = null) : CredentialStore {
    private var value = initial
    override fun load(): CredentialMapping? = value?.let { CredentialMapping(it.credentialId.copyOf(), it.spki.copyOf()) }
    override fun save(mapping: CredentialMapping): Boolean {
        value = CredentialMapping(mapping.credentialId.copyOf(), mapping.spki.copyOf())
        return true
    }
    override fun clear(): Boolean { value = null; return true }
}

private class FakeChannel(
    private val responses: MutableList<ByteArray>,
    private val failConnect: Boolean = false,
    private val failAtTransceive: Int? = null,
) : IsoDepChannel {
    private var count = 0
    override fun connect() { if (failConnect) throw java.io.IOException("connect") }
    override fun setTimeout(milliseconds: Int) = Unit
    override fun transceive(command: ByteArray): ByteArray {
        count++
        if (count == failAtTransceive) throw java.io.IOException("transceive")
        return responses.removeAt(0)
    }
    override fun close() = Unit
}

private class ObservableFuture(private val done: Boolean) : Future<Unit> {
    val cancelCalls = AtomicInteger()
    override fun cancel(mayInterruptIfRunning: Boolean): Boolean {
        cancelCalls.incrementAndGet()
        return false
    }
    override fun isCancelled(): Boolean = false
    override fun isDone(): Boolean = done
    override fun get(): Unit = Unit
    override fun get(timeout: Long, unit: TimeUnit): Unit = Unit
}
