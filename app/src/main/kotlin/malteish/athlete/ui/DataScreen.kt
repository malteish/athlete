package malteish.athlete.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.FileNotFoundException
import java.io.IOException
import java.time.ZoneId
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import malteish.athlete.R
import malteish.athlete.backup.BackupException
import malteish.athlete.backup.BackupFailure
import malteish.athlete.backup.BackupManager
import malteish.athlete.backup.RestorePreview
import malteish.athlete.morning.BlindNoteWriter
import malteish.athlete.morning.HrvBlindMode
import malteish.athlete.morning.MorningEngine
import malteish.athlete.morning.hidesValues
import malteish.athlete.recording.MorningGate
import malteish.athlete.recording.RecordingEngine

/** Steps of a restore as the screen shows them. */
sealed interface RestoreUi {
    data object Idle : RestoreUi
    data class AskPassphrase(val uri: Uri, val wrongBefore: Boolean) : RestoreUi
    data object Checking : RestoreUi
    data class Preview(val preview: RestorePreview, val passphrase: String?) : RestoreUi
    data object Staging : RestoreUi
    data object Ready : RestoreUi
    data class Failed(val message: Int, val detail: String?) : RestoreUi
}

@HiltViewModel
class DataViewModel @Inject constructor(
    private val backups: BackupManager,
    private val engine: RecordingEngine,
    private val morningGate: MorningGate,
    morning: MorningEngine,
    private val blindMode: HrvBlindMode,
    private val blindWriter: BlindNoteWriter,
) : ViewModel() {
    val status = backups.status

    /** A running morning measurement blocks backup and restore like a recording session. */
    val morningLive = morning.live
    // A restore staged earlier still waits for the restart; recording is blocked until then, so offer it again.
    // A restore the last restart could not switch in was undone; say so once.
    private val _restore = MutableStateFlow<RestoreUi>(
        when {
            backups.restoreReady() -> RestoreUi.Ready
            backups.takeSwitchFailure() -> RestoreUi.Failed(R.string.restore_error_switch, null)
            else -> RestoreUi.Idle
        },
    )
    val restore: StateFlow<RestoreUi> = _restore.asStateFlow()
    private val _lastRun = MutableStateFlow<BackupFailure?>(null)

    /** Result of the last manual run in this screen; null after success or before any run. */
    val lastRun: StateFlow<BackupFailure?> = _lastRun.asStateFlow()

    fun now(): Long = engine.clock.nowUtcMs()
    fun recording(): Boolean = engine.live.value.sessionId != null || morningGate.running
    fun refresh() = backups.refresh()

    fun setFolder(uri: Uri) = runCatching { backups.setFolder(uri) }
    fun setDaily(on: Boolean) = backups.setDaily(on)
    fun setPassphrase(p: String?) = backups.setPassphrase(p?.toCharArray())

    private val _blindBlocked = MutableStateFlow(false)

    /** The last manual backup was not written because a note could not be stored first (blind mode). */
    val blindBlocked: StateFlow<Boolean> = _blindBlocked.asStateFlow()

    /**
     * A manual backup the user can read (not encrypted) shows the morning values, so while they are hidden the notes
     * written so far are locked in as blind notes first (a new blind period starts, spec 3.11). Encrypted and the
     * daily automatic backups leave the blind period alone.
     */
    fun backupNow() {
        viewModelScope.launch {
            _blindBlocked.value = false
            if (!status.value.encrypted && blindMode.current().hidesValues && blindWriter.freezeBeforeExport().isFailure) {
                _blindBlocked.value = true
                return@launch
            }
            _lastRun.value = backups.backupNow()
        }
    }

    fun pickedBackup(uri: Uri) {
        viewModelScope.launch {
            val encrypted = runCatching { backups.isEncrypted(uri) }.getOrElse {
                _restore.value = failed(it)
                return@launch
            }
            if (encrypted) _restore.value = RestoreUi.AskPassphrase(uri, wrongBefore = false) else inspect(uri, null)
        }
    }

    fun inspect(uri: Uri, passphrase: String?) {
        _restore.value = RestoreUi.Checking
        viewModelScope.launch {
            _restore.value = try {
                RestoreUi.Preview(backups.inspect(uri, passphrase?.toCharArray()), passphrase)
            } catch (e: BackupException) {
                if (e.kind == BackupException.Kind.WRONG_PASSPHRASE) RestoreUi.AskPassphrase(uri, wrongBefore = true) else failed(e)
            } catch (e: Exception) {
                failed(e)
            }
        }
    }

    fun confirm(p: RestoreUi.Preview) {
        if (recording()) {
            _restore.value = RestoreUi.Failed(R.string.restore_error_recording, null)
            return
        }
        _restore.value = RestoreUi.Staging
        viewModelScope.launch {
            _restore.value = try {
                backups.stage(p.preview, p.passphrase?.toCharArray())
                RestoreUi.Ready
            } catch (e: Exception) {
                failed(e)
            }
        }
    }

    fun dismiss() {
        _restore.value = RestoreUi.Idle
    }

    fun restart() = backups.restartApp()

    private fun failed(e: Throwable): RestoreUi.Failed = RestoreUi.Failed(
        when {
            e is BackupException -> when (e.kind) {
                BackupException.Kind.NOT_A_BACKUP -> R.string.restore_error_not_backup
                BackupException.Kind.PASSPHRASE_REQUIRED, BackupException.Kind.WRONG_PASSPHRASE -> R.string.restore_error_passphrase
                BackupException.Kind.TRUNCATED -> R.string.restore_error_truncated
                BackupException.Kind.CORRUPT -> R.string.restore_error_corrupt
                BackupException.Kind.UNSUPPORTED_VERSION -> R.string.restore_error_version
                BackupException.Kind.LIMIT_EXCEEDED -> R.string.restore_error_limits
            }
            BackupManager.isNoSpace(e) -> R.string.restore_error_space
            e is SecurityException || e is FileNotFoundException -> R.string.restore_error_access
            e is IllegalStateException && e.message == "recording" -> R.string.restore_error_recording
            e is IOException -> R.string.restore_error_read
            else -> R.string.restore_error_other
        },
        e.message,
    )
}

fun backupFailureText(f: BackupFailure): Int = when (f) {
    BackupFailure.NO_FOLDER -> R.string.backup_fail_no_folder
    BackupFailure.ACCESS_LOST -> R.string.backup_fail_access
    BackupFailure.TARGET_FULL -> R.string.backup_fail_target_full
    BackupFailure.LOCAL_SPACE -> R.string.backup_fail_local_space
    BackupFailure.RECORDING -> R.string.backup_fail_recording
    BackupFailure.NO_PASSPHRASE -> R.string.backup_fail_passphrase
    BackupFailure.VERIFY_FAILED -> R.string.backup_fail_verify
    BackupFailure.WRITE_FAILED -> R.string.backup_fail_write
    BackupFailure.ALREADY_RUNNING -> R.string.backup_fail_already_running
}

/** Data and backup (spec 4, 6 "Profil"): last successful backup with its target, settings, restore. */
@Composable
fun DataScreen(app: AppViewModel) {
    val vm: DataViewModel = viewModel()
    val status by vm.status.collectAsStateWithLifecycle()
    val restore by vm.restore.collectAsStateWithLifecycle()
    val lastRun by vm.lastRun.collectAsStateWithLifecycle()
    val blindBlocked by vm.blindBlocked.collectAsStateWithLifecycle()
    val live by app.live.collectAsStateWithLifecycle()
    val morningLive by vm.morningLive.collectAsStateWithLifecycle()
    val busy = live.sessionId != null || morningLive.measurementId != null
    val locale = LocalConfiguration.current.locales[0]
    var askPassphrase by remember { mutableStateOf(false) }
    var folderError by remember { mutableStateOf(false) }

    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) vm.refresh() }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) folderError = vm.setFolder(uri).isFailure
    }
    val pickBackup = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) vm.pickedBackup(uri) }

    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionCard(stringResource(R.string.backup_title)) {
            val ok = status.lastSuccessUtcMs
            if (ok == null) {
                Text(stringResource(R.string.backup_never), style = MaterialTheme.typography.bodyLarge)
            } else {
                MetricRow(stringResource(R.string.backup_last_success), Format.dateTime(ok))
                MetricRow(stringResource(R.string.backup_target), listOfNotNull(status.folderName, status.lastSuccessFile).joinToString(" / "))
                status.lastSuccessBytes?.let { MetricRow(stringResource(R.string.backup_size), Format.bytes(it, locale)) }
            }
            val failure = status.lastFailure
            if (failure != null && (status.lastFailureUtcMs ?: 0) >= (ok ?: 0)) {
                Text(
                    stringResource(R.string.backup_last_failure, Format.dateTime(status.lastFailureUtcMs ?: 0), stringResource(backupFailureText(failure))),
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (status.folderUri != null && !status.accessOk) {
                Text(stringResource(R.string.backup_fail_access), color = MaterialTheme.colorScheme.error)
            }
            if (status.overdue(vm.now())) Text(stringResource(R.string.backup_overdue), color = MaterialTheme.colorScheme.error)
            Button(
                onClick = vm::backupNow,
                enabled = !status.running && status.folderUri != null && !busy,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(if (status.running) R.string.backup_running else R.string.action_backup_now)) }
            if (busy) Muted(stringResource(R.string.backup_fail_recording))
            if (lastRun == BackupFailure.ALREADY_RUNNING) Muted(stringResource(R.string.backup_fail_already_running))
            if (blindBlocked) Text(stringResource(R.string.blind_export_blocked), color = MaterialTheme.colorScheme.error)
            if (LocalHrvHidden.current && !status.encrypted) Muted(stringResource(R.string.blind_backup_hint))
            if (lastRun == null && !status.running && ok != null && (vm.now() - ok) < 60_000) Muted(stringResource(R.string.backup_done_checked))
        }

        SectionCard(stringResource(R.string.backup_settings)) {
            MetricRow(stringResource(R.string.backup_folder), status.folderName ?: stringResource(R.string.backup_folder_none))
            OutlinedButton(onClick = { pickFolder.launch(null) }) { Text(stringResource(R.string.action_choose_folder)) }
            if (folderError) Text(stringResource(R.string.backup_folder_error), color = MaterialTheme.colorScheme.error)
            Muted(stringResource(R.string.backup_folder_hint))
            SwitchRow(stringResource(R.string.backup_daily), status.daily, enabled = status.folderUri != null) { vm.setDaily(it) }
            SwitchRow(stringResource(R.string.backup_encrypt), status.encrypted) { on ->
                if (on) askPassphrase = true else vm.setPassphrase(null)
            }
            Muted(stringResource(R.string.backup_encrypt_hint))
            Muted(stringResource(R.string.backup_keep_hint, BackupManager.KEEP))
        }

        SectionCard(stringResource(R.string.restore_title)) {
            Muted(stringResource(R.string.restore_hint))
            OutlinedButton(onClick = { pickBackup.launch(arrayOf("*/*")) }, enabled = !busy && restore == RestoreUi.Idle) {
                Text(stringResource(R.string.action_choose_backup))
            }
            if (busy) Muted(stringResource(R.string.restore_error_recording))
        }
    }

    if (askPassphrase) {
        NewPassphraseDialog(onDismiss = { askPassphrase = false }) { p ->
            askPassphrase = false
            vm.setPassphrase(p)
        }
    }
    RestoreDialogs(restore, vm, locale)
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

@Composable
private fun PassphraseField(label: String, value: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value, onValueChange = onChange, label = { Text(label) }, singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun NewPassphraseDialog(onDismiss: () -> Unit, onSet: (String) -> Unit) {
    var a by remember { mutableStateOf("") }
    var b by remember { mutableStateOf("") }
    val ok = a.length >= MIN_PASSPHRASE && a == b
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.backup_passphrase_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.backup_passphrase_text, MIN_PASSPHRASE))
                PassphraseField(stringResource(R.string.backup_passphrase), a) { a = it }
                PassphraseField(stringResource(R.string.backup_passphrase_repeat), b) { b = it }
                if (b.isNotEmpty() && a != b) Text(stringResource(R.string.backup_passphrase_mismatch), color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = { TextButton(enabled = ok, onClick = { onSet(a) }) { Text(stringResource(R.string.action_save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

private const val MIN_PASSPHRASE = 8

@Composable
private fun RestoreDialogs(state: RestoreUi, vm: DataViewModel, locale: java.util.Locale) {
    when (state) {
        RestoreUi.Idle -> Unit
        is RestoreUi.AskPassphrase -> {
            var p by remember(state) { mutableStateOf("") }
            AlertDialog(
                onDismissRequest = vm::dismiss,
                title = { Text(stringResource(R.string.restore_passphrase_title)) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (state.wrongBefore) Text(stringResource(R.string.restore_error_passphrase), color = MaterialTheme.colorScheme.error)
                        PassphraseField(stringResource(R.string.backup_passphrase), p) { p = it }
                    }
                },
                confirmButton = { TextButton(enabled = p.isNotEmpty(), onClick = { vm.inspect(state.uri, p) }) { Text(stringResource(R.string.action_ok)) } },
                dismissButton = { TextButton(onClick = vm::dismiss) { Text(stringResource(R.string.action_cancel)) } },
            )
        }
        RestoreUi.Checking, RestoreUi.Staging -> AlertDialog(
            onDismissRequest = {},
            title = { Text(stringResource(if (state == RestoreUi.Checking) R.string.restore_checking else R.string.restore_staging)) },
            text = { Text(stringResource(R.string.restore_wait)) },
            confirmButton = {},
        )
        is RestoreUi.Preview -> {
            val p = state.preview
            val enough = p.freeBytes >= p.neededBytes
            AlertDialog(
                onDismissRequest = vm::dismiss,
                title = { Text(stringResource(R.string.restore_preview_title)) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        MetricRow(stringResource(R.string.restore_created), Format.dateTime(p.manifest.createdUtcMs, ZoneId.systemDefault()))
                        MetricRow(stringResource(R.string.restore_from_app), "${p.manifest.app.applicationId} ${p.manifest.app.versionName}")
                        MetricRow(stringResource(R.string.restore_schema), p.manifest.database.schemaVersion.toString())
                        MetricRow(stringResource(R.string.restore_sessions), p.sessions.toString())
                        MetricRow(stringResource(R.string.restore_needed), Format.bytes(p.neededBytes, locale))
                        MetricRow(stringResource(R.string.restore_free), Format.bytes(p.freeBytes, locale))
                        Text(
                            if (p.currentSessions > 0) stringResource(R.string.restore_replaces, p.currentSessions) else stringResource(R.string.restore_fresh),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        if (!enough) Text(stringResource(R.string.restore_error_space), color = MaterialTheme.colorScheme.error)
                    }
                },
                confirmButton = {
                    TextButton(enabled = enough, onClick = { vm.confirm(state) }) {
                        Text(stringResource(if (p.currentSessions > 0) R.string.action_restore_replace else R.string.action_restore))
                    }
                },
                dismissButton = { TextButton(onClick = vm::dismiss) { Text(stringResource(R.string.action_cancel)) } },
            )
        }
        RestoreUi.Ready -> AlertDialog(
            onDismissRequest = {},
            title = { Text(stringResource(R.string.restore_ready_title)) },
            text = { Text(stringResource(R.string.restore_ready_text)) },
            confirmButton = { TextButton(onClick = vm::restart) { Text(stringResource(R.string.action_restart)) } },
        )
        is RestoreUi.Failed -> AlertDialog(
            onDismissRequest = vm::dismiss,
            title = { Text(stringResource(R.string.restore_failed_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(state.message))
                    Muted(stringResource(R.string.restore_unchanged))
                    state.detail?.let { Muted(it) }
                }
            },
            confirmButton = { TextButton(onClick = vm::dismiss) { Text(stringResource(R.string.action_ok)) } },
        )
    }
}
