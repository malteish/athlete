package malteish.athlete.ui.strength

import android.content.Context
import android.net.Uri
import android.util.Log
import android.widget.Toast
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.LocalDate
import java.time.LocalTime
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import malteish.athlete.R
import malteish.athlete.backup.RestoreSwitch
import malteish.athlete.strength.Catalogue
import malteish.athlete.strength.EffectiveSet
import malteish.athlete.strength.Exercise
import malteish.athlete.strength.SetFlags
import malteish.athlete.strength.SetValues
import malteish.athlete.strength.StrengthData
import malteish.athlete.strength.StrengthImport
import malteish.athlete.strength.StrengthRepository
import malteish.athlete.strength.Template
import malteish.athlete.strength.Workout
import malteish.athlete.strength.WorkoutState
import malteish.athlete.strength.errorReport

/** Outcome of an import as the data screen shows it. */
sealed interface ImportUi {
    data object Idle : ImportUi
    data object Working : ImportUi
    data class Done(val added: Int, val unchanged: Int) : ImportUi
    data class Rejected(val report: String, val count: Int) : ImportUi
    data class Failed(val message: String?) : ImportUi
}

@HiltViewModel
class StrengthViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val repository: StrengthRepository,
) : ViewModel() {
    val data: StateFlow<StrengthData?> = repository.data.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val showRir: StateFlow<Boolean> = repository.showRir

    private val _import = MutableStateFlow<ImportUi>(ImportUi.Idle)
    val import: StateFlow<ImportUi> = _import.asStateFlow()

    init {
        viewModelScope.launch { repository.loadSettings() }
    }

    fun now(): Long = repository.now()

    fun catalogue(data: StrengthData?): Catalogue = Catalogue(data?.exercises.orEmpty())

    fun active(data: StrengthData?): Workout? = data?.workouts?.firstOrNull { it.state == WorkoutState.ACTIVE }

    fun start(template: Template?, onStarted: (String) -> Unit) {
        // A staged restore replaces the database at the next start; a workout logged now would be lost (as for
        // recordings, RecordingEngine.start). An already active workout is still opened.
        if (active(data.value) == null && RestoreSwitch.pending(context.filesDir)) {
            Toast.makeText(context, R.string.restore_pending_blocks_recording, Toast.LENGTH_LONG).show()
            return
        }
        viewModelScope.launch { onStarted(repository.start(template)) }
    }

    fun createManual(date: LocalDate, time: LocalTime, minutes: Int, onCreated: (String) -> Unit) {
        viewModelScope.launch { onCreated(repository.createManual(date, time, minutes)) }
    }

    fun finish(id: String) = launch { repository.finish(id) }
    fun delete(id: String, onDone: () -> Unit) = viewModelScope.launch {
        repository.delete(id)
        onDone()
    }

    fun addExercise(workoutId: String, ref: String) = launch { repository.addExercise(workoutId, ref) }
    fun removeEmptyEntry(entryId: String) = launch { repository.removeEmptyEntry(entryId) }

    /** Workout entries with a set save in progress. Accessed on the ViewModel's main dispatcher. */
    private val confirming = mutableSetOf<String>()

    /** Confirms a set; [onSaved] gets its id once it is stored, so the screen can offer to take it back. */
    fun confirm(workoutId: String, entryId: String, values: SetValues, rir: Double?, flags: SetFlags, addedLater: Boolean, onSaved: (String) -> Unit) {
        viewModelScope.launch {
            if (!confirming.add(entryId)) return@launch
            val id = try {
                repository.confirmSet(workoutId, entryId, values, rir, flags, addedLater)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("StrengthViewModel", "Could not save set", e)
                Toast.makeText(context, R.string.strength_confirm_failed, Toast.LENGTH_LONG).show()
                return@launch
            } finally {
                confirming.remove(entryId)
            }
            onSaved(id)
        }
    }

    fun withdraw(workoutId: String, setId: String) = launch { repository.withdraw(workoutId, setId) }
    fun restore(workoutId: String, setId: String) = launch { repository.restore(workoutId, setId) }
    fun correct(workoutId: String, current: EffectiveSet, values: SetValues, rir: Double?, flags: SetFlags) =
        launch { repository.correctSet(workoutId, current, values, rir, flags) }
    fun changeExercise(workoutId: String, entryId: String, ref: String) = launch { repository.changeExercise(workoutId, entryId, ref) }
    fun revoke(correctionId: String) = launch { repository.revoke(correctionId) }
    fun setEntryNote(entryId: String, note: String) = launch { repository.setEntryNote(entryId, note) }
    fun setWorkoutNote(workoutId: String, note: String) = launch { repository.setWorkoutNote(workoutId, note) }
    fun setBodyWeight(workoutId: String, grams: Long?) = launch { repository.setBodyWeight(workoutId, grams) }
    fun setSuperset(workout: Workout, index: Int, linked: Boolean) = launch { repository.setSuperset(workout, index, linked) }

    fun newTemplate(name: String): Template = repository.newTemplate(name)
    fun saveTemplate(template: Template) = launch { repository.saveTemplate(template) }
    fun deleteTemplate(id: String) = launch { repository.deleteTemplate(id) }
    fun templateFromWorkout(workout: Workout, name: String, onSaved: (String) -> Unit) {
        viewModelScope.launch { onSaved(repository.templateFromWorkout(workout, name)) }
    }

    fun saveExercise(exercise: Exercise) = launch { repository.saveExercise(exercise) }
    fun createdNow(): Long = repository.newExerciseCreatedUtcMs()

    fun setShowRir(on: Boolean) = launch { repository.setShowRir(on) }

    // ------------------------------------------------------------ files

    fun exportJson(uri: Uri, onDone: (Boolean) -> Unit) = write(uri, onDone) { repository.exportJson() }
    fun exportCsv(uri: Uri, language: String, onDone: (Boolean) -> Unit) = write(uri, onDone) { repository.exportCsv(language) }

    private fun write(uri: Uri, onDone: (Boolean) -> Unit, content: suspend () -> String) {
        viewModelScope.launch {
            val ok = runCatching {
                val text = content()
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(text.toByteArray(Charsets.UTF_8)) }
                }
            }.isSuccess
            onDone(ok)
        }
    }

    fun importFrom(uri: Uri) {
        _import.value = ImportUi.Working
        viewModelScope.launch {
            _import.value = try {
                val text = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)!!.use { input ->
                        // Exchange files are small; refuse anything absurdly large instead of reading it into memory.
                        val bytes = input.readNBytes(MAX_IMPORT_BYTES + 1)
                        require(bytes.size <= MAX_IMPORT_BYTES) { "file larger than ${MAX_IMPORT_BYTES / 1_000_000} MB" }
                        bytes.toString(Charsets.UTF_8)
                    }
                }
                when (val r = repository.import(text)) {
                    is StrengthImport.Invalid -> ImportUi.Rejected(errorReport(r.errors), r.errors.size)
                    is StrengthImport.Ready -> ImportUi.Done(r.toAdd.exercises.size + r.toAdd.templates.size + r.toAdd.workouts.size, r.unchanged)
                }
            } catch (e: Exception) {
                ImportUi.Failed(e.message)
            }
        }
    }

    fun clearImport() {
        _import.value = ImportUi.Idle
    }

    private fun launch(block: suspend () -> Unit) {
        viewModelScope.launch { block() }
    }

    companion object {
        const val MAX_IMPORT_BYTES = 10_000_000
    }
}
