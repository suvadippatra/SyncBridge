package com.omni.syncbridge

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Handles the one-tap "Copy OTP" notification action on the Secondary device,
 * placing the extracted verification code into the system clipboard and dismissing the alert.
 */
class OtpActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != ACTION_COPY_OTP) return
        val otpCode = intent.getStringExtra(EXTRA_OTP_CODE)?.takeIf { it.isNotBlank() } ?: return
        val notificationId = intent.getIntExtra(EXTRA_NOTIFICATION_ID, -1)

        val clipboard = context.getSystemService(ClipboardManager::class.java)
        clipboard?.setPrimaryClip(ClipData.newPlainText("SyncBridge OTP", otpCode))

        if (notificationId != -1) {
            context.getSystemService(NotificationManager::class.java)?.cancel(notificationId)
        }
        _lastCopiedOtp.value = otpCode
    }

    companion object {
        const val ACTION_COPY_OTP = "com.omni.syncbridge.action.COPY_OTP"
        const val EXTRA_OTP_CODE = "extra_otp_code"
        const val EXTRA_NOTIFICATION_ID = "extra_notification_id"

        private val _lastCopiedOtp = MutableStateFlow<String?>(null)
        val lastCopiedOtp: StateFlow<String?> = _lastCopiedOtp.asStateFlow()
    }
}
