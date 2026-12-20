package com.zerogpu.flashlock.service

import android.app.Notification
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.zerogpu.flashlock.data.FlashlockStateStore

class FlashlockNotificationListener : NotificationListenerService() {

    private val relevantTriggerRegex = Regex(
        """(debited|credited|utr|ref|upi|rs\.|inr|\u20B9|arrest|cbi|rbi|police|escrow)""",
        RegexOption.IGNORE_CASE,
    )

    override fun onListenerConnected() {
        super.onListenerConnected()
        FlashlockStateStore.setNotificationListenerConnected(true)
    }

    override fun onListenerDisconnected() {
        FlashlockStateStore.setNotificationListenerConnected(false)
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val pkg = sbn.packageName ?: return
        if (pkg == packageName) return

        val t0 = SystemClock.elapsedRealtime()
        val extras = sbn.notification?.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim().orEmpty()
        val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim().orEmpty()

        val chunks = listOf(title, bigText.ifBlank { text }, subText)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        if (chunks.isEmpty()) return

        val joined = chunks.joinToString(" | ")
        if (!relevantTriggerRegex.containsMatchIn(joined)) return

        val elapsed = (SystemClock.elapsedRealtime() - t0).coerceAtLeast(1L)
        FlashlockStateStore.setLastNotifSummary("[$pkg] $joined")
        FlashlockStateStore.ingestScreenChunks("notif.$pkg", chunks, elapsed)
    }
}
