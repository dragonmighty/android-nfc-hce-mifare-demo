package com.example.nfcpoc.card

import android.content.Context
import android.content.Intent

object CardStatusReporter {
    const val ACTION_STATUS = "com.example.nfcpoc.card.action.STATUS"
    const val EXTRA_STATUS = "com.example.nfcpoc.card.extra.STATUS"
    const val INTERNAL_STATUS_PERMISSION = "com.example.nfcpoc.card.permission.INTERNAL_STATUS"

    fun send(context: Context, status: String) {
        context.sendBroadcast(
            Intent(ACTION_STATUS)
                .setPackage(context.packageName)
                .putExtra(EXTRA_STATUS, status),
            INTERNAL_STATUS_PERMISSION,
        )
    }
}
