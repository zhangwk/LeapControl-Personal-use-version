package com.leapcontrol.app

import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PushPlusTest {
    private val token = "0123456789abcdef0123456789abcdef"

    @Test
    fun `accepts only a 32 hex pushplus token`() {
        assertTrue(PushPlus.isValidToken(" $token "))
        assertFalse(PushPlus.isValidToken(""))
        assertFalse(PushPlus.isValidToken("short"))
        assertFalse(PushPlus.isValidToken("z".repeat(32)))
        assertFalse(PushPlus.isValidToken("$token extra"))
    }

    @Test
    fun `request posts generic cmcc txt payload with the token in the body`() {
        val request = PushPlus.request(token, "零控 · 锁车后车窗未关", "车辆已锁，但有车窗已 5 分钟未关，请检查。")
        assertEquals("POST", request.method)
        assertEquals("https://www.pushplus.plus/send", request.url.toString())
        val output = Buffer()
        requireNotNull(request.body).writeTo(output)
        val body = JSONObject(output.readUtf8())
        assertEquals(setOf("token", "title", "content", "channel", "template"), body.keySet())
        assertEquals(token, body.getString("token"))
        assertEquals("零控 · 锁车后车窗未关", body.getString("title"))
        assertEquals("车辆已锁，但有车窗已 5 分钟未关，请检查。", body.getString("content"))
        assertEquals("cmcc", body.getString("channel"))
        assertEquals("txt", body.getString("template"))
    }

    @Test
    fun `reminder and recovery text stays generic without vin phone or location`() {
        val expected = mapOf(
            VehicleReminderKind.WINDOW to (5L to "车辆已锁，但有车窗已 5 分钟未关，请检查。"),
            VehicleReminderKind.DOOR to (7L to "车辆已锁，但有车门已 7 分钟未关，请检查。"),
            VehicleReminderKind.UNLOCKED to (10L to "车辆下电后已 10 分钟未锁车，请检查。"),
        )
        for ((kind, pair) in expected) {
            val (minutes, content) = pair
            assertEquals("零控 · ${kind.title}", PushPlus.reminderTitle(kind))
            assertEquals(content, PushPlus.reminderContent(kind, minutes))
            assertEquals("${kind.title}提醒已结束。", PushPlus.recoveryContent(kind))
        }
        assertFalse(expected.keys.joinToString { PushPlus.reminderContent(it, 1) }.contains("vin", ignoreCase = true))
        assertFalse(expected.keys.joinToString { PushPlus.reminderContent(it, 1) }.contains("138", ignoreCase = true))
    }

    @Test
    fun `only a documented success code reports acceptance not delivery`() {
        assertEquals(PushPlusResult.ACCEPTED, PushPlus.result(200, """{"code":200,"msg":"请求成功","data":"3cbc5eab"}"""))
        assertEquals(PushPlusResult.REJECTED, PushPlus.result(200, """{"code":1001,"msg":"token错误","data":null}"""))
        assertEquals(PushPlusResult.REJECTED, PushPlus.result(403, ""))
        assertEquals(PushPlusResult.UNAVAILABLE, PushPlus.result(429, ""))
        assertEquals(PushPlusResult.UNAVAILABLE, PushPlus.result(500, ""))
        assertEquals(PushPlusResult.UNAVAILABLE, PushPlus.result(200, "<html>"))
    }

    @Test
    fun `each reminder can use PushPlus without local alerts only when both its switches are enabled`() {
        val config = VehicleReminderConfig(inApp = false, notification = false)
        for (kind in VehicleReminderKind.entries) {
            val selected = config.copy(delays = mapOf(kind to 5), pushplusKinds = setOf(kind))
            assertTrue(selected.enabled)
            assertTrue(selected.hasChannel(kind))
            assertFalse(selected.copy(delays = emptyMap()).enabled)
            assertFalse(selected.copy(pushplusKinds = emptySet()).enabled)
            VehicleReminderKind.entries.filter { it != kind }.forEach { assertFalse(selected.hasChannel(it)) }
        }
    }

    @Test
    fun `pushplus kinds load only known names`() {
        assertEquals(emptySet<VehicleReminderKind>(), VehicleReminderConfig.loadPushPlusKinds(null))
        assertEquals(emptySet<VehicleReminderKind>(), VehicleReminderConfig.loadPushPlusKinds(emptySet()))
        assertEquals(
            setOf(VehicleReminderKind.DOOR, VehicleReminderKind.WINDOW),
            VehicleReminderConfig.loadPushPlusKinds(setOf("DOOR", "WINDOW", "UNKNOWN")),
        )
    }
}
