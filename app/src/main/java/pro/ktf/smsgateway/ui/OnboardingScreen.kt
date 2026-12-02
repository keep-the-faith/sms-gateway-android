package pro.ktf.smsgateway.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import pro.ktf.smsgateway.R

/** First launch (and "Setup" in the menu): permissions, default SMS app, battery exemption. */
@Composable
fun OnboardingScreen(requirements: Requirements, onFinish: () -> Unit) {
    Scaffold { padding ->
        Column(
            Modifier.padding(padding).padding(16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(stringResource(R.string.onboarding_title), style = MaterialTheme.typography.headlineSmall)
            Text(stringResource(R.string.onboarding_intro))
            Step(1, stringResource(R.string.step_permissions), stringResource(R.string.step_permissions_text), requirements.permissionsGranted, requirements::requestPermissions)
            Step(2, stringResource(R.string.step_sms_role), stringResource(R.string.step_sms_role_text), requirements.defaultSmsApp, requirements::requestSmsRole)
            Step(3, stringResource(R.string.step_battery), stringResource(R.string.step_battery_text), requirements.batteryUnrestricted, requirements::requestBattery)
            Text(stringResource(R.string.step_battery_samsung), style = MaterialTheme.typography.bodySmall)
            Button(onClick = onFinish, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(if (requirements.allMet) R.string.onboarding_start else R.string.onboarding_skip))
            }
        }
    }
}

@Composable
private fun Step(number: Int, title: String, text: String, done: Boolean, action: () -> Unit) {
    SectionCard("$number. $title") {
        Text(text, style = MaterialTheme.typography.bodyMedium)
        if (done) {
            Text("✓ " + stringResource(R.string.step_done), color = MaterialTheme.colorScheme.primary)
        } else {
            OutlinedButton(onClick = action) { Text(stringResource(R.string.step_do)) }
        }
    }
}
