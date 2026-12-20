package com.zerogpu.flashlock.messages

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

data class StoredCustomSms(
    val sender: String,
    val bankName: String,
    val body: String,
    val createdAtMs: Long,
)

object DemoSmsStore {
    private const val PREFS = "flashlock_demo_messages_v2"
    private const val KEY_CUSTOM_LIST = "custom_sms_list"

    private val _revision = MutableStateFlow(0L)
    val revision: StateFlow<Long> = _revision.asStateFlow()

    fun appendCustomSms(context: Context, sender: String, bankName: String, body: String, createdAtMs: Long) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val arr = try {
            JSONArray(prefs.getString(KEY_CUSTOM_LIST, "[]"))
        } catch (_: Exception) {
            JSONArray()
        }
        arr.put(
            JSONObject().apply {
                put("sender", sender)
                put("bankName", bankName)
                put("body", body)
                put("createdAtMs", createdAtMs)
            },
        )
        prefs.edit().putString(KEY_CUSTOM_LIST, arr.toString()).apply()
        _revision.value = System.currentTimeMillis()
    }

    fun loadCustomSms(context: Context): List<StoredCustomSms> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val arr = try {
            JSONArray(prefs.getString(KEY_CUSTOM_LIST, "[]"))
        } catch (_: Exception) {
            return emptyList()
        }
        val out = mutableListOf<StoredCustomSms>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val sender = obj.optString("sender", "AD-HDFCBK")
            val bankName = obj.optString("bankName", "")
            val body = obj.optString("body", "")
            val ts = obj.optLong("createdAtMs", System.currentTimeMillis())
            if (body.isNotBlank()) out.add(StoredCustomSms(sender, bankName, body, ts))
        }
        return out
    }

    fun clearCustomSms(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_CUSTOM_LIST).apply()
        _revision.value = System.currentTimeMillis()
    }
}

class DemoBankSmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != "com.zerogpu.flashlock.DEMO_BANK_SMS") return
        val sender = intent.getStringExtra("sender")?.takeIf { it.isNotBlank() } ?: "AD-HDFCBK"
        val bankName = intent.getStringExtra("bankName")?.takeIf { it.isNotBlank() } ?: sender
        val body = intent.getStringExtra("body")?.takeIf { it.isNotBlank() } ?: return
        val ts = intent.getLongExtra("createdAtMs", System.currentTimeMillis())
        DemoSmsStore.appendCustomSms(context, sender, bankName, body, ts)
        postIncomingSmsNotification(context, sender, body)
    }

    private fun postIncomingSmsNotification(context: Context, sender: String, body: String) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val chId = "messages_incoming_sms"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(chId, "Bank SMS Messages", NotificationManager.IMPORTANCE_HIGH),
            )
        }
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            android.app.Notification.Builder(context, chId)
        } else {
            @Suppress("DEPRECATION")
            android.app.Notification.Builder(context)
        }
        val notif = builder
            .setSmallIcon(android.R.drawable.ic_dialog_email)
            .setContentTitle(sender)
            .setContentText(body)
            .setStyle(android.app.Notification.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .build()
        try {
            nm.notify(((System.currentTimeMillis() / 10) % 90000).toInt(), notif)
        } catch (_: SecurityException) {
        }
    }
}
