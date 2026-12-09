package malteish.athlete

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dagger.hilt.android.AndroidEntryPoint
import malteish.athlete.ui.StatusScreen
import malteish.athlete.ui.StatusViewModel

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(colorScheme = AthleteDarkColors) {
                val viewModel: StatusViewModel = viewModel()
                val state by viewModel.state.collectAsStateWithLifecycle()
                StatusScreen(state)
            }
        }
    }
}

/** Dark by default. Colours are placeholders until the visual design is settled. */
private val AthleteDarkColors = darkColorScheme(
    background = Color(0xFF0B0C0E),
    surface = Color(0xFF15171A),
    onBackground = Color(0xFFF2F3F5),
    onSurface = Color(0xFFF2F3F5),
    onSurfaceVariant = Color(0xFFA6ABB3),
    primary = Color(0xFFF2F3F5),
    onPrimary = Color(0xFF0B0C0E),
)
