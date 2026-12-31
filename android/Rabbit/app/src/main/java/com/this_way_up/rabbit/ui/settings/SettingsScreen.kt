package com.this_way_up.rabbit.ui.settings

import androidx.compose.ui.platform.LocalResources
import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.text.format.DateFormat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.health.connect.client.HealthConnectClient
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.this_way_up.rabbit.HealthViewModel
import com.this_way_up.rabbit.data.remote.RabbitApiClient
import com.this_way_up.rabbit.data.remote.ServerSyncViewModel
import com.this_way_up.rabbit.data.remote.ServerUploader
import com.this_way_up.rabbit.notifications.Notifications
import com.this_way_up.rabbit.settings.AppSettings
import com.this_way_up.rabbit.settings.AppSettingsStore
import com.this_way_up.rabbit.settings.DataExport
import com.this_way_up.rabbit.settings.GlucoseUnit
import com.this_way_up.rabbit.food.SugarAlcoholAdjustment
import com.this_way_up.rabbit.ui.components.DashedSeparator
import com.this_way_up.rabbit.ui.components.ListRow
import com.this_way_up.rabbit.ui.components.LoadingSpinner
import com.this_way_up.rabbit.ui.components.RabbitCard
import com.this_way_up.rabbit.ui.components.RabbitScreen
import com.this_way_up.rabbit.ui.components.RabbitSheet
import com.this_way_up.rabbit.ui.components.RowLoading
import com.this_way_up.rabbit.ui.components.RowValue
import com.this_way_up.rabbit.ui.components.SheetButton
import com.this_way_up.rabbit.ui.components.SheetField
import com.this_way_up.rabbit.ui.components.SheetFrame
import com.this_way_up.rabbit.ui.components.SheetHint
import com.this_way_up.rabbit.ui.components.ToggleRow
import com.this_way_up.rabbit.data.remote.ServerUploadStatus
import com.this_way_up.rabbit.pump.PumpViewModel
import com.this_way_up.rabbit.ui.theme.Icons
import com.this_way_up.rabbit.ui.theme.RabbitColors
import com.this_way_up.rabbit.ui.theme.RabbitMotion
import com.this_way_up.rabbit.ui.theme.RabbitShapes
import com.this_way_up.rabbit.ui.theme.RabbitType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.text.NumberFormat
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import androidx.compose.ui.res.stringResource
import com.this_way_up.rabbit.R
import com.this_way_up.rabbit.text.resolve
import androidx.compose.ui.res.pluralStringResource
import com.this_way_up.rabbit.text.UiText

/**
 * The Settings screen from the Figma "Settings" frame, opened from the gear beside the date.
 *
 * Data & Sync is wired to [HealthViewModel] (its arrow opens the detailed Data & sync screen). Everything else is
 * saved in [AppSettingsStore]: goals, units, alerts and reminders take effect across the app straight away.
 * Turning on an alert or reminder asks for notification permission if Rabbit doesn't have it yet. Rabbit Server's
 * Sync to Server uploads everything waiting through [ServerSyncViewModel]; Automatic Upload does the same in the
 * background (ServerUploadWorker).
 */
@Composable
fun SettingsScreen(
    health: HealthViewModel,
    server: ServerSyncViewModel,
    pump: PumpViewModel,
    today: LocalDate,
    healthConnected: Boolean,
    onOpenSyncDetails: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val store = remember(context) { AppSettingsStore.getInstance(context) }
    val settings by store.settings.collectAsState()
    val unit = settings.glucoseUnit
    val syncSettings by health.syncSettings.collectAsState()
    val syncStates by health.syncStates.collectAsState()
    val busy = health.busy
    val scope = rememberCoroutineScope()
    var dialog by rememberSaveable { mutableStateOf<SettingsDialog?>(null) }
    var exporting by remember { mutableStateOf(false) }
    var exportFailed by remember { mutableStateOf(false) }

    // Whether notifications can be posted; checked again whenever Rabbit comes back (e.g. from system settings).
    var notificationsAllowed by remember { mutableStateOf(Notifications.allowed(context)) }
    val lifecycle = (context as? LifecycleOwner)?.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) notificationsAllowed = Notifications.allowed(context)
        }
        lifecycle?.addObserver(observer)
        onDispose { lifecycle?.removeObserver(observer) }
    }
    val openNotificationSettings = {
        context.startSafely(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
        Unit
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        notificationsAllowed = Notifications.allowed(context)
    }
    /** Saves a toggle; turning on something that notifies asks for permission first if it's missing. */
    fun toggle(on: Boolean, change: (AppSettings) -> AppSettings) {
        store.update(change)
        if (on && !Notifications.allowed(context)) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            else openNotificationSettings()
        }
    }

    // Popups slide up over the blurred app (see SheetHost). The last one stays drawn while it slides away.
    val lastDialog = remember { arrayOfNulls<SettingsDialog>(1) }
    SideEffect { if (dialog != null) lastDialog[0] = dialog }
    val closeDialog = { dialog = null }
    RabbitSheet(visible = dialog != null, onDismiss = closeDialog) {
        when (dialog ?: lastDialog[0]) {
            SettingsDialog.CLEAR_DATA -> SheetFrame(stringResource(R.string.settings_clear_data_title), onClose = closeDialog) {
                SheetBody(stringResource(R.string.settings_clear_data_body))
                SheetButton(stringResource(R.string.settings_clear_data_button)) {
                    dialog = null
                    health.clearSavedData()
                }
            }
            SettingsDialog.TARGET_RANGE -> TargetRangeSheet(settings, onClose = closeDialog) { low, high ->
                store.update { it.copy(targetLow = low, targetHigh = high) }
                dialog = null
            }
            SettingsDialog.STEP_GOAL -> StepGoalSheet(settings.stepGoal, onClose = closeDialog) { goal ->
                store.update { it.copy(stepGoal = goal) }
                dialog = null
            }
            SettingsDialog.WATER_GOAL -> WaterGoalSheet(settings.waterGoal, onClose = closeDialog) { goal ->
                store.update { it.copy(waterGoal = goal) }
                dialog = null
            }
            SettingsDialog.MOOD_TIME -> ReminderTimeSheet(settings.moodReminderTime, onClose = closeDialog) { time ->
                store.update { it.copy(moodReminderTime = time) }
                dialog = null
            }
            SettingsDialog.SERVER -> ServerSheet(settings, onClose = closeDialog) { url, key ->
                store.update { it.copy(serverUrl = url, serverKey = key) }
            }
            SettingsDialog.RESTORE -> RestoreSheet(server, onClose = closeDialog)
            SettingsDialog.ADJUSTED_CARBS -> AdjustedCarbsSheet(settings.sugarAlcoholAdjustment, onClose = closeDialog) { choice ->
                store.update { it.copy(sugarAlcoholAdjustment = choice) }
            }
            SettingsDialog.PRIVACY -> InfoSheet(stringResource(R.string.settings_privacy_title), stringResource(R.string.settings_privacy_text), onClose = closeDialog)
            SettingsDialog.DISCLAIMER -> InfoSheet(stringResource(R.string.settings_disclaimer_title), stringResource(R.string.settings_disclaimer_text), onClose = closeDialog)
            null -> Unit
        }
    }

    RabbitScreen(stringResource(R.string.screen_settings), today, modifier) {
        RabbitCard(stringResource(R.string.settings_data_sync), onOpen = onOpenSyncDetails, openLabel = stringResource(R.string.settings_open_sync_details)) {
            ListRow(
                Icons.Sync,
                stringResource(R.string.settings_sync_now),
                if (busy) stringResource(R.string.settings_syncing) else stringResource(R.string.settings_sync_now_subtitle),
                modifier = Modifier.clickable(enabled = !busy, role = Role.Button, onClick = health::syncNow),
                trailing = { if (busy) RowLoading() },
            )
            DashedSeparator()
            ToggleRow(
                Icons.Automatic,
                stringResource(R.string.settings_background_sync),
                if (health.supportsBackground) stringResource(R.string.settings_background_sync_subtitle) else stringResource(R.string.settings_not_supported),
                checked = syncSettings?.backgroundEnabled == true,
                enabled = health.supportsBackground && !busy,
                onCheckedChange = { on -> if (on) health.enableBackgroundSync() else health.disableBackgroundSync() },
            )
            DashedSeparator()
            val olderHistory = syncStates.any { it.historyAccess }
            ToggleRow(
                Icons.History,
                stringResource(R.string.settings_older_history),
                if (health.supportsExtendedHistory) stringResource(R.string.settings_older_history_subtitle) else stringResource(R.string.settings_not_supported),
                checked = olderHistory,
                // Granted access can only be withdrawn in Health Connect, so the checkbox only turns it on.
                enabled = health.supportsExtendedHistory && !olderHistory && !busy,
                onCheckedChange = { on -> if (on) health.requestOlderHistory() },
            )
            DashedSeparator()
            ListRow(
                Icons.Export,
                stringResource(R.string.settings_export),
                when {
                    exporting -> stringResource(R.string.settings_export_preparing)
                    exportFailed -> stringResource(R.string.settings_export_failed)
                    else -> stringResource(R.string.settings_export_subtitle)
                },
                modifier = Modifier.clickable(enabled = !exporting, role = Role.Button) {
                    exporting = true
                    exportFailed = false
                    scope.launch {
                        try {
                            context.startActivity(DataExport.shareIntent(context))
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            exportFailed = true
                        } finally {
                            exporting = false
                        }
                    }
                },
                trailing = { if (exporting) RowLoading() },
            )
            DashedSeparator()
            ListRow(
                Icons.Delete,
                stringResource(R.string.settings_clear_data),
                stringResource(R.string.settings_clear_data_subtitle),
                modifier = Modifier.clickable(enabled = !busy, role = Role.Button) { dialog = SettingsDialog.CLEAR_DATA },
            )
            GlucoseCollectionRows(server)
        }

        RabbitCard(stringResource(R.string.settings_goals)) {
            ListRow(
                Icons.Range, stringResource(R.string.settings_target_range), stringResource(R.string.settings_target_range_subtitle),
                modifier = Modifier.clickable(role = Role.Button, onClickLabel = stringResource(R.string.settings_change_target_range)) { dialog = SettingsDialog.TARGET_RANGE },
                trailing = { RowValue(stringResource(R.string.settings_range_value, unit.format(settings.targetLow), unit.format(settings.targetHigh))) },
            )
            DashedSeparator()
            ListRow(
                Icons.Steps, stringResource(R.string.settings_step_goal), stringResource(R.string.settings_step_goal_subtitle),
                modifier = Modifier.clickable(role = Role.Button, onClickLabel = stringResource(R.string.settings_change_step_goal)) { dialog = SettingsDialog.STEP_GOAL },
                trailing = { RowValue(NumberFormat.getIntegerInstance().format(settings.stepGoal)) },
            )
            DashedSeparator()
            ListRow(
                Icons.Water, stringResource(R.string.settings_water_goal), stringResource(R.string.settings_water_goal_subtitle),
                modifier = Modifier.clickable(role = Role.Button, onClickLabel = stringResource(R.string.settings_change_water_goal)) { dialog = SettingsDialog.WATER_GOAL },
                trailing = { RowValue(stringResource(R.string.water_drink, NumberFormat.getIntegerInstance().format(settings.waterGoal))) },
            )
        }

        RabbitCard(stringResource(R.string.settings_glucose_units_card)) {
            ListRow(
                Icons.Units, stringResource(R.string.settings_glucose_units), stringResource(R.string.settings_glucose_units_subtitle),
                modifier = Modifier.clickable(role = Role.Button, onClickLabel = stringResource(R.string.settings_switch_units)) {
                    store.update { it.copy(glucoseUnit = if (it.glucoseUnit == GlucoseUnit.MMOL) GlucoseUnit.MGDL else GlucoseUnit.MMOL) }
                },
                trailing = { RowValue(stringResource(unit.label)) },
            )
        }

        RabbitCard(stringResource(R.string.settings_food)) {
            FoodDatabaseRows(server, settings.serverConfigured)
            DashedSeparator()
            ListRow(
                Icons.Snack, stringResource(R.string.settings_adjusted_carbs), stringResource(settings.sugarAlcoholAdjustment.description),
                modifier = Modifier.clickable(role = Role.Button, onClickLabel = stringResource(R.string.settings_change_adjusted_carbs)) {
                    dialog = SettingsDialog.ADJUSTED_CARBS
                },
                trailing = { RowValue(stringResource(settings.sugarAlcoholAdjustment.label)) },
            )
        }

        RabbitCard(stringResource(R.string.settings_alerts)) {
            ToggleRow(Icons.SugarHigh, stringResource(R.string.settings_high_alert), stringResource(R.string.settings_high_alert_subtitle, unit.withUnit(settings.targetHigh).resolve()), settings.highAlert,
                { on -> toggle(on) { it.copy(highAlert = on) } })
            DashedSeparator()
            ToggleRow(Icons.SugarLow, stringResource(R.string.settings_low_alert), stringResource(R.string.settings_low_alert_subtitle, unit.withUnit(settings.targetLow).resolve()), settings.lowAlert,
                { on -> toggle(on) { it.copy(lowAlert = on) } })
            DashedSeparator()
            ListRow(Icons.Urgent, stringResource(R.string.settings_urgent_low), stringResource(R.string.settings_urgent_low_subtitle, unit.withUnit(AppSettings.URGENT_LOW).resolve()),
                trailing = { RowValue(stringResource(R.string.settings_always_on)) })
            DashedSeparator()
            ToggleRow(Icons.TrendingUp, stringResource(R.string.settings_rapid_change), stringResource(R.string.settings_rapid_change_subtitle), settings.rapidChangeAlert,
                { on -> toggle(on) { it.copy(rapidChangeAlert = on) } })
            DashedSeparator()
            ToggleRow(Icons.Sleep, stringResource(R.string.settings_quiet_hours), stringResource(R.string.settings_quiet_hours_subtitle), settings.quietHours,
                { on -> store.update { it.copy(quietHours = on) } })
            Text(
                stringResource(R.string.settings_alerts_note),
                style = RabbitType.RowSubtitle, color = RabbitColors.ForegroundMiddleGrey,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            )
        }

        RabbitCard(stringResource(R.string.settings_reminders)) {
            ToggleRow(Icons.MoodNeutral, stringResource(R.string.settings_mood_reminder), stringResource(R.string.settings_mood_reminder_subtitle, timeText(settings.moodReminderTime)),
                settings.moodReminder, { on -> toggle(on) { it.copy(moodReminder = on) } })
            if (settings.moodReminder) {
                DashedSeparator()
                ListRow(
                    Icons.Notifications, stringResource(R.string.settings_reminder_time), stringResource(R.string.settings_reminder_time_subtitle),
                    modifier = Modifier.clickable(role = Role.Button, onClickLabel = stringResource(R.string.settings_change_reminder_time)) { dialog = SettingsDialog.MOOD_TIME },
                    trailing = { RowValue(timeText(settings.moodReminderTime)) },
                )
            }
            DashedSeparator()
            ToggleRow(Icons.Water, stringResource(R.string.settings_water_reminder), stringResource(R.string.settings_water_reminder_subtitle),
                settings.waterReminder, { on -> toggle(on) { it.copy(waterReminder = on) } })
            DashedSeparator()
            ToggleRow(Icons.Meal, stringResource(R.string.settings_meal_reminder), stringResource(R.string.settings_meal_reminder_subtitle),
                settings.mealReminder, { on -> toggle(on) { it.copy(mealReminder = on) } })
            DashedSeparator()
            ToggleRow(Icons.Insulin, stringResource(R.string.settings_insulin_check_in), stringResource(R.string.settings_insulin_check_in_subtitle),
                settings.insulinCheckIn, { on -> toggle(on) { it.copy(insulinCheckIn = on) } })
            DashedSeparator()
            ToggleRow(Icons.Meal, stringResource(R.string.settings_meal_check_in), stringResource(R.string.settings_meal_check_in_subtitle),
                settings.mealCheckIn, { on -> toggle(on) { it.copy(mealCheckIn = on) } })
            Text(
                stringResource(R.string.settings_check_ins_note),
                style = RabbitType.RowSubtitle, color = RabbitColors.ForegroundMiddleGrey,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            )
        }

        RabbitCard(stringResource(R.string.settings_server)) {
            ListRow(
                Icons.RabbitApi,
                stringResource(R.string.settings_server_connection),
                if (settings.serverUrl.isBlank()) stringResource(R.string.settings_server_not_set_up)
                else settings.serverUrl.removePrefix("https://").trimEnd('/'),
                modifier = Modifier.clickable(role = Role.Button, onClickLabel = stringResource(R.string.settings_set_up_server)) { dialog = SettingsDialog.SERVER },
            )
            DashedSeparator()
            val configured = settings.serverConfigured
            val uploadStatus by server.status.collectAsState()
            ToggleRow(
                Icons.Sync,
                stringResource(R.string.settings_auto_upload),
                autoUploadText(settings.autoUpload, configured, uploadStatus),
                settings.autoUpload && configured,
                { on -> store.update { it.copy(autoUpload = on) } },
                enabled = configured,
            )
            DashedSeparator()
            val pending = server.pending
            ListRow(
                Icons.Sync,
                stringResource(R.string.settings_sync_to_server),
                server.message ?: when {
                    !configured -> stringResource(R.string.server_set_up_first)
                    pending == null -> stringResource(R.string.settings_counting)
                    pending.measurements == 0 -> stringResource(R.string.settings_all_uploaded)
                    else -> stringResource(R.string.settings_pending_measurements, NumberFormat.getIntegerInstance().format(pending.measurements), ServerUploader.BATCH_SIZE)
                },
                enabled = configured,
                modifier = Modifier.clickable(enabled = configured && !server.syncing, role = Role.Button, onClick = server::syncNow),
                // Also while it counts what's waiting, before the first count arrives.
                trailing = { if (server.syncing || (configured && pending == null)) RowLoading() },
            )
            DashedSeparator()
            GlookoRow(pump, today)
            DashedSeparator()
            BackupRow(server, configured)
            DashedSeparator()
            ListRow(
                Icons.History,
                stringResource(R.string.settings_restore),
                server.restoreMessage ?: if (configured) stringResource(R.string.settings_restore_subtitle) else stringResource(R.string.server_set_up_first),
                enabled = configured,
                modifier = Modifier.clickable(enabled = configured, role = Role.Button) { dialog = SettingsDialog.RESTORE },
                trailing = { if (server.restoring) RowLoading() },
            )
        }

        RabbitCard(stringResource(R.string.settings_permissions)) {
            ListRow(
                Icons.Heart,
                stringResource(R.string.settings_health_connect),
                stringResource(R.string.settings_health_connect_subtitle),
                // Until it's connected, a tap asks for access. After that it opens Health Connect's own settings.
                modifier = Modifier.clickable(
                    enabled = healthConnected || !busy,
                    role = Role.Button,
                    onClickLabel = if (healthConnected) null else stringResource(R.string.settings_connect_health_connect),
                ) {
                    if (!healthConnected || !context.startSafely(Intent(HealthConnectClient.ACTION_HEALTH_CONNECT_SETTINGS))) health.syncNow()
                },
                trailing = {
                    RowValue(stringResource(when {
                        healthConnected -> R.string.settings_on
                        busy -> R.string.home_connecting
                        else -> R.string.home_connect
                    }))
                },
            )
            DashedSeparator()
            ListRow(
                Icons.Notifications,
                stringResource(R.string.settings_notifications),
                when {
                    notificationsAllowed -> stringResource(R.string.settings_notifications_on)
                    settings.anyNotifications -> stringResource(R.string.settings_notifications_blocked)
                    else -> stringResource(R.string.settings_notifications_off)
                },
                modifier = Modifier.clickable(role = Role.Button, onClick = openNotificationSettings),
                trailing = { RowValue(if (notificationsAllowed) stringResource(R.string.settings_on) else stringResource(R.string.settings_off)) },
            )
            DashedSeparator()
            ListRow(
                Icons.Battery,
                stringResource(R.string.settings_battery),
                stringResource(R.string.settings_battery_subtitle),
                modifier = Modifier.clickable(role = Role.Button) {
                    context.startSafely(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                },
            )
        }

        RabbitCard(stringResource(R.string.settings_about)) {
            val version = remember(context) { context.versionName() }
            ListRow(Icons.AppVersion, stringResource(R.string.settings_app_version), stringResource(R.string.settings_app_version_subtitle), trailing = { RowValue(version) })
            DashedSeparator()
            ListRow(Icons.Privacy, stringResource(R.string.settings_privacy), stringResource(R.string.settings_privacy_subtitle),
                modifier = Modifier.clickable(role = Role.Button) { dialog = SettingsDialog.PRIVACY })
            DashedSeparator()
            ListRow(Icons.Notice, stringResource(R.string.settings_disclaimer), stringResource(R.string.settings_disclaimer_subtitle),
                modifier = Modifier.clickable(role = Role.Button) { dialog = SettingsDialog.DISCLAIMER })
        }
    }
}

private enum class SettingsDialog { CLEAR_DATA, TARGET_RANGE, STEP_GOAL, WATER_GOAL, MOOD_TIME, SERVER, PRIVACY, DISCLAIMER, ADJUSTED_CARBS, RESTORE }

/** Low and high targets in the chosen unit. Saved in mmol/L, rounded to 0.1. */
@Composable
private fun TargetRangeSheet(settings: AppSettings, onClose: () -> Unit, onSave: (Double, Double) -> Unit) {
    val unit = settings.glucoseUnit
    var low by rememberSaveable { mutableStateOf(unit.format(settings.targetLow)) }
    var high by rememberSaveable { mutableStateOf(unit.format(settings.targetHigh)) }
    fun parse(text: String) = text.trim().replace(',', '.').toDoubleOrNull()?.let { Math.round(unit.toMmol(it) * 10.0) / 10.0 }
    val lowMmol = parse(low)
    val highMmol = parse(high)
    val range = AppSettings.TARGET_MIN..AppSettings.TARGET_MAX
    val error = when {
        lowMmol == null || highMmol == null -> stringResource(R.string.settings_range_enter_both)
        lowMmol !in range || highMmol !in range ->
            stringResource(R.string.settings_range_between, unit.withUnit(AppSettings.TARGET_MIN).resolve(), unit.withUnit(AppSettings.TARGET_MAX).resolve())
        highMmol - lowMmol < 1.0 -> stringResource(R.string.settings_range_gap, unit.withUnit(1.0).resolve())
        else -> null
    }
    val decimal = unit == GlucoseUnit.MMOL
    val save = { if (error == null && lowMmol != null && highMmol != null) onSave(lowMmol, highMmol) }
    SheetFrame(stringResource(R.string.settings_target_range_title), onClose = onClose) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                SheetHint(stringResource(R.string.settings_range_low, stringResource(unit.label)))
                SheetField(low, { low = it }, unit.format(AppSettings.DEFAULT_TARGET_LOW), numeric = true, decimal = decimal, onDone = save)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                SheetHint(stringResource(R.string.settings_range_high, stringResource(unit.label)))
                SheetField(high, { high = it }, unit.format(AppSettings.DEFAULT_TARGET_HIGH), numeric = true, decimal = decimal, onDone = save)
            }
        }
        SheetHint(error ?: stringResource(R.string.settings_target_range_hint))
        val defaults = stringResource(R.string.settings_range_value, unit.format(AppSettings.DEFAULT_TARGET_LOW), unit.format(AppSettings.DEFAULT_TARGET_HIGH))
        Text(
            stringResource(R.string.settings_range_reset, defaults),
            style = RabbitType.RowTitle,
            color = RabbitColors.ForegroundSecondary,
            modifier = Modifier
                .clickable(role = Role.Button) {
                    low = unit.format(AppSettings.DEFAULT_TARGET_LOW)
                    high = unit.format(AppSettings.DEFAULT_TARGET_HIGH)
                }
                .padding(vertical = 10.dp),
        )
        SheetButton(stringResource(R.string.settings_save_range), enabled = error == null, onClick = save)
    }
}

@Composable
private fun StepGoalSheet(current: Long, onClose: () -> Unit, onSave: (Long) -> Unit) {
    var text by rememberSaveable { mutableStateOf(current.toString()) }
    val goal = text.filter { it.isDigit() }.toLongOrNull()
    val numbers = NumberFormat.getIntegerInstance()
    val valid = goal != null && goal in AppSettings.STEP_GOAL_MIN..AppSettings.STEP_GOAL_MAX
    val save = { if (valid && goal != null) onSave(goal) }
    SheetFrame(stringResource(R.string.settings_step_goal_title), onClose = onClose) {
        SheetField(text, { text = it }, stringResource(R.string.settings_step_goal_placeholder), numeric = true, decimal = false, onDone = save)
        SheetHint(
            if (valid) stringResource(R.string.settings_step_goal_hint)
            else stringResource(R.string.settings_step_goal_between, numbers.format(AppSettings.STEP_GOAL_MIN), numbers.format(AppSettings.STEP_GOAL_MAX)),
        )
        SheetButton(stringResource(R.string.settings_save_goal), enabled = valid, onClick = save)
    }
}

/** Daily water target in millilitres, with quick picks for common goals. */
@Composable
private fun WaterGoalSheet(current: Long, onClose: () -> Unit, onSave: (Long) -> Unit) {
    var text by rememberSaveable { mutableStateOf(current.toString()) }
    val goal = text.filter { it.isDigit() }.toLongOrNull()
    val numbers = NumberFormat.getIntegerInstance()
    val valid = goal != null && goal in AppSettings.WATER_GOAL_MIN..AppSettings.WATER_GOAL_MAX
    val save = { if (valid && goal != null) onSave(goal) }
    SheetFrame(stringResource(R.string.settings_water_goal_title), onClose = onClose) {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for (pick in listOf(1_500L, 2_000L, 2_500L, 3_000L)) {
                TimeChip(stringResource(R.string.water_drink, numbers.format(pick)), selected = goal == pick, modifier = Modifier.weight(1f)) { text = pick.toString() }
            }
        }
        Spacer(Modifier.height(5.dp))
        SheetField(text, { text = it }, stringResource(R.string.settings_water_goal_placeholder), numeric = true, decimal = false, onDone = save)
        SheetHint(
            if (valid) stringResource(R.string.settings_water_goal_hint)
            else stringResource(R.string.settings_water_goal_between, numbers.format(AppSettings.WATER_GOAL_MIN), numbers.format(AppSettings.WATER_GOAL_MAX)),
        )
        SheetButton(stringResource(R.string.settings_save_goal), enabled = valid, onClick = save)
    }
}

/** The mood reminder's time: an hour from a 6 × 4 grid and a quarter hour, in the sheet's black-on-grey chips. */
@Composable
private fun ReminderTimeSheet(current: LocalTime, onClose: () -> Unit, onSave: (LocalTime) -> Unit) {
    val context = LocalContext.current
    val twentyFour = remember(context) { DateFormat.is24HourFormat(context) }
    var hour by rememberSaveable { mutableIntStateOf(current.hour) }
    var minute by rememberSaveable { mutableIntStateOf(current.minute - current.minute % 15) }
    val time = LocalTime.of(hour, minute)
    SheetFrame(stringResource(R.string.settings_mood_reminder_title), onClose = onClose) {
        SheetHint(stringResource(R.string.settings_hour))
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for (row in 0 until 4) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (h in row * 6 until row * 6 + 6) {
                        val label = if (twentyFour) "%02d".format(h)
                            else stringResource(if (h < 12) R.string.time_hour_am else R.string.time_hour_pm, if (h % 12 == 0) 12 else h % 12)
                        TimeChip(label, selected = h == hour, modifier = Modifier.weight(1f)) { hour = h }
                    }
                }
            }
        }
        Spacer(Modifier.height(5.dp))
        SheetHint(stringResource(R.string.settings_minute))
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for (m in listOf(0, 15, 30, 45)) {
                TimeChip(":%02d".format(m), selected = m == minute, modifier = Modifier.weight(1f)) { minute = m }
            }
        }
        SheetHint(stringResource(R.string.settings_reminder_arrives, timeText(time)))
        SheetButton(stringResource(R.string.settings_save_time)) { onSave(time) }
    }
}

/**
 * Settings → Food → Adjusted carbohydrate: off, or half or all of a food's sugar alcohols taken off its carbohydrate,
 * shown beside the recorded figure. Choosing saves straight away; the sheet stays open to show what it does.
 */
@Composable
private fun AdjustedCarbsSheet(current: SugarAlcoholAdjustment, onClose: () -> Unit, onChoose: (SugarAlcoholAdjustment) -> Unit) {
    SheetFrame(stringResource(R.string.settings_adjusted_carbs_title), onClose = onClose) {
        SheetBody(stringResource(R.string.settings_adjusted_carbs_body))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (choice in SugarAlcoholAdjustment.entries) {
                TimeChip(stringResource(choice.label), choice == current, Modifier.weight(1f)) { onChoose(choice) }
            }
        }
        SheetHint(stringResource(current.description), Modifier.padding(top = 10.dp))
        SheetHint(stringResource(R.string.settings_adjusted_carbs_note), Modifier.padding(top = 6.dp))
    }
}

/** One choice in the time grid: grey, or black with white text when chosen. */
@Composable
private fun TimeChip(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val background by animateColorAsState(
        if (selected) RabbitColors.BackgroundPrimary else RabbitColors.BackgroundMiddleGrey,
        tween(RabbitMotion.COLOUR, easing = RabbitMotion.Standard), label = "timeChip",
    )
    val text by animateColorAsState(
        if (selected) RabbitColors.ForegroundPrimary else RabbitColors.ForegroundSecondary,
        tween(RabbitMotion.COLOUR, easing = RabbitMotion.Standard), label = "timeChipText",
    )
    Box(
        modifier
            .height(38.dp)
            .clip(RabbitShapes.Pill)
            .drawBehind { drawRect(background) }
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = RabbitType.SheetChip, color = text, maxLines = 1)
    }
}

/**
 * The Rabbit server's address and API key. "Test the connection." saves them, then asks the server for its
 * status (GET /api/status with the X-Rabbit-Key header) and shows what it holds, or why it couldn't connect.
 */
@Composable
private fun ServerSheet(settings: AppSettings, onClose: () -> Unit, onSave: (String, String) -> Unit) {
    var serverUrl by rememberSaveable { mutableStateOf(settings.serverUrl) }
    var apiKey by rememberSaveable { mutableStateOf(settings.serverKey) }
    var message by rememberSaveable { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val res = LocalResources.current
    val ready = serverUrl.isNotBlank() && apiKey.isNotBlank() && !testing
    val test = {
        if (ready) {
            val url = serverUrl.trim().trimEnd('/')
            val key = apiKey.trim()
            onSave(url, key)
            testing = true
            message = res.getString(R.string.server_connecting)
            scope.launch {
                try {
                    val api = RabbitApiClient(
                        baseUrl = url,
                        apiKey = key,
                    )

                    val status = api.getStatus()

                    message = res.getString(R.string.server_connected, status.summary(res))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    message = res.getString(R.string.status_connection_failed, e.message ?: e.javaClass.simpleName)
                } finally {
                    testing = false
                }
            }
        }
    }
    SheetFrame(stringResource(R.string.settings_server), onClose = onClose) {
        SheetHint(stringResource(R.string.settings_server_address))
        SheetField(serverUrl, { serverUrl = it; message = null }, stringResource(R.string.settings_server_address_placeholder), numeric = false,
            keyboardType = KeyboardType.Uri)
        Spacer(Modifier.height(5.dp))
        SheetHint(stringResource(R.string.settings_api_key))
        SheetField(apiKey, { apiKey = it; message = null }, stringResource(R.string.settings_api_key_placeholder), numeric = false, secret = true, onDone = test)
        LoadingHint(message ?: stringResource(R.string.settings_server_hint), loading = testing)
        SheetButton(if (testing) stringResource(R.string.settings_testing) else stringResource(R.string.settings_test_connection), enabled = ready, onClick = test)
    }
}

/** Restore from Server: what it does, what the server holds, and the button. Progress and the outcome show in place of the counts. */
@Composable
private fun RestoreSheet(server: ServerSyncViewModel, onClose: () -> Unit) {
    LaunchedEffect(Unit) { server.refreshRestoreSource() }
    val numbers = remember { NumberFormat.getIntegerInstance() }
    val source = server.restoreSource
    val error = server.restoreSourceError
    val counts = when {
        source != null -> stringResource(R.string.settings_restore_counts,
            numbers.format(source.foods), numbers.format(source.savedMeals), numbers.format(source.meals),
            numbers.format(source.insulinDoses + source.medications + source.ketones + source.moods + source.illnesses + source.notes))
        error != null -> stringResource(R.string.settings_restore_unreachable, error)
        else -> stringResource(R.string.settings_restore_counting)
    }
    SheetFrame(stringResource(R.string.settings_restore), onClose = onClose) {
        SheetBody(stringResource(R.string.settings_restore_body))
        LoadingHint(server.restoreMessage ?: counts, loading = server.restoring || (source == null && error == null))
        SheetButton(
            stringResource(if (server.restoring) R.string.settings_restoring else R.string.settings_restore_button),
            enabled = !server.restoring,
            onClick = server::restoreFromServer,
        )
    }
}

/** A popup's hint line, with the spinner before it while [loading]. */
@Composable
private fun LoadingHint(text: String, loading: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (loading) LoadingSpinner(size = 14.dp)
        SheetHint(text, Modifier.weight(1f))
    }
}

@Composable
private fun InfoSheet(title: String, body: String, onClose: () -> Unit) {
    SheetFrame(title, onClose = onClose) {
        Column(
            Modifier
                .heightIn(max = 380.dp)
                .verticalScroll(rememberScrollState()),
        ) { SheetBody(body) }
        SheetButton(stringResource(R.string.action_done), onClick = onClose)
    }
}

/** A popup's paragraph text: dark grey on white. */
@Composable
private fun SheetBody(text: String) {
    Text(text, style = RabbitType.RowSubtitle, color = RabbitColors.ForegroundDarkGrey, modifier = Modifier.padding(bottom = 5.dp))
}

/** "7:00 pm" or "19:00", following the phone's 12/24-hour setting. */
@Composable
private fun timeText(time: LocalTime): String {
    val context = LocalContext.current
    val pattern = if (DateFormat.is24HourFormat(context)) "H:mm" else "h:mm a"
    return DateTimeFormatter.ofPattern(pattern, Locale.getDefault()).format(time)
}

/** Starts [intent], returning false when no app on the phone handles it. */
private fun Context.startSafely(intent: Intent): Boolean = try {
    startActivity(intent)
    true
} catch (_: ActivityNotFoundException) {
    false
}

@Suppress("DEPRECATION") // getPackageInfo(String, Int) is fine at minSdk 28.
private fun Context.versionName(): String =
    try { packageManager.getPackageInfo(packageName, 0).versionName ?: "—" } catch (_: Exception) { "—" }

/** Automatic Upload's subtitle: what it does, then how the last upload (manual or background) went. */
@Composable
private fun autoUploadText(on: Boolean, configured: Boolean, status: ServerUploadStatus): String {
    fun ago(time: java.time.Instant) = android.text.format.DateUtils.getRelativeTimeSpanString(
        time.toEpochMilli(), System.currentTimeMillis(), android.text.format.DateUtils.MINUTE_IN_MILLIS).toString()
    val lastSuccess = status.lastSuccess
    val lastErrorAt = status.lastErrorAt
    return when {
        !configured -> stringResource(R.string.server_set_up_first)
        !on -> stringResource(R.string.auto_upload_off)
        status.failing && lastErrorAt != null -> stringResource(R.string.auto_upload_failed, ago(lastErrorAt), status.lastError.orEmpty())
        lastSuccess != null -> stringResource(R.string.auto_upload_last, ago(lastSuccess))
        else -> stringResource(R.string.auto_upload_on)
    }
}

/**
 * Data & Sync's glucose footnote: the server's LibreLinkUp collector (last collection, newest reading, errors) as
 * small text lines, read from /api/glucose/status when Settings opens and every minute while it's showing.
 * Tapping it checks again.
 */
@Composable
private fun GlucoseCollectionRows(server: ServerSyncViewModel) {
    LaunchedEffect(Unit) {
        while (true) {
            server.refreshGlucoseStatus()
            kotlinx.coroutines.delay(60_000)
        }
    }
    val status = server.glucoseStatus
    val error = server.glucoseStatusError

    val collected = when {
        status == null && error != null -> stringResource(R.string.collection_check_failed, error)
        status == null -> stringResource(R.string.collection_checking)
        !status.collectorEnabled -> stringResource(R.string.collection_off)
        status.lastSuccessAt == null -> stringResource(R.string.collection_waiting)
        else -> status.intervalMinutes?.let { stringResource(R.string.collection_every, whenText(status.lastSuccessAt), it) } ?: whenText(status.lastSuccessAt)
    }
    val latest = when {
        status == null -> "—"
        status.latestMeasurementAt == null -> stringResource(R.string.collection_none_stored)
        else -> whenText(status.latestMeasurementAt)
    }
    val errors = when {
        status == null -> "—"
        !status.failing -> stringResource(R.string.collection_no_errors)
        else -> {
            // The HTTP status and error type are diagnostics from the server, shown as they are.
            val cause = listOfNotNull(status.lastHttpStatusCode?.let { "HTTP $it" }, status.lastErrorType).joinToString(UiText.SEPARATOR)
            pluralStringResource(R.plurals.collection_failures, status.consecutiveFailures, status.consecutiveFailures) +
                (status.lastFailureAt?.let { stringResource(R.string.collection_failure_last, whenText(it)) } ?: "") +
                (if (cause.isNotEmpty()) stringResource(R.string.collection_failure_cause, cause) else "")
        }
    }

    Column(
        Modifier
            .clickable(enabled = !server.checkingGlucose, role = Role.Button,
                onClickLabel = stringResource(R.string.collection_check_again), onClick = server::refreshGlucoseStatus)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.collection_title), style = RabbitType.RowSubtitle, color = RabbitColors.ForegroundSecondary)
            if (server.checkingGlucose) LoadingSpinner(size = 12.dp)
        }
        for (line in listOf(stringResource(R.string.collection_last_collected, collected),
            stringResource(R.string.collection_latest_reading, latest), stringResource(R.string.collection_errors, errors))) {
            Text(line, style = RabbitType.RowSubtitle, color = RabbitColors.ForegroundMiddleGrey)
        }
    }
}

/**
 * Settings → Food → Australian Food Database: the server's active build and last check, read when Settings opens.
 * Tapping it has the server check FSANZ now. A pending build (a new release, or a revision that changed a lot) gets
 * its own row, which activates it on a second tap.
 */
@Composable
private fun FoodDatabaseRows(server: ServerSyncViewModel, configured: Boolean) {
    LaunchedEffect(configured) { if (configured) server.refreshReferenceStatus() }
    val status = server.referenceStatus
    val error = server.referenceError
    val numbers = remember { NumberFormat.getIntegerInstance() }
    val active = status?.active
    val lastCheckAt = status?.lastCheck?.at

    val subtitle = server.referenceMessage ?: when {
        !configured -> stringResource(R.string.server_set_up_first)
        status == null && error != null -> stringResource(R.string.settings_food_database_unreachable, error)
        status == null -> stringResource(R.string.settings_food_database_loading)
        active == null && status.lastCheckFailed -> stringResource(R.string.settings_food_database_failed, status.lastCheck?.message.orEmpty())
        active == null -> stringResource(R.string.settings_food_database_not_built)
        else -> listOfNotNull(
            stringResource(R.string.settings_food_database_active, active.release, numbers.format(active.foodCount)),
            lastCheckAt?.let { stringResource(if (status.lastCheckFailed) R.string.settings_food_database_check_failed else R.string.settings_food_database_checked, relative(it)) },
            stringResource(R.string.settings_food_database_manual).takeIf { !status.enabled },
        ).joinToString(UiText.SEPARATOR)
    }
    ListRow(
        Icons.Database,
        stringResource(R.string.settings_food_database),
        subtitle,
        enabled = configured,
        modifier = Modifier.clickable(enabled = configured && !server.referenceBusy, role = Role.Button,
            onClickLabel = stringResource(R.string.settings_food_database_check), onClick = server::checkReference),
        trailing = { if (server.referenceBusy) RowLoading() else RowValue(stringResource(R.string.settings_check)) },
    )

    val pending = status?.pending ?: return
    var confirm by remember(pending) { mutableStateOf(false) }
    DashedSeparator()
    ListRow(
        Icons.Notice,
        stringResource(R.string.settings_food_database_pending, pending.release),
        stringResource(
            if (confirm) R.string.settings_food_database_activate_confirm else R.string.settings_food_database_pending_subtitle,
            numbers.format(pending.foodCount)),
        modifier = Modifier.clickable(enabled = !server.referenceBusy, role = Role.Button,
            onClickLabel = stringResource(R.string.settings_activate)) {
            if (confirm) {
                confirm = false
                server.activateReference()
            } else confirm = true
        },
        trailing = { RowValue(stringResource(if (confirm) R.string.settings_confirm else R.string.settings_activate)) },
    )
}

/**
 * Glooko: when the server last read the pump's records and how far they reach, or what went wrong. Tap to have it
 * check now, or try again after a failure. [PumpViewModel] keeps the status fresh while Rabbit is open.
 */
@Composable
private fun GlookoRow(pump: PumpViewModel, today: LocalDate) {
    val glooko = pump.glooko
    val checking = pump.checkingGlooko
    val action = stringResource(if (glooko.failing) R.string.settings_try_again else R.string.settings_glooko_check)
    ListRow(
        Icons.Insulin,
        stringResource(R.string.settings_glooko),
        if (checking) stringResource(R.string.settings_glooko_checking) else glooko.summary(today).resolve(),
        enabled = glooko.serverConfigured,
        modifier = Modifier.clickable(enabled = glooko.canCheck && !checking, role = Role.Button, onClickLabel = action, onClick = pump::checkGlooko),
        trailing = { if (checking) RowLoading() else if (glooko.canCheck) RowValue(action) },
    )
}

/**
 * Server Backups: when the server last backed its database up to the backup drive, how many it keeps and the space
 * left, and when the next runs; or why it can't (not set up, drive missing, last one failed). Tap to back up now.
 */
@Composable
private fun BackupRow(server: ServerSyncViewModel, configured: Boolean) {
    LaunchedEffect(configured) { if (configured) server.refreshBackupStatus() }
    val context = LocalContext.current
    val status = server.backupStatus
    val error = server.backupError
    val lastRun = status?.lastRun
    val lastSuccess = status?.lastSuccess
    fun size(bytes: Long) = android.text.format.Formatter.formatShortFileSize(context, bytes)

    val next = status?.nextRunAt?.let { stringResource(R.string.settings_backups_next, relative(it)) }
    val subtitle = server.backupMessage ?: when {
        !configured -> stringResource(R.string.server_set_up_first)
        error != null -> stringResource(R.string.settings_backups_unreachable, error)
        status == null -> stringResource(R.string.settings_backups_loading)
        !status.configured -> stringResource(R.string.settings_backups_not_set_up)
        !status.folderAvailable -> stringResource(R.string.settings_backups_drive_missing, status.folder.orEmpty())
        lastRun != null && !lastRun.succeeded ->
            stringResource(R.string.settings_backups_failed, lastRun.at?.let(::relative).orEmpty(), lastRun.message)
        lastSuccess != null -> listOfNotNull(
            stringResource(R.string.settings_backups_last, lastSuccess.at?.let(::relative).orEmpty(), size(lastSuccess.bytes ?: 0)),
            pluralStringResource(R.plurals.settings_backups_warnings, lastSuccess.warnings.size, lastSuccess.warnings.size)
                .takeIf { lastSuccess.warnings.isNotEmpty() },
            stringResource(R.string.settings_backups_kept, status.fileCount, size(status.totalBytes),
                status.freeBytes?.let(::size) ?: "—"),
            next,
        ).joinToString(UiText.SEPARATOR)
        else -> listOfNotNull(stringResource(R.string.settings_backups_none), next).joinToString(UiText.SEPARATOR)
    }
    val ready = configured && status?.configured == true
    ListRow(
        Icons.Archive,
        stringResource(R.string.settings_backups),
        subtitle,
        enabled = configured,
        modifier = Modifier.clickable(enabled = ready && !server.backupBusy, role = Role.Button,
            onClickLabel = stringResource(R.string.settings_back_up), onClick = server::runBackup),
        trailing = {
            when {
                server.backupBusy || status?.running == true -> RowLoading()
                ready -> RowValue(stringResource(R.string.settings_back_up))
            }
        },
    )
}

/** "2 hours ago". */
private fun relative(time: java.time.Instant): String = android.text.format.DateUtils.getRelativeTimeSpanString(
    time.toEpochMilli(), System.currentTimeMillis(), android.text.format.DateUtils.MINUTE_IN_MILLIS).toString()

/** "3 minutes ago (5:01 am)": relative, with the clock time so a stale value is obvious. */
@Composable
private fun whenText(time: java.time.Instant): String {
    val ago = android.text.format.DateUtils.getRelativeTimeSpanString(
        time.toEpochMilli(), System.currentTimeMillis(), android.text.format.DateUtils.MINUTE_IN_MILLIS).toString()
    val clock = java.time.format.DateTimeFormatter.ofLocalizedTime(java.time.format.FormatStyle.SHORT)
        .format(time.atZone(java.time.ZoneId.systemDefault()))
    return stringResource(R.string.when_text, ago, clock)
}
