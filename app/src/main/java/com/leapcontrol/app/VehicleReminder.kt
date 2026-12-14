package com.leapcontrol.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.media.AudioAttributes
import android.provider.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

internal object VehicleReminders {
    private const val DISCOVERY_JOB = 0x4C521
    private const val RECHECK_JOB = 0x4C522
    private const val RECHECK_AT = "recheck_at"
    private const val DISCOVERY_INTERVAL_MS = 15 * 60_000L
    private const val AUDIBLE_CHANNEL = "vehicle_reminders_audible"
    private const val SILENT_CHANNEL = "vehicle_reminders_silent"
    private val flashdutyScope = CoroutineScope(Dispatchers.IO.limitedParallelism(1))
    private val pushplusScope = CoroutineScope(Dispatchers.IO.limitedParallelism(1))
    private val revisionFlow = MutableStateFlow(0)
    val revision = revisionFlow.asStateFlow()

    private fun prefs(context: Context) =
        context.getSharedPreferences("leapcontrol_vehicle_reminders", Context.MODE_PRIVATE)

    fun unread(context: Context, vin: String): Map<VehicleReminderKind, String> =
        VehicleReminderKind.entries.mapNotNull { kind ->
            prefs(context).getString("$vin:${kind.name}:unread", null)?.let { kind to it }
        }.toMap()

    @Synchronized
    fun dismiss(context: Context, vin: String, kind: VehicleReminderKind) {
        prefs(context).edit().remove("$vin:${kind.name}:unread").apply()
        revisionFlow.value++
    }

    fun config(context: Context, vin: String): VehicleReminderConfig {
        val prefs = prefs(context)
        return VehicleReminderConfig(
            delays = VehicleReminderKind.entries.mapNotNull { kind ->
                prefs.getInt("$vin:${kind.name}:minutes", 0)
                    .takeIf { it in VehicleReminderRules.MIN_MINUTES..VehicleReminderRules.MAX_MINUTES }
                    ?.let { kind to it }
            }.toMap(),
            inApp = prefs.getBoolean("$vin:in_app", true),
            notification = prefs.getBoolean("$vin:notification", true),
            audible = prefs.getBoolean("$vin:audible", true),
            flashdutyKinds = VehicleReminderConfig.loadFlashdutyKinds(
                prefs.getStringSet("$vin:flashduty_kinds", null),
                prefs.getBoolean("$vin:flashduty", false),
            ),
            pushplusKinds = VehicleReminderConfig.loadPushPlusKinds(
                prefs.getStringSet("$vin:pushplus_kinds", null),
            ),
        )
    }

    @Synchronized
    fun save(context: Context, vin: String, config: VehicleReminderConfig, flashdutyKey: String?, pushplusToken: String?) {
        if (vin.isBlank()) return
        val old = config(context, vin)
        require(config.flashdutyKinds.isEmpty() ||
            (flashdutyKey != null && config.delays.keys.containsAll(config.flashdutyKinds)))
        require(config.pushplusKinds.isEmpty() ||
            (pushplusToken != null && config.delays.keys.containsAll(config.pushplusKinds)))
        val storedFlashdutyKey = Flashduty.savedKey(context, vin)
        if (flashdutyKey != storedFlashdutyKey) Flashduty.saveKey(context, vin, flashdutyKey)
        if (pushplusToken != PushPlus.savedToken(context, vin)) PushPlus.saveToken(context, vin, pushplusToken)
        val editor = prefs(context).edit()
        for (kind in VehicleReminderKind.entries) {
            if (!config.sendsToFlashduty(kind) || flashdutyKey != storedFlashdutyKey) {
                endFlashdutyAlert(context, vin, kind, storedFlashdutyKey)
                editor.clearFlashdutyAlert(vin, kind)
            }
            val minutes = config.delays[kind]?.coerceIn(VehicleReminderRules.MIN_MINUTES, VehicleReminderRules.MAX_MINUTES) ?: 0
            editor.putInt("$vin:${kind.name}:minutes", minutes)
            if ((kind in old.delays) != (kind in config.delays) || !config.hasChannel(kind)) {
                editor.remove("$vin:${kind.name}:since").remove("$vin:${kind.name}:notified")
                cancelNotification(context, kind)
            }
            if (minutes == 0 || !config.inApp) editor.remove("$vin:${kind.name}:unread")
        }
        editor.putBoolean("$vin:in_app", config.inApp)
            .putBoolean("$vin:notification", config.notification)
            .putBoolean("$vin:audible", config.audible)
            .putStringSet("$vin:flashduty_kinds", config.flashdutyKinds.map { it.name }.toSet())
            .putStringSet("$vin:pushplus_kinds", config.pushplusKinds.map { it.name }.toSet())
            .remove("$vin:flashduty")
            .apply()
        if (!config.notification) VehicleReminderKind.entries.forEach { cancelNotification(context, it) }
        revisionFlow.value++
        sync(context, vin, checkNow = config.enabled)
    }

    @Synchronized
    fun sync(context: Context, vin: String, checkNow: Boolean = false) {
        val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
        if (vin.isBlank() || !config(context, vin).enabled) {
            scheduler.cancel(DISCOVERY_JOB)
            scheduler.cancel(RECHECK_JOB)
            return
        }
        if (scheduler.getPendingJob(DISCOVERY_JOB) == null) {
            scheduler.schedule(job(context, DISCOVERY_JOB).setPeriodic(DISCOVERY_INTERVAL_MS).build())
        }
        if (checkNow) scheduleRecheck(context, System.currentTimeMillis())
    }

    @Synchronized
    fun reset(context: Context, oldVin: String) {
        if (oldVin.isNotBlank()) {
            val key = if (VehicleReminderKind.entries.any { flashdutyAlertId(context, oldVin, it) != null }) {
                runCatching { Flashduty.savedKey(context, oldVin) }.getOrNull()
            } else null
            prefs(context).edit().apply {
                remove("$oldVin:last_read")
                for (kind in VehicleReminderKind.entries) {
                    endFlashdutyAlert(context, oldVin, kind, key)
                    clearFlashdutyAlert(oldVin, kind)
                    remove("$oldVin:${kind.name}:since")
                    remove("$oldVin:${kind.name}:notified")
                    remove("$oldVin:${kind.name}:unread")
                    cancelNotification(context, kind)
                }
            }.apply()
        }
        sync(context, "")
        revisionFlow.value++
    }

    @Synchronized
    fun observe(
        context: Context,
        vin: String,
        generation: Long,
        carType: String,
        status: JSONObject,
        requestedAt: Long,
        deferScheduling: Boolean = false,
    ): CheckResult? {
        if (vin.isBlank() || !SessionStore(context).isCurrentVehicle(vin, generation)) return null
        val config = config(context, vin)
        if (!config.enabled) return null
        val prefs = prefs(context)
        val lastRead = prefs.getLong("$vin:last_read", 0)
        val now = System.currentTimeMillis()
        if (requestedAt < lastRead && lastRead <= now) return null
        val editor = prefs.edit().putLong("$vin:last_read", requestedAt)
        val readings = VehicleReminderRules.readings(status, carType)
        var recheckAt: Long? = null
        val alerts = mutableMapOf<VehicleReminderKind, String>()
        var unreadChanged = false
        val flashdutyEvents = mutableListOf<FlashdutyDispatch>()
        val pushplusEvents = mutableListOf<PushPlusDispatch>()
        for ((kind, minutes) in config.delays) {
            if (!config.hasChannel(kind)) continue
            val key = "$vin:${kind.name}"
            val previous = prefs.getLong("$key:since", 0).takeIf { it > 0 }?.let {
                VehicleReminderEpisode(it, prefs.getBoolean("$key:notified", false))
            }
            val reading = readings.getValue(kind)
            val decision = VehicleReminderRules.decide(previous, reading, minutes, now, lastRead)
            editor.putLong("$key:since", decision.episode?.since ?: 0)
                .putBoolean("$key:notified", decision.episode?.notified == true)
            decision.checkAt?.let { recheckAt = minOf(recheckAt ?: it, it) }
            if (reading.active == false) {
                if (previous?.notified == true) cancelNotification(context, kind)
                if (prefs.contains("$key:unread")) {
                    editor.remove("$key:unread")
                    unreadChanged = true
                }
                if (config.sendsToFlashduty(kind)) {
                    flashdutyAlertId(context, vin, kind)?.let { alertId ->
                        flashdutyEvents += FlashdutyDispatch(kind, alertId)
                        editor.clearFlashdutyAlert(vin, kind)
                    }
                }
                if (config.sendsToPushPlus(kind) && previous?.notified == true) {
                    pushplusEvents += PushPlusDispatch(kind)
                }
            }
            val alertMinutes = decision.alertMinutes
            if (alertMinutes != null) {
                val message = message(kind, reading.parts)
                if (config.inApp) {
                    editor.putString("$key:unread", message)
                    unreadChanged = true
                }
                alerts[kind] = message
                if (config.sendsToFlashduty(kind)) {
                    val alertId = Flashduty.newAlertId()
                    editor.clearFlashdutyAlert(vin, kind).putString(flashdutyAlertPref(vin, kind), alertId)
                    flashdutyEvents += FlashdutyDispatch(kind, alertId, alertMinutes)
                }
                if (config.sendsToPushPlus(kind)) {
                    pushplusEvents += PushPlusDispatch(kind, alertMinutes)
                }
            }
        }
        editor.apply()
        if (unreadChanged) revisionFlow.value++
        if (config.notification) alerts.forEach { (kind, message) -> notify(context, config.audible, kind, message) }
        val flashdutyDispatch = if (flashdutyEvents.isEmpty()) null else {
            val app = context.applicationContext
            runCatching { Flashduty.savedKey(app, vin) }.getOrNull()?.let { key ->
                flashdutyScope.launch {
                    flashdutyEvents.forEach { (kind, alertId, alertMinutes) ->
                        runCatching {
                            if (alertMinutes == null) {
                                Flashduty.send(key, alertId, FlashdutyEvent.recovery(kind))
                            } else if (SessionStore(app).isCurrentVehicle(vin, generation) &&
                                config(app, vin).sendsToFlashduty(kind) && Flashduty.savedKey(app, vin) == key &&
                                flashdutyAlertId(app, vin, kind) == alertId
                            ) Flashduty.send(key, alertId, FlashdutyEvent.reminder(kind, alertMinutes))
                        }
                    }
                }
            }
        }
        val pushplusDispatch = if (pushplusEvents.isEmpty()) null else {
            val app = context.applicationContext
            runCatching { PushPlus.savedToken(app, vin) }.getOrNull()?.let { token ->
                pushplusScope.launch {
                    pushplusEvents.forEach { (kind, alertMinutes) ->
                        runCatching {
                            if (SessionStore(app).isCurrentVehicle(vin, generation) &&
                                config(app, vin).sendsToPushPlus(kind) &&
                                PushPlus.savedToken(app, vin) == token
                            ) {
                                if (alertMinutes == null) {
                                    PushPlus.send(token, PushPlus.reminderTitle(kind), PushPlus.recoveryContent(kind))
                                } else {
                                    PushPlus.send(token, PushPlus.reminderTitle(kind), PushPlus.reminderContent(kind, alertMinutes))
                                }
                            }
                        }
                    }
                }
            }
        }
        if (!deferScheduling) scheduleAfterObservation(context, vin, generation, requestedAt, recheckAt)
        return CheckResult(recheckAt, flashdutyDispatch, pushplusDispatch)
    }

    data class CheckResult(val recheckAt: Long?, val flashdutyDispatch: Job?, val pushplusDispatch: Job?)

    private data class FlashdutyDispatch(val kind: VehicleReminderKind, val alertId: String, val alertMinutes: Long? = null)

    private data class PushPlusDispatch(val kind: VehicleReminderKind, val alertMinutes: Long? = null)

    private fun flashdutyAlertPref(vin: String, kind: VehicleReminderKind) = "$vin:${kind.name}:flashduty_alert"

    private fun flashdutyAlertId(context: Context, vin: String, kind: VehicleReminderKind): String? {
        val prefs = prefs(context)
        return prefs.getString(flashdutyAlertPref(vin, kind), null)
            ?: if (kind == VehicleReminderKind.UNLOCKED) prefs.getString("$vin:flashduty_alert", null) else null
    }

    private fun SharedPreferences.Editor.clearFlashdutyAlert(vin: String, kind: VehicleReminderKind): SharedPreferences.Editor {
        if (kind == VehicleReminderKind.UNLOCKED) remove("$vin:flashduty_alert")
        return remove(flashdutyAlertPref(vin, kind))
    }

    private fun endFlashdutyAlert(context: Context, vin: String, kind: VehicleReminderKind, key: String?) {
        if (key == null) return
        val alertId = flashdutyAlertId(context, vin, kind) ?: return
        flashdutyScope.launch { Flashduty.send(key, alertId, FlashdutyEvent.recovery(kind)) }
    }


    @Synchronized
    fun scheduleAfterObservation(context: Context, vin: String, generation: Long, requestedAt: Long, recheckAt: Long?) {
        if (!SessionStore(context).isCurrentVehicle(vin, generation) || !config(context, vin).enabled ||
            prefs(context).getLong("$vin:last_read", 0) != requestedAt
        ) return
        sync(context, vin)
        scheduleRecheck(context, recheckAt)
    }

    private fun job(context: Context, id: Int) =
        JobInfo.Builder(id, ComponentName(context, VehicleReminderJob::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPersisted(true)

    private fun scheduleRecheck(context: Context, at: Long?) {
        val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
        val pending = scheduler.getPendingJob(RECHECK_JOB)
        if (at == null) {
            if (pending != null) scheduler.cancel(RECHECK_JOB)
            return
        }
        if (pending?.extras?.getLong(RECHECK_AT) == at) return
        scheduler.schedule(
            job(context, RECHECK_JOB)
                .setMinimumLatency((at - System.currentTimeMillis()).coerceAtLeast(0))
                .setExtras(android.os.PersistableBundle().apply { putLong(RECHECK_AT, at) })
                .build(),
        )
    }

    fun notificationsEnabled(context: Context, audible: Boolean): Boolean {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false
        val channel = manager.getNotificationChannel(if (audible) AUDIBLE_CHANNEL else SILENT_CHANNEL)
        return manager.areNotificationsEnabled() && channel?.importance != NotificationManager.IMPORTANCE_NONE
    }

    private fun cancelNotification(context: Context, kind: VehicleReminderKind) {
        context.getSystemService(NotificationManager::class.java)?.cancel(RECHECK_JOB + 1 + kind.ordinal)
    }

    private fun message(kind: VehicleReminderKind, parts: List<String>): String = when (kind) {
        VehicleReminderKind.WINDOW, VehicleReminderKind.DOOR ->
            "车况显示车辆已锁，${parts.joinToString("、")}仍未关闭，请检查。"
        VehicleReminderKind.UNLOCKED -> "车况显示车辆已下电，但仍未锁车，请检查。"
    }

    private fun notify(
        context: Context,
        audible: Boolean,
        kind: VehicleReminderKind,
        message: String,
    ) {
        if (!notificationsEnabled(context, audible)) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val channel = if (audible) AUDIBLE_CHANNEL else SILENT_CHANNEL
        val id = RECHECK_JOB + 1 + kind.ordinal
        val open = PendingIntent.getActivity(
            context, id,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        runCatching {
            manager.createNotificationChannel(
                NotificationChannel(
                    channel,
                    if (audible) "车辆安全提醒（声音与振动）" else "车辆安全提醒（静音）",
                    if (audible) NotificationManager.IMPORTANCE_HIGH else NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    enableVibration(audible)
                    setSound(
                        if (audible) Settings.System.DEFAULT_NOTIFICATION_URI else null,
                        if (audible) AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_NOTIFICATION).build() else null,
                    )
                },
            )
            manager.notify(id, Notification.Builder(context, channel)
                .setSmallIcon(R.drawable.ic_stat_control)
                .setContentTitle(kind.title)
                .setContentText(message)
                .setStyle(Notification.BigTextStyle().bigText(message))
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setContentIntent(open)
                .setAutoCancel(true)
                .build())
        }
    }
}

class VehicleReminderJob : JobService() {
    private val running = mutableMapOf<Int, Job>()

    override fun onStartJob(params: JobParameters): Boolean {
        running[params.jobId] = CoroutineScope(Dispatchers.Main).launch {
            val sample = withContext(Dispatchers.IO) {
                runCatching {
                    val session = SessionStore(applicationContext).load()
                    if (session.oldAuth == null && session.newAuth == null) return@runCatching null
                    if (!VehicleReminders.config(applicationContext, session.selectedVin).enabled) return@runCatching null
                    val requestedAt = System.currentTimeMillis()
                    Triple(session, requestedAt, LeapmotorApi(session).getVehicleState())
                }.getOrNull()
            }
            val check = sample?.let { (session, requestedAt, status) ->
                withContext(Dispatchers.IO) { runCatching {
                    VehicleReminders.observe(
                        applicationContext, session.selectedVin, session.generation, session.selectedCarType, status, requestedAt,
                        deferScheduling = true,
                    )
                }.getOrNull() }
            }
            check?.flashdutyDispatch?.join()
            check?.pushplusDispatch?.join()
            running.remove(params.jobId)
            jobFinished(params, false)
            if (sample != null && check != null) {
                val (session, requestedAt, _) = sample
                VehicleReminders.scheduleAfterObservation(
                    applicationContext, session.selectedVin, session.generation, requestedAt, check.recheckAt,
                )
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        running.remove(params.jobId)?.cancel()
        return true
    }

    override fun onDestroy() {
        running.values.forEach { it.cancel() }
        running.clear()
        super.onDestroy()
    }
}
