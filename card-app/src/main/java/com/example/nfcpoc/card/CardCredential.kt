package com.example.nfcpoc.card

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.example.nfcpoc.protocol.NfcPocProtocol
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec

data class CardCredential(
    val credentialId: ByteArray,
    val publicKeySpki: ByteArray,
    val privateKey: PrivateKey,
)

object CardCredentialStore {
    private const val KEY_ALIAS = "nfc_hce_poc_signing_key_v1"
    private val readiness = PreparedCredentialRegistry<CardCredential>()

    @Synchronized
    fun prepare(): CardCredential {
        readiness.current()?.let { return it }
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (!keyStore.containsAlias(KEY_ALIAS)) {
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").apply {
                initialize(
                    KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_SIGN)
                        .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                        .setDigests(KeyProperties.DIGEST_SHA256)
                        .build(),
                )
            }.generateKeyPair()
        }

        val privateKey = keyStore.getKey(KEY_ALIAS, null) as? PrivateKey
            ?: error("Keystore private key is unavailable")
        val spki = keyStore.getCertificate(KEY_ALIAS)?.publicKey?.encoded
            ?: error("Keystore public key is unavailable")

        // Fail preparation before accepting AUTH if this key cannot initialize the required signer.
        Signature.getInstance(SIGNATURE_ALGORITHM).initSign(privateKey)
        return CardCredential(NfcPocProtocol.credentialId(spki), spki, privateKey).also {
            readiness.publish(it)
        }
    }

    fun observePrepared(listener: (CardCredential) -> Unit): Cancellation = readiness.observe(listener)

    const val SIGNATURE_ALGORITHM = "SHA256withECDSA"
}
