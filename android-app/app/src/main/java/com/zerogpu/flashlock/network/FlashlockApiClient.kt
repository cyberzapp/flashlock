package com.zerogpu.flashlock.network

import android.util.Log
import com.zerogpu.flashlock.data.DetectedTransaction
import com.zerogpu.flashlock.data.FlashlockStateStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.TimeUnit

object FlashlockApiClient {
    private const val TAG = "FlashlockApiClient"
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var currentSessionId: String? = null

    fun ensureSessionSync(baseUrl: String): String {
        val existing = currentSessionId?.takeIf { it.isNotBlank() }
            ?: FlashlockStateStore.state.value.sessionId.takeIf { it.isNotBlank() }
        if (existing != null) {
            currentSessionId = existing
            return existing
        }

        val cleanBase = baseUrl.trim().trimEnd('/')
        try {
            val req = Request.Builder()
                .url("$cleanBase/api/session/new")
                .post("{}".toRequestBody(jsonMediaType))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val bodyStr = resp.body?.string().orEmpty()
                    val sid = JSONObject(bodyStr).optString("session_id", "")
                    if (sid.isNotBlank()) {
                        currentSessionId = sid
                        FlashlockStateStore.setSessionId(sid)
                        return sid
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Backend session creation unreachable, using local session ID: ${e.message}")
        }

        val fallback = UUID.randomUUID().toString().replace("-", "").take(10)
        currentSessionId = fallback
        FlashlockStateStore.setSessionId(fallback)
        return fallback
    }

    suspend fun syncLocalTransactionsToBackend() = withContext(Dispatchers.IO) {
        val st = FlashlockStateStore.state.value
        if (st.transactions.isEmpty()) return@withContext
        val cleanBase = st.backendBaseUrl.trim().trimEnd('/')
        val sid = ensureSessionSync(cleanBase)
        try {
            val txArray = buildTransactionJsonArray(st.transactions)
            val cluesArray = JSONArray().apply { st.coercionClues.forEach { put(it) } }
            val syncBody = JSONObject().apply {
                put("transactions", txArray)
                put("transcript", st.spokenTranscript)
                put("coercion_clues", cluesArray)
            }
            val syncReq = Request.Builder()
                .url("$cleanBase/api/session/$sid/sync-phone-demo")
                .post(syncBody.toString().toRequestBody(jsonMediaType))
                .build()
            httpClient.newCall(syncReq).execute().use { resp ->
                if (resp.isSuccessful) {
                    val root = JSONObject(resp.body?.string().orEmpty())
                    val arr = root.optJSONArray("transactions") ?: return@use
                    val parsed = parseTransactionJsonArray(arr)
                    if (parsed.isNotEmpty()) {
                        FlashlockStateStore.mergeBackendTransactions(parsed)
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "syncLocalTransactionsToBackend skipped: ${e.message}")
        }
    }

    suspend fun sendScreenFrame(jpegBase64: String) = withContext(Dispatchers.IO) {
        val st = FlashlockStateStore.state.value
        if (st.isFrozenLocked || jpegBase64.isBlank()) return@withContext

        val cleanBase = st.backendBaseUrl.trim().trimEnd('/')
        val sid = ensureSessionSync(cleanBase)

        try {
            val payload = JSONObject().apply {
                put("session_id", sid)
                put("image_base64", jpegBase64)
                put("package_name", st.activePackageName)
            }
            val req = Request.Builder()
                .url("$cleanBase/api/scan-frame")
                .post(payload.toString().toRequestBody(jsonMediaType))
                .build()

            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext
                val bodyStr = resp.body?.string().orEmpty()
                if (bodyStr.isBlank()) return@withContext

                val root = JSONObject(bodyStr)
                val parsedTxs = parseTransactionJsonArray(root.optJSONArray("transactions") ?: JSONArray())
                val cluesArr = root.optJSONArray("coercion_clues") ?: JSONArray()
                val clues = mutableListOf<String>()
                for (i in 0 until cluesArr.length()) {
                    val c = cluesArr.optString(i, "").trim()
                    if (c.isNotEmpty()) clues.add(c)
                }
                FlashlockStateStore.mergeBackendTransactions(parsedTxs, clues)
            }
        } catch (e: Exception) {
            Log.w(TAG, "scan-frame skipped: ${e.message}")
        }
    }

    suspend fun pushFreezePacketToBackend(summary: String = ""): Boolean = withContext(Dispatchers.IO) {
        val st = FlashlockStateStore.state.value
        val selected = st.transactions.filter { it.selectedForFreeze }
        if (selected.isEmpty()) return@withContext false

        val cleanBase = st.backendBaseUrl.trim().trimEnd('/')
        val sid = ensureSessionSync(cleanBase)

        try {
            val txArray = buildTransactionJsonArray(st.transactions)
            val cluesArray = JSONArray().apply { st.coercionClues.forEach { put(it) } }
            val complaint = summary.ifBlank { FlashlockStateStore.buildFormalComplaint() }

            val syncBody = JSONObject().apply {
                put("transactions", txArray)
                put("transcript", st.spokenTranscript)
                put("coercion_clues", cluesArray)
                put("summary", complaint)
            }

            val syncReq = Request.Builder()
                .url("$cleanBase/api/session/$sid/sync-phone-demo")
                .post(syncBody.toString().toRequestBody(jsonMediaType))
                .build()
            httpClient.newCall(syncReq).execute().close()

            val freezeBody = JSONObject().apply {
                put("summary", complaint)
                if (st.lastDocketId.isNotBlank()) {
                    put("docket_id", st.lastDocketId)
                }
            }
            val freezeReq = Request.Builder()
                .url("$cleanBase/api/freeze/$sid")
                .post(freezeBody.toString().toRequestBody(jsonMediaType))
                .build()
            httpClient.newCall(freezeReq).execute().use { resp ->
                if (resp.isSuccessful) {
                    val docket = JSONObject(resp.body?.string().orEmpty()).optString("docket_id", "")
                    if (docket.isNotBlank()) {
                        FlashlockStateStore.setLastDocketId(docket)
                    }
                    return@withContext true
                }
                Log.w(TAG, "Backend freeze returned HTTP ${resp.code}")
                return@withContext false
            }
        } catch (e: Exception) {
            Log.w(TAG, "pushFreezePacketToBackend warning: ${e.message}")
            return@withContext false
        }
    }

    suspend fun resetSession() = withContext(Dispatchers.IO) {
        val cleanBase = FlashlockStateStore.state.value.backendBaseUrl.trim().trimEnd('/')
        val sid = currentSessionId
        currentSessionId = null
        FlashlockStateStore.resetCase()
        if (!sid.isNullOrBlank()) {
            try {
                val req = Request.Builder()
                    .url("$cleanBase/api/session/$sid")
                    .delete()
                    .build()
                httpClient.newCall(req).execute().close()
            } catch (_: Exception) {
            }
        }
    }

    private fun buildTransactionJsonArray(list: List<DetectedTransaction>): JSONArray {
        val txArray = JSONArray()
        for (tx in list) {
            txArray.put(
                JSONObject().apply {
                    put("utr", tx.utr)
                    put("amount", tx.amount)
                    put("payee", tx.payee)
                    put("vpa", tx.vpa)
                    put("timestamp", tx.timestamp)
                    put("bank_name", tx.bankName)
                    put("app_source", tx.appSource)
                    put("status", tx.status)
                    put("raw_text", tx.rawSnippet)
                    if (tx.userOverride != null) {
                        put("selected_for_freeze", tx.userOverride)
                    } else {
                        put("selected_for_freeze", tx.selectedForFreeze)
                    }
                },
            )
        }
        return txArray
    }

    fun parseTransactionJsonArray(txArr: JSONArray): List<DetectedTransaction> {
        val parsedTxs = mutableListOf<DetectedTransaction>()
        for (i in 0 until txArr.length()) {
            val item = txArr.optJSONObject(i) ?: continue
            val utr = item.optString("utr", "").trim()
            if (utr.length != 12) continue
            val payeeRaw = item.optString("payee", "").trim()
            val vpa = item.optString("vpa", "").trim().ifBlank {
                if (payeeRaw.contains("@")) payeeRaw else ""
            }
            val overrideVal: Boolean? = if (item.has("user_override") && !item.isNull("user_override")) {
                item.optBoolean("user_override")
            } else {
                null
            }
            parsedTxs.add(
                DetectedTransaction(
                    utr = utr,
                    amount = item.optDouble("amount", 0.0).let { if (it.isNaN()) 0.0 else it },
                    payee = payeeRaw.ifBlank { vpa.ifBlank { "UPI Beneficiary" } },
                    vpa = vpa,
                    timestamp = item.optString("timestamp", ""),
                    bankName = item.optString("bank_name", ""),
                    appSource = item.optString("app_source", "vision"),
                    status = item.optString("status", "completed"),
                    rawSnippet = item.optString("raw_text", ""),
                    selectedForFreeze = item.optBoolean("selected_for_freeze", true),
                    userOverride = overrideVal,
                    votes = item.optInt("votes", 1),
                ),
            )
        }
        return parsedTxs
    }
}
