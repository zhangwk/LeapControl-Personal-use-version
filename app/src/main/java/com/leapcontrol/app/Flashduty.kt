package com.leapcontrol.app

import android.content.Context
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

internal class FlashdutyEvent private constructor(val status: String, val title: String, val description: String) {
    companion object {
        val TEST = FlashdutyEvent("Critical", "零控 · 电话通知测试", "这是一条测试通知，不代表车辆有异常。")

        fun reminder(kind: VehicleReminderKind, alertMinutes: Long): FlashdutyEvent {
            val description = when (kind) {
                VehicleReminderKind.WINDOW -> "车辆已锁，但有车窗已 $alertMinutes 分钟未关，请检查。"
                VehicleReminderKind.DOOR -> "车辆已锁，但有车门已 $alertMinutes 分钟未关，请检查。"
                VehicleReminderKind.UNLOCKED -> "车辆下电后已 $alertMinutes 分钟未锁车，请检查。"
            }
            return FlashdutyEvent("Critical", "零控 · ${kind.title}", description)
        }

        fun recovery(kind: VehicleReminderKind) =
            FlashdutyEvent("Ok", "零控 · ${kind.title}", "${kind.title}提醒已结束。")
    }
}

internal enum class FlashdutyResult(val message: String) {
    ACCEPTED("Flashduty 已接收告警，请留意来电。没响铃时，请检查分派策略和语音渠道。"),
    REJECTED("Flashduty 拒绝了请求，请检查推送地址和集成配置。"),
    UNAVAILABLE("暂未确认 Flashduty 已接收。请先查看控制台，再决定是否重试。"),
}

internal object Flashduty {
    private val endpoint = "https://api.flashcat.cloud/event/push/alert/standard".toHttpUrl()
    private val keyPattern = Regex("[A-Za-z0-9_-]{1,256}")
    private val client = OkHttpClient.Builder()
        .callTimeout(6, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .build()

    fun integrationKey(address: String): String? {
        val url = address.trim().toHttpUrlOrNull() ?: return null
        if (!url.isHttps || url.host != endpoint.host || url.port != endpoint.port ||
            url.encodedPath != endpoint.encodedPath || url.username.isNotEmpty() || url.password.isNotEmpty() ||
            url.fragment != null || url.querySize != 1
        ) return null
        return url.queryParameter("integration_key")?.takeIf(keyPattern::matches)
    }

    fun address(key: String): String = endpoint.newBuilder().addQueryParameter("integration_key", key).build().toString()

    fun newAlertId(): String = "leapcontrol-${UUID.randomUUID()}"

    fun request(key: String, alertId: String, event: FlashdutyEvent): Request {
        require(keyPattern.matches(key))
        val body = JSONObject()
            .put("title_rule", event.title)
            .put("event_status", event.status)
            .put("description", event.description)
            .put("alert_key", alertId)
            .put("labels", JSONObject().put("source", "leapcontrol"))
        return Request.Builder()
            .url(address(key))
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
    }

    fun result(code: Int, body: String): FlashdutyResult {
        if (code in 400..499 && code != 429) return FlashdutyResult.REJECTED
        if (code !in 200..299) return FlashdutyResult.UNAVAILABLE
        val response = runCatching { JSONObject(body) }.getOrNull() ?: return FlashdutyResult.UNAVAILABLE
        if (response.optJSONObject("error") != null) return FlashdutyResult.REJECTED
        if (response.optString("request_id").isBlank()) return FlashdutyResult.UNAVAILABLE
        return FlashdutyResult.ACCEPTED
    }

    fun send(key: String, alertId: String, event: FlashdutyEvent): FlashdutyResult = try {
        client.newCall(request(key, alertId, event)).execute().use { response ->
            val body = if (response.isSuccessful) response.peekBody(16_384).string() else ""
            result(response.code, body)
        }
    } catch (_: IOException) {
        FlashdutyResult.UNAVAILABLE
    }

    private fun prefs(context: Context) = context.getSharedPreferences("leapcontrol_flashduty", Context.MODE_PRIVATE)

    fun savedKey(context: Context, vin: String): String? =
        SecureValueStore(context, prefs(context)).getString(vin)?.takeIf(keyPattern::matches)

    fun saveKey(context: Context, vin: String, key: String?) {
        val preferences = prefs(context)
        val editor = preferences.edit()
        if (key == null) editor.remove(vin) else SecureValueStore(context, preferences).putString(editor, vin, key)
        check(editor.commit())
    }
}
