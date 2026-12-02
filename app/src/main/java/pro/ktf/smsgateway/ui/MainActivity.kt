package pro.ktf.smsgateway.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import pro.ktf.smsgateway.GatewayApp
import pro.ktf.smsgateway.data.settings.Settings
import pro.ktf.smsgateway.di.AppContainer
import pro.ktf.smsgateway.service.GatewayService

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as GatewayApp).container
        setContent { GatewayTheme { GatewayRoot(container) } }
    }
}

private enum class Screen { MAIN, SETUP, SETTINGS, EVENTS }

@Composable
private fun GatewayRoot(container: AppContainer) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Null until DataStore is read, so that the setup does not flash on every launch.
    val settings: Settings? by container.settings.flow.collectAsStateWithLifecycle(null)
    var screen by rememberSaveable { mutableStateOf(Screen.MAIN) }
    val requirements = rememberRequirements()
    LaunchedEffect(Unit) { container.initialize() } // API key and certificate, even before the server starts

    val loaded = settings ?: return
    BackHandler(enabled = screen == Screen.SETUP && loaded.onboardingDone) { screen = Screen.MAIN }
    if (!loaded.onboardingDone || screen == Screen.SETUP) {
        OnboardingScreen(requirements) {
            scope.launch { container.settings.update { it.copy(onboardingDone = true) } }
            GatewayService.start(context)
            screen = Screen.MAIN
        }
        return
    }
    when (screen) {
        Screen.SETTINGS -> SettingsScreen(container) { screen = Screen.MAIN }
        Screen.EVENTS -> EventLogScreen(container.events) { screen = Screen.MAIN }
        else -> MainScreen(
            container,
            requirements,
            onSettings = { screen = Screen.SETTINGS },
            onSetup = { screen = Screen.SETUP },
            onEvents = { screen = Screen.EVENTS },
        )
    }
}
