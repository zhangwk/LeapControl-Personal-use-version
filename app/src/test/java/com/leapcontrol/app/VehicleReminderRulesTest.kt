package com.leapcontrol.app

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VehicleReminderRulesTest {
    private val start = 1_000_000L
    private val active = VehicleReminderReading(true)
    private val closed = VehicleReminderReading(false)
    private val unknown = VehicleReminderReading(null)

    @Test
    fun `each delay starts on observation and requires a matching check at its deadline`() {
        val first = VehicleReminderRules.decide(null, active, 2, start, 0)
        assertEquals(start + 120_000L, first.checkAt)
        assertNull(VehicleReminderRules.decide(first.episode, active, 5, start + 120_000L, start).alertMinutes)
        assertNull(VehicleReminderRules.decide(first.episode, active, 2, start + 119_999L, start).alertMinutes)
        assertEquals(2L, VehicleReminderRules.decide(first.episode, active, 2, start + 120_000L, start).alertMinutes)
        assertNull(VehicleReminderRules.decide(first.episode, unknown, 2, start + 120_000L, start).alertMinutes)
    }

    @Test
    fun `a late recheck reports the elapsed whole minutes rather than the configured delay`() {
        val first = VehicleReminderRules.decide(null, active, 5, start, 0)
        val late = VehicleReminderRules.decide(first.episode, active, 5, start + 479_000L, start)
        assertEquals(7L, late.alertMinutes)
    }

    @Test
    fun `notifies once until a confirmed reset and ignores unknown samples`() {
        val alerted = VehicleReminderRules.decide(VehicleReminderEpisode(start), active, 1, start + 60_000L, start)
        assertEquals(1L, alerted.alertMinutes)
        val missing = VehicleReminderRules.decide(alerted.episode, unknown, 1, start + 61_000L, start + 60_000L)
        assertEquals(alerted.episode, missing.episode)
        assertNull(VehicleReminderRules.decide(missing.episode, active, 1, start + 62_000L, start + 61_000L).alertMinutes)
        val cleared = VehicleReminderRules.decide(missing.episode, closed, 1, start + 63_000L, start + 62_000L)
        assertNull(cleared.episode)
        val next = VehicleReminderRules.decide(cleared.episode, active, 1, start + 64_000L, start + 63_000L)
        assertEquals(start + 124_000L, next.checkAt)
    }

    @Test
    fun `old observations after a long offline gap start a fresh timer`() {
        val backOnline = start + 2 * 60 * 60_000L
        val decision = VehicleReminderRules.decide(VehicleReminderEpisode(start), active, 1, backOnline, start)
        assertNull(decision.alertMinutes)
        assertEquals(backOnline + 60_000L, decision.checkAt)
    }

    @Test
    fun `locked and parked reports name open windows and doors`() {
        val status = JSONObject().put("driverDoorLockStatus", 1)
            .put("leftFrontWindowPercent", 7).put("1280", "open").put("gearStatus", "P")
        val readings = VehicleReminderRules.readings(status, "C16")
        assertEquals(VehicleReminderReading(true, listOf("左前车窗")), readings[VehicleReminderKind.WINDOW])
        assertEquals(VehicleReminderReading(true, listOf("右后门")), readings[VehicleReminderKind.DOOR])
        assertEquals(false, readings[VehicleReminderKind.UNLOCKED]?.active)
        assertNull(VehicleReminderRules.readings(status, "T03")[VehicleReminderKind.WINDOW]?.active)

        status.put("gearStatus", "D").put("speed", 0)
        assertTrue(VehicleReminderRules.readings(status, "C16").values.all { it.active == false })
    }

    @Test
    fun `forgotten lock needs explicit unlock and shutdown not merely parking brake`() {
        val status = JSONObject().put("1298", 0).put("parkingBrakeState", 1).put("gearStatus", "P")
        fun unlocked() = VehicleReminderRules.readings(status, "C16").getValue(VehicleReminderKind.UNLOCKED).active
        assertNull(unlocked())
        status.put("vehicleState", 0)
        assertEquals(true, unlocked())
        status.put("bcmKeyPositionOn3", 1)
        assertEquals(false, unlocked())
        status.put("bcmKeyPositionOn3", 0).put("1298", 255)
        assertNull(unlocked())
        status.put("1298", 0).put("gearStatus", "R").put("speed", 0)
        assertEquals(false, unlocked())
    }

    @Test
    fun `invalid aperture or lock signals never prove an anomaly`() {
        val status = JSONObject().put("driverDoorLockStatus", 1)
            .put("driverWindowStatus", 255).put("1277", 255)
        assertTrue(VehicleReminderRules.readings(status, "C16").values.none { it.active == true })
        status.put("driverDoorLockStatus", 255).put("driverWindowStatus", 1).put("1277", 1)
        assertTrue(VehicleReminderRules.readings(status, "C16").values.none { it.active == true })
    }
}
