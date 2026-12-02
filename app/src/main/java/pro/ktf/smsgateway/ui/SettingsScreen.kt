package pro.ktf.smsgateway.ui

import android.widget.Toast
import androidx.activity.compose.BackHandler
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
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import pro.ktf.smsgateway.R
import pro.ktf.smsgateway.di.AppContainer
import pro.ktf.smsgateway.service.SimCard
import pro.ktf.smsgateway.ui.SettingsForm.Field
import pro.ktf.smsgateway.util.SmsEncoding

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(container: AppContainer, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val saved by container.settings.state.collectAsStateWithLifecycle()
    var form by remember { mutableStateOf<SettingsForm?>(null) }
    var errors by remember { mutableStateOf(emptyMap<Field, String>()) }
    var confirmDiscard by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { form = SettingsForm.from(container.settings.current()) }

    val dirty = form != null && form != SettingsForm.from(saved)
    val back = { if (dirty) confirmDiscard = true else onBack() }
    BackHandler(onBack = back)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings)) },
                navigationIcon = { TextButton(onClick = back) { Text("←") } },
                actions = {
                    TextButton(
                        enabled = dirty,
                        onClick = {
                            val current = form ?: return@TextButton
                            errors = current.validate()
                            if (errors.isNotEmpty()) {
                                Toast.makeText(context, R.string.settings_invalid, Toast.LENGTH_SHORT).show()
                                return@TextButton
                            }
                            scope.launch {
                                container.webhookConfig.setUrl(current.webhookUrlOrNull)
                                container.settings.update { current.applyTo(it) }
                                Toast.makeText(context, R.string.settings_saved, Toast.LENGTH_SHORT).show()
                            }
                        },
                    ) { Text(stringResource(R.string.action_save)) }
                },
            )
        },
    ) { padding ->
        val current = form
        if (current == null) {
            CircularProgressIndicator(Modifier.padding(padding).padding(32.dp))
            return@Scaffold
        }
        val update: (SettingsForm) -> Unit = { form = it }
        Column(
            Modifier.padding(padding).padding(horizontal = 16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ServerSection(current, errors, update)
            SendingSection(container, current, errors, update)
            OptOutSection(container, current, errors, update)
            WebhookSection(container, current, saved.webhookUrl, errors, update)
        }
    }

    if (confirmDiscard) {
        ConfirmDialog(
            stringResource(R.string.discard_title), stringResource(R.string.discard_text), stringResource(R.string.action_discard),
            onConfirm = onBack,
            onDismiss = { confirmDiscard = false },
        )
    }
}

@Composable
private fun ServerSection(form: SettingsForm, errors: Map<Field, String>, update: (SettingsForm) -> Unit) {
    SectionCard(stringResource(R.string.section_server)) {
        NumberField(stringResource(R.string.setting_port), form.port, errors[Field.PORT], stringResource(R.string.setting_port_hint)) { update(form.copy(port = it)) }
        SwitchRow(stringResource(R.string.setting_expose_docs), stringResource(R.string.setting_expose_docs_hint), form.exposeDocs) { update(form.copy(exposeDocs = it)) }
    }
}

@Composable
private fun SendingSection(container: AppContainer, form: SettingsForm, errors: Map<Field, String>, update: (SettingsForm) -> Unit) {
    var cards by remember { mutableStateOf(emptyList<SimCard>()) }
    LaunchedEffect(Unit) { cards = withContext(Dispatchers.IO) { container.simInfo.cards() } }

    SectionCard(stringResource(R.string.section_sending)) {
        NumberField(stringResource(R.string.setting_delay), form.sendDelaySeconds, errors[Field.SEND_DELAY], stringResource(R.string.setting_delay_hint), decimal = true) {
            update(form.copy(sendDelaySeconds = it))
        }
        NumberField(stringResource(R.string.setting_mms_max), form.mmsMaxKb, errors[Field.MMS_MAX], stringResource(R.string.setting_mms_max_hint)) { update(form.copy(mmsMaxKb = it)) }
        NumberField(stringResource(R.string.setting_queue_capacity), form.queueCapacity, errors[Field.QUEUE_CAPACITY], null) { update(form.copy(queueCapacity = it)) }

        Text(stringResource(R.string.setting_sim), style = MaterialTheme.typography.labelLarge)
        RadioRow(stringResource(R.string.setting_sim_default), form.subscriptionId == -1) { update(form.copy(subscriptionId = -1)) }
        cards.forEach { card ->
            RadioRow(stringResource(R.string.sim_line, card.carrier, card.slot), form.subscriptionId == card.subscriptionId) {
                update(form.copy(subscriptionId = card.subscriptionId))
            }
        }
        if (form.subscriptionId != -1 && cards.none { it.subscriptionId == form.subscriptionId }) {
            Text(stringResource(R.string.setting_sim_missing), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }

        SwitchRow(stringResource(R.string.setting_allow_ignore), stringResource(R.string.setting_allow_ignore_hint), form.allowIgnoreOptOut) {
            update(form.copy(allowIgnoreOptOut = it))
        }
    }
}

@Composable
private fun OptOutSection(container: AppContainer, form: SettingsForm, errors: Map<Field, String>, update: (SettingsForm) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val count by remember { container.database.optOutDao().observeOptedOutCount() }.collectAsStateWithLifecycle(0)
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    val csv = container.optOutsCsv()
                    checkNotNull(context.contentResolver.openOutputStream(uri)).use { it.write(csv.toByteArray()) }
                }.isSuccess
            }
            Toast.makeText(context, if (ok) R.string.export_done else R.string.export_failed, Toast.LENGTH_SHORT).show()
        }
    }

    SectionCard(stringResource(R.string.section_optout)) {
        TextSetting(stringResource(R.string.setting_stop_keywords), form.stopKeywords, errors[Field.STOP_KEYWORDS], stringResource(R.string.setting_keywords_hint)) {
            update(form.copy(stopKeywords = it))
        }
        TextSetting(stringResource(R.string.setting_start_keywords), form.startKeywords, errors[Field.START_KEYWORDS], stringResource(R.string.setting_keywords_hint)) {
            update(form.copy(startKeywords = it))
        }
        ConfirmationSetting(
            stringResource(R.string.label_stop_confirmation), form.stopConfirmationEnabled, form.stopConfirmationText, errors[Field.STOP_TEXT],
            onEnabled = { update(form.copy(stopConfirmationEnabled = it)) },
            onText = { update(form.copy(stopConfirmationText = it)) },
        )
        ConfirmationSetting(
            stringResource(R.string.label_start_confirmation), form.startConfirmationEnabled, form.startConfirmationText, errors[Field.START_TEXT],
            onEnabled = { update(form.copy(startConfirmationEnabled = it)) },
            onText = { update(form.copy(startConfirmationText = it)) },
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.optout_count, count), Modifier.weight(1f))
            TextButton(onClick = { export.launch("opt-outs.csv") }) { Text(stringResource(R.string.action_export_csv)) }
        }
    }
}

@Composable
private fun ConfirmationSetting(
    title: String,
    enabled: Boolean,
    text: String,
    error: String?,
    onEnabled: (Boolean) -> Unit,
    onText: (String) -> Unit,
) {
    SwitchRow(title, null, enabled, onEnabled)
    if (!enabled) return
    val length = SmsEncoding.measure(text)
    val counter = if (length.encoding == SmsEncoding.GSM7) {
        stringResource(R.string.sms_counter_gsm, length.units)
    } else {
        stringResource(R.string.sms_counter_unicode)
    }
    OutlinedTextField(
        value = text,
        onValueChange = onText,
        modifier = Modifier.fillMaxWidth(),
        isError = error != null || length.encoding != SmsEncoding.GSM7 || length.segments > 1,
        supportingText = { Text(error ?: counter) },
        minLines = 2,
    )
}

@Composable
private fun WebhookSection(container: AppContainer, form: SettingsForm, savedUrl: String?, errors: Map<Field, String>, update: (SettingsForm) -> Unit) {
    val scope = rememberCoroutineScope()
    var secret by remember { mutableStateOf<String?>(null) }
    var showSecret by remember { mutableStateOf(false) }
    var confirmSecret by remember { mutableStateOf(false) }
    var pingResult by remember { mutableStateOf<String?>(null) }
    val testing = stringResource(R.string.webhook_testing)
    // The secret is created when a URL is first saved: read it again after each save.
    LaunchedEffect(savedUrl) { secret = container.webhookConfig.secret() }

    SectionCard(stringResource(R.string.webhook)) {
        TextSetting(
            stringResource(R.string.setting_webhook_url), form.webhookUrl, errors[Field.WEBHOOK_URL],
            if (form.webhookInsecure) stringResource(R.string.setting_webhook_http_warning) else stringResource(R.string.setting_webhook_hint),
            keyboard = KeyboardType.Uri,
        ) { update(form.copy(webhookUrl = it)) }

        secret?.let { value ->
            val label = stringResource(R.string.webhook_secret)
            ValueRow(label, if (showSecret) value else Format.maskedKey(value)) {
                TextButton(onClick = { showSecret = !showSecret }) { Text(stringResource(if (showSecret) R.string.action_hide else R.string.action_show)) }
                CopyButton(label, value)
                TextButton(onClick = { confirmSecret = true }) { Text(stringResource(R.string.action_regenerate)) }
            }
        }

        Text(stringResource(R.string.setting_webhook_events), style = MaterialTheme.typography.labelLarge)
        CheckRow(stringResource(R.string.setting_webhook_optout_events), form.webhookOptOutEvents) { update(form.copy(webhookOptOutEvents = it)) }
        CheckRow(stringResource(R.string.setting_webhook_message_events), form.webhookMessageEvents) { update(form.copy(webhookMessageEvents = it)) }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                pingResult ?: stringResource(if (savedUrl == form.webhookUrlOrNull) R.string.webhook_test_hint else R.string.webhook_save_first),
                Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall,
            )
            TextButton(
                enabled = savedUrl != null && savedUrl == form.webhookUrlOrNull,
                onClick = {
                    pingResult = testing
                    scope.launch { pingResult = container.pingWebhook() }
                },
            ) { Text(stringResource(R.string.action_test)) }
        }
    }

    if (confirmSecret) {
        ConfirmDialog(
            stringResource(R.string.regenerate_secret_title), stringResource(R.string.regenerate_secret_text), stringResource(R.string.action_regenerate),
            onConfirm = { scope.launch { secret = container.webhookConfig.regenerateSecret() } },
            onDismiss = { confirmSecret = false },
        )
    }
}

@Composable
private fun NumberField(label: String, value: String, error: String?, hint: String?, decimal: Boolean = false, onChange: (String) -> Unit) =
    TextSetting(label, value, error, hint, if (decimal) KeyboardType.Decimal else KeyboardType.Number, onChange)

@Composable
private fun TextSetting(
    label: String,
    value: String,
    error: String?,
    hint: String?,
    keyboard: KeyboardType = KeyboardType.Text,
    onChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        isError = error != null,
        supportingText = (error ?: hint)?.let { { Text(it) } },
        keyboardOptions = KeyboardOptions(keyboardType = keyboard),
    )
}

@Composable
private fun SwitchRow(title: String, hint: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title)
            hint?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun CheckRow(title: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = checked, onCheckedChange = onChange)
        Text(title)
    }
}

@Composable
private fun RadioRow(title: String, selected: Boolean, onSelect: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected, onClick = onSelect)
        Text(title)
    }
}
