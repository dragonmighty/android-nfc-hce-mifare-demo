package com.example.nfcpoc.protocol

import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NfcPocProtocolTest {
    @Test
    fun selectAndAuthCommandsHaveExactWireEncoding() {
        assertEquals(
            "00A4040007F0123456789001",
            NfcPocProtocol.selectAidCommand.toHex(),
        )

        val challenge = ByteArray(32) { it.toByte() }
        val auth = NfcPocProtocol.authCommand(challenge)
        assertEquals(38, auth.size)
        assertEquals("8010000020", auth.copyOfRange(0, 5).toHex())
        assertArrayEquals(challenge, auth.copyOfRange(5, 37))
        assertEquals(0, auth.last().toInt())
    }

    @Test
    fun callersCannotMutateFixedWireConstants() {
        NfcPocProtocol.attendanceAid[0] = 0x00
        NfcPocProtocol.signingDomain[0] = 0x00

        assertEquals("00A4040007F0123456789001", NfcPocProtocol.selectAidCommand.toHex())
        assertEquals(
            "NFC-HCE-POC-AUTH-v1",
            NfcPocProtocol.signingInput(ByteArray(16), ByteArray(32))
                .copyOfRange(0, 19).toString(Charsets.US_ASCII),
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun authCommandRejectsWrongChallengeLength() {
        NfcPocProtocol.authCommand(ByteArray(31))
    }

    @Test
    fun signingInputIsExact74ByteConcatenation() {
        val credentialId = ByteArray(16) { (0xA0 + it).toByte() }
        val challenge = ByteArray(32) { (0x20 + it).toByte() }
        val input = NfcPocProtocol.signingInput(credentialId, challenge)

        assertEquals(74, input.size)
        assertEquals("NFC-HCE-POC-AUTH-v1", input.copyOfRange(0, 19).toString(Charsets.US_ASCII))
        assertArrayEquals(NfcPocProtocol.attendanceAid, input.copyOfRange(19, 26))
        assertArrayEquals(credentialId, input.copyOfRange(26, 42))
        assertArrayEquals(challenge, input.copyOfRange(42, 74))
    }

    @Test
    fun commandParserAcceptsValidCommands() {
        assertEquals(CommandParseResult.Select, NfcPocProtocol.parseCommand(NfcPocProtocol.selectAidCommand))

        val challenge = ByteArray(32) { it.toByte() }
        val parsed = NfcPocProtocol.parseCommand(NfcPocProtocol.authCommand(challenge))
        assertTrue(parsed is CommandParseResult.Auth)
        assertArrayEquals(challenge, (parsed as CommandParseResult.Auth).challenge)
    }

    @Test
    fun commandValidationUsesSpecifiedPriority() {
        val badEverything = byteArrayOf(0x7F, 0x7F, 0x7F, 0x7F)
        assertRejected(StatusWord.CLA_NOT_SUPPORTED, badEverything)

        val badInsAndP = byteArrayOf(0x00, 0x7F, 0x7F, 0x7F)
        assertRejected(StatusWord.INS_NOT_SUPPORTED, badInsAndP)

        val badPAndLength = byteArrayOf(0x00, 0xA4.toByte(), 0x00, 0x7F)
        assertRejected(StatusWord.INCORRECT_P1_P2, badPAndLength)

        assertRejected(StatusWord.WRONG_LENGTH, byteArrayOf(0x00, 0xA4.toByte(), 0x04, 0x00))
        assertRejected(StatusWord.WRONG_LENGTH, NfcPocProtocol.selectAidCommand + 0x00)

        val otherAid = NfcPocProtocol.selectAidCommand.clone().also { it[11] = 0x02 }
        assertRejected(StatusWord.NOT_FOUND, otherAid)
    }

    @Test
    fun authParserRejectsWrongLcMissingLeAndExtraBytes() {
        val valid = NfcPocProtocol.authCommand(ByteArray(32))
        assertRejected(StatusWord.WRONG_LENGTH, valid.clone().also { it[4] = 31 })
        assertRejected(StatusWord.WRONG_LENGTH, valid.copyOf(37))
        assertRejected(StatusWord.WRONG_LENGTH, valid.clone().also { it[37] = 1 })
        assertRejected(StatusWord.WRONG_LENGTH, valid + 0x00)
    }

    @Test
    fun responseParserPreservesKnownAndUnknownStatus() {
        assertEquals(ResponseParseResult.Malformed, NfcPocProtocol.parseResponse(byteArrayOf(0x90.toByte())))

        val known = NfcPocProtocol.parseResponse(byteArrayOf(0x01, 0x90.toByte(), 0x00)) as ResponseParseResult.Parsed
        assertArrayEquals(byteArrayOf(0x01), known.data)
        assertEquals(StatusWord.SUCCESS, known.statusWord)
        assertEquals(0x9000, known.statusCode)

        val unknown = NfcPocProtocol.parseResponse(byteArrayOf(0x62, 0x00)) as ResponseParseResult.Parsed
        assertEquals(null, unknown.statusWord)
        assertEquals(0x6200, unknown.statusCode)
    }

    @Test
    fun onlyExact6a82SelectAllowsUidFallback() {
        assertEquals(SelectDecision.PhysicalUidFallback, NfcPocProtocol.decideSelect(byteArrayOf(0x6A, 0x82.toByte())))
        assertEquals(SelectDecision.AidSelected, NfcPocProtocol.decideSelect(byteArrayOf(0x90.toByte(), 0x00)))
        assertEquals(SelectDecision.Error, NfcPocProtocol.decideSelect(byteArrayOf(0x01, 0x6A, 0x82.toByte())))
        assertEquals(SelectDecision.Error, NfcPocProtocol.decideSelect(byteArrayOf(0x6A)))
        assertEquals(SelectDecision.Error, NfcPocProtocol.decideSelect(byteArrayOf(0x6F, 0x00)))
        assertEquals(SelectDecision.Error, NfcPocProtocol.decideSelect(byteArrayOf(0x62, 0x00)))
    }

    @Test
    fun onceAidIsSelectedFailureNeverDowngradesToPhysicalUid() {
        assertEquals(ReaderRoute.HceAuthenticated, NfcPocProtocol.routeAfterAidSelected(true))
        assertEquals(ReaderRoute.HceRejected, NfcPocProtocol.routeAfterAidSelected(false))
        assertEquals(ReaderRoute.PhysicalUid, NfcPocProtocol.routeWithoutIsoDep(true))
        assertEquals(ReaderRoute.Error, NfcPocProtocol.routeWithoutIsoDep(false))
    }

    @Test
    fun authResponseParsesCanonicalDerAtBothLengthBoundaries() {
        val id = ByteArray(16) { it.toByte() }
        val minimum = byteArrayOf(0x30, 0x06, 0x02, 0x01, 0x01, 0x02, 0x01, 0x01)
        val maximum = byteArrayOf(0x30, 0x46, 0x02, 0x21, 0x00) +
            ByteArray(32) { if (it == 0) 0x80.toByte() else 0x01 } +
            byteArrayOf(0x02, 0x21, 0x00) +
            ByteArray(32) { if (it == 0) 0x80.toByte() else 0x02 }

        assertEquals(8, minimum.size)
        assertEquals(72, maximum.size)
        assertAuthSuccess(id, minimum)
        assertAuthSuccess(id, maximum)
    }

    @Test
    fun authResponseRejectsMalformedAndNoncanonicalDer() {
        val id = ByteArray(16)
        val negative = byteArrayOf(0x30, 0x06, 0x02, 0x01, 0x80.toByte(), 0x02, 0x01, 0x01)
        val padded = byteArrayOf(0x30, 0x07, 0x02, 0x02, 0x00, 0x01, 0x02, 0x01, 0x01)
        val zero = byteArrayOf(0x30, 0x06, 0x02, 0x01, 0x00, 0x02, 0x01, 0x01)
        val trailing = byteArrayOf(0x30, 0x06, 0x02, 0x01, 0x01, 0x02, 0x01, 0x01, 0x00)

        for (signature in listOf(negative, padded, zero, trailing)) {
            assertEquals(
                AuthResponseParseResult.Malformed,
                NfcPocProtocol.parseAuthResponse(id + signature + StatusWord.SUCCESS.bytes),
            )
        }
        assertEquals(AuthResponseParseResult.Malformed, NfcPocProtocol.parseAuthResponse(StatusWord.SUCCESS.bytes))
        assertEquals(
            AuthResponseParseResult.Malformed,
            NfcPocProtocol.parseAuthResponse(id + ByteArray(7) + StatusWord.SUCCESS.bytes),
        )
        assertEquals(
            AuthResponseParseResult.Malformed,
            NfcPocProtocol.parseAuthResponse(id + ByteArray(73) + StatusWord.SUCCESS.bytes),
        )
        assertEquals(
            AuthResponseParseResult.Rejected(0x6985),
            NfcPocProtocol.parseAuthResponse(StatusWord.CONDITIONS_NOT_SATISFIED.bytes),
        )
    }

    @Test
    fun enrollmentBundleRoundTripsP256KeyAndComputedCredentialId() {
        val spki = keyPair("secp256r1").public.encoded
        val id = NfcPocProtocol.credentialId(spki)
        val bundle = NfcPocProtocol.enrollmentBundle(id, spki)
        val parsed = NfcPocProtocol.parseEnrollmentBundle(bundle)

        assertTrue(parsed is EnrollmentParseResult.Valid)
        parsed as EnrollmentParseResult.Valid
        assertArrayEquals(id, parsed.credentialId)
        assertArrayEquals(spki, parsed.spki)
        assertEquals("EC", parsed.publicKey.algorithm)
    }

    @Test
    fun enrollmentValidationDistinguishesMismatchFromInvalidBundle() {
        val spki = keyPair("secp256r1").public.encoded
        val id = NfcPocProtocol.credentialId(spki)
        val mismatch = id.clone().also { it[0] = (it[0].toInt() xor 1).toByte() }
        assertEquals(
            EnrollmentParseResult.CredentialIdMismatch,
            NfcPocProtocol.parseEnrollmentBundle(NfcPocProtocol.enrollmentBundle(mismatch, spki)),
        )

        val valid = NfcPocProtocol.enrollmentBundle(id, spki)
        val malformed = listOf(
            "",
            valid.lowercase(),
            "$valid:EXTRA",
            valid.replace(':', ';'),
            "$valid=",
            NfcPocProtocol.enrollmentBundle(id, spki + 0x00),
            NfcPocProtocol.enrollmentBundle(id, keyPair("secp384r1").public.encoded),
        )
        malformed.forEach { assertEquals(EnrollmentParseResult.InvalidBundle, NfcPocProtocol.parseEnrollmentBundle(it)) }

        val encoded = valid.substringAfterLast(':')
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
        val lastIndex = alphabet.indexOf(encoded.last())
        val nonCanonical = encoded.dropLast(1) + alphabet[lastIndex xor 1]
        assertEquals(
            EnrollmentParseResult.InvalidBundle,
            NfcPocProtocol.parseEnrollmentBundle(valid.substringBeforeLast(':') + ":" + nonCanonical),
        )
    }

    @Test
    fun credentialIdIsFirst16BytesOfSha256() {
        assertEquals("BA7816BF8F01CFEA414140DE5DAE2223", NfcPocProtocol.credentialId("abc".toByteArray()).toHex())
    }

    private fun assertRejected(statusWord: StatusWord, command: ByteArray) {
        assertEquals(CommandParseResult.Rejected(statusWord), NfcPocProtocol.parseCommand(command))
    }

    private fun assertAuthSuccess(id: ByteArray, signature: ByteArray) {
        val parsed = NfcPocProtocol.parseAuthResponse(id + signature + StatusWord.SUCCESS.bytes)
        assertTrue(parsed is AuthResponseParseResult.Success)
        parsed as AuthResponseParseResult.Success
        assertArrayEquals(id, parsed.credentialId)
        assertArrayEquals(signature, parsed.signature)
    }

    private fun keyPair(curve: String) = KeyPairGenerator.getInstance("EC").apply {
        initialize(ECGenParameterSpec(curve))
    }.generateKeyPair()

    private fun ByteArray.toHex() = with(NfcPocProtocol) { toHex() }
}
