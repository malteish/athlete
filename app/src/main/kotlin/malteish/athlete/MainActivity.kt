package malteish.athlete

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import android.graphics.Color
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.viewmodel.compose.viewModel
import dagger.Lazy
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import malteish.athlete.sensor.HeartRateSensor
import malteish.athlete.ui.AppRoot
import malteish.athlete.ui.AppViewModel
import malteish.athlete.ui.AthleteTheme
import malteish.athlete.ui.rememberNavigator

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject lateinit var sensor: Lazy<HeartRateSensor>

    private val athlete get() = application as AthleteApp

    /** Incremented when the recording notification asks to show the live screen. */
    private val openLive = mutableIntStateOf(0)

    /** Incremented when the morning-measurement notification asks to show the measuring screen. */
    private val openMorning = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The app is always dark, so the system bars need light icons regardless of the system theme.
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        if (savedInstanceState == null && intent?.action == ACTION_OPEN_LIVE) openLive.intValue++
        if (savedInstanceState == null && intent?.action == ACTION_OPEN_MORNING) openMorning.intValue++
        setContent {
            AthleteTheme {
                if (athlete.restoreBlocked) {
                    AlertDialog(
                        onDismissRequest = { finish() },
                        title = { Text(stringResource(R.string.restore_failed_title)) },
                        text = { Text(stringResource(R.string.restore_recovery_blocked)) },
                        confirmButton = {
                            TextButton(onClick = { if (athlete.retryRestore()) recreate() }) {
                                Text(stringResource(R.string.restore_recovery_retry))
                            }
                        },
                    )
                } else {
                    val app: AppViewModel = viewModel()
                    AppRoot(app, rememberNavigator(), openLive.intValue, openMorning.intValue)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == ACTION_OPEN_LIVE) openLive.intValue++
        if (intent.action == ACTION_OPEN_MORNING) openMorning.intValue++
    }

    override fun onStart() {
        super.onStart()
        if (!athlete.restoreBlocked) sensor.get().setUiVisible(true)
    }

    override fun onStop() {
        if (!athlete.restoreBlocked) sensor.get().setUiVisible(false)
        super.onStop()
    }

    companion object {
        const val ACTION_OPEN_LIVE = "malteish.athlete.action.OPEN_LIVE"
        const val ACTION_OPEN_MORNING = "malteish.athlete.action.OPEN_MORNING"
    }
}
