package com.example.nfcpoc.reader

import android.os.Handler

enum class ReaderDemoState { NFC_DISABLED, NO_CREDENTIAL, READY, READING, PHYSICAL_UID, HCE_AUTHENTICATED, FAILED }

data class ReaderPresentation(
    val state: ReaderDemoState,
    val title: String,
    val description: String,
    val displayId: String,
    val color: Int,
    val terminal: Boolean,
)

object ReaderPresentationFactory {
    const val READY_COLOR = 0xFF0B3A67.toInt()
    const val PROCESSING_COLOR = 0xFF075985.toInt()
    const val SUCCESS_COLOR = 0xFF0B5D3B.toInt()
    const val FAILURE_COLOR = 0xFF8B1E2D.toInt()
    const val NO_VERIFIED_ID = "NO VERIFIED ID"

    fun operational(nfcEnabled: Boolean, credentialRegistered: Boolean, debugHint: String?): ReaderPresentation = when {
        !nfcEnabled -> ReaderPresentation(
            ReaderDemoState.NFC_DISABLED,
            "NFC_DISABLED",
            "Enable NFC to read a card or phone.",
            NO_VERIFIED_ID,
            FAILURE_COLOR,
            false,
        )
        !credentialRegistered -> ReaderPresentation(
            ReaderDemoState.NO_CREDENTIAL,
            "NO_CREDENTIAL",
            buildString {
                append("Physical UID reading is ready. Register an HCE credential to verify a phone.")
                if (!debugHint.isNullOrBlank()) append("\n\n").append(debugHint)
            },
            NO_VERIFIED_ID,
            READY_COLOR,
            false,
        )
        else -> ReaderPresentation(
            ReaderDemoState.READY,
            "READY",
            "Present a physical card or HCE phone.",
            NO_VERIFIED_ID,
            READY_COLOR,
            false,
        )
    }

    fun reading(): ReaderPresentation = ReaderPresentation(
        ReaderDemoState.READING,
        "READING",
        "Target detected. Reading and verifying…",
        NO_VERIFIED_ID,
        PROCESSING_COLOR,
        false,
    )

    fun terminal(result: ReaderResult): ReaderPresentation = when (result) {
        is ReaderResult.PhysicalUid -> ReaderPresentation(
            ReaderDemoState.PHYSICAL_UID,
            "PHYSICAL_UID",
            "Physical UID route succeeded. Remove the card. Ready again in 10 seconds.",
            groupHexForDisplay(result.uidHex),
            SUCCESS_COLOR,
            true,
        )
        is ReaderResult.HceAuthenticated -> ReaderPresentation(
            ReaderDemoState.HCE_AUTHENTICATED,
            "HCE_AUTHENTICATED",
            "Signature authentication succeeded. Remove the phone. Ready again in 10 seconds.",
            groupHexForDisplay(result.credentialIdHex),
            SUCCESS_COLOR,
            true,
        )
        is ReaderResult.HceRejected -> ReaderPresentation(
            ReaderDemoState.FAILED,
            "FAILED",
            "HCE authentication rejected (${result.reason}). UID fallback is blocked after AID selection. Remove the phone and retry. Ready again in 10 seconds.",
            NO_VERIFIED_ID,
            FAILURE_COLOR,
            true,
        )
        is ReaderResult.Error -> ReaderPresentation(
            ReaderDemoState.FAILED,
            "FAILED",
            "Read failed (${result.reason}). No credential was accepted. Remove the target and retry. Ready again in 10 seconds.",
            NO_VERIFIED_ID,
            FAILURE_COLOR,
            true,
        )
    }

    fun groupHexForDisplay(value: String): String = value
        .uppercase()
        .chunked(4)
        .chunked(3)
        .joinToString("\n") { it.joinToString(" ") }
}

fun interface ScheduledReset {
    fun cancel()
}

fun interface ResetScheduler {
    fun schedule(delayMillis: Long, callback: () -> Unit): ScheduledReset
}

class HandlerResetScheduler(private val handler: Handler) : ResetScheduler {
    override fun schedule(delayMillis: Long, callback: () -> Unit): ScheduledReset {
        val runnable = Runnable(callback)
        handler.postDelayed(runnable, delayMillis)
        return ScheduledReset { handler.removeCallbacks(runnable) }
    }
}

class ReaderResetController(
    private val attempts: AttemptGate,
    private val scheduler: ResetScheduler,
    private val onReset: () -> Unit,
) {
    private var scheduled: ScheduledReset? = null
    private var presentationGeneration = 0L

    @Synchronized
    fun schedule(attempt: Long) {
        scheduled?.cancel()
        presentationGeneration += 1
        val presentation = presentationGeneration
        scheduled = scheduler.schedule(RESET_DELAY_MS) {
            synchronized(this) {
                if (presentation != presentationGeneration) return@synchronized
                if (attempts.resetIfCurrent(attempt)) {
                    presentationGeneration += 1
                    scheduled = null
                    onReset()
                }
            }
        }
    }

    @Synchronized
    fun cancel() {
        scheduled?.cancel()
        scheduled = null
        presentationGeneration += 1
    }

    companion object {
        const val RESET_DELAY_MS = 10_000L
    }
}
