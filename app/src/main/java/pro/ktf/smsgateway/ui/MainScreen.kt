package pro.ktf.smsgateway.ui

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import pro.ktf.smsgateway.R
import pro.ktf.smsgateway.data.db.QueueStatus
import pro.ktf.smsgateway.di.AppContainer
import pro.ktf.smsgateway.messaging.MessageState
import pro.ktf.smsgateway.messaging.SmsNetworkState
import pro.ktf.smsgateway.security.TlsMaterial
import pro.ktf.smsgateway.service.GatewayService
import pro.ktf.smsgateway.service.SimStatus
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** One line of the message list: a queued item or a recently finished message. Never the text. */
private data class MessageRow(
    val id: String,
    val type: String,
    val phone: String,
    val status: String,
    val label: Format.Label?,
    val error: String?,
    val updatedAt: Long,
)

private val TIME = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault())

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(container: AppContainer, requirements: Requirements, onSettings: () -> Unit, onSetup: () -> Unit, onEvents: () -> Unit) {
    val server by container.serverState.collectAsStateWithLifecycle()
    var menu by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.app_name)) },
                actions = {
                    ServerBadge(running = server.running, error = server.error != null)
                    TextButton(onClick = onSettings) { Text(stringResource(R.string.settings)) }
                    Box {
                        TextButton(onClick = { menu = true }) { Text("⋮") }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            val context = LocalContext.current
                            DropdownMenuItem(
                                text = { Text(stringResource(if (server.running) R.string.server_stop else R.string.server_start)) },
                                onClick = {
                                    menu = false
                                    if (server.running) GatewayService.stop(context) else GatewayService.start(context)
                                },
                            )
                            DropdownMenuItem(text = { Text(stringResource(R.string.menu_setup)) }, onClick = { menu = false; onSetup() })
                            DropdownMenuItem(text = { Text(stringResource(R.string.menu_events)) }, onClick = { menu = false; onEvents() })
                        }
                    }
                },
            )
        },
    ) { padding ->
        val rows = rememberMessageRows(container)
        LazyColumn(
            Modifier.padding(padding).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (!requirements.allMet) item { RequirementsCard(requirements) }
            if (!server.running) item { ServerCard(server.error) }
            item { ConnectionCard(container) }
            item { SimCard(container) }
            item { ProgressCard(container) }
            if (rows.isEmpty()) {
                item { Text(stringResource(R.string.messages_none), style = MaterialTheme.typography.bodyMedium) }
            } else {
                item { Text(stringResource(R.string.messages_title), style = MaterialTheme.typography.titleMedium) }
                items(rows, key = { it.id }) { MessageLine(it) }
            }
            item { Box(Modifier.size(16.dp)) }
        }
    }
}

@Composable
private fun ServerBadge(running: Boolean, error: Boolean) {
    val (text, color) = when {
        running -> stringResource(R.string.status_running) to StatusColors.running
        error -> stringResource(R.string.status_error) to MaterialTheme.colorScheme.error
        else -> stringResource(R.string.status_stopped) to StatusColors.stopped
    }
    Text(text, color = color, style = MaterialTheme.typography.labelLarge)
}

@Composable
private fun RequirementsCard(requirements: Requirements) {
    SectionCard(stringResource(R.string.requirements_title)) {
        if (!requirements.permissionsGranted) Fix(stringResource(R.string.requirement_permissions), requirements::requestPermissions)
        if (!requirements.defaultSmsApp) Fix(stringResource(R.string.requirement_sms_role), requirements::requestSmsRole)
        if (!requirements.batteryUnrestricted) Fix(stringResource(R.string.requirement_battery), requirements::requestBattery)
    }
}

@Composable
private fun Fix(text: String, action: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("⚠ $text", Modifier.weight(1f), color = MaterialTheme.colorScheme.error)
        TextButton(onClick = action) { Text(stringResource(R.string.action_fix)) }
    }
}

@Composable
private fun ServerCard(error: String?) {
    val context = LocalContext.current
    SectionCard(stringResource(R.string.server_stopped_title)) {
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        Button(onClick = { GatewayService.start(context) }) { Text(stringResource(R.string.server_start)) }
    }
}

@Composable
private fun ConnectionCard(container: AppContainer) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val server by container.serverState.collectAsStateWithLifecycle()
    val settings by container.settings.state.collectAsStateWithLifecycle()
    val addresses by container.network.addresses.collectAsStateWithLifecycle()
    val apiKey by container.apiKeys.apiKey.collectAsStateWithLifecycle()
    val tls by container.tls.material.collectAsStateWithLifecycle()
    var showKey by remember { mutableStateOf(false) }
    var confirmKey by remember { mutableStateOf(false) }
    var confirmCert by remember { mutableStateOf(false) }
    var pingResult by remember { mutableStateOf<String?>(null) }
    val testing = stringResource(R.string.webhook_testing)

    SectionCard(stringResource(R.string.connection_title)) {
        val port = server.port ?: settings.port
        val urls = addresses.map { "https://$it:$port" }
        val apiUrlLabel = stringResource(R.string.api_url)
        if (urls.isEmpty()) {
            ValueRow(apiUrlLabel, stringResource(R.string.no_network))
        } else {
            urls.forEach { url ->
                ValueRow(apiUrlLabel, url) {
                    CopyButton(apiUrlLabel, url)
                    TextButton(
                        enabled = server.running && settings.exposeDocs,
                        onClick = { context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri())) },
                    ) { Text(stringResource(R.string.action_docs)) }
                }
            }
            Text(stringResource(R.string.dhcp_hint), style = MaterialTheme.typography.bodySmall)
        }

        apiKey?.let { key ->
            val label = stringResource(R.string.api_key)
            ValueRow(label, if (showKey) key else Format.maskedKey(key)) {
                TextButton(onClick = { showKey = !showKey }) { Text(stringResource(if (showKey) R.string.action_hide else R.string.action_show)) }
                CopyButton(label, key)
                TextButton(onClick = { confirmKey = true }) { Text(stringResource(R.string.action_regenerate)) }
            }
        }

        tls?.let { material ->
            val fingerprintLabel = stringResource(R.string.cert_fingerprint)
            ValueRow(fingerprintLabel, material.sha256Fingerprint) {
                CopyButton(fingerprintLabel, material.sha256Fingerprint)
                TextButton(onClick = { sharePem(context, material) }) { Text(stringResource(R.string.action_share_pem)) }
                TextButton(onClick = { confirmCert = true }) { Text(stringResource(R.string.action_regenerate)) }
            }
            val pinLabel = stringResource(R.string.cert_pin)
            ValueRow(pinLabel, material.spkiPin) { CopyButton(pinLabel, material.spkiPin) }
        }

        ValueRow(stringResource(R.string.webhook), settings.webhookUrl ?: stringResource(R.string.webhook_not_set)) {
            if (settings.webhookUrl != null) {
                TextButton(onClick = {
                    pingResult = testing
                    scope.launch { pingResult = container.pingWebhook() }
                }) { Text(stringResource(R.string.action_test)) }
            }
        }
        pingResult?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    }

    if (confirmKey) {
        ConfirmDialog(
            stringResource(R.string.regenerate_key_title), stringResource(R.string.regenerate_key_text), stringResource(R.string.action_regenerate),
            onConfirm = { scope.launch { container.apiKeys.regenerate() } },
            onDismiss = { confirmKey = false },
        )
    }
    if (confirmCert) {
        ConfirmDialog(
            stringResource(R.string.regenerate_cert_title), stringResource(R.string.regenerate_cert_text), stringResource(R.string.action_regenerate),
            onConfirm = { scope.launch { container.tls.regenerate() } },
            onDismiss = { confirmCert = false },
        )
    }
}

/** Shares `gateway.pem` (plus the fingerprint and pin as text) through the app's FileProvider. */
private fun sharePem(context: Context, material: TlsMaterial) {
    val file = File(File(context.cacheDir, "share").apply { mkdirs() }, "gateway.pem")
    file.writeText(material.toPem())
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.mms", file)
    val send = Intent(Intent.ACTION_SEND)
        .setType("application/x-pem-file")
        .putExtra(Intent.EXTRA_STREAM, uri)
        .putExtra(Intent.EXTRA_TEXT, "SHA-256 ${material.sha256Fingerprint}\nSPKI pin ${material.spkiPin}")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(send, context.getString(R.string.action_share_pem)))
}

@Composable
private fun SimCard(container: AppContainer) {
    val settings by container.settings.state.collectAsStateWithLifecycle()
    // Polled: signal and network type have no cheap callback that works without the location permission.
    val state by produceState(SimStatus(null, null, null) to SmsNetworkState.READY, settings.subscriptionId) {
        while (true) {
            value = withContext(Dispatchers.IO) {
                container.simInfo.status(settings.subscriptionId) to container.device.smsNetwork(settings.subscriptionId)
            }
            delay(10_000)
        }
    }
    val (sim, network) = state
    val text = when {
        sim.card == null -> stringResource(R.string.sim_none)
        network != SmsNetworkState.READY -> stringResource(R.string.sim_line, sim.card.carrier, sim.card.slot) + " · " + Format.errorCode(network.code)
        else -> listOfNotNull(
            stringResource(R.string.sim_line, sim.card.carrier, sim.card.slot),
            sim.networkType,
            Format.signalBars(sim.signalLevel).ifEmpty { null },
        ).joinToString(" · ")
    }
    SectionCard(stringResource(R.string.sim_title)) {
        Text(text, color = if (network == SmsNetworkState.READY && sim.card != null) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun ProgressCard(container: AppContainer) {
    val progress by container.queueProgress.state.collectAsStateWithLifecycle()
    SectionCard(stringResource(R.string.queue_title)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(contentAlignment = Alignment.Center) {
                CircularProgressIndicator(progress = { progress.fraction }, modifier = Modifier.size(88.dp), strokeWidth = 8.dp)
                Text("${progress.done}/${progress.total}", style = MaterialTheme.typography.titleMedium)
            }
            Box(Modifier.width(16.dp))
            Column {
                if (progress.pending == 0) Text(stringResource(R.string.queue_empty), style = MaterialTheme.typography.titleMedium)
                else Text(stringResource(R.string.queue_pending, progress.pending), style = MaterialTheme.typography.titleMedium)
                if (progress.done > 0) {
                    Text(
                        stringResource(if (progress.pending == 0) R.string.queue_last_batch else R.string.queue_batch, progress.done - progress.failed, progress.failed),
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (progress.failed > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/** Queued and sending messages (Room), then the 100 most recently finished ones (memory). */
@Composable
private fun rememberMessageRows(container: AppContainer): List<MessageRow> {
    val queued by remember { container.database.queueDao().observeAll() }.collectAsStateWithLifecycle(emptyList())
    val revision by container.statusCache.revision.collectAsStateWithLifecycle()
    val finished = remember(revision) { container.statusCache.recent(100) }
    return remember(queued, finished) {
        val pending = queued.map {
            MessageRow(
                id = it.id,
                type = it.type,
                phone = it.phone,
                status = if (it.status == QueueStatus.SENDING) MessageState.SENDING else MessageState.QUEUED,
                label = Format.systemLabel(it.reference),
                error = null,
                updatedAt = it.updatedAt,
            )
        }
        val pendingIds = pending.mapTo(HashSet()) { it.id }
        pending + finished.filter { it.id !in pendingIds }.map {
            MessageRow(it.id, it.type, it.to, it.status, Format.systemLabel(it.reference), it.error?.code, it.updatedAt)
        }
    }
}

@Composable
private fun MessageLine(row: MessageRow) {
    val (icon, statusText) = when (row.status) {
        MessageState.QUEUED -> "⏳" to stringResource(R.string.state_queued)
        MessageState.SENDING -> "⟳" to stringResource(R.string.state_sending)
        MessageState.SENT -> "✓" to stringResource(R.string.state_sent)
        MessageState.DELIVERED -> "✓✓" to stringResource(R.string.state_delivered)
        else -> "✗" to (row.error?.let(Format::errorCode) ?: stringResource(R.string.state_failed))
    }
    val label = when (row.label) {
        Format.Label.STOP_CONFIRMATION -> stringResource(R.string.label_stop_confirmation)
        Format.Label.START_CONFIRMATION -> stringResource(R.string.label_start_confirmation)
        null -> null
    }
    val finished = row.status != MessageState.QUEUED && row.status != MessageState.SENDING
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(icon, Modifier.width(32.dp), color = if (row.status == MessageState.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
            Text(row.type.uppercase(), Modifier.width(44.dp), style = MaterialTheme.typography.labelMedium)
            // The number keeps its width on one line; a long status is ellipsized instead.
            Text(Format.maskedPhone(row.phone), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium, maxLines = 1, softWrap = false)
            Text(
                listOfNotNull(label, statusText, if (finished) TIME.format(Instant.ofEpochMilli(row.updatedAt)) else null).joinToString(" "),
                Modifier.weight(1f).padding(start = 8.dp),
                textAlign = TextAlign.End,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall,
                color = if (row.status == MessageState.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        HorizontalDivider(Modifier.fillMaxWidth().padding(top = 4.dp))
    }
}
