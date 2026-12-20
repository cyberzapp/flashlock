package com.zerogpu.flashlock.messages

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import org.json.JSONArray
import org.json.JSONObject

object DemoSmsStore {
    private const val PREFS = "flashlock_demo_messages"
    private const val KEY_CUSTOM_LIST = "custom_sms_list"

    fun appendCustomSms(context: Context, sender: String, body: String, createdAtMs: Long) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val arr = try {
            JSONArray(prefs.getString(KEY_CUSTOM_LIST, "[]"))
        } catch (_: Exception) {
            JSONArray()
        }
        arr.put(
            JSONObject().apply {
                put("sender", sender)
                put("body", body)
                put("createdAtMs", createdAtMs)
            },
        )
        prefs.edit().putString(KEY_CUSTOM_LIST, arr.toString()).apply()
    }

    fun loadCustomSms(context: Context): List<Triple<String, String, Long>> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val arr = try {
            JSONArray(prefs.getString(KEY_CUSTOM_LIST, "[]"))
        } catch (_: Exception) {
            return emptyList()
        }
        val out = mutableListOf<Triple<String, String, Long>>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val sender = obj.optString("sender", "AD-HDFCBK")
            val body = obj.optString("body", "")
            val ts = obj.optLong("createdAtMs", System.currentTimeMillis())
            if (body.isNotBlank()) out.add(Triple(sender, body, ts))
        }
        return out
    }

    fun clearCustomSms(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_CUSTOM_LIST).apply()
    }
}

class DemoBankSmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != "com.zerogpu.flashlock.DEMO_BANK_SMS") return
        val sender = intent.getStringExtra("sender")?.takeIf { it.isNotBlank() } ?: "AD-HDFCBK"
        val body = intent.getStringExtra("body")?.takeIf { it.isNotBlank() } ?: return
        val ts = intent.getLongExtra("createdAtMs", System.currentTimeMillis())
        DemoSmsStore.appendCustomSms(context, sender, body, ts)
    }
}
