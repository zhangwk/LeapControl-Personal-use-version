package com.leapcontrol.app.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.leapcontrol.app.Flashduty
import com.leapcontrol.app.FlashdutyEvent
import com.leapcontrol.app.PushPlus
import com.leapcontrol.app.VehicleReminderConfig
import com.leapcontrol.app.VehicleReminderKind
import com.leapcontrol.app.VehicleReminderRules
import com.leapcontrol.app.VehicleReminders
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun VehicleReminderSettingsDialog(
    initial: VehicleReminderConfig,
    vin: String,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = LocalAppColors.current
    val validMinutes = VehicleReminderRules.MIN_MINUTES..VehicleReminderRules.MAX_MINUTES
    var enabled by remember { mutableStateOf(initial.delays.keys.toSet()) }
    var minutes by remember {
        mutableStateOf(VehicleReminderKind.entries.associateWith { (initial.delays[it] ?: it.defaultMinutes).toString() })
    }
    var inApp by remember { mutableStateOf(initial.inApp) }
    var notification by remember { mutableStateOf(initial.notification) }
    var audible by remember { mutableStateOf(initial.audible) }
    var flashduty by remember { mutableStateOf(initial.flashdutyKinds.isNotEmpty()) }
    var flashdutyKinds by remember { mutableStateOf(initial.flashdutyKinds) }
    var address by remember { mutableStateOf("") }
    var addressLoaded by remember { mutableStateOf(false) }
    var pushplus by remember { mutableStateOf(initial.pushplusKinds.isNotEmpty()) }
    var pushplusKinds by remember { mutableStateOf(initial.pushplusKinds) }
    var token by remember { mutableStateOf("") }
    var tokenLoaded by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<String?>(null) }
    var saveError by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    LaunchedEffect(vin) {
        address = withContext(Dispatchers.IO) {
            runCatching { Flashduty.savedKey(context, vin)?.let(Flashduty::address).orEmpty() }.getOrDefault("")
        }
        token = withContext(Dispatchers.IO) {
            runCatching { PushPlus.savedToken(context, vin).orEmpty() }.getOrDefault("")
        }
        addressLoaded = true
        tokenLoaded = true
    }
    var notificationAvailable by remember(audible) { mutableStateOf(VehicleReminders.notificationsEnabled(context, audible)) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        notificationAvailable = VehicleReminders.notificationsEnabled(context, audible)
    }
    LaunchedEffect(audible) {
        ForegroundSignal.events.collect { notificationAvailable = VehicleReminders.notificationsEnabled(context, audible) }
    }
    val pushplusToken = remember(token) { token.trim().takeIf(PushPlus::isValidToken) }
    val flashdutyKey = remember(address) { Flashduty.integrationKey(address) }
    val activeFlashdutyKinds = if (flashduty) flashdutyKinds.intersect(enabled) else emptySet()
    val activePushPlusKinds = if (pushplus) pushplusKinds.intersect(enabled) else emptySet()
    val hasChannel = enabled.all { inApp || notification || it in activeFlashdutyKinds || it in activePushPlusKinds }
    val canSave = addressLoaded && tokenLoaded && !testing && !saving && hasChannel &&
        (activeFlashdutyKinds.isEmpty() || flashdutyKey != null) &&
        (address.isBlank() || flashdutyKey != null) &&
        (activePushPlusKinds.isEmpty() || pushplusToken != null) &&
        (token.isBlank() || pushplusToken != null) &&
        enabled.all { minutes[it]?.toIntOrNull()?.let(validMinutes::contains) == true }

    AlertDialog(
        onDismissRequest = { if (!testing && !saving) onDismiss() },
        containerColor = colors.panelBg,
        title = { Text("车辆安全提醒", color = colors.textPrimary) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "后台定期查询当前车辆，发现异常才开始计时，到期再复查。系统省电、网络和车辆休眠都可能导致延迟。提醒不会自动控车。",
                    color = colors.textSecondary,
                    fontSize = 12.sp,
                )
                VehicleReminderKind.entries.forEach { kind ->
                    val isEnabled = kind in enabled
                    SwitchRow(
                        label = kind.title,
                        desc = if (kind == VehicleReminderKind.UNLOCKED) "车辆下电后仍未锁车" else "车辆已锁，但对应部位仍未关",
                        checked = isEnabled,
                        onCheckedChange = { enabled = if (it) enabled + kind else enabled - kind },
                    )
                    if (isEnabled) {
                        val value = minutes.getValue(kind)
                        OutlinedTextField(
                            value = value,
                            onValueChange = { minutes = minutes + (kind to it.filter(Char::isDigit).take(3)) },
                            label = { Text("延迟分钟数（${validMinutes.first}–${validMinutes.last}）") },
                            modifier = Modifier.fillMaxWidth(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            isError = value.toIntOrNull()?.let(validMinutes::contains) != true,
                        )
                    }
                }
                SwitchRow("App 内提醒", "打开 App 可看到尚未处理的提醒", inApp) { inApp = it }
                SwitchRow("系统通知", "退出界面也可通过 Android 通知收到提醒", notification) { notification = it }
                if (notification) {
                    SwitchRow("声音与振动", "关闭后改发静音通知；实际效果以系统设置为准", audible) { audible = it }
                    if (!notificationAvailable) {
                        Text("系统通知未获授权，或该通知类别已关闭。", color = colors.textSecondary, fontSize = 12.sp)
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                        ) {
                            TextButton(onClick = { permission.launch(Manifest.permission.POST_NOTIFICATIONS) }) {
                                Text("允许通知")
                            }
                        }
                    }
                    TextButton(onClick = {
                        runCatching {
                            context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
                        }
                    }) { Text("打开系统通知设置") }
                }
                SwitchRow(
                    "Flashduty 电话通知",
                    "按提醒项目选择；接收人和通知渠道在 Flashduty 中设置",
                    flashduty,
                ) { flashduty = it }
                if (flashduty) {
                    Text(
                        "请在 Flashduty 创建「自定义事件」集成，将告警分派给自己，并为严重告警开启语音通知。这里只发送提醒文案，不发送车架号或位置。",
                        color = colors.textSecondary,
                        fontSize = 12.sp,
                    )
                    if (enabled.isEmpty()) {
                        Text("先开启要接听电话的提醒项目；也可以先发测试。", color = colors.textSecondary, fontSize = 12.sp)
                    }
                    VehicleReminderKind.entries.filter { it in enabled }.forEach { kind ->
                        SwitchRow(
                            kind.title,
                            "该项到期复查仍异常时通知",
                            kind in flashdutyKinds,
                        ) { on -> flashdutyKinds = if (on) flashdutyKinds + kind else flashdutyKinds - kind }
                    }
                    OutlinedTextField(
                        value = address,
                        onValueChange = { address = it.take(2048); testResult = null },
                        label = { Text("自定义事件推送地址") },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = addressLoaded && !testing && !saving,
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        isError = address.isNotBlank() && flashdutyKey == null,
                    )
                    if (address.isNotBlank() && flashdutyKey == null) {
                        Text("请粘贴 Flashduty 自定义事件的完整 HTTPS 推送地址。", color = colors.textSecondary, fontSize = 12.sp)
                    }
                    TextButton(enabled = flashdutyKey != null && !testing && !saving, onClick = {
                        val key = flashdutyKey ?: return@TextButton
                        testing = true
                        testResult = null
                        scope.launch {
                            testResult = withContext(Dispatchers.IO) {
                                Flashduty.send(key, Flashduty.newAlertId(), FlashdutyEvent.TEST).message
                            }
                            testing = false
                        }
                    }) { Text(if (testing) "正在发送…" else "发送测试告警（可能来电）") }
                    testResult?.let { Text(it, color = colors.textSecondary, fontSize = 12.sp) }
                }
                SwitchRow(
                    "PushPlus 短信通知",
                    "按提醒项目选择；仅支持中国移动手机",
                    pushplus,
                ) { pushplus = it }
                if (pushplus) {
                    Text(
                        "请先在 PushPlus 官网绑定「新消息ClawBot」渠道（发短信“绑定龙虾”到 12520098，或在 5G 消息中授权）。这里只发送提醒文案，不发送车架号或位置。",
                        color = colors.textSecondary,
                        fontSize = 12.sp,
                    )
                    if (enabled.isEmpty()) {
                        Text("先开启要接收短信的提醒项目；也可以先发测试。", color = colors.textSecondary, fontSize = 12.sp)
                    }
                    VehicleReminderKind.entries.filter { it in enabled }.forEach { kind ->
                        SwitchRow(
                            kind.title,
                            "该项到期复查仍异常时通知",
                            kind in pushplusKinds,
                        ) { on -> pushplusKinds = if (on) pushplusKinds + kind else pushplusKinds - kind }
                    }
                    OutlinedTextField(
                        value = token,
                        onValueChange = { token = it.take(64); testResult = null },
                        label = { Text("PushPlus token") },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = tokenLoaded && !testing && !saving,
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        isError = token.isNotBlank() && pushplusToken == null,
                    )
                    if (token.isNotBlank() && pushplusToken == null) {
                        Text("请粘贴 32 位 PushPlus token。", color = colors.textSecondary, fontSize = 12.sp)
                    }
                    TextButton(enabled = pushplusToken != null && !testing && !saving, onClick = {
                        val value = pushplusToken ?: return@TextButton
                        testing = true
                        testResult = null
                        scope.launch {
                            testResult = withContext(Dispatchers.IO) {
                                PushPlus.send(value, PushPlus.TEST_TITLE, PushPlus.TEST_CONTENT).message
                            }
                            testing = false
                        }
                    }) { Text(if (testing) "正在发送…" else "发送测试短信") }
                    testResult?.let { Text(it, color = colors.textSecondary, fontSize = 12.sp) }
                }
                if (saveError) Text("未保存，请重试。", color = colors.textSecondary, fontSize = 12.sp)
            }
        },
        confirmButton = {
            TextButton(enabled = canSave, onClick = {
                val config = VehicleReminderConfig(
                    delays = enabled.associateWith { minutes.getValue(it).toInt() },
                    inApp = inApp,
                    notification = notification,
                    audible = audible,
                    flashdutyKinds = activeFlashdutyKinds,
                    pushplusKinds = activePushPlusKinds,
                )
                saving = true
                saveError = false
                scope.launch {
                    val saved = withContext(Dispatchers.IO) {
                        runCatching { VehicleReminders.save(context, vin, config, flashdutyKey, pushplusToken) }.isSuccess
                    }
                    saving = false
                    if (saved) onDismiss() else saveError = true
                }
            }) { Text(if (saving) "正在保存…" else "保存") }
        },
        dismissButton = { TextButton(enabled = !testing && !saving, onClick = onDismiss) { Text("取消") } },
    )
}
