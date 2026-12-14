package com.leapcontrol.app

import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FlashdutyTest {
    private val endpoint = "https://api.flashcat.cloud/event/push/alert/standard"
    private val key = "test-Key_42"

    @Test
    fun `accepts only the official standard alert endpoint and a single integration key`() {
        assertEquals(key, Flashduty.integrationKey(" $endpoint?integration_key=$key "))
        listOf(
            "http://api.flashcat.cloud/event/push/alert/standard?integration_key=$key",
            "https://api.flashcat.cloud.evil.example/event/push/alert/standard?integration_key=$key",
            "https://attacker@api.flashcat.cloud/event/push/alert/standard?integration_key=$key",
            "$endpoint?integration_key=$key&integration_key=duplicate",
            "$endpoint?integration_key=$key#fragment",
            "$endpoint?integration_key=",
            "$endpoint?token=$key",
        ).forEach { assertNull(Flashduty.integrationKey(it)) }
    }

    @Test
    fun `standard alert payload contains only generic data and reuses the alert id for recovery`() {
        fun body(alertId: String, event: FlashdutyEvent): JSONObject {
            val request = Flashduty.request(key, alertId, event)
            assertEquals("POST", request.method)
            assertEquals(key, request.url.queryParameter("integration_key"))
            val output = Buffer()
            requireNotNull(request.body).writeTo(output)
            return JSONObject(output.readUtf8())
        }
        val expected = mapOf(
            VehicleReminderKind.WINDOW to (5L to "车辆已锁，但有车窗已 5 分钟未关，请检查。"),
            VehicleReminderKind.DOOR to (7L to "车辆已锁，但有车门已 7 分钟未关，请检查。"),
            VehicleReminderKind.UNLOCKED to (10L to "车辆下电后已 10 分钟未锁车，请检查。"),
        )
        val ids = VehicleReminderKind.entries.associateWith { Flashduty.newAlertId() }
        for ((kind, id) in ids) {
            val (minutes, description) = expected.getValue(kind)
            val alert = body(id, FlashdutyEvent.reminder(kind, minutes))
            assertEquals(setOf("title_rule", "description", "event_status", "alert_key", "labels"), alert.keySet())
            assertEquals("Critical", alert.getString("event_status"))
            assertEquals("零控 · ${kind.title}", alert.getString("title_rule"))
            assertEquals(description, alert.getString("description"))
            val recovered = body(id, FlashdutyEvent.recovery(kind))
            assertEquals("Ok", recovered.getString("event_status"))
            assertEquals("${kind.title}提醒已结束。", recovered.getString("description"))
            assertEquals(id, recovered.getString("alert_key"))
            assertEquals(id, alert.getString("alert_key"))
            assertEquals(alert.getString("title_rule"), recovered.getString("title_rule"))
        }
        assertEquals(ids.size, ids.values.toSet().size)
        assertEquals("Critical", body(Flashduty.newAlertId(), FlashdutyEvent.TEST).getString("event_status"))
    }

    @Test
    fun `only a documented receipt reports acceptance not delivery`() {
        assertEquals(FlashdutyResult.ACCEPTED, Flashduty.result(200, """{"request_id":"test-request"}"""))
        assertEquals(FlashdutyResult.REJECTED, Flashduty.result(200, """{"request_id":"test-request","error":{"code":"InvalidParameter"}}"""))
        assertEquals(FlashdutyResult.REJECTED, Flashduty.result(403, ""))
        assertEquals(FlashdutyResult.UNAVAILABLE, Flashduty.result(429, ""))
        assertEquals(FlashdutyResult.UNAVAILABLE, Flashduty.result(200, "<html>"))
    }

    @Test
    fun `each reminder can use Flashduty without local alerts only when both its switches are enabled`() {
        val config = VehicleReminderConfig(inApp = false, notification = false)
        for (kind in VehicleReminderKind.entries) {
            val selected = config.copy(delays = mapOf(kind to 5), flashdutyKinds = setOf(kind))
            assertTrue(selected.enabled)
            assertTrue(selected.hasChannel(kind))
            assertFalse(selected.copy(delays = emptyMap()).enabled)
            assertFalse(selected.copy(flashdutyKinds = emptySet()).enabled)
            VehicleReminderKind.entries.filter { it != kind }.forEach { assertFalse(selected.hasChannel(it)) }
        }
    }

    @Test
    fun `legacy phone switch enables only forgotten lock and explicit choices take priority`() {
        assertEquals(setOf(VehicleReminderKind.UNLOCKED), VehicleReminderConfig.loadFlashdutyKinds(null, true))
        assertEquals(emptySet<VehicleReminderKind>(), VehicleReminderConfig.loadFlashdutyKinds(emptySet(), true))
        assertEquals(
            setOf(VehicleReminderKind.DOOR, VehicleReminderKind.WINDOW),
            VehicleReminderConfig.loadFlashdutyKinds(setOf("DOOR", "WINDOW", "UNKNOWN"), true),
        )
    }
}
