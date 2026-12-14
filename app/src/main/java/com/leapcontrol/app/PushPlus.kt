package com.leapcontrol.app

import android.content.Context
import java.io.IOException
import java.util.concurrent.TimeUnit
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

internal enum class PushPlusResult(val message: String) {
    ACCEPTED("PushPlus 已接收提醒，请留意中国移动手机短信。未收到时，请检查 token 和「新消息ClawBot」渠道绑定。"),
    REJECTED("PushPlus 拒绝了请求，请检查 token、账号实名认证和「新消息ClawBot」渠道绑定。"),
    UNAVAILABLE("暂未确认 PushPlus 已接收。请稍后重试，或先到官网发一条测试消息排查。"),
}

internal object PushPlus {
    const val TEST_TITLE = "零控 · PushPlus 短信通知测试"
    const val TEST_CONTENT = "这是一条测试通知，不代表车辆有异常。"

    private val endpoint = "https://www.pushplus.plus/send".toHttpUrl()
    private val tokenPattern = Regex("[0-9a-fA-F]{32}")
    private val client = OkHttpClient.Builder()
        .callTimeout(6, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .build()

    fun isValidToken(token: String): Boolean = token.trim().let(tokenPattern::matches)

    fun reminderTitle(kind: VehicleReminderKind): String = "零控 · ${kind.title}"

    fun reminderContent(kind: VehicleReminderKind, alertMinutes: Long): String = when (kind) {
        VehicleReminderKind.WINDOW -> "车辆已锁，但有车窗已 $alertMinutes 分钟未关，请检查。"
        VehicleReminderKind.DOOR -> "车辆已锁，但有车门已 $alertMinutes 分钟未关，请检查。"
        VehicleReminderKind.UNLOCKED -> "车辆下电后已 $alertMinutes 分钟未锁车，请检查。"
    }

    fun recoveryContent(kind: VehicleReminderKind): String = "${kind.title}提醒已结束。"

    fun request(token: String, title: String, content: String): Request {
        require(tokenPattern.matches(token))
        val body = JSONObject()
            .put("token", token)
            .put("title", title)
            .put("content", content)
            .put("channel", "cmcc")
            .put("template", "txt")
        return Request.Builder()
            .url(endpoint)
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
    }

    fun result(code: Int, body: String): PushPlusResult {
        if (code in 400..499 && code != 429) return PushPlusResult.REJECTED
        if (code !in 200..299) return PushPlusResult.UNAVAILABLE
        val response = runCatching { JSONObject(body) }.getOrNull() ?: return PushPlusResult.UNAVAILABLE
        if (response.optInt("code", -1) != 200) return PushPlusResult.REJECTED
        return PushPlusResult.ACCEPTED
    }

    fun send(token: String, title: String, content: String): PushPlusResult = try {
        client.newCall(request(token, title, content)).execute().use { response ->
            val body = if (response.isSuccessful) response.peekBody(16_384).string() else ""
            result(response.code, body)
        }
    } catch (_: IOException) {
        PushPlusResult.UNAVAILABLE
    }

    private fun prefs(context: Context) = context.getSharedPreferences("leapcontrol_pushplus", Context.MODE_PRIVATE)

    fun savedToken(context: Context, vin: String): String? =
        SecureValueStore(context, prefs(context)).getString(vin)?.takeIf(tokenPattern::matches)

    fun saveToken(context: Context, vin: String, token: String?) {
        val preferences = prefs(context)
        val editor = preferences.edit()
        if (token == null) editor.remove(vin) else SecureValueStore(context, preferences).putString(editor, vin, token)
        check(editor.commit())
    }
}
