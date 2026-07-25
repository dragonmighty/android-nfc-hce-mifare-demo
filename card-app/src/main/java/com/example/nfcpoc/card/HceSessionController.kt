package com.example.nfcpoc.card

import com.example.nfcpoc.protocol.CommandParseResult
import com.example.nfcpoc.protocol.NfcPocProtocol
import com.example.nfcpoc.protocol.StatusWord

fun interface Cancellation {
    fun cancel()
}

interface ChallengeSigner {
    val credentialId: ByteArray

    @Throws(Exception::class)
    fun sign(challenge: ByteArray, completion: (Result<ByteArray>) -> Unit): Cancellation
}

class HceSessionController(
    private val responseSender: (ByteArray) -> Unit,
    private val stateReporter: (String) -> Unit,
) {
    private var generation = 0L
    private var selected = false
    private var signer: ChallengeSigner? = null
    private var pending: PendingAuth? = null
    private var presentationStage = PresentationStage.IDLE

    @Synchronized
    fun setSigner(value: ChallengeSigner?) {
        signer = value
    }

    fun process(command: ByteArray): ByteArray? {
        return when (val parsed = NfcPocProtocol.parseCommand(command)) {
            CommandParseResult.Select -> handleSelect()
            is CommandParseResult.Auth -> handleAuth(parsed.challenge)
            is CommandParseResult.Rejected -> reject(parsed.statusWord)
        }
    }

    @Synchronized
    fun deactivate() {
        generation++
        selected = false
        pending?.cancellation?.cancel()
        pending = null
        if (presentationStage == PresentationStage.SELECTED ||
            presentationStage == PresentationStage.AUTHENTICATING
        ) {
            stateReporter("FAILED:SESSION_DEACTIVATED")
        }
        presentationStage = PresentationStage.IDLE
    }

    @Synchronized
    private fun handleSelect(): ByteArray {
        generation++
        selected = true
        pending?.cancellation?.cancel()
        pending = null
        presentationStage = PresentationStage.SELECTED
        stateReporter("SELECTED")
        return NfcPocProtocol.response(statusWord = StatusWord.SUCCESS)
    }

    private fun handleAuth(challenge: ByteArray): ByteArray? {
        val currentSigner: ChallengeSigner
        val token: PendingAuth
        synchronized(this) {
            currentSigner = signer ?: return rejectLocked(StatusWord.CONDITIONS_NOT_SATISFIED)
            if (!selected || pending != null) {
                return rejectLocked(StatusWord.CONDITIONS_NOT_SATISFIED)
            }
            token = PendingAuth(generation, challenge.copyOf())
            pending = token
            presentationStage = PresentationStage.AUTHENTICATING
            // Publish acceptance under the session lock so deactivation/new SELECT
            // cannot be followed by a stale AUTHENTICATING event.
            stateReporter("AUTHENTICATING")
        }

        val cancellation = try {
            currentSigner.sign(token.challenge) { result -> complete(token, currentSigner, result) }
        } catch (_: Exception) {
            synchronized(this) {
                if (pending === token && generation == token.generation && selected) {
                    pending = null
                    return rejectLocked(StatusWord.CONDITIONS_NOT_SATISFIED)
                }
            }
            // RF teardown or a newer SELECT already superseded this submission.
            return NfcPocProtocol.response(statusWord = StatusWord.CONDITIONS_NOT_SATISFIED)
        }

        synchronized(this) {
            if (pending === token) {
                token.cancellation = cancellation
            } else {
                cancellation.cancel()
            }
        }
        return null
    }

    private fun complete(token: PendingAuth, usedSigner: ChallengeSigner, result: Result<ByteArray>) {
        synchronized(this) {
            if (pending !== token || generation != token.generation || !selected) return
            pending = null
            presentationStage = PresentationStage.TERMINAL
            val outcome = result.fold(
                onSuccess = { signature ->
                    NfcPocProtocol.response(
                        usedSigner.credentialId.copyOf() + signature,
                        StatusWord.SUCCESS,
                    ) to "AUTHENTICATED"
                },
                onFailure = {
                    NfcPocProtocol.response(statusWord = StatusWord.INTERNAL_ERROR) to
                        "APDU_ERROR:INTERNAL_ERROR"
                },
            )
            // Keep validation and delivery atomic with respect to SELECT/deactivation.
            responseSender(outcome.first)
            stateReporter(outcome.second)
        }
    }

    private fun reject(statusWord: StatusWord): ByteArray = synchronized(this) {
        rejectLocked(statusWord)
    }

    private fun rejectLocked(statusWord: StatusWord): ByteArray {
        presentationStage = PresentationStage.TERMINAL
        stateReporter("APDU_ERROR:${statusWord.code.toString(16).uppercase()}")
        return NfcPocProtocol.response(statusWord = statusWord)
    }

    private class PendingAuth(
        val generation: Long,
        val challenge: ByteArray,
        var cancellation: Cancellation? = null,
    )

    private enum class PresentationStage { IDLE, SELECTED, AUTHENTICATING, TERMINAL }
}
