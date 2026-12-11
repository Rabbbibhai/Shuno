package com.startickets.alert.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.startickets.alert.BuildConfig
import com.startickets.alert.Config
import com.startickets.alert.MainViewModel
import com.startickets.alert.MovieDef
import com.startickets.alert.MovieStatus
import com.startickets.alert.Notifier
import com.startickets.alert.Snapshot
import kotlinx.coroutines.delay

enum class UiStatus(val label: String) {
    ComingSoon("Coming Soon"),
    Available("Tickets Available"),
    Checking("Checking"),
    Paused("Monitoring Paused"),
    Unavailable("Website Unavailable"),
}

fun deriveStatus(s: Snapshot, m: MovieStatus?, monitoring: Boolean, now: Long): UiStatus {
    if (s.checking) return UiStatus.Checking
    if (m != null && m.isAvailable) return UiStatus.Available
    if (!monitoring) return UiStatus.Paused
    if (m == null) return if (s.networkError != null) UiStatus.Unavailable else UiStatus.Checking
    if (m.monitoringStatus != "ok") return UiStatus.Unavailable
    val last = m.lastCheckedAtMs
    if (last != null && now - last > Config.STALE_AFTER_MS) return UiStatus.Unavailable
    return if (m.status == "coming_soon") UiStatus.ComingSoon else UiStatus.Checking
}

private fun statusColor(s: UiStatus): Color = when (s) {
    UiStatus.Available -> Palette.Green
    UiStatus.ComingSoon -> Palette.Cyan
    UiStatus.Checking -> Palette.ElectricBlue
    UiStatus.Paused -> Palette.Muted
    UiStatus.Unavailable -> Palette.Amber
}

private fun ago(ms: Long?, now: Long): String {
    if (ms == null) return "—"
    val s = ((now - ms) / 1000).coerceAtLeast(0)
    return when {
        s < 60 -> "just now"
        s < 3600 -> "${s / 60} min ago"
        s < 86_400 -> "${s / 3600} h ago"
        else -> "${s / 86_400} d ago"
    }
}

@Composable
fun AppRoot(vm: MainViewModel) {
    val ctx = LocalContext.current
    val snap by vm.snapshot.collectAsStateWithLifecycle()
    val monitoring by vm.monitoring.collectAsStateWithLifecycle()
    val notifOn by vm.notificationsEnabled.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableIntStateOf(0) }

    // UI-only clock for "x min ago" labels. This is NOT a network loop.
    val now by produceState(System.currentTimeMillis()) {
        while (true) {
            delay(30_000)
            value = System.currentTimeMillis()
        }
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val askNotificationPermission = {
        if (Build.VERSION.SDK_INT >= 33 && !Notifier.hasPermission(ctx)) {
            permission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    LaunchedEffect(Unit) { askNotificationPermission() }

    val openUrl: (String) -> Unit = { url ->
        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            NavigationBar(containerColor = Palette.Surface) {
                val colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = Color(0xFF00252E),
                    selectedTextColor = Palette.Cyan,
                    indicatorColor = Palette.Cyan,
                    unselectedIconColor = Palette.Muted,
                    unselectedTextColor = Palette.Muted,
                )
                NavigationBarItem(
                    selected = tab == 0, onClick = { tab = 0 }, colors = colors,
                    icon = { Icon(Icons.Filled.Home, contentDescription = null) }, label = { Text("Home") },
                )
                NavigationBarItem(
                    selected = tab == 1, onClick = { tab = 1 }, colors = colors,
                    icon = { Icon(Icons.Filled.Settings, contentDescription = null) }, label = { Text("Settings") },
                )
            }
        },
    ) { padding ->
        AnimatedContent(
            targetState = tab,
            modifier = Modifier.padding(padding).fillMaxSize(),
            transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(160)) },
            label = "tab",
        ) { page ->
            if (page == 0) {
                HomeScreen(
                    snap = snap,
                    monitoring = monitoring,
                    now = now,
                    onStart = { askNotificationPermission(); vm.startMonitoring() },
                    onStop = vm::stopMonitoring,
                    onCheck = vm::checkNow,
                    onOpen = { def, m ->
                        openUrl(
                            if (m != null && m.isAvailable) Notifier.safeBookingUrl(m.bookingUrl, def.url) else def.url
                        )
                    },
                )
            } else {
                SettingsScreen(
                    monitoring = monitoring,
                    notificationsOn = notifOn,
                    onMonitoring = { if (it) { askNotificationPermission(); vm.startMonitoring() } else vm.stopMonitoring() },
                    onNotifications = { enabled ->
                        vm.setNotificationsEnabled(enabled)
                        if (enabled) askNotificationPermission()
                    },
                    onTest = {
                        val ok = vm.sendTestNotification()
                        Toast.makeText(
                            ctx,
                            if (ok) "Test notification sent" else "Notifications are blocked. Allow them in system settings.",
                            Toast.LENGTH_LONG,
                        ).show()
                    },
                    onBatterySettings = {
                        ctx.startActivity(
                            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    },
                )
            }
        }
    }
}

@Composable
private fun HomeScreen(
    snap: Snapshot,
    monitoring: Boolean,
    now: Long,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onCheck: () -> Unit,
    onOpen: (MovieDef, MovieStatus?) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Config.MOVIES.forEach { def ->
            val movie = snap.movie(def.id)
            val status = deriveStatus(snap, movie, monitoring, now)
            Poster(def.title)
            StatusCard(status, movie)
            OutlinedButton(onClick = { onOpen(def, movie) }, modifier = Modifier.fillMaxWidth()) {
                Text("Open Star Cineplex — ${def.title}")
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(24.dp),
        ) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Config.MOVIES.forEach { def ->
                    InfoRow("${def.title}: last successful check", ago(snap.movie(def.id)?.lastCheckedAtMs, now))
                }
                InfoRow("Monitoring", if (monitoring) "Active · every 60 s" else "Paused")
                InfoRow("App last synced", if (snap.lastAppCheckMs == 0L) "—" else ago(snap.lastAppCheckMs, now))
                Text(
                    "The backend refreshes the check time about every 5 minutes while nothing changes (to save database writes).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (snap.networkError != null) {
                    Text(
                        "Can't reach the server (${snap.networkError}). Showing the last known state.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Palette.Amber,
                    )
                }
            }
        }

        Button(
            onClick = onStart, enabled = !monitoring, modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = Palette.Cyan, contentColor = Color(0xFF00252E)),
        ) {
            Icon(Icons.Filled.PlayArrow, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("Start Monitoring")
        }
        OutlinedButton(onClick = onStop, enabled = monitoring, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Filled.Close, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("Stop Monitoring")
        }
        FilledTonalButton(onClick = onCheck, enabled = !snap.checking, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Filled.Refresh, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("Check Now")
        }
    }
}

@Composable
private fun Poster(title: String) {
    val shape = RoundedCornerShape(28.dp)
    val parts = title.uppercase().split(": ", limit = 2)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(2.1f)
            .clip(shape)
            .background(Brush.linearGradient(listOf(Color(0xFF001F2B), Color(0xFF004A63), Palette.Black)))
            .border(1.dp, Palette.Outline, shape),
        contentAlignment = Alignment.BottomStart,
    ) {
        Column(Modifier.padding(20.dp)) {
            Text(parts[0], fontSize = 28.sp, fontWeight = FontWeight.Black, letterSpacing = 5.sp, color = Color.White)
            if (parts.size > 1) {
                Text(parts[1], fontSize = 28.sp, fontWeight = FontWeight.Black, letterSpacing = 5.sp, color = Palette.Cyan)
            }
            Spacer(Modifier.size(4.dp))
            Text("Star Cineplex · ticket watch", style = MaterialTheme.typography.bodySmall, color = Palette.Muted)
        }
    }
}

@Composable
private fun StatusCard(status: UiStatus, movie: MovieStatus?) {
    val color by animateColorAsState(statusColor(status), animationSpec = tween(400), label = "statusColor")
    val detail = when (status) {
        UiStatus.Available -> "Tickets are on sale. Tap the button below to book."
        UiStatus.ComingSoon -> "Not on sale yet. You'll be notified the moment it is."
        UiStatus.Checking -> "Contacting the server…"
        UiStatus.Paused -> "Start monitoring to get alerts." +
            (if (movie != null && movie.status == "coming_soon") " Last known: Coming Soon." else "")
        UiStatus.Unavailable -> "Star Cineplex could not be checked reliably. The last valid state is preserved."
    }
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(24.dp),
        modifier = Modifier.border(1.dp, color.copy(alpha = 0.5f), RoundedCornerShape(24.dp)),
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(12.dp).clip(CircleShape).background(color))
                Spacer(Modifier.width(10.dp))
                Text(status.label, style = MaterialTheme.typography.headlineSmall, color = color)
            }
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (status == UiStatus.Available && movie != null && movie.showtimes.isNotEmpty()) {
                Text(
                    "Showtimes: " + movie.showtimes.take(8).joinToString(" · "),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun SettingsScreen(
    monitoring: Boolean,
    notificationsOn: Boolean,
    onMonitoring: (Boolean) -> Unit,
    onNotifications: (Boolean) -> Unit,
    onTest: () -> Unit,
    onBatterySettings: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("Settings", style = MaterialTheme.typography.headlineSmall)
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(24.dp),
        ) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
                SwitchRow("Monitoring", "Poll the backend every 60 seconds", monitoring, onMonitoring)
                SwitchRow("Notifications", "Alert when tickets become available", notificationsOn, onNotifications)
                InfoRow("Polling interval", "60 seconds")
                InfoRow("Movies watched", Config.MOVIES.size.toString())
                InfoRow("App version", BuildConfig.VERSION_NAME)
            }
        }
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(24.dp),
        ) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                FilledTonalButton(onClick = onTest, modifier = Modifier.fillMaxWidth()) { Text("Send test notification") }
                OutlinedButton(onClick = onBatterySettings, modifier = Modifier.fillMaxWidth()) {
                    Text("Battery optimisation settings")
                }
                Text(
                    "A foreground service runs the 60-second loop. Android can still delay it under Doze, battery saver " +
                        "or manufacturer task killers, so exact 60-second timing is not guaranteed. Exempting this app " +
                        "from battery optimisation improves reliability.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun SwitchRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color(0xFF00252E),
                checkedTrackColor = Palette.Cyan,
            ),
        )
    }
}
