package net.enet.probe

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings as SystemSettings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatterySaver
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import java.util.Locale

private val StatusIdle = Color(0xFF7C8794)
private val StatusPending = Color(0xFFE0A82E)
private val StatusConnected = Color(0xFF35C26B)
private val StatusError = Color(0xFFE05252)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val dark = isSystemInDarkTheme()
            MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    ProbeScreen()
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProbeScreen() {
    val context = LocalContext.current
    val stored = remember { Settings.load(context) }

    var server by remember { mutableStateOf(stored.server) }
    var token by remember { mutableStateOf(stored.token) }
    var tls by remember { mutableStateOf(stored.tls) }
    var jobs by remember { mutableStateOf(stored.jobs.toString()) }
    var timeout by remember { mutableStateOf(stored.timeoutSecs.toString()) }
    var keepAwake by remember { mutableStateOf(stored.keepAwake) }
    var ipMode by remember { mutableStateOf(stored.ipMode) }
    var autoStart by remember { mutableStateOf(Settings.autoStart(context)) }
    var tokenVisible by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    val state by ProbeStore.state.collectAsStateWithLifecycle()
    val log by ProbeStore.log.collectAsStateWithLifecycle()

    val notificationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (!granted) message = "Без уведомлений сервис работает незаметно"
    }
    val notificationsGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
        PackageManager.PERMISSION_GRANTED

    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(state.running, state.startedAt) {
        while (state.running) {
            now = System.currentTimeMillis()
            delay(1_000)
        }
    }
    val uptime = if (state.running && state.startedAt > 0) {
        (now - state.startedAt).coerceAtLeast(0) / 1000
    } else {
        0
    }

    fun start() {
        val cfg = ProbeConfig(
            server = server.trim(),
            token = token.trim(),
            tls = tls,
            jobs = jobs.toIntOrNull()?.coerceIn(1, 256) ?: 64,
            timeoutSecs = timeout.toIntOrNull()?.coerceIn(1, 120) ?: 10,
            keepAwake = keepAwake,
            ipMode = ipMode,
        )
        if (!cfg.valid) {
            message = "Укажите сервер как host:port, например 203.0.113.5:8080"
            return
        }
        Settings.save(context, cfg)
        Settings.setAutoStart(context, autoStart)
        if (!notificationsGranted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        try {
            ProbeService.start(context)
            message = null
        } catch (t: Throwable) {
            message = "Не удалось запустить сервис: ${t.message}"
        }
    }

    fun stop() {
        try {
            ProbeService.stop(context)
        } catch (t: Throwable) {
            message = "Не удалось остановить: ${t.message}"
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("ENET Probe", fontWeight = FontWeight.SemiBold)
                        Text(
                            "v${BuildConfig.VERSION_NAME} · Go core",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            StatusCard(state, uptime)

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                StatTile("Выполнено", state.done.toString(), Modifier.weight(1f))
                StatTile("Ошибок", state.failed.toString(), Modifier.weight(1f))
            }

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                StatTile("Принято", formatBytes(state.rxBytes), Modifier.weight(1f))
                StatTile("Отправлено", formatBytes(state.txBytes), Modifier.weight(1f))
            }

            Card(shape = RoundedCornerShape(16.dp)) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text("Подключение", style = MaterialTheme.typography.titleMedium)
                    OutlinedTextField(
                        value = server,
                        onValueChange = { server = it },
                        label = { Text("Сервер (host:port)") },
                        placeholder = { Text("203.0.113.5:8080") },
                        singleLine = true,
                        enabled = !state.running,
                        modifier = Modifier.fillMaxWidth(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    )
                    OutlinedTextField(
                        value = token,
                        onValueChange = { token = it },
                        label = { Text("Токен (необязательно)") },
                        singleLine = true,
                        enabled = !state.running,
                        visualTransformation = if (tokenVisible) {
                            VisualTransformation.None
                        } else {
                            PasswordVisualTransformation()
                        },
                        trailingIcon = {
                            TextButton(onClick = { tokenVisible = !tokenVisible }) {
                                Text(if (tokenVisible) "Скрыть" else "Показать", fontSize = 11.sp)
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedTextField(
                            value = jobs,
                            onValueChange = { jobs = it.filter(Char::isDigit).take(3) },
                            label = { Text("Параллельно") },
                            singleLine = true,
                            enabled = !state.running,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedTextField(
                            value = timeout,
                            onValueChange = { timeout = it.filter(Char::isDigit).take(3) },
                            label = { Text("Таймаут, с") },
                            singleLine = true,
                            enabled = !state.running,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f),
                        )
                    }
                    SwitchRow(
                        title = "wss:// (TLS)",
                        subtitle = "Выключите для ws:// без шифрования",
                        checked = tls,
                        enabled = !state.running,
                        onCheckedChange = { tls = it },
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            "IP-режим",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            IpMode.entries.forEach { mode ->
                                FilterChip(
                                    selected = ipMode == mode,
                                    onClick = { ipMode = mode },
                                    enabled = !state.running,
                                    label = { Text(mode.label) },
                                )
                            }
                        }
                    }
                }
            }

            Card(shape = RoundedCornerShape(16.dp)) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text("Фоновая работа", style = MaterialTheme.typography.titleMedium)
                    SwitchRow(
                        title = "Wake lock + Wi-Fi lock",
                        subtitle = "Не давать системе усыплять сеть во время проверок",
                        checked = keepAwake,
                        enabled = !state.running,
                        onCheckedChange = { keepAwake = it },
                    )
                    SwitchRow(
                        title = "Автозапуск после перезагрузки",
                        subtitle = "Android 15+ может потребовать подтверждение",
                        checked = autoStart,
                        enabled = !state.running,
                        onCheckedChange = {
                            autoStart = it
                            Settings.setAutoStart(context, it)
                        },
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                    BatteryRow()
                    if (!notificationsGranted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        TextButton(
                            onClick = {
                                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                            },
                        ) {
                            Icon(
                                Icons.Filled.NotificationsActive,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("Разрешить уведомления")
                        }
                    }
                }
            }

            if (state.running) {
                Button(
                    onClick = { stop() },
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                ) {
                    Icon(Icons.Filled.Stop, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Остановить пробу", fontSize = 16.sp)
                }
            } else {
                Button(
                    onClick = { start() },
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                ) {
                    Icon(Icons.Filled.PlayArrow, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Запустить пробу", fontSize = 16.sp)
                }
            }

            message?.let {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                    ),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Text(
                        it,
                        modifier = Modifier.padding(12.dp),
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }

            LogCard(
                log = log,
                onCopy = {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("enet probe log", log.joinToString("\n")))
                    message = "Лог скопирован"
                },
                onClear = { ProbeStore.clearLog() },
            )

            Text(
                "Ядро проверок — Go (xray-core) через gomobile. " +
                    "Протокол WebSocket/Protobuf реализован на Kotlin.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 16.dp),
            )
        }
    }
}

@Composable
private fun BatteryRow() {
    val context = LocalContext.current
    val power = context.getSystemService(PowerManager::class.java)
    val optimized = power?.isIgnoringBatteryOptimizations(context.packageName) != true

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                if (optimized) "Оптимизация батареи включена" else "Оптимизация батареи отключена",
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                if (optimized) "Система может выгружать сервис" else "Сервис защищён от выгрузки",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        TextButton(
            onClick = {
                try {
                    context.startActivity(
                        Intent(
                            SystemSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                            Uri.parse("package:${context.packageName}"),
                        ),
                    )
                } catch (_: Throwable) {
                    context.startActivity(
                        Intent(SystemSettings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
                    )
                }
            },
        ) {
            Icon(Icons.Filled.BatterySaver, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(if (optimized) "Разрешить" else "Настройки")
        }
    }
}

@Composable
private fun StatusCard(state: ProbeStore.State, uptime: Long) {
    val color = when (state.status) {
        ProbeStore.Status.CONNECTED -> StatusConnected
        ProbeStore.Status.CONNECTING, ProbeStore.Status.RECONNECTING -> StatusPending
        ProbeStore.Status.ERROR -> StatusError
        else -> StatusIdle
    }
    val label = when (state.status) {
        ProbeStore.Status.CONNECTED -> "Подключено"
        ProbeStore.Status.CONNECTING -> "Подключение…"
        ProbeStore.Status.RECONNECTING -> "Переподключение…"
        ProbeStore.Status.ERROR -> "Ошибка"
        ProbeStore.Status.STOPPED -> "Остановлено"
        else -> "Готово к запуску"
    }

    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(modifier = Modifier.size(12.dp).background(color, CircleShape))
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(label, style = MaterialTheme.typography.titleMedium, color = color)
                Text(
                    if (state.server.isBlank()) "Сервер не задан" else state.server,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (state.detail.isNotBlank()) {
                    Text(
                        state.detail,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                    )
                }
            }
            if (state.running) {
                Text(
                    formatUptime(uptime),
                    style = MaterialTheme.typography.titleMedium,
                    fontFamily = FontFamily.Monospace,
                )
            }
        }
    }
}

@Composable
private fun StatTile(title: String, value: String, modifier: Modifier = Modifier) {
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(modifier = Modifier.padding(vertical = 10.dp, horizontal = 12.dp)) {
            Text(value, style = MaterialTheme.typography.titleLarge, fontFamily = FontFamily.Monospace)
            Text(
                title,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun SwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
    }
}

@Composable
private fun LogCard(
    log: List<String>,
    onCopy: () -> Unit,
    onClear: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    LaunchedEffect(log.size, expanded) {
        if (expanded && log.isNotEmpty()) listState.scrollToItem(log.lastIndex)
    }

    Card(shape = RoundedCornerShape(16.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Лог · ${log.size}",
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onCopy, enabled = log.isNotEmpty()) {
                Icon(Icons.Outlined.ContentCopy, contentDescription = "Копировать лог", modifier = Modifier.size(18.dp))
            }
            IconButton(onClick = onClear, enabled = log.isNotEmpty()) {
                Icon(Icons.Outlined.DeleteSweep, contentDescription = "Очистить лог", modifier = Modifier.size(18.dp))
            }
            IconButton(onClick = { expanded = !expanded }) {
                Icon(
                    if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    contentDescription = if (expanded) "Свернуть" else "Развернуть",
                )
            }
        }
        if (expanded) {
            if (log.isEmpty()) {
                Text(
                    "Пока пусто",
                    modifier = Modifier.padding(16.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 260.dp)
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    items(log) { line ->
                        Text(
                            line,
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                        )
                    }
                }
            }
        }
    }
}

private fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes Б"
    val units = listOf("КБ", "МБ", "ГБ", "ТБ")
    var value = bytes.toDouble()
    var unit = -1
    while (value >= 1024.0 && unit < units.lastIndex) {
        value /= 1024.0
        unit++
    }
    return String.format(Locale.US, if (value >= 100) "%.0f %s" else "%.1f %s", value, units[unit])
}

private fun formatUptime(totalSecs: Long): String {
    val h = totalSecs / 3600
    val m = (totalSecs % 3600) / 60
    val s = totalSecs % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}
