package com.example.nfcpoc.reader

import com.example.nfcpoc.protocol.AuthResponseParseResult
import com.example.nfcpoc.protocol.EnrollmentParseResult
import com.example.nfcpoc.protocol.NfcPocProtocol
import com.example.nfcpoc.protocol.SelectDecision
import java.io.Closeable
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.util.concurrent.Future

data class CredentialMapping(val credentialId: ByteArray, val spki: ByteArray)

interface CredentialStore {
    fun load(): CredentialMapping?
    fun save(mapping: CredentialMapping): Boolean
    fun clear(): Boolean
}

enum class EnrollmentOperation { ENROLL, CLEAR }

class EnrollmentProcessor(private val store: CredentialStore) {
    fun process(operation: EnrollmentOperation, bundle: String? = null, replace: Boolean = false): String {
        if (operation == EnrollmentOperation.CLEAR) {
            return if (store.load() == null) NOT_ENROLLED else {
                if (store.clear()) CLEARED else INVALID_BUNDLE
            }
        }
        val parsed = bundle?.let(NfcPocProtocol::parseEnrollmentBundle)
            ?: return INVALID_BUNDLE
        return when (parsed) {
            EnrollmentParseResult.InvalidBundle -> INVALID_BUNDLE
            EnrollmentParseResult.CredentialIdMismatch -> CREDENTIAL_ID_MISMATCH
            is EnrollmentParseResult.Valid -> enroll(parsed, replace)
        }
    }

    private fun enroll(parsed: EnrollmentParseResult.Valid, replace: Boolean): String {
        val incoming = CredentialMapping(parsed.credentialId.copyOf(), parsed.spki.copyOf())
        val existing = store.load()
        if (existing == null) {
            return if (store.save(incoming)) success(parsed.credentialId) else INVALID_BUNDLE
        }
        val sameId = MessageDigest.isEqual(existing.credentialId, parsed.credentialId)
        val sameKey = MessageDigest.isEqual(existing.spki, parsed.spki)
        if (sameId && sameKey) return success(parsed.credentialId)
        if (!replace) return "$ALREADY_ENROLLED_PREFIX${existing.credentialId.toHex()}"
        return if (store.save(incoming)) "$REPLACED_PREFIX${parsed.credentialId.toHex()}" else INVALID_BUNDLE
    }

    private fun success(id: ByteArray) = "$SUCCESS_PREFIX${id.toHex()}"

    companion object {
        const val SUCCESS_PREFIX = "NFC_POC_ENROLLMENT_RESULT=SUCCESS:"
        const val REPLACED_PREFIX = "NFC_POC_ENROLLMENT_RESULT=REPLACED:"
        const val ALREADY_ENROLLED_PREFIX = "NFC_POC_ENROLLMENT_RESULT=ALREADY_ENROLLED:"
        const val INVALID_BUNDLE = "NFC_POC_ENROLLMENT_RESULT=INVALID_BUNDLE"
        const val CREDENTIAL_ID_MISMATCH = "NFC_POC_ENROLLMENT_RESULT=CREDENTIAL_ID_MISMATCH"
        const val CLEARED = "NFC_POC_ENROLLMENT_RESULT=CLEARED"
        const val NOT_ENROLLED = "NFC_POC_ENROLLMENT_RESULT=NOT_ENROLLED"
    }
}

interface IsoDepChannel : Closeable {
    fun connect()
    fun setTimeout(milliseconds: Int)
    fun transceive(command: ByteArray): ByteArray
}

interface ChallengeLifetime {
    fun attach(challenge: ByteArray): Boolean
    fun clear(challenge: ByteArray)
}

sealed interface ReaderResult {
    data class PhysicalUid(val uidHex: String) : ReaderResult
    data class HceAuthenticated(val credentialIdHex: String) : ReaderResult
    data class HceRejected(val reason: String) : ReaderResult
    data class Error(val reason: String) : ReaderResult
}

class ReaderEngine(
    private val credentialStore: CredentialStore,
    private val challengeSource: ChallengeSource = SecureRandomChallengeSource,
) {
    fun process(
        uid: ByteArray?,
        isoDep: IsoDepChannel?,
        challengeLifetime: ChallengeLifetime? = null,
    ): ReaderResult {
        val retainedUid = uid?.copyOf()
        if (isoDep == null) return physicalUidOrError(retainedUid)

        try {
            isoDep.connect()
            isoDep.setTimeout(ISO_DEP_TIMEOUT_MS)
            val selectResponse = isoDep.transceive(NfcPocProtocol.selectAidCommand)
            when (NfcPocProtocol.decideSelect(selectResponse)) {
                SelectDecision.PhysicalUidFallback -> return physicalUidOrError(retainedUid)
                SelectDecision.Error -> return ReaderResult.Error("SELECT_PROTOCOL")
                SelectDecision.AidSelected -> Unit
            }
        } catch (_: Exception) {
            return ReaderResult.Error("SELECT_TRANSPORT")
        }

        val challenge = challengeSource.create().also {
            require(it.size == NfcPocProtocol.CHALLENGE_LENGTH) { "challenge must be 32 bytes" }
        }
        if (challengeLifetime != null && !challengeLifetime.attach(challenge)) {
            challenge.fill(0)
            return ReaderResult.HceRejected("ATTEMPT_CANCELLED")
        }
        val verifier = ChallengeVerifier(credentialStore, challenge, copyChallenge = false)
        return try {
            isoDep.setTimeout(ISO_DEP_TIMEOUT_MS)
            val authResponse = isoDep.transceive(NfcPocProtocol.authCommand(challenge))
            verifier.verify(authResponse)
        } catch (_: Exception) {
            verifier.discard()
            ReaderResult.HceRejected("AUTH_TRANSPORT")
        } finally {
            challenge.fill(0)
            challengeLifetime?.clear(challenge)
        }
    }

    private fun physicalUidOrError(uid: ByteArray?): ReaderResult =
        if (uid == null || uid.isEmpty()) ReaderResult.Error("UID_MISSING")
        else ReaderResult.PhysicalUid(uid.toHex())

    companion object {
        const val ISO_DEP_TIMEOUT_MS = 3_000
    }
}

fun interface ChallengeSource {
    fun create(): ByteArray
}

object SecureRandomChallengeSource : ChallengeSource {
    private val random = SecureRandom()
    override fun create(): ByteArray =
        ByteArray(NfcPocProtocol.CHALLENGE_LENGTH).also(random::nextBytes)
}

class ChallengeVerifier(
    private val store: CredentialStore,
    challenge: ByteArray,
    copyChallenge: Boolean = true,
) {
    private val challenge = if (copyChallenge) challenge.copyOf() else challenge
    private var consumed = false

    @Synchronized
    fun verify(response: ByteArray): ReaderResult {
        if (consumed) return ReaderResult.HceRejected("REUSED_RESPONSE")
        consumed = true
        val currentChallenge = challenge.copyOf()
        challenge.fill(0)
        try {
            val parsed = NfcPocProtocol.parseAuthResponse(response)
            if (parsed !is AuthResponseParseResult.Success) {
                return when (parsed) {
                    is AuthResponseParseResult.Rejected -> ReaderResult.HceRejected("AUTH_STATUS")
                    else -> ReaderResult.HceRejected("AUTH_MALFORMED")
                }
            }
            val mapping = store.load() ?: return ReaderResult.HceRejected("UNREGISTERED")
            if (!MessageDigest.isEqual(mapping.credentialId, parsed.credentialId)) {
                return ReaderResult.HceRejected("UNREGISTERED")
            }
            if (!MessageDigest.isEqual(NfcPocProtocol.credentialId(mapping.spki), parsed.credentialId)) {
                return ReaderResult.HceRejected("PIN_MISMATCH")
            }
            val validated = NfcPocProtocol.parseEnrollmentBundle(
                NfcPocProtocol.enrollmentBundle(mapping.credentialId, mapping.spki),
            ) as? EnrollmentParseResult.Valid ?: return ReaderResult.HceRejected("PIN_INVALID")
            val signingInput = NfcPocProtocol.signingInput(parsed.credentialId, currentChallenge)
            val valid = try {
                Signature.getInstance("SHA256withECDSA").run {
                    initVerify(validated.publicKey)
                    update(signingInput)
                    verify(parsed.signature)
                }
            } catch (_: Exception) {
                false
            } finally {
                signingInput.fill(0)
            }
            return if (valid) ReaderResult.HceAuthenticated(parsed.credentialId.toHex())
            else ReaderResult.HceRejected("BAD_SIGNATURE")
        } finally {
            currentChallenge.fill(0)
        }
    }

    @Synchronized
    fun discard() {
        consumed = true
        challenge.fill(0)
    }
}

class AttemptGate {
    private var generation = 0L
    private var processing = false
    private var workerFinished = false
    private var future: Future<*>? = null
    private var closeable: Closeable? = null
    private var challenge: ByteArray? = null

    @Synchronized
    fun claim(): Long? {
        if (processing) return null
        processing = true
        workerFinished = false
        generation += 1
        return generation
    }

    @Synchronized
    fun attachFuture(attempt: Long, value: Future<*>) {
        if (attempt != generation || !processing) {
            value.cancel(true)
        } else if (!workerFinished && !value.isDone) {
            // A very fast worker may finish and clear its resources before submit()
            // returns to the callback. Never resurrect that completed Future here.
            future = value
        }
    }

    @Synchronized
    fun attachCloseable(attempt: Long, value: Closeable): Boolean {
        if (attempt != generation || !processing) {
            value.close()
            return false
        }
        closeable = value
        return true
    }

    @Synchronized
    fun attachChallenge(attempt: Long, value: ByteArray): Boolean {
        if (attempt != generation || !processing) {
            value.fill(0)
            return false
        }
        challenge?.fill(0)
        challenge = value
        return true
    }

    @Synchronized
    fun clearChallenge(attempt: Long, value: ByteArray) {
        if (attempt == generation && challenge === value) challenge = null
    }

    @Synchronized
    fun isCurrent(attempt: Long): Boolean = processing && attempt == generation

    @Synchronized
    fun clearResources(attempt: Long) {
        if (attempt == generation) {
            workerFinished = true
            closeable = null
            future = null
        }
    }

    @Synchronized
    fun reset() {
        resetLocked()
    }

    @Synchronized
    fun resetIfCurrent(attempt: Long): Boolean {
        if (!processing || attempt != generation) return false
        resetLocked()
        return true
    }

    private fun resetLocked() {
        generation += 1
        // Sensitive state is detached and zeroed before any potentially
        // blocking cancellation or transport close.
        challenge?.fill(0)
        challenge = null
        future?.cancel(true)
        future = null
        closeable?.runCatching { close() }
        closeable = null
        workerFinished = false
        processing = false
    }
}

internal fun ByteArray.toHex(): String = joinToString("") { "%02X".format(it.toInt() and 0xFF) }
