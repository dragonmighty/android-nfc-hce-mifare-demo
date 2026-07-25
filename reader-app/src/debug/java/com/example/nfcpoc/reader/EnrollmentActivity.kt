package com.example.nfcpoc.reader

import android.app.Activity
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.widget.TextView

class EnrollmentActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val processor = EnrollmentProcessor(CredentialPreferences(this))
        val result = when (intent?.action) {
            ACTION_ENROLL -> processor.process(
                EnrollmentOperation.ENROLL,
                intent.getStringExtra(EXTRA_BUNDLE),
                intent.getBooleanExtra(EXTRA_REPLACE, false),
            )
            ACTION_CLEAR -> processor.process(EnrollmentOperation.CLEAR)
            else -> EnrollmentProcessor.INVALID_BUNDLE
        }
        setContentView(TextView(this).apply {
            gravity = Gravity.CENTER
            text = result
        })
        Log.i(LOG_TAG, result)
    }

    companion object {
        const val ACTION_ENROLL = "com.example.nfcpoc.reader.action.ENROLL"
        const val ACTION_CLEAR = "com.example.nfcpoc.reader.action.CLEAR_ENROLLMENT"
        const val EXTRA_BUNDLE = "com.example.nfcpoc.reader.extra.ENROLLMENT_BUNDLE"
        const val EXTRA_REPLACE = "com.example.nfcpoc.reader.extra.REPLACE"
        private const val LOG_TAG = "NfcPocEnrollment"
    }
}
