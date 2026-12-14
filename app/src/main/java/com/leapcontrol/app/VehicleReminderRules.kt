package com.leapcontrol.app

import org.json.JSONObject

internal enum class VehicleReminderKind(val title: String, val defaultMinutes: Int) {
    WINDOW("锁车后车窗未关", 5),
    DOOR("锁车后车门未关", 5),
    UNLOCKED("忘锁车", 10),
}

internal data class VehicleReminderConfig(
    val delays: Map<VehicleReminderKind, Int> = emptyMap(),
    val inApp: Boolean = true,
    val notification: Boolean = true,
    val audible: Boolean = true,
    val flashdutyKinds: Set<VehicleReminderKind> = emptySet(),
    val pushplusKinds: Set<VehicleReminderKind> = emptySet(),
) {
    fun hasChannel(kind: VehicleReminderKind): Boolean =
        inApp || notification || sendsToFlashduty(kind) || sendsToPushPlus(kind)

    fun sendsToFlashduty(kind: VehicleReminderKind): Boolean = kind in flashdutyKinds && kind in delays

    fun sendsToPushPlus(kind: VehicleReminderKind): Boolean = kind in pushplusKinds && kind in delays

    val enabled: Boolean get() = delays.keys.any(::hasChannel)

    companion object {
        fun loadFlashdutyKinds(saved: Set<String>?, legacyEnabled: Boolean): Set<VehicleReminderKind> =
            if (saved == null && legacyEnabled) setOf(VehicleReminderKind.UNLOCKED)
            else VehicleReminderKind.entries.filterTo(mutableSetOf()) { it.name in saved.orEmpty() }

        fun loadPushPlusKinds(saved: Set<String>?): Set<VehicleReminderKind> =
            VehicleReminderKind.entries.filterTo(mutableSetOf()) { it.name in saved.orEmpty() }
    }
}

internal data class VehicleReminderEpisode(val since: Long, val notified: Boolean = false)

internal data class VehicleReminderReading(
    val active: Boolean?,
    val parts: List<String> = emptyList(),
)

internal data class VehicleReminderDecision(
    val episode: VehicleReminderEpisode?,
    val alertMinutes: Long? = null,
    val checkAt: Long? = null,
)

internal object VehicleReminderRules {
    const val MIN_MINUTES = 1
    const val MAX_MINUTES = 120
    private const val MINUTE_MS = 60_000L
    private const val MAX_TRACKING_GAP_MS = 60 * MINUTE_MS

    fun decide(
        previous: VehicleReminderEpisode?,
        reading: VehicleReminderReading,
        minutes: Int,
        now: Long,
        lastReadAt: Long,
    ): VehicleReminderDecision {
        if (reading.active == false) return VehicleReminderDecision(null)
        if (reading.active == null) return VehicleReminderDecision(previous?.takeIf { it.notified })
        val episode = previous?.takeIf {
            it.since <= now && (it.notified || now - lastReadAt in 0..MAX_TRACKING_GAP_MS)
        } ?: VehicleReminderEpisode(now)
        if (episode.notified) return VehicleReminderDecision(episode)
        val due = episode.since + minutes.coerceIn(MIN_MINUTES, MAX_MINUTES) * MINUTE_MS
        return if (now >= due) {
            VehicleReminderDecision(episode.copy(notified = true), alertMinutes = (now - episode.since) / MINUTE_MS)
        } else VehicleReminderDecision(episode, checkAt = due)
    }

    fun readings(status: JSONObject, carType: String): Map<VehicleReminderKind, VehicleReminderReading> {
        val moving = VehicleSignals.isDriving(status) ||
            VehicleHomeStatus.isDrivingGear(status.opt("gearStatus")?.toString())
        val locked = binary(status.opt("driverDoorLockStatus"), "locked", "unlocked")
            ?: binary(status.opt("1298"), "locked", "unlocked")
        val poweredOff = binary(status.opt("bcmKeyPositionOn3"))?.not()
            ?: binary(status.opt("vehicleState"))?.not()
        val doors = DOORS.mapValues { (_, keys) ->
            keys.firstNotNullOfOrNull { key ->
                when (val raw = status.opt(key)?.toString()?.trim()?.lowercase()) {
                    "on", "opened" -> true
                    "off", "close" -> false
                    else -> binary(raw, "open", "closed")
                }
            }
        }
        val openDoors = doors.filterValues { it == true }.keys.toList()
        val doorOpen = when {
            openDoors.isNotEmpty() -> true
            doors.values.all { it == false } -> false
            else -> null
        }
        fun whileLocked(open: Boolean?, parts: List<String>): VehicleReminderReading =
            VehicleReminderReading(
                when {
                    moving || locked == false || open == false -> false
                    locked == true && open == true -> true
                    else -> null
                },
                parts,
            )
        return mapOf(
            VehicleReminderKind.WINDOW to whileLocked(
                VehicleSignals.windowOpen(status, carType),
                VehicleSignals.openWindowLabels(status, carType).map { "${it}车窗" },
            ),
            VehicleReminderKind.DOOR to whileLocked(doorOpen, openDoors),
            VehicleReminderKind.UNLOCKED to VehicleReminderReading(
                when {
                    moving || locked == true || poweredOff == false -> false
                    locked == false && poweredOff == true -> true
                    else -> null
                },
            ),
        )
    }

    private fun binary(value: Any?, trueWord: String = "", falseWord: String = ""): Boolean? {
        val text = value?.toString()?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        return when (text) {
            "true", trueWord -> true
            "false", falseWord -> false
            else -> when (text?.toDoubleOrNull()) {
                1.0 -> true
                0.0 -> false
                else -> null
            }
        }
    }

    private val DOORS = linkedMapOf(
        "左前门" to listOf("lbcmDriverDoorStatus", "1277"),
        "右前门" to listOf("rbcmDriverDoorStatus", "1278"),
        "左后门" to listOf("lbcmLeftRearDoorStatus", "1279"),
        "右后门" to listOf("rbcmRightRearDoorStatus", "1280"),
    )
}
