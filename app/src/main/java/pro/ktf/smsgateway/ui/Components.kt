package pro.ktf.smsgateway.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.role.RoleManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import pro.ktf.smsgateway.R

/** Runtime permissions the gateway needs (notifications only exist from Android 13). */
val GATEWAY_PERMISSIONS: Array<String> = buildList {
    add(Manifest.permission.SEND_SMS)
    add(Manifest.permission.RECEIVE_SMS)
    add(Manifest.permission.READ_SMS)
    add(Manifest.permission.RECEIVE_MMS)
    add(Manifest.permission.READ_PHONE_STATE)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
}.toTypedArray()

/** The 3 setup requirements, re-read when the app comes back to the foreground or a dialog closes. */
@Stable
class Requirements(private val context: Context, revisionState: MutableIntState, private val actions: Actions) {
    class Actions(val permissions: () -> Unit, val smsRole: () -> Unit, val battery: () -> Unit)

    /** Read by every getter, so that a bump recomposes the screens that use them. */
    internal var revision by revisionState

    val permissionsGranted: Boolean
        get() = revision.let { GATEWAY_PERMISSIONS.all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED } }
    val defaultSmsApp: Boolean
        get() = revision.let { context.getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_SMS) }
    val batteryUnrestricted: Boolean
        get() = revision.let { context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName) }
    val allMet: Boolean get() = permissionsGranted && defaultSmsApp && batteryUnrestricted

    fun requestPermissions() = actions.permissions()
    fun requestSmsRole() = actions.smsRole()
    fun requestBattery() = actions.battery()
}

@SuppressLint("BatteryLife") // Sideloaded dedicated gateway: the exemption is the documented setup.
@Composable
fun rememberRequirements(): Requirements {
    val context = LocalContext.current
    val revision = remember { mutableIntStateOf(0) }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { revision.intValue++ }
    val activityLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { revision.intValue++ }
    val requirements = remember(context) {
        Requirements(
            context,
            revision,
            Requirements.Actions(
                permissions = { permissionLauncher.launch(GATEWAY_PERMISSIONS) },
                smsRole = { activityLauncher.launch(context.getSystemService(RoleManager::class.java).createRequestRoleIntent(RoleManager.ROLE_SMS)) },
                battery = {
                    activityLauncher.launch(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, "package:${context.packageName}".toUri()))
                },
            ),
        )
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { revision.intValue++ }
    return requirements
}

@Composable
fun SectionCard(title: String, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Card(modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

/** Label, monospace value (selectable) and a row of buttons under it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ValueRow(label: String, value: String, buttons: @Composable () -> Unit = {}) {
    Column {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        SelectionContainer { Text(value, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) { buttons() }
    }
}

@Composable
fun CopyButton(label: String, value: String) {
    val context = LocalContext.current
    TextButton(onClick = { copy(context, label, value) }) { Text(stringResource(R.string.action_copy)) }
}

fun copy(context: Context, label: String, value: String) {
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(label, value))
    // Android 13+ shows its own confirmation.
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
        Toast.makeText(context, context.getString(R.string.copied, label), Toast.LENGTH_SHORT).show()
    }
}

@Composable
fun ConfirmDialog(title: String, text: String, confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = { TextButton(onClick = { onDismiss(); onConfirm() }) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}
