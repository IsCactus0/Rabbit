package com.this_way_up.rabbit.ui.data

import com.this_way_up.rabbit.ui.components.RabbitSheet
import com.this_way_up.rabbit.ui.components.SheetButton
import com.this_way_up.rabbit.ui.components.SheetFrame
import com.this_way_up.rabbit.ui.theme.RabbitColors
import com.this_way_up.rabbit.ui.theme.RabbitType
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.this_way_up.rabbit.HealthViewModel
import com.this_way_up.rabbit.health.MeasurementType
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import androidx.compose.ui.res.stringResource
import com.this_way_up.rabbit.R

/**
 * Imports, sync controls and diagnostics (the app's original screen). Health Connect permission
 * requests are launched by the activity, so they work from here and from the home screen.
 */
@Composable
fun DataScreen(viewModel: HealthViewModel, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val syncStates by viewModel.syncStates.collectAsState()
    val syncCounts by viewModel.syncCounts.collectAsState()
    val syncSettings by viewModel.syncSettings.collectAsState()
    val busy = viewModel.busy
    val status = viewModel.status
    val todaySteps = viewModel.todaySteps
    val latest = viewModel.latest
    val lastImport = viewModel.lastImport
    // Screen-only state; everything that matters to the work lives in the ViewModel.
    var showSteps by rememberSaveable { mutableStateOf(false) }
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    val zone = ZoneId.systemDefault()
    val formatter = remember(zone) { DateTimeFormatter.ofPattern("dd MMM yyyy HH:mm:ss XXX").withZone(zone) }

    // The same white popup as Settings' Clear Saved Data, over the blurred screen.
    RabbitSheet(visible = confirmClear, onDismiss = { confirmClear = false }) {
        SheetFrame(stringResource(R.string.settings_clear_data_title), onClose = { confirmClear = false }) {
            Text(
                stringResource(R.string.settings_clear_data_body),
                style = RabbitType.RowSubtitle, color = RabbitColors.ForegroundDarkGrey,
            )
            SheetButton(stringResource(R.string.settings_clear_data_button)) {
                confirmClear = false
                viewModel.clearSavedData()
            }
        }
    }

    // Surface supplies the white-on-black content colour for the theme.
    Surface(modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
    LazyColumn(
        modifier = Modifier.fillMaxSize().safeDrawingPadding(),
        contentPadding = PaddingValues(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            TextButton(onClick = onBack, contentPadding = PaddingValues(0.dp)) { Text(stringResource(R.string.data_home)) }
            Text(stringResource(R.string.data_title), style = MaterialTheme.typography.headlineLarge)
            Text(stringResource(R.string.data_subtitle))
        }
        item {
            OutlinedTextField(viewModel.startDate, viewModel::updateStartDate, enabled = !busy,
                label = { Text(stringResource(R.string.data_start_date)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(viewModel.endDate, viewModel::updateEndDate, enabled = !busy,
                label = { Text(stringResource(R.string.data_end_date)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Text(stringResource(R.string.data_dates_zone, zone.id))
        }
        item {
            Button(enabled = !busy, onClick = viewModel::connect) { Text(stringResource(if (busy) R.string.data_loading else R.string.data_connect_refresh)) }
            Button(enabled = !busy, onClick = viewModel::syncNow) { Text(stringResource(R.string.data_sync_now)) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(enabled = !busy, onClick = viewModel::loadSaved) { Text(stringResource(R.string.data_load_saved)) }
                TextButton(enabled = !busy, onClick = { confirmClear = true }) { Text(stringResource(R.string.data_clear_saved)) }
            }
            if (!busy && viewModel.supportsExtendedHistory) {
                TextButton(onClick = viewModel::requestOlderHistory) { Text(stringResource(R.string.data_older_history)) }
            }
            if (syncSettings?.backgroundEnabled == true) {
                TextButton(enabled = !busy, onClick = viewModel::disableBackgroundSync) { Text(stringResource(R.string.data_disable_background)) }
            } else if (viewModel.supportsBackground) {
                TextButton(enabled = !busy, onClick = viewModel::enableBackgroundSync) { Text(stringResource(R.string.data_enable_background)) }
            } else Text(stringResource(R.string.data_background_unavailable))
            Text(stringResource(R.string.data_background_status,
                stringResource(if (syncSettings?.backgroundEnabled == true) R.string.data_background_enabled else R.string.data_background_disabled)))
            Text(stringResource(R.string.data_stored, syncCounts.heartRecords, syncCounts.samples, syncCounts.stepRecords,
                syncCounts.sleepSessions, syncCounts.exerciseSessions, syncCounts.drinks))
            Text(stringResource(R.string.data_deleted_pending, syncCounts.deletedRecords, syncCounts.pendingUploads))
            syncStates.forEach { state ->
                Text(stringResource(R.string.data_sync_state, MeasurementType.fromId(state.kind)?.label?.let { stringResource(it) } ?: state.kind,
                    state.phase.toString(), state.lastSuccess?.let { formatter.format(Instant.parse(it)) } ?: stringResource(R.string.data_not_yet)))
                state.lastError?.let { Text(stringResource(R.string.data_sync_error, it)) }
                state.warning?.let { Text(it) }
            }
            syncSettings?.lastError?.let { Text(stringResource(R.string.data_last_sync_error, it)) }
            Text(stringResource(R.string.data_history_note))
            Text(stringResource(R.string.data_today_steps, todaySteps?.toString() ?: "—"))
            Text(stringResource(R.string.data_latest_heart_rate, latest?.let { stringResource(R.string.heart_rate_value, it.beatsPerMinute.toString()) } ?: "—"))
            latest?.let { Text(stringResource(R.string.data_measured, formatter.format(it.time))) }
            Text(stringResource(R.string.data_status, status))
            lastImport?.let { Text(stringResource(R.string.data_last_import, formatter.format(Instant.parse(it)))) }
        }
        viewModel.history?.let { loaded ->
            item {
                Text(stringResource(R.string.data_loaded_range, formatter.format(loaded.range.start), formatter.format(loaded.range.end)))
                Text(stringResource(R.string.data_saved_history_note))
                Text(stringResource(R.string.data_loaded_counts, loaded.heartRates.size, loaded.heartRates.sumOf { it.samples.size }, loaded.steps.size))
                Text(stringResource(R.string.data_raw_intervals_note))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { showSteps = false }) { Text(stringResource(R.string.data_heart_rate)) }
                    TextButton(onClick = { showSteps = true }) { Text(stringResource(R.string.data_steps)) }
                }
                if (if (showSteps) loaded.steps.isEmpty() else loaded.heartRates.isEmpty()) {
                    Text(stringResource(R.string.data_no_records))
                }
            }
            if (showSteps) {
                items(loaded.steps) { record ->
                    Text(stringResource(R.string.data_step_record, record.count.toString(), record.source.packageName))
                    Text(stringResource(R.string.data_record_span, formatter.format(record.start), formatter.format(record.end)))
                    Text(stringResource(R.string.data_record_id, record.source.recordId, record.startZoneOffset.toString(), record.endZoneOffset.toString()),
                        style = MaterialTheme.typography.bodySmall)
                }
            } else {
                loaded.heartRates.forEach { record ->
                    item {
                        Text(record.source.packageName, style = MaterialTheme.typography.titleSmall)
                        Text(stringResource(R.string.data_record_id, record.source.recordId, record.startZoneOffset.toString(), record.endZoneOffset.toString()),
                            style = MaterialTheme.typography.bodySmall)
                    }
                    items(record.samples) { sample ->
                        Text(stringResource(if (sample.time in loaded.range) R.string.data_sample else R.string.data_sample_outside,
                            formatter.format(sample.time), sample.beatsPerMinute))
                    }
                }
            }
        }
    }
    }
}
