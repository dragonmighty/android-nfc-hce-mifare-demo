package com.example.nfcpoc.card

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.app.Activity
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.nfc.NfcAdapter
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ImageView
import android.widget.ScrollView
import android.widget.TextView
import com.example.nfcpoc.protocol.NfcPocProtocol
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private val preparationExecutor = Executors.newSingleThreadExecutor()
    private lateinit var rootView: ScrollView
    private lateinit var statusView: TextView
    private lateinit var descriptionView: TextView
    private lateinit var idView: TextView
    private lateinit var enrollmentView: TextView
    private lateinit var presentationController: CardPresentationController
    private var receiverRegistered = false
    private var preparationRequested = false
    private var preparedIdHex: String? = null
    private var preparedEnrollmentBundle: String? = null
    private var enrollmentLogged = false
    private val backgroundTransition = CardBackgroundTransition(
        Color.parseColor(CardDemoTone.PROCESSING.backgroundHex),
    )
    private var backgroundAnimator: ValueAnimator? = null

    private val statusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            intent?.getStringExtra(CardStatusReporter.EXTRA_STATUS)?.let(presentationController::serviceEvent)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildScreen()
        // PhoneWindow requires an attached decor before getInsetsController().
        configureEdgeToEdge(window)
        rootView.requestApplyInsets()
        presentationController = CardPresentationController(
            scheduler = HandlerCardPresentationScheduler(Handler(Looper.getMainLooper())),
            debugBuild = BuildConfig.DEBUG,
            render = ::render,
        )
        presentationController.preparing()
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag") // Pre-33 branch is protected by a signature permission.
    override fun onStart() {
        super.onStart()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(
                statusReceiver,
                IntentFilter(CardStatusReporter.ACTION_STATUS),
                CardStatusReporter.INTERNAL_STATUS_PERMISSION,
                null,
                RECEIVER_NOT_EXPORTED,
            )
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(
                statusReceiver,
                IntentFilter(CardStatusReporter.ACTION_STATUS),
                CardStatusReporter.INTERNAL_STATUS_PERMISSION,
                null,
            )
        }
        receiverRegistered = true
        presentationController.onStart()
        prepareCard()
    }

    override fun onStop() {
        presentationController.onStop()
        if (receiverRegistered) {
            unregisterReceiver(statusReceiver)
            receiverRegistered = false
        }
        super.onStop()
    }

    override fun onDestroy() {
        presentationController.onDestroy()
        backgroundAnimator?.cancel()
        preparationExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun prepareCard() {
        val adapter = NfcAdapter.getDefaultAdapter(this)
        val capability = cardCapabilityDecision(
            hasHceFeature = packageManager.hasSystemFeature(PackageManager.FEATURE_NFC_HOST_CARD_EMULATION),
            hasNfcAdapter = adapter != null,
            nfcEnabled = adapter?.isEnabled == true,
        )
        if (!capability.canPrepareCredential) {
            presentationController.unavailable("This device does not support HCE.")
            return
        }
        val nfcEnabled = capability.rfReady
        preparedIdHex?.let { id ->
            if (nfcEnabled) {
                presentationController.credentialReady(id, preparedEnrollmentBundle)
                logEnrollmentIfReady(preparedEnrollmentBundle)
            } else {
                presentationController.credentialUnavailable(
                    id,
                    preparedEnrollmentBundle,
                    "NFC is disabled. Enable NFC to present this credential.",
                )
            }
            return
        }
        if (preparationRequested) {
            if (nfcEnabled) {
                presentationController.preparing()
            } else {
                presentationController.unavailable("NFC is disabled. Preparing the credential for display.")
            }
            return
        }
        if (nfcEnabled) {
            presentationController.preparing()
        } else {
            presentationController.unavailable("NFC is disabled. Preparing the credential for display.")
        }
        preparationRequested = true

        preparationExecutor.execute {
            try {
                val credential = CardCredentialStore.prepare()
                val idHex = with(NfcPocProtocol) { credential.credentialId.toHex() }
                val bundle = if (BuildConfig.DEBUG) {
                    NfcPocProtocol.enrollmentBundle(credential.credentialId, credential.publicKeySpki)
                } else {
                    null
                }
                runOnUiThread {
                    preparedIdHex = idHex
                    preparedEnrollmentBundle = bundle
                    val currentAdapter = NfcAdapter.getDefaultAdapter(this)
                    if (currentAdapter != null && currentAdapter.isEnabled) {
                        presentationController.credentialReady(idHex, bundle)
                        logEnrollmentIfReady(bundle)
                    } else {
                        presentationController.credentialUnavailable(
                            idHex,
                            bundle,
                            "NFC is disabled. Enable NFC to present this credential.",
                        )
                    }
                }
            } catch (exception: Exception) {
                Log.e(APP_LOG_TAG, "Credential preparation failed: ${exception.javaClass.simpleName}")
                runOnUiThread {
                    preparationRequested = false
                    val currentAdapter = NfcAdapter.getDefaultAdapter(this)
                    if (currentAdapter == null || !currentAdapter.isEnabled) {
                        presentationController.unavailable(
                            "NFC is disabled. Credential preparation will retry when the app starts again.",
                        )
                    } else {
                        presentationController.keyError(exception.javaClass.simpleName)
                    }
                }
            }
        }
    }

    private fun logEnrollmentIfReady(bundle: String?) {
        if (bundle != null && !enrollmentLogged) {
            enrollmentLogged = true
            Log.i(ENROLLMENT_LOG_TAG, ENROLLMENT_LOG_PREFIX + bundle)
        }
    }

    private fun buildScreen() {
        rootView = ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
            setBackgroundColor(backgroundTransition.renderedColor)
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(32), dp(24), dp(32))
        }
        rootView.addView(
            content,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )

        val eyebrow = TextView(this).apply {
            text = getString(R.string.screen_role)
            setTextColor(Color.argb(210, 255, 255, 255))
            textSize = 14f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            letterSpacing = 0.12f
            gravity = Gravity.CENTER
        }
        content.addView(eyebrow, matchWrap(bottom = 18))

        val roleHero = ImageView(this).apply {
            setImageResource(R.drawable.card_role_hero)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            adjustViewBounds = true
            maxWidth = dp(CARD_HERO_MAX_WIDTH_DP)
            maxHeight = dp(CARD_HERO_MAX_HEIGHT_DP)
            contentDescription = getString(R.string.card_role_hero_content_description)
        }
        content.addView(
            roleHero,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(18)
            },
        )

        statusView = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 40f
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            gravity = Gravity.CENTER
            isAccessibilityHeading = true
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        content.addView(statusView, matchWrap(bottom = 10))

        descriptionView = TextView(this).apply {
            setTextColor(Color.argb(225, 255, 255, 255))
            textSize = 17f
            gravity = Gravity.CENTER
            setLineSpacing(0f, 1.15f)
        }
        content.addView(descriptionView, matchWrap(bottom = 24))

        idView = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 30f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            gravity = Gravity.CENTER
            setLineSpacing(dp(5).toFloat(), 1f)
            setPadding(dp(18), dp(22), dp(18), dp(22))
            background = translucentSurface(24)
            contentDescription = "Credential ID"
        }
        content.addView(idView, matchWrap(bottom = 18))

        enrollmentView = TextView(this).apply {
            setTextColor(Color.argb(230, 255, 255, 255))
            textSize = 12f
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            setPadding(dp(18), dp(16), dp(18), dp(16))
            background = translucentSurface(20)
            visibility = View.GONE
        }
        content.addView(enrollmentView, matchWrap())

        rootView.setOnApplyWindowInsetsListener { view, insets ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val systemBars =
                insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                view.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            } else {
                @Suppress("DEPRECATION")
                view.setPadding(
                    insets.systemWindowInsetLeft,
                    insets.systemWindowInsetTop,
                    insets.systemWindowInsetRight,
                    insets.systemWindowInsetBottom,
                )
            }
            insets
        }
        setContentView(rootView)
    }

    private fun render(presentation: CardDemoPresentation) {
        animateBackground(Color.parseColor(presentation.tone.backgroundHex))
        statusView.text = presentation.state
        descriptionView.text = presentation.description
        idView.text = presentation.displayId
        idView.contentDescription = "Credential ID ${presentation.displayId.replace('\n', ' ')}"
        val bundle = presentation.enrollmentBundle
        enrollmentView.visibility = if (bundle == null) View.GONE else View.VISIBLE
        enrollmentView.text = bundle ?: ""
        enrollmentView.contentDescription = bundle?.let { "Debug enrollment bundle. $it" }
    }

    private fun animateBackground(target: Int) {
        if (target == backgroundTransition.targetColor) return
        backgroundAnimator?.let { active ->
            (active.animatedValue as? Int)?.let(backgroundTransition::recordRendered)
            active.cancel()
            backgroundAnimator = null
        }
        val start = backgroundTransition.begin(target) ?: return
        if (start == target) {
            rootView.setBackgroundColor(target)
            return
        }
        backgroundAnimator = ValueAnimator.ofObject(ArgbEvaluator(), start, target).apply {
            duration = 300L
            addUpdateListener {
                val rendered = it.animatedValue as Int
                backgroundTransition.recordRendered(rendered)
                rootView.setBackgroundColor(rendered)
            }
            start()
        }
    }

    private fun translucentSurface(radiusDp: Int) = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(radiusDp).toFloat()
        setColor(Color.argb(34, 255, 255, 255))
        setStroke(dp(1), Color.argb(55, 255, 255, 255))
    }

    private fun matchWrap(bottom: Int = 0) = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
    ).apply { bottomMargin = dp(bottom) }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    @Suppress("DEPRECATION")
    private fun configureEdgeToEdge(window: Window) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.setSystemBarsAppearance(
                0,
                android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                    android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
            )
        } else {
            window.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        }
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
    }

    companion object {
        private const val APP_LOG_TAG = "NfcPocCard"
        private const val ENROLLMENT_LOG_TAG = "NfcPocEnrollment"
        private const val ENROLLMENT_LOG_PREFIX = "NFC_POC_ENROLLMENT_BUNDLE="
    }
}
