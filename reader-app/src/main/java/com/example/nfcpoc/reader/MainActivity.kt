package com.example.nfcpoc.reader

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.nfc.tech.IsoDep
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import kotlin.math.max

class MainActivity : Activity(), NfcAdapter.ReaderCallback {
    private lateinit var root: FrameLayout
    private lateinit var stateText: TextView
    private lateinit var descriptionText: TextView
    private lateinit var idText: TextView
    private lateinit var credentials: CredentialPreferences
    private lateinit var resets: ReaderResetController
    private var nfcAdapter: NfcAdapter? = null
    private var worker: ExecutorService? = null
    private val attempts = AttemptGate()
    private var renderedBackgroundColor = ReaderPresentationFactory.READY_COLOR
    private var backgroundTarget = ReaderPresentationFactory.READY_COLOR
    private var backgroundAnimator: ValueAnimator? = null
    @Volatile private var resumed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        credentials = CredentialPreferences(this)
        nfcAdapter = NfcAdapter.getDefaultAdapter(this)
        resets = ReaderResetController(attempts, HandlerResetScheduler(Handler(Looper.getMainLooper()))) {
            if (resumed) showOperationalState()
        }
        buildScreen()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        resets.cancel()
        backgroundAnimator?.cancel()
        attempts.reset()
        worker?.shutdownNow()
        worker = Executors.newSingleThreadExecutor()
        showOperationalState()
        nfcAdapter?.takeIf { it.isEnabled }?.enableReaderMode(this, this, READER_FLAGS, null)
    }

    override fun onPause() {
        resumed = false
        nfcAdapter?.disableReaderMode(this)
        resets.cancel()
        backgroundAnimator?.cancel()
        attempts.reset()
        worker?.shutdownNow()
        worker = null
        super.onPause()
    }

    override fun onDestroy() {
        resets.cancel()
        backgroundAnimator?.cancel()
        super.onDestroy()
    }

    override fun onTagDiscovered(tag: Tag) {
        val attempt = attempts.claim() ?: return
        val uid = tag.id?.copyOf()
        publish(attempt, ReaderPresentationFactory.reading())
        val executor = worker ?: run {
            attempts.resetIfCurrent(attempt)
            return
        }
        val future = try {
            executor.submit {
                var channel: AndroidIsoDepChannel? = null
                try {
                    val isoDep = IsoDep.get(tag)
                    if (isoDep != null) {
                        channel = AndroidIsoDepChannel(isoDep)
                        if (!attempts.attachCloseable(attempt, channel)) return@submit
                    }
                    val challengeLifetime = object : ChallengeLifetime {
                        override fun attach(challenge: ByteArray): Boolean =
                            attempts.attachChallenge(attempt, challenge)

                        override fun clear(challenge: ByteArray) =
                            attempts.clearChallenge(attempt, challenge)
                    }
                    val result = ReaderEngine(credentials).process(uid, channel, challengeLifetime)
                    if (!Thread.currentThread().isInterrupted) {
                        publish(attempt, ReaderPresentationFactory.terminal(result))
                    }
                } finally {
                    channel?.runCatching { close() }
                    attempts.clearResources(attempt)
                }
            }
        } catch (_: RejectedExecutionException) {
            publish(attempt, ReaderPresentationFactory.terminal(ReaderResult.Error("WORKER_UNAVAILABLE")))
            return
        }
        attempts.attachFuture(attempt, future)
    }

    private fun buildScreen() {
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        }
        window.statusBarColor = ReaderPresentationFactory.READY_COLOR
        window.navigationBarColor = ReaderPresentationFactory.READY_COLOR
        root = FrameLayout(this).apply {
            setBackgroundColor(renderedBackgroundColor)
            setOnApplyWindowInsetsListener { view, insets ->
                val left: Int
                val top: Int
                val right: Int
                val bottom: Int
                if (android.os.Build.VERSION.SDK_INT >= 30) {
                    val bars = insets.getInsets(
                        WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
                    )
                    left = bars.left
                    top = bars.top
                    right = bars.right
                    bottom = bars.bottom
                } else {
                    val cutout = insets.displayCutout
                    @Suppress("DEPRECATION")
                    left = max(insets.systemWindowInsetLeft, cutout?.safeInsetLeft ?: 0)
                    @Suppress("DEPRECATION")
                    top = max(insets.systemWindowInsetTop, cutout?.safeInsetTop ?: 0)
                    @Suppress("DEPRECATION")
                    right = max(insets.systemWindowInsetRight, cutout?.safeInsetRight ?: 0)
                    @Suppress("DEPRECATION")
                    bottom = max(insets.systemWindowInsetBottom, cutout?.safeInsetBottom ?: 0)
                }
                view.setPadding(left, top, right, bottom)
                insets
            }
        }
        stateText = textView(40f, Typeface.DEFAULT_BOLD).apply {
            gravity = Gravity.CENTER
            isAccessibilityHeading = true
        }
        descriptionText = textView(18f, Typeface.DEFAULT).apply { gravity = Gravity.CENTER }
        idText = textView(30f, Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)).apply {
            gravity = Gravity.CENTER
            setTextIsSelectable(true)
        }
        val statusCard = verticalCard().apply {
            addView(stateText, matchWrap(bottom = 12))
            addView(descriptionText, matchWrap())
        }
        val idCard = verticalCard().apply {
            addView(textView(13f, Typeface.DEFAULT_BOLD).apply {
                text = getString(R.string.verified_id)
                letterSpacing = 0.12f
                gravity = Gravity.CENTER
                alpha = 0.78f
            }, matchWrap(bottom = 12))
            addView(idText, matchWrap())
        }
        val reset = Button(this).apply {
            text = getString(R.string.reset)
            setTextColor(Color.WHITE)
            minHeight = dp(48)
            minimumHeight = dp(48)
            background = roundedSurface(0x26FFFFFF, 24f)
            setOnClickListener { resetReader() }
        }
        val roleHero = ImageView(this).apply {
            setImageResource(R.drawable.reader_role_hero)
            contentDescription = getString(R.string.reader_hero_description)
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            maxWidth = dp(HERO_MAX_WIDTH_DP)
            maxHeight = dp(HERO_MAX_HEIGHT_DP)
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(32), dp(24), dp(32))
            addView(roleHero, LinearLayout.LayoutParams(
                dp(HERO_MAX_WIDTH_DP),
                dp(HERO_MAX_HEIGHT_DP),
            ).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(16)
            })
            addView(statusCard, matchWrap(bottom = 20))
            addView(idCard, matchWrap(bottom = 24))
            addView(reset, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)))
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
            addView(content, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        root.addView(scroll, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(root)
    }

    private fun resetReader() {
        resets.cancel()
        attempts.reset()
        showOperationalState()
    }

    private fun showOperationalState() {
        show(
            ReaderPresentationFactory.operational(
                nfcEnabled = nfcAdapter?.isEnabled == true,
                credentialRegistered = credentials.load() != null,
                debugHint = getString(R.string.no_credential_hint).takeIf { it.isNotBlank() },
            ),
        )
    }

    private fun publish(attempt: Long, presentation: ReaderPresentation) {
        runOnUiThread {
            if (resumed && attempts.isCurrent(attempt)) {
                show(presentation)
                if (presentation.terminal) resets.schedule(attempt)
            }
        }
    }

    private fun show(presentation: ReaderPresentation) {
        stateText.accessibilityLiveRegion = if (presentation.terminal) {
            View.ACCESSIBILITY_LIVE_REGION_POLITE
        } else {
            View.ACCESSIBILITY_LIVE_REGION_NONE
        }
        stateText.text = presentation.title
        descriptionText.text = presentation.description
        idText.text = presentation.displayId
        animateBackground(presentation.color)
        Log.i(LOG_TAG, "${presentation.state} ${presentation.displayId.replace('\n', ' ')}")
    }

    private fun animateBackground(target: Int) {
        if (target == backgroundTarget && backgroundAnimator?.isRunning == true) return
        backgroundAnimator?.cancel()
        if (target == renderedBackgroundColor) {
            backgroundTarget = target
            return
        }
        val start = renderedBackgroundColor
        backgroundTarget = target
        backgroundAnimator = ValueAnimator.ofObject(ArgbEvaluator(), start, target).apply {
            duration = 300L
            addUpdateListener {
                val color = it.animatedValue as Int
                renderedBackgroundColor = color
                root.setBackgroundColor(color)
                window.statusBarColor = color
                window.navigationBarColor = color
            }
            start()
        }
    }

    private fun verticalCard() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setPadding(dp(22), dp(22), dp(22), dp(22))
        background = roundedSurface(0x20FFFFFF, 22f)
    }

    private fun textView(sizeSp: Float, face: Typeface) = TextView(this).apply {
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        typeface = face
        includeFontPadding = false
    }

    private fun roundedSurface(color: Int, radiusDp: Float) = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(color)
        cornerRadius = dp(radiusDp.toInt()).toFloat()
    }

    private fun matchWrap(bottom: Int = 0) = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
    ).apply { bottomMargin = dp(bottom) }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

    companion object {
        const val READER_FLAGS = NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK
        private const val LOG_TAG = "NfcPocReader"
        internal const val HERO_MAX_WIDTH_DP = 280
        internal const val HERO_MAX_HEIGHT_DP = 176
    }
}

private class AndroidIsoDepChannel(private val isoDep: IsoDep) : IsoDepChannel {
    override fun connect() = isoDep.connect()
    override fun setTimeout(milliseconds: Int) { isoDep.timeout = milliseconds }
    override fun transceive(command: ByteArray): ByteArray = isoDep.transceive(command)
    override fun close() = isoDep.close()
}
