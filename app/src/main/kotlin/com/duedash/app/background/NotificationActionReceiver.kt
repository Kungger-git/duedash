package com.duedash.app.background

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.util.UUID

/** Handles the "Mark paid" and "Undo" notification actions through the Rust core. */
class NotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        val appContext = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            try {
                when (intent.action) {
                    NotificationPublisher.ACTION_MARK_PAID -> {
                        val itemId = intent.getStringExtra(NotificationPublisher.EXTRA_ITEM_ID)
                        if (itemId != null) {
                            val commandId = intent.getStringExtra(NotificationPublisher.EXTRA_COMMAND_ID)
                                ?: UUID.randomUUID().toString()
                            NotificationActions.markPaid(appContext, itemId, commandId)
                        }
                    }
                    NotificationPublisher.ACTION_UNDO_PAYMENT -> {
                        val paymentId = intent.getStringExtra(NotificationPublisher.EXTRA_PAYMENT_ID)
                        if (paymentId != null) {
                            val itemId = intent.getStringExtra(NotificationPublisher.EXTRA_ITEM_ID)
                            NotificationActions.undoPayment(appContext, paymentId, itemId)
                        }
                    }
                }
            } finally {
                pending.finish()
            }
        }
    }
}
