package com.example.nfcpoc.reader

import android.content.Context
import com.example.nfcpoc.protocol.EnrollmentParseResult
import com.example.nfcpoc.protocol.NfcPocProtocol

class CredentialPreferences(context: Context) : CredentialStore {
    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    override fun load(): CredentialMapping? {
        val bundle = preferences.getString(KEY_BUNDLE, null) ?: return null
        val parsed = NfcPocProtocol.parseEnrollmentBundle(bundle) as? EnrollmentParseResult.Valid ?: return null
        return CredentialMapping(parsed.credentialId.copyOf(), parsed.spki.copyOf())
    }

    override fun save(mapping: CredentialMapping): Boolean {
        val bundle = NfcPocProtocol.enrollmentBundle(mapping.credentialId, mapping.spki)
        if (NfcPocProtocol.parseEnrollmentBundle(bundle) !is EnrollmentParseResult.Valid) return false
        return preferences.edit().putString(KEY_BUNDLE, bundle).commit()
    }

    override fun clear(): Boolean = preferences.edit().remove(KEY_BUNDLE).commit()

    companion object {
        private const val PREFERENCES_NAME = "poc_credential"
        private const val KEY_BUNDLE = "enrollment_bundle"
    }
}
