package com.example.nfcpoc.card

import android.nfc.cardemulation.HostApduService
import android.os.Bundle
import android.util.Log
import com.example.nfcpoc.protocol.NfcPocProtocol
import java.security.Signature
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class AttendanceHostApduService : HostApduService() {
    private lateinit var signingExecutor: ExecutorService
    private lateinit var session: HceSessionController
    private var readinessObservation: Cancellation? = null
    @Volatile
    private var destroyed = false

    override fun onCreate() {
        super.onCreate()
        signingExecutor = Executors.newSingleThreadExecutor()
        session = HceSessionController(
            responseSender = ::sendResponseApdu,
            stateReporter = ::reportState,
        )
        readinessObservation = CardCredentialStore.observePrepared(::installCredential)
        signingExecutor.execute {
            try {
                CardCredentialStore.prepare()
            } catch (exception: Exception) {
                Log.e(LOG_TAG, "Credential preparation failed: ${exception.javaClass.simpleName}")
                session.setSigner(null)
                reportState("KEY_ERROR:${exception.javaClass.simpleName}")
            }
        }
    }

    override fun processCommandApdu(commandApdu: ByteArray?, extras: Bundle?): ByteArray? {
        return session.process(commandApdu ?: byteArrayOf())
    }

    override fun onDeactivated(reason: Int) {
        session.deactivate()
        Log.i(LOG_TAG, "HCE session deactivated: reason=$reason")
    }

    override fun onDestroy() {
        destroyed = true
        readinessObservation?.cancel()
        readinessObservation = null
        session.deactivate()
        signingExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun installCredential(credential: CardCredential) {
        if (destroyed) return
        session.setSigner(KeystoreChallengeSigner(credential, signingExecutor))
        reportState("READY:${with(NfcPocProtocol) { credential.credentialId.toHex() }}")
    }

    private fun reportState(state: String) {
        Log.i(LOG_TAG, state)
        CardStatusReporter.send(this, state)
    }

    private class KeystoreChallengeSigner(
        private val credential: CardCredential,
        private val executor: ExecutorService,
    ) : ChallengeSigner {
        override val credentialId: ByteArray
            get() = credential.credentialId.copyOf()

        override fun sign(challenge: ByteArray, completion: (Result<ByteArray>) -> Unit): Cancellation {
            val future = executor.submit {
                completion(
                    runCatching {
                        Signature.getInstance(CardCredentialStore.SIGNATURE_ALGORITHM).run {
                            initSign(credential.privateKey)
                            update(NfcPocProtocol.signingInput(credential.credentialId, challenge))
                            sign()
                        }
                    },
                )
            }
            return Cancellation { future.cancel(true) }
        }
    }

    companion object {
        private const val LOG_TAG = "NfcPocCard"
    }
}
