package malteish.athlete.ui

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import malteish.athlete.R
import malteish.athlete.sensor.PolarHeartRateSensor
import malteish.athlete.sensor.SensorConnection

/** Profile (spec 6): sensors, permissions, storage, data, about. */
@Composable
fun ProfileScreen(app: AppViewModel, navigator: Navigator) {
    val sensor by app.sensorStatus.collectAsStateWithLifecycle()
    val locale = LocalConfiguration.current.locales[0]
    val storage by produceState<Pair<Long, Long>?>(null) { value = app.storage() }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionHeading(stringResource(R.string.ux_profile_devices))
        val status = stringResource(sensor.statusText())
        val battery = sensor.batteryPercent?.let { stringResource(R.string.sensor_battery, it) }
        NavigationRow(
            sensor.device?.name ?: stringResource(R.string.title_sensor),
            listOfNotNull(status, battery).joinToString(" · "), R.drawable.ic_pulse, emphasized = true,
        ) { navigator.push(Route.Sensor) }

        SectionHeading(stringResource(R.string.ux_profile_training))
        NavigationRow(stringResource(R.string.zones_title), icon = R.drawable.ic_pulse) { navigator.push(Route.Zones) }
        NavigationRow(stringResource(R.string.morning_title), icon = R.drawable.ic_sunrise) { navigator.push(Route.Morning) }
        NavigationRow(stringResource(R.string.morning_protocol), icon = R.drawable.ic_sliders) { navigator.push(Route.MorningProtocol) }

        SectionHeading(stringResource(R.string.ux_profile_admin))
        val backup by app.backupStatus.collectAsStateWithLifecycle()
        NavigationRow(
            stringResource(R.string.profile_data),
            backup.lastSuccessUtcMs?.let { stringResource(R.string.backup_last_success) + " · " + Format.dateTime(it) }
                ?: stringResource(R.string.backup_never),
            R.drawable.ic_note,
        ) { navigator.push(Route.Data) }
        NavigationRow(stringResource(R.string.strength_data_title), stringResource(R.string.strength_data_open), R.drawable.ic_dumbbell) {
            navigator.push(Route.StrengthData)
        }
        PermissionsCard()
        Disclosure(stringResource(R.string.profile_storage), icon = R.drawable.ic_sliders) {
            val s = storage
            MetricRow(stringResource(R.string.storage_database), s?.let { Format.bytes(it.first, locale) } ?: "…")
            MetricRow(stringResource(R.string.storage_raw), s?.let { Format.bytes(it.second, locale) } ?: "…")
            Muted(stringResource(R.string.storage_hint))
        }
        NavigationRow(stringResource(R.string.title_about), icon = R.drawable.ic_book) { navigator.push(Route.About) }
    }
}

/** Current state of every permission the app uses, re-read whenever the screen becomes visible again. */
@Composable
private fun PermissionsCard() {
    val context = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) tick++ }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    Disclosure(stringResource(R.string.profile_permissions), icon = R.drawable.ic_profile) {
        val rows = remember(tick) { permissionRows(context) }
        rows.forEach { (label, ok) ->
            MetricRow(stringResource(label), stringResource(if (ok) R.string.perm_granted else R.string.perm_not_granted))
        }
        Muted(stringResource(R.string.perm_hint))
        TextButton(onClick = { context.openAppSettings() }) { Text(stringResource(R.string.action_app_settings)) }
    }
}

private fun permissionRows(context: android.content.Context): List<Pair<Int, Boolean>> {
    return listOf(
        R.string.perm_nearby to PolarHeartRateSensor.PERMISSIONS.all { context.granted(it) },
        R.string.perm_location to context.granted(Manifest.permission.ACCESS_FINE_LOCATION),
        R.string.perm_notifications to context.granted(Manifest.permission.POST_NOTIFICATIONS),
    )
}

/** Find, remember and forget the chest strap; shows connection details and recent events (spec 5.1). */
@Composable
fun SensorScreen() {
    val vm: SensorViewModel = viewModel()
    val context = LocalContext.current
    val status by vm.status.collectAsStateWithLifecycle()
    val found by vm.found.collectAsStateWithLifecycle()
    val scanning by vm.scanning.collectAsStateWithLifecycle()
    val scanError by vm.scanError.collectAsStateWithLifecycle()
    val log by vm.log.collectAsStateWithLifecycle()
    var denied by rememberSaveable { mutableStateOf(false) }

    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        vm.refresh()
        denied = result.values.any { !it }
        if (!denied) vm.scan()
    }
    val enableBluetooth = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { vm.refresh() }
    LaunchedEffect(Unit) { vm.refresh() }

    fun startScan() {
        if (PolarHeartRateSensor.PERMISSIONS.all { context.granted(it) }) vm.scan() else permissions.launch(PolarHeartRateSensor.PERMISSIONS)
    }

    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionCard(null) {
            status.device?.name?.let { Text(it, style = MaterialTheme.typography.headlineSmall) }
            val battery = status.batteryPercent?.let { stringResource(R.string.sensor_battery, it) }
            SignalLabel(status.signal, stringResource(status.statusText()), battery, prominent = true)
            if (status.connection != SensorConnection.STREAMING) Muted(stringResource(explanationOf(status.connection)))
            else if (status.contact == false) Text(stringResource(R.string.ux_contact_help), style = MaterialTheme.typography.bodyMedium)
            if (status.recoveryAction == "REMOVE_PAIRING_AND_PAIR_AGAIN" || status.recoveryAction == "RETRY_PAIRING") {
                Text(stringResource(R.string.sensor_pairing_hint), color = MaterialTheme.colorScheme.error)
            }
            when (status.connection) {
                SensorConnection.BLUETOOTH_OFF -> Button(onClick = {
                    if (context.granted(Manifest.permission.BLUETOOTH_CONNECT)) {
                        enableBluetooth.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
                    }
                }) { Text(stringResource(R.string.action_enable_bluetooth)) }
                SensorConnection.NO_PERMISSION -> Button(onClick = { permissions.launch(PolarHeartRateSensor.PERMISSIONS) }) {
                    Text(stringResource(R.string.action_grant))
                }
                else -> Unit
            }
            if (denied) {
                Text(stringResource(R.string.sensor_permission_denied), color = MaterialTheme.colorScheme.error)
                TextButton(onClick = { context.openAppSettings() }) { Text(stringResource(R.string.action_app_settings)) }
            }
            scanError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }

        Disclosure(stringResource(R.string.ux_sensor_help), icon = R.drawable.ic_book) {
            Text(stringResource(R.string.ux_guide_strap_body), style = MaterialTheme.typography.bodyMedium)
        }

        androidx.compose.runtime.key(status.device?.id) {
            Disclosure(stringResource(R.string.sensor_search), initiallyExpanded = status.device == null) {
                Muted(stringResource(R.string.sensor_search_hint))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = ::startScan, enabled = !scanning) {
                        Text(stringResource(if (scanning) R.string.sensor_searching else R.string.action_search))
                    }
                    if (scanning) OutlinedButton(onClick = vm::stopScan) { Text(stringResource(R.string.action_cancel)) }
                }
                found.forEach { f ->
                    HorizontalDivider()
                    Column(
                        Modifier.fillMaxWidth().clickable(role = Role.Button) { vm.remember(f) }.padding(vertical = 8.dp),
                    ) {
                        Text(f.name, style = MaterialTheme.typography.titleSmall)
                        Muted(stringResource(R.string.sensor_found_line, f.id, f.rssi))
                    }
                }
                if (!scanning && found.isEmpty()) Muted(stringResource(R.string.sensor_none_found))
            }
        }

        if (status.device != null) Disclosure(stringResource(R.string.ux_sensor_details)) {
            Text(sensorSummary(status), style = MaterialTheme.typography.bodyMedium)
            status.device?.let { MetricRow(stringResource(R.string.sensor_id), it.id) }
            status.firmware?.let { MetricRow(stringResource(R.string.sensor_firmware), it) }
            status.lastDisconnectReason?.let {
                MetricRow(stringResource(R.string.sensor_last_disconnect), it, status.recoveryAction?.let { a -> stringResource(R.string.sensor_recovery, a) })
            }
            OutlinedButton(onClick = vm::forget) { Text(stringResource(R.string.action_forget_sensor), color = MaterialTheme.colorScheme.error) }
        }
        Disclosure(stringResource(R.string.sensor_log)) {
            if (log.isEmpty()) Muted("–")
            log.asReversed().forEach { Muted("${Format.time(it.utcMs)}  ${it.message}") }
        }
    }
}

private fun explanationOf(c: SensorConnection): Int = when (c) {
    SensorConnection.NOT_SET_UP -> R.string.sensor_explain_not_set_up
    SensorConnection.NO_PERMISSION -> R.string.sensor_explain_no_permission
    SensorConnection.BLUETOOTH_OFF -> R.string.sensor_explain_bt_off
    SensorConnection.IDLE -> R.string.sensor_explain_idle
    SensorConnection.CONNECTING -> R.string.sensor_explain_connecting
    SensorConnection.CONNECTED -> R.string.sensor_explain_connected
    SensorConnection.STREAMING -> R.string.sensor_explain_streaming
    SensorConnection.RECONNECTING -> R.string.sensor_explain_reconnecting
}
