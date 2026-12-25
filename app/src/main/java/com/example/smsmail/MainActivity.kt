package com.example.smsmail

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.example.smsmail.data.LogEntry
import com.example.smsmail.data.LogStatus
import com.example.smsmail.data.MessageLog
import com.example.smsmail.data.QueueStore
import com.example.smsmail.data.Store
import com.example.smsmail.forward.ForwardScheduler
import com.example.smsmail.forward.Forwarder
import com.example.smsmail.sms.Capture
import com.example.smsmail.sms.MmsScanner
import com.example.smsmail.sms.SmsNotificationListener
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {

    private val smsPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { /* status refreshes via onResume tick */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                AppScreen(
                    onRequestSmsPermissions = {
                        smsPermissionLauncher.launch(
                            arrayOf(
                                Manifest.permission.RECEIVE_SMS,
                                Manifest.permission.READ_SMS,
                                Manifest.permission.RECEIVE_MMS,
                                Manifest.permission.RECEIVE_WAP_PUSH
                            )
                        )
                    }
                )
            }
        }
    }
}

private data class AppStatus(
    val smsGranted: Boolean,
    val notificationAccess: Boolean,
    val batteryUnrestricted: Boolean,
    val googleMessagesInstalled: Boolean
)

private fun readStatus(context: Context): AppStatus {
    fun granted(p: String) = context.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
    val sms = granted(Manifest.permission.RECEIVE_SMS) && granted(Manifest.permission.READ_SMS)
    val notifAccess = try {
        val enabled = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners") ?: ""
        val cn = ComponentName(context, SmsNotificationListener::class.java)
        enabled.split(':').any {
            val parsed = ComponentName.unflattenFromString(it.trim())
            parsed != null && parsed.packageName == cn.packageName && parsed.className == cn.className
        }
    } catch (e: Exception) {
        false
    }
    val battery = try {
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        pm.isIgnoringBatteryOptimizations(context.packageName)
    } catch (e: Exception) {
        false
    }
    val gm = try {
        context.packageManager.getPackageInfo(SmsNotificationListener.GOOGLE_MESSAGES_PKG, 0) != null
    } catch (e: Exception) {
        false
    }
    return AppStatus(sms, notifAccess, battery, gm)
}

@Composable
private fun AppScreen(onRequestSmsPermissions: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { Store(context) }

    var tick by remember { mutableIntStateOf(0) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) tick++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    // Periodic refresh so the log updates as emails are sent
    LaunchedEffect(Unit) {
        while (true) {
            delay(2000)
            tick++
        }
    }

    val status = remember(tick) { readStatus(context) }
    val log = remember { MessageLog(context) }
    val queue = remember { QueueStore(context) }
    val entries = remember(tick) { log.entries() }
    val pendingCount = remember(tick) { queue.size() }

    var enabled by remember { mutableStateOf(store.enabled) }
    var gmail by remember { mutableStateOf(store.gmailAddress) }
    var password by remember { mutableStateOf(store.appPassword) }
    var destination by remember { mutableStateOf(store.destination) }
    var showPassword by remember { mutableStateOf(false) }
    var savedMsg by remember { mutableStateOf<String?>(null) }
    var testMsg by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Simple SMS forwarder", style = MaterialTheme.typography.headlineSmall)
        Text(
            "Forwards incoming SMS, MMS and (best effort) RCS messages to your email. " +
                "Works alongside Google Messages; keep Google Messages as your default SMS app.",
            style = MaterialTheme.typography.bodySmall
        )

        // ---------- Status / permissions ----------
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Permissions & status", fontWeight = FontWeight.Bold)
                StatusRow("SMS & MMS permission", status.smsGranted)
                if (!status.smsGranted) {
                    Button(onClick = onRequestSmsPermissions) { Text("Grant SMS permission") }
                }
                StatusRow("Notification access (for RCS)", status.notificationAccess)
                if (!status.notificationAccess) {
                    OutlinedButton(onClick = {
                        try {
                            context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                        } catch (e: Exception) {
                        }
                    }) { Text("Open notification access settings") }
                    Text(
                        "Turn on “Simple SMS forwarder (RCS capture)”. RCS is text-only and depends on Google Messages notifications.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                StatusRow("Battery optimization disabled", status.batteryUnrestricted)
                if (!status.batteryUnrestricted) {
                    OutlinedButton(onClick = {
                        try {
                            context.startActivity(
                                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                                    .setData(Uri.parse("package:${context.packageName}"))
                            )
                        } catch (e: Exception) {
                            try {
                                context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                            } catch (e2: Exception) {
                            }
                        }
                    }) { Text("Disable battery optimization") }
                }
                if (!status.googleMessagesInstalled) {
                    Text(
                        "Google Messages was not found on this device. SMS/MMS forwarding still works with any SMS app; RCS capture needs Google Messages.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        }

        // ---------- Enable ----------
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Forwarding enabled", fontWeight = FontWeight.Bold)
                        Text(
                            if (enabled) "Only messages received from now on are forwarded."
                            else "Turn on to start forwarding new messages.",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    Switch(checked = enabled, onCheckedChange = { checked ->
                        if (checked) {
                            // Only messages received from now on are forwarded
                            store.forwardingSince = System.currentTimeMillis()
                        }
                        store.enabled = checked
                        enabled = checked
                        if (checked) {
                            ForwardScheduler.schedulePeriodic(context)
                            ForwardScheduler.scanNow(context)
                            ForwardScheduler.kick(context)
                        } else {
                            ForwardScheduler.schedulePeriodic(context)
                        }
                        tick++
                    })
                }
                if (store.forwardingSince > 0) {
                    Text(
                        "Forwarding messages received after ${Capture.formatTime(store.forwardingSince)}",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }

        // ---------- Email settings ----------
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Email settings", fontWeight = FontWeight.Bold)
                Text(
                    "Uses Gmail SMTP with a Google App Password (needs 2-Step Verification on the account). " +
                        "The password is stored encrypted on this device.",
                    style = MaterialTheme.typography.bodySmall
                )
                OutlinedTextField(
                    value = gmail,
                    onValueChange = { gmail = it.trim() },
                    label = { Text("Gmail address (sends the email)") },
                    placeholder = { Text("you@gmail.com") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("Gmail App Password (16 characters)") },
                    singleLine = true,
                    visualTransformation = if (showPassword) androidx.compose.ui.text.input.VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth()
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = showPassword, onCheckedChange = { showPassword = it })
                    Text("Show password", style = MaterialTheme.typography.bodySmall)
                }
                OutlinedTextField(
                    value = destination,
                    onValueChange = { destination = it.trim() },
                    label = { Text("Send forwarded messages to") },
                    placeholder = { Text("destination@example.com") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        val err = validate(gmail, password, destination)
                        if (err != null) {
                            savedMsg = err
                        } else {
                            store.gmailAddress = gmail.trim()
                            store.appPassword = password
                            store.destination = destination.trim()
                            password = store.appPassword // normalized (spaces removed)
                            savedMsg = "Settings saved."
                            if (store.enabled) ForwardScheduler.kick(context)
                        }
                        tick++
                    }) { Text("Save") }
                    OutlinedButton(
                        enabled = !testing,
                        onClick = {
                            val err = validate(gmail, password, destination)
                            if (err != null) {
                                testMsg = err
                            } else {
                                testing = true
                                testMsg = null
                                scope.launch {
                                    val result = withContext(Dispatchers.IO) {
                                        Forwarder.sendTestEmail(gmail, password, destination)
                                    }
                                    testMsg = if (result == null) "Test email sent. Check the destination inbox." else "Test failed: $result"
                                    testing = false
                                }
                            }
                        }
                    ) { Text(if (testing) "Sending…" else "Send test email") }
                }
                savedMsg?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                testMsg?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (it.startsWith("Test failed") || it.startsWith("Enter")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                    )
                }
                Text(
                    "Create an App Password at myaccount.google.com → Security → 2-Step Verification → App passwords.",
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }

        // ---------- Queue ----------
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Pending: $pendingCount", fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        scope.launch {
                            withContext(Dispatchers.IO) { Forwarder.retryPending(context) }
                            tick++
                        }
                    }) { Text("Retry now") }
                    OutlinedButton(onClick = {
                        scope.launch {
                            withContext(Dispatchers.IO) { MmsScanner.scan(context) }
                            tick++
                        }
                    }) { Text("Rescan MMS") }
                }
            }
        }

        // ---------- Log ----------
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Forwarding log", fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    TextButton(onClick = {
                        log.clear()
                        tick++
                    }) { Text("Clear") }
                }
                if (entries.isEmpty()) {
                    Text("No messages yet.", style = MaterialTheme.typography.bodySmall)
                } else {
                    entries.forEachIndexed { index, entry ->
                        if (index > 0) HorizontalDivider()
                        LogRow(entry)
                    }
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun StatusRow(label: String, ok: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(if (ok) "✓ " else "✗ ", fontWeight = FontWeight.Bold,
            color = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
        Text(label, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun LogRow(entry: LogEntry) {
    val statusColor = when (entry.status) {
        LogStatus.SENT -> MaterialTheme.colorScheme.primary
        LogStatus.FAILED -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.tertiary
    }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row {
            Text("[${entry.kind}] ${entry.sender}", fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            Text(entry.status.uppercase(Locale.US), color = statusColor, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }
        Text(Capture.formatTime(entry.timestamp), style = MaterialTheme.typography.bodySmall)
        if (entry.preview.isNotBlank()) Text(entry.preview, style = MaterialTheme.typography.bodySmall)
        if (entry.status == LogStatus.SENT && entry.recipient.isNotBlank()) {
            Text("Sent to ${entry.recipient}", style = MaterialTheme.typography.bodySmall)
        }
        if (!entry.error.isNullOrBlank()) {
            Text(
                (if (entry.status == LogStatus.FAILED) "Failed: " else "Last error: ") + entry.error +
                    if (entry.attempts > 0) " (attempt ${entry.attempts})" else "",
                style = MaterialTheme.typography.bodySmall,
                color = if (entry.status == LogStatus.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

private fun validate(gmail: String, password: String, destination: String): String? {
    val g = gmail.trim()
    val d = destination.trim()
    val p = password.replace("\\s".toRegex(), "")
    if (g.isEmpty() || !g.contains("@")) return "Enter the Gmail address to send from."
    if (p.isEmpty()) return "Enter the Gmail App Password."
    if (d.isEmpty() || !d.contains("@")) return "Enter the destination email address."
    return null
}
