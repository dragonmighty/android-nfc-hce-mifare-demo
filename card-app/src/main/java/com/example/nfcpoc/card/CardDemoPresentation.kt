package com.example.nfcpoc.card

import android.os.Handler

internal const val CARD_TERMINAL_RESET_DELAY_MS = 10_000L
internal const val CARD_HERO_MAX_WIDTH_DP = 280
internal const val CARD_HERO_MAX_HEIGHT_DP = 176

internal enum class CardDemoTone(val backgroundHex: String) {
    READY("#0B3A67"),
    PROCESSING("#075985"),
    SUCCESS("#0B5D3B"),
    FAILURE("#8B1E2D"),
}

internal data class CardDemoPresentation(
    val state: String,
    val description: String,
    val displayId: String,
    val tone: CardDemoTone,
    val enrollmentBundle: String? = null,
    val terminal: Boolean = false,
)

/** Tracks the color actually drawn separately from the latest animation target. */
internal class CardBackgroundTransition(initialColor: Int) {
    var renderedColor: Int = initialColor
        private set
    var targetColor: Int = initialColor
        private set

    fun recordRendered(color: Int) {
        renderedColor = color
    }

    fun begin(target: Int): Int? {
        if (target == targetColor) return null
        targetColor = target
        return renderedColor
    }
}

internal data class CardCapabilityDecision(
    val canPrepareCredential: Boolean,
    val rfReady: Boolean,
)

internal fun cardCapabilityDecision(
    hasHceFeature: Boolean,
    hasNfcAdapter: Boolean,
    nfcEnabled: Boolean,
) = CardCapabilityDecision(
    canPrepareCredential = hasHceFeature && hasNfcAdapter,
    rfReady = hasHceFeature && hasNfcAdapter && nfcEnabled,
)

internal fun groupedHexForDisplay(value: String): String {
    val groups = value.uppercase().chunked(4)
    return groups.chunked(3).joinToString("\n") { row -> row.joinToString(" ") }
}

internal fun interface CardPresentationScheduler {
    fun schedule(delayMs: Long, callback: () -> Unit): Cancellation
}

internal class HandlerCardPresentationScheduler(
    private val handler: Handler,
) : CardPresentationScheduler {
    override fun schedule(delayMs: Long, callback: () -> Unit): Cancellation {
        val runnable = Runnable(callback)
        handler.postDelayed(runnable, delayMs)
        return Cancellation { handler.removeCallbacks(runnable) }
    }
}

/** Owns only Activity presentation state; it has no reference to the HCE session. */
internal class CardPresentationController(
    private val scheduler: CardPresentationScheduler,
    private val debugBuild: Boolean,
    private val render: (CardDemoPresentation) -> Unit,
) {
    private var generation = 0L
    private var scheduledReset: Cancellation? = null
    private var started = false
    private var credentialIdHex: String? = null
    private var enrollmentBundle: String? = null
    private var persistentProblem: CardDemoPresentation? = null

    @Synchronized
    fun onStart() {
        started = true
        val initial = persistentProblem ?: readyOrPreparing()
        accept(initial)
    }

    @Synchronized
    fun onStop() {
        started = false
        invalidateTimer()
    }

    @Synchronized
    fun onDestroy() {
        started = false
        invalidateTimer()
    }

    @Synchronized
    fun preparing() {
        persistentProblem = null
        accept(preparingPresentation())
    }

    @Synchronized
    fun unavailable(reason: String = "HCE is unavailable or NFC is disabled") {
        persistentProblem = CardDemoPresentation(
            state = "UNAVAILABLE",
            description = reason,
            displayId = credentialDisplayOrDash(),
            tone = CardDemoTone.FAILURE,
        )
        accept(persistentProblem!!)
    }

    @Synchronized
    fun keyError(reason: String) {
        persistentProblem = CardDemoPresentation(
            state = "FAILED",
            description = "Credential preparation failed: $reason",
            displayId = credentialDisplayOrDash(),
            tone = CardDemoTone.FAILURE,
        )
        accept(persistentProblem!!)
    }

    @Synchronized
    fun credentialReady(idHex: String, bundle: String?) {
        credentialIdHex = idHex.uppercase()
        enrollmentBundle = bundle
        persistentProblem = null
        accept(readyPresentation())
    }

    @Synchronized
    fun credentialUnavailable(idHex: String, bundle: String?, reason: String) {
        credentialIdHex = idHex.uppercase()
        enrollmentBundle = bundle
        persistentProblem = CardDemoPresentation(
            state = "UNAVAILABLE",
            description = reason,
            displayId = credentialDisplayOrDash(),
            tone = CardDemoTone.FAILURE,
        )
        accept(persistentProblem!!)
    }

    @Synchronized
    fun serviceEvent(rawStatus: String) {
        when {
            rawStatus.startsWith("READY:") -> {
                val id = rawStatus.substringAfter(':')
                if (id.isNotBlank()) credentialIdHex = id.uppercase()
                persistentProblem = null
                accept(
                    if (debugBuild && enrollmentBundle == null) {
                        preparingPresentation()
                    } else {
                        readyPresentation()
                    },
                )
            }

            rawStatus == "SELECTED" || rawStatus == "AUTHENTICATING" -> accept(
                CardDemoPresentation(
                    state = "AUTHENTICATING",
                    description = if (rawStatus == "SELECTED") {
                        "Reader connected. Waiting for challenge."
                    } else {
                        "Signing the reader challenge."
                    },
                    displayId = credentialDisplayOrDash(),
                    tone = CardDemoTone.PROCESSING,
                ),
            )

            rawStatus == "AUTHENTICATED" -> accept(
                CardDemoPresentation(
                    state = "AUTHENTICATED",
                    description = "Challenge signed successfully. Remove phone. Returning to READY in 10 seconds.",
                    displayId = credentialDisplayOrDash(),
                    tone = CardDemoTone.SUCCESS,
                    terminal = true,
                ),
            )

            rawStatus.startsWith("APDU_ERROR:") -> transientFailure(
                "APDU rejected: ${rawStatus.substringAfter(':')}"
            )

            rawStatus.startsWith("FAILED:") -> transientFailure(
                when (rawStatus.substringAfter(':')) {
                    "SESSION_DEACTIVATED" -> "NFC connection ended before authentication completed."
                    else -> "Authentication failed: ${rawStatus.substringAfter(':')}"
                },
            )

            rawStatus.startsWith("KEY_ERROR:") -> keyError(rawStatus.substringAfter(':'))
        }
    }

    @Synchronized
    private fun transientFailure(reason: String) {
        accept(
            CardDemoPresentation(
                state = "FAILED",
                description = "$reason Remove phone and try again. Returning to READY in 10 seconds.",
                displayId = credentialDisplayOrDash(),
                tone = CardDemoTone.FAILURE,
                terminal = true,
            ),
        )
    }

    private fun accept(presentation: CardDemoPresentation) {
        invalidateTimer()
        if (!started) return
        render(presentation)
        if (!presentation.terminal || credentialIdHex == null) return

        val acceptedGeneration = generation
        scheduledReset = scheduler.schedule(CARD_TERMINAL_RESET_DELAY_MS) {
            resetIfCurrent(acceptedGeneration)
        }
    }

    @Synchronized
    private fun resetIfCurrent(acceptedGeneration: Long) {
        if (!started || generation != acceptedGeneration) return
        scheduledReset = null
        generation++
        render(readyPresentation())
    }

    private fun invalidateTimer() {
        generation++
        scheduledReset?.cancel()
        scheduledReset = null
    }

    private fun readyOrPreparing() = if (credentialIdHex == null) {
        preparingPresentation()
    } else {
        readyPresentation()
    }

    private fun preparingPresentation() = CardDemoPresentation(
        state = "PREPARING",
        description = "Preparing credential",
        displayId = credentialDisplayOrDash(),
        tone = CardDemoTone.PROCESSING,
    )

    private fun readyPresentation() = CardDemoPresentation(
        state = "READY",
        description = "HCE card is ready. Present this phone to the reader.",
        displayId = credentialDisplayOrDash(),
        tone = CardDemoTone.READY,
        enrollmentBundle = enrollmentBundle.takeIf { debugBuild },
    )

    private fun credentialDisplayOrDash() = credentialIdHex?.let(::groupedHexForDisplay) ?: "—"
}
