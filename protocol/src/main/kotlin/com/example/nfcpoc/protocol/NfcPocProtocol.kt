package com.example.nfcpoc.protocol

import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.PublicKey
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

object NfcPocProtocol {
    private val fixedAttendanceAid = hexToBytes("F0123456789001")
    private val fixedSigningDomain = "NFC-HCE-POC-AUTH-v1".toByteArray(Charsets.US_ASCII)

    val attendanceAid: ByteArray
        get() = fixedAttendanceAid.copyOf()

    val signingDomain: ByteArray
        get() = fixedSigningDomain.copyOf()

    const val CHALLENGE_LENGTH = 32
    const val CREDENTIAL_ID_LENGTH = 16
    const val SIGNING_INPUT_LENGTH = 74
    const val MIN_DER_SIGNATURE_LENGTH = 8
    const val MAX_DER_SIGNATURE_LENGTH = 72

    val selectAidCommand: ByteArray
        get() = byteArrayOf(0x00, 0xA4.toByte(), 0x04, 0x00, 0x07) + fixedAttendanceAid

    fun authCommand(challenge: ByteArray): ByteArray {
        require(challenge.size == CHALLENGE_LENGTH) { "challenge must be 32 bytes" }
        return byteArrayOf(0x80.toByte(), 0x10, 0x00, 0x00, 0x20) +
            challenge + byteArrayOf(0x00)
    }

    fun signingInput(credentialId: ByteArray, challenge: ByteArray): ByteArray {
        require(credentialId.size == CREDENTIAL_ID_LENGTH) { "credential ID must be 16 bytes" }
        require(challenge.size == CHALLENGE_LENGTH) { "challenge must be 32 bytes" }
        return fixedSigningDomain + fixedAttendanceAid + credentialId + challenge
    }

    fun credentialId(spki: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(spki).copyOf(CREDENTIAL_ID_LENGTH)

    fun parseCommand(command: ByteArray): CommandParseResult {
        if (command.isEmpty()) return CommandParseResult.Rejected(StatusWord.WRONG_LENGTH)

        val cla = command[0].toInt() and 0xFF
        if (cla != 0x00 && cla != 0x80) {
            return CommandParseResult.Rejected(StatusWord.CLA_NOT_SUPPORTED)
        }
        if (command.size < 2) return CommandParseResult.Rejected(StatusWord.WRONG_LENGTH)

        val ins = command[1].toInt() and 0xFF
        val expectedIns = if (cla == 0x00) 0xA4 else 0x10
        if (ins != expectedIns) {
            return CommandParseResult.Rejected(StatusWord.INS_NOT_SUPPORTED)
        }
        if (command.size < 4) return CommandParseResult.Rejected(StatusWord.WRONG_LENGTH)

        val expectedP1 = if (cla == 0x00) 0x04 else 0x00
        if ((command[2].toInt() and 0xFF) != expectedP1 || command[3].toInt() != 0) {
            return CommandParseResult.Rejected(StatusWord.INCORRECT_P1_P2)
        }

        return if (cla == 0x00) parseSelectCommand(command) else parseAuthCommand(command)
    }

    private fun parseSelectCommand(command: ByteArray): CommandParseResult {
        if (command.size != 12 || (command[4].toInt() and 0xFF) != fixedAttendanceAid.size) {
            return CommandParseResult.Rejected(StatusWord.WRONG_LENGTH)
        }
        val aid = command.copyOfRange(5, 12)
        return if (aid.contentEquals(fixedAttendanceAid)) {
            CommandParseResult.Select
        } else {
            CommandParseResult.Rejected(StatusWord.NOT_FOUND)
        }
    }

    private fun parseAuthCommand(command: ByteArray): CommandParseResult {
        if (command.size != 38 || (command[4].toInt() and 0xFF) != CHALLENGE_LENGTH || command[37].toInt() != 0) {
            return CommandParseResult.Rejected(StatusWord.WRONG_LENGTH)
        }
        return CommandParseResult.Auth(command.copyOfRange(5, 37))
    }

    fun response(data: ByteArray = byteArrayOf(), statusWord: StatusWord): ByteArray =
        data + statusWord.bytes

    fun parseResponse(response: ByteArray): ResponseParseResult {
        if (response.size < 2) return ResponseParseResult.Malformed
        val data = response.copyOf(response.size - 2)
        val code = ((response[response.size - 2].toInt() and 0xFF) shl 8) or
            (response.last().toInt() and 0xFF)
        return ResponseParseResult.Parsed(data, StatusWord.fromCode(code), code)
    }

    fun decideSelect(response: ByteArray): SelectDecision {
        val parsed = parseResponse(response)
        if (parsed !is ResponseParseResult.Parsed || parsed.data.isNotEmpty()) {
            return SelectDecision.Error
        }
        return when (parsed.statusWord) {
            StatusWord.SUCCESS -> SelectDecision.AidSelected
            StatusWord.NOT_FOUND -> SelectDecision.PhysicalUidFallback
            else -> SelectDecision.Error
        }
    }

    fun routeWithoutIsoDep(hasUid: Boolean): ReaderRoute =
        if (hasUid) ReaderRoute.PhysicalUid else ReaderRoute.Error

    fun routeAfterAidSelected(authenticationSucceeded: Boolean): ReaderRoute =
        if (authenticationSucceeded) ReaderRoute.HceAuthenticated else ReaderRoute.HceRejected

    fun parseAuthResponse(response: ByteArray): AuthResponseParseResult {
        val parsed = parseResponse(response)
        if (parsed !is ResponseParseResult.Parsed) return AuthResponseParseResult.Malformed
        if (parsed.statusWord != StatusWord.SUCCESS) {
            return AuthResponseParseResult.Rejected(parsed.statusCode)
        }
        if (parsed.data.size !in (CREDENTIAL_ID_LENGTH + MIN_DER_SIGNATURE_LENGTH)..
            (CREDENTIAL_ID_LENGTH + MAX_DER_SIGNATURE_LENGTH)
        ) {
            return AuthResponseParseResult.Malformed
        }
        val credentialId = parsed.data.copyOfRange(0, CREDENTIAL_ID_LENGTH)
        val signature = parsed.data.copyOfRange(CREDENTIAL_ID_LENGTH, parsed.data.size)
        if (!isCanonicalP256EcdsaDer(signature)) return AuthResponseParseResult.Malformed
        return AuthResponseParseResult.Success(credentialId, signature)
    }

    fun isCanonicalP256EcdsaDer(signature: ByteArray): Boolean {
        if (signature.size !in MIN_DER_SIGNATURE_LENGTH..MAX_DER_SIGNATURE_LENGTH) return false
        if ((signature[0].toInt() and 0xFF) != 0x30) return false
        val sequenceLength = signature[1].toInt() and 0xFF
        if (sequenceLength and 0x80 != 0 || sequenceLength != signature.size - 2) return false
        var offset = 2
        repeat(2) {
            if (offset + 2 > signature.size || (signature[offset].toInt() and 0xFF) != 0x02) return false
            val length = signature[offset + 1].toInt() and 0xFF
            if (length !in 1..33 || offset + 2 + length > signature.size) return false
            val first = signature[offset + 2].toInt() and 0xFF
            if (first and 0x80 != 0) return false
            if (length > 1 && first == 0 && (signature[offset + 3].toInt() and 0x80) == 0) return false
            if (signature.copyOfRange(offset + 2, offset + 2 + length).all { it == 0.toByte() }) return false
            offset += 2 + length
        }
        return offset == signature.size
    }

    fun enrollmentBundle(credentialId: ByteArray, spki: ByteArray): String {
        require(credentialId.size == CREDENTIAL_ID_LENGTH) { "credential ID must be 16 bytes" }
        val encodedKey = Base64.getUrlEncoder().withoutPadding().encodeToString(spki)
        return "$ENROLLMENT_PREFIX:${credentialId.toHex()}:$encodedKey"
    }

    fun parseEnrollmentBundle(bundle: String): EnrollmentParseResult {
        val parts = bundle.split(':')
        if (parts.size != 3 || parts[0] != ENROLLMENT_PREFIX ||
            !parts[1].matches(Regex("[0-9A-F]{32}")) || parts[2].isEmpty() ||
            '=' in parts[2] || !parts[2].matches(Regex("[A-Za-z0-9_-]+"))
        ) {
            return EnrollmentParseResult.InvalidBundle
        }
        val statedId = try {
            hexToBytes(parts[1])
        } catch (_: IllegalArgumentException) {
            return EnrollmentParseResult.InvalidBundle
        }
        val spki = try {
            Base64.getUrlDecoder().decode(parts[2])
        } catch (_: IllegalArgumentException) {
            return EnrollmentParseResult.InvalidBundle
        }
        if (Base64.getUrlEncoder().withoutPadding().encodeToString(spki) != parts[2]) {
            return EnrollmentParseResult.InvalidBundle
        }
        val key = parseP256PublicKey(spki) ?: return EnrollmentParseResult.InvalidBundle
        val computedId = credentialId(spki)
        if (!MessageDigest.isEqual(statedId, computedId)) {
            return EnrollmentParseResult.CredentialIdMismatch
        }
        return EnrollmentParseResult.Valid(statedId, spki, key)
    }

    private fun parseP256PublicKey(spki: ByteArray): PublicKey? {
        return try {
            if (!derObjectConsumesAll(spki)) return null
            val publicKey = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(spki)) as? ECPublicKey
                ?: return null
            if (!publicKey.encoded.contentEquals(spki)) return null
            val expected = AlgorithmParameters.getInstance("EC").apply {
                init(ECGenParameterSpec("secp256r1"))
            }.getParameterSpec(ECParameterSpec::class.java)
            if (!sameParameters(publicKey.params, expected)) return null
            publicKey
        } catch (_: Exception) {
            null
        }
    }

    private fun sameParameters(actual: ECParameterSpec, expected: ECParameterSpec): Boolean =
        actual.curve == expected.curve && actual.generator == expected.generator &&
            actual.order == expected.order && actual.cofactor == expected.cofactor

    private fun derObjectConsumesAll(value: ByteArray): Boolean {
        if (value.size < 2 || (value[0].toInt() and 0xFF) != 0x30) return false
        val firstLength = value[1].toInt() and 0xFF
        val headerLength: Int
        val contentLength: Int
        if (firstLength and 0x80 == 0) {
            headerLength = 2
            contentLength = firstLength
        } else {
            val lengthBytes = firstLength and 0x7F
            if (lengthBytes !in 1..4 || value.size < 2 + lengthBytes || value[2].toInt() == 0) return false
            var length = 0
            for (index in 0 until lengthBytes) {
                length = (length shl 8) or (value[2 + index].toInt() and 0xFF)
            }
            if (length < 128) return false
            headerLength = 2 + lengthBytes
            contentLength = length
        }
        return headerLength + contentLength == value.size
    }

    fun ByteArray.toHex(): String = joinToString("") { "%02X".format(it.toInt() and 0xFF) }

    fun hexToBytes(value: String): ByteArray {
        require(value.length % 2 == 0 && value.matches(Regex("[0-9A-Fa-f]*"))) { "invalid hex" }
        return ByteArray(value.length / 2) { index -> value.substring(index * 2, index * 2 + 2).toInt(16).toByte() }
    }

    const val ENROLLMENT_PREFIX = "NFC-HCE-POC-ENROLL-v1"
}

enum class StatusWord(val code: Int) {
    SUCCESS(0x9000),
    NOT_FOUND(0x6A82),
    CLA_NOT_SUPPORTED(0x6E00),
    INS_NOT_SUPPORTED(0x6D00),
    INCORRECT_P1_P2(0x6A86),
    WRONG_LENGTH(0x6700),
    CONDITIONS_NOT_SATISFIED(0x6985),
    INTERNAL_ERROR(0x6F00);

    val bytes: ByteArray
        get() = byteArrayOf((code ushr 8).toByte(), code.toByte())

    companion object {
        fun fromCode(code: Int): StatusWord? = entries.firstOrNull { it.code == code }
    }
}

sealed interface CommandParseResult {
    data object Select : CommandParseResult
    data class Auth(val challenge: ByteArray) : CommandParseResult
    data class Rejected(val statusWord: StatusWord) : CommandParseResult
}

sealed interface ResponseParseResult {
    data object Malformed : ResponseParseResult
    data class Parsed(val data: ByteArray, val statusWord: StatusWord?, val statusCode: Int) : ResponseParseResult
}

sealed interface AuthResponseParseResult {
    data object Malformed : AuthResponseParseResult
    data class Rejected(val statusCode: Int) : AuthResponseParseResult
    data class Success(val credentialId: ByteArray, val signature: ByteArray) : AuthResponseParseResult
}

enum class SelectDecision { AidSelected, PhysicalUidFallback, Error }

enum class ReaderRoute { PhysicalUid, HceAuthenticated, HceRejected, Error }

sealed interface EnrollmentParseResult {
    data object InvalidBundle : EnrollmentParseResult
    data object CredentialIdMismatch : EnrollmentParseResult
    data class Valid(val credentialId: ByteArray, val spki: ByteArray, val publicKey: PublicKey) : EnrollmentParseResult
}
