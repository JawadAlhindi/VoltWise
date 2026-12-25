package com.voltwise.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

private val Bg = Color(0xFF101413)
private val Card = Color(0xFF1A201E)
private val Accent = Color(0xFF3DDC97)
private val Warn = Color(0xFFFFB547)
private val Bad = Color(0xFFFF6B6B)
private val Muted = Color(0xFF8A9590)

class MainActivity : ComponentActivity() {
    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        MonitorService.start(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            MonitorService.start(this)
        }
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Accent, background = Bg, surface = Card)) {
                App()
            }
        }
    }
}

@Composable
private fun App() {
    var tab by remember { mutableIntStateOf(0) }
    val tabs = listOf(
        "Now" to R.drawable.ic_tab_now,
        "Health" to R.drawable.ic_tab_health,
        "History" to R.drawable.ic_tab_history,
        "Settings" to R.drawable.ic_tab_settings,
    )
    Scaffold(
        containerColor = Bg,
        bottomBar = {
            NavigationBar(containerColor = Card) {
                tabs.forEachIndexed { i, (t, icon) ->
                    NavigationBarItem(
                        selected = tab == i, onClick = { tab = i },
                        icon = { Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(24.dp)) },
                        label = { Text(t) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = Bg,
                            selectedTextColor = Accent,
                            indicatorColor = Accent,
                            unselectedIconColor = Muted,
                            unselectedTextColor = Muted,
                        ),
                    )
                }
            }
        },
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            when (tab) {
                0 -> NowScreen()
                1 -> HealthScreen()
                2 -> HistoryScreen()
                else -> SettingsScreen()
            }
        }
    }
}

// ---------- Now ----------

@Composable
private fun NowScreen() {
    val live by Live.flow.collectAsState()
    val ctx = LocalContext.current
    val store = remember { Store(ctx) }
    val s = live.snapshot
    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (s == null) {
            Text("Waiting for the first reading…", color = Muted)
            return@Column
        }
        Ring(s.level, if (s.charging) "Charging · ${s.plugType}" else "On battery")

        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Stat("Current", s.currentMa?.let { "${if (it > 0) "+" else ""}$it mA" } ?: "n/a", Modifier.weight(1f),
                color = if ((s.currentMa ?: 0) > 0) Accent else Color.White)
            Stat("Power", s.currentMa?.let { "%.1f W".format(abs(it) * s.voltageMv / 1_000_000.0) } ?: "n/a", Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Stat("Temperature", "%.1f °C".format(s.tempC), Modifier.weight(1f),
                color = when { s.tempC >= 45 -> Bad; s.tempC >= 38 -> Warn; else -> Color.White })
            Stat("Voltage", "%.2f V".format(s.voltageMv / 1000.0), Modifier.weight(1f))
        }

        if (s.charging) {
            val alarm = store.alarmLevel
            val toAlarm = estimateMinutes(s, alarm, store.designCapacity())
            val toFull = estimateMinutes(s, 100, store.designCapacity())
            Section("This charge") {
                Line("Started at", "${live.sessionStartLevel}%  ·  ${time(live.sessionStart)}")
                Line("Charged in", "%.0f mAh".format(live.mahThisSession))
                Line("Wear so far", "%.3f cycles".format(live.sessionWear),
                    if (s.level > 80) Warn else Color.White)
                if (s.level < alarm) Line("Time to $alarm%", toAlarm?.let(::mins) ?: "…")
                if (s.level < 100) Line("Time to 100%", toFull?.let(::mins) ?: "…")
            }
            Section("Wear cost") {
                if (s.level < alarm) Line("${s.level}% → $alarm%","%.2f cycles".format(Wear.cycles(s.level, alarm)))
                Line("0% → $alarm%", "%.2f cycles".format(Wear.cycles(0, alarm)))
                Line("0% → 100%", "%.2f cycles".format(Wear.cycles(0, 100)), Warn)
            }
            if (s.level >= 80) Hint("Above 80% each percent wears the battery up to twice as much. Unplug soon if you can.")
        } else {
            Section("Since unplugged") {
                Line("Started at", "${live.sessionStartLevel}%  ·  ${time(live.sessionStart)}")
                Line("Screen on", "${mins(live.screenOnMs / 60_000)}  ·  %.0f%% used".format(live.screenOnDrop))
                Line("Screen off", "${mins(live.screenOffMs / 60_000)}  ·  %.0f%% used".format(live.screenOffDrop))
                rate(live.screenOnDrop, live.screenOnMs)?.let { Line("Screen-on drain", "%.1f %%/h".format(it)) }
                rate(live.screenOffDrop, live.screenOffMs)?.let { Line("Screen-off drain", "%.1f %%/h".format(it)) }
                rate(live.screenOnDrop, live.screenOnMs)?.let {
                    Line("Screen-on time left", mins((s.level / it * 60).toLong()))
                }
            }
        }

        LastsFor(s.level, store, live)

        if (live.recentCurrents.size > 3) {
            Section("Current (mA), recent") { Spark(live.recentCurrents) }
        }
    }
}

private fun estimateMinutes(s: Snapshot, target: Int, capacity: Int?): Long? {
    val ma = s.currentMa ?: return null
    if (ma <= 50 || capacity == null || s.level >= target) return null
    // Charging slows a lot above ~80%, so count those percents as 2.5x slower.
    var hours = 0.0
    for (p in s.level until target) hours += capacity / 100.0 / ma * (if (p >= 80) 2.5 else 1.0)
    return (hours * 60).toLong()
}

@Composable
private fun LastsFor(level: Int, store: Store, live: LiveState) {
    val (histOn, histOff, share) = remember { store.typicalDrain() }
    // Fall back to this session's rates until there is discharge history.
    val on = histOn ?: rate(live.screenOnDrop, live.screenOnMs)
    val off = histOff ?: rate(live.screenOffDrop, live.screenOffMs)
    if (on == null && off == null) {
        Section("At $level% the battery lasts") { Hint("Shown after the first hour or so on battery.") }
        return
    }
    Section("At $level% the battery lasts") {
        on?.let { Line("Screen on", mins((level / it * 60).toLong())) }
        if (on != null && off != null) {
            val mixed = on * share + off * (1 - share)
            Line("Typical mix", mins((level / mixed * 60).toLong()))
        }
        off?.let { Line("Screen off", mins((level / it * 60).toLong())) }
    }
}

private fun rate(drop: Double, ms: Long) = if (ms > 5 * 60_000 && drop > 0) drop / (ms / 3_600_000.0) else null

// ---------- Health ----------

@Composable
private fun HealthScreen() {
    val ctx = LocalContext.current
    val store = remember { Store(ctx) }
    val live by Live.flow.collectAsState()
    val design = store.design()
    val measured = store.estimatedCapacity()
    val gauge = remember { Battery.gaugeFullCapacityMah() }
    val cycles = remember { Battery.cycleCount(ctx) }
    val sessions = remember { store.chargeSessions() }
    // Quick estimate from the fuel gauge's charge counter: remaining mAh ÷ level.
    val quick = live.snapshot?.let { s ->
        val c = s.chargeCounterMah
        if (c != null && s.level >= 20) c * 100 / s.level else null
    }
    val best = measured ?: gauge ?: quick
    val pct = if (best != null && design != null) Math.round(best * 100.0 / design).toInt() else null

    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Section("Battery health") {
            Text(
                pct?.let { "$it%" } ?: "Measuring…",
                fontSize = 48.sp, fontWeight = FontWeight.Bold,
                color = when { pct == null -> Muted; pct >= 85 -> Accent; pct >= 75 -> Warn; else -> Bad },
            )
            Text(
                when {
                    measured != null && store.baseCapacityMah > 0 && store.ownValidSessions() < 5 ->
                        "Includes your AccuBattery result. Your own charges replace it one by one " +
                            "(${store.ownValidSessions()} of 5 so far)."
                    measured != null -> "Average of your last ${minOf(5, store.ownValidSessions())} charges of 30% or more"
                    gauge != null -> "From the phone's fuel gauge. Your own charges will refine it."
                    quick != null -> "Rough estimate from the charge counter, which reads high on some phones. " +
                        "Charge 30% or more in one go to get a real measurement."
                    else -> "Charge 30% or more in one go to get a first measurement."
                },
                color = Muted, fontSize = 13.sp,
            )
            Spacer(Modifier.height(8.dp))
            Line("Design capacity", design?.let { "$it mAh" } ?: "unknown, set it in Settings")
            measured?.let { Line("Measured capacity", "$it mAh") }
            gauge?.let { Line("Fuel-gauge capacity", "$it mAh") }
            quick?.let { Line("Charge-counter reading", "$it mAh") }
            cycles?.let { Line("Charge cycles (phone)", "$it") }
            live.snapshot?.let { Line("Android health status", it.healthLabel) }
        }
        Section("Battery wear") {
            Line("Total tracked", "%.2f cycles".format(store.totalWearCycles()))
            store.cyclesPerDay(7)?.let { Line("Past 7 days", "%.2f cycles/day".format(it)) }
            store.cyclesPerDay(30)?.let { Line("Past 30 days", "%.2f cycles/day".format(it)) }
            if (store.baseCycles > 0) Hint("Includes %.2f cycles imported from AccuBattery.".format(store.baseCycles))
        }
        val caps = sessions.mapNotNull { it.estCapacityMah }
        if (caps.size >= 2) Section("Capacity per charge") { Spark(caps) }
        Hint("Capacity is measured from the charge that flows in per percent gained. Longer charges from a low level give more accurate results.")
    }
}

private fun Store.design() = designCapacity()

// ---------- History ----------

@Composable
private fun HistoryScreen() {
    val ctx = LocalContext.current
    val store = remember { Store(ctx) }
    val charges = remember { store.chargeSessions().reversed() }
    val discharges = remember { store.dischargeSessions().reversed() }
    var showCharge by remember { mutableStateOf(true) }

    Column(Modifier.padding(16.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(showCharge, { showCharge = true }, { Text("Charges (${charges.size})") })
            FilterChip(!showCharge, { showCharge = false }, { Text("Discharges (${discharges.size})") })
        }
        Spacer(Modifier.height(12.dp))
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (showCharge) {
                if (charges.isEmpty()) item { Text("No charges recorded yet.", color = Muted) }
                items(charges) { c ->
                    Section("${c.startLevel}% → ${c.endLevel}%  ·  ${date(c.start)}") {
                        Line("Duration", mins((c.end - c.start) / 60_000))
                        Line("Charged in", "%.0f mAh".format(c.mahIn))
                        c.estCapacityMah?.let { Line("Implied capacity", "$it mAh") }
                        Line("Average current", "${c.avgCurrentMa} mA")
                        Line("Wear", "%.3f cycles".format(c.wearCycles), if (c.endLevel > 85) Warn else Color.White)
                        Line("Max temperature", "%.1f °C".format(c.maxTempC), if (c.maxTempC >= 40) Warn else Color.White)
                    }
                }
            } else {
                if (discharges.isEmpty()) item { Text("No discharges recorded yet.", color = Muted) }
                items(discharges) { d ->
                    Section("${d.startLevel}% → ${d.endLevel}%  ·  ${date(d.start)}") {
                        Line("Duration", mins((d.end - d.start) / 60_000))
                        Line("Screen on", "${mins(d.screenOnMs / 60_000)}  ·  %.0f%%".format(d.screenOnDrop))
                        Line("Screen off", "${mins(d.screenOffMs / 60_000)}  ·  %.0f%%".format(d.screenOffDrop))
                        d.onRate?.let { Line("Screen-on drain", "%.1f %%/h".format(it)) }
                        d.offRate?.let { Line("Screen-off drain", "%.1f %%/h".format(it)) }
                    }
                }
            }
        }
    }
}

// ---------- Settings ----------

@Composable
private fun SettingsScreen() {
    val ctx = LocalContext.current
    val store = remember { Store(ctx) }
    var alarmOn by remember { mutableStateOf(store.alarmEnabled) }
    var alarm by remember { mutableFloatStateOf(store.alarmLevel.toFloat()) }
    var temp by remember { mutableFloatStateOf(store.tempAlarmC.toFloat()) }
    var design by remember { mutableStateOf(store.designCapacityOverride.takeIf { it > 0 }?.toString() ?: "") }
    var confirmClear by remember { mutableStateOf(false) }
    val detected = remember { Battery.designCapacityMah(ctx) }
    var baseCap by remember { mutableStateOf(store.baseCapacityMah.takeIf { it > 0 }?.toString() ?: "") }
    var basePct by remember { mutableStateOf(store.basePercentCharged.takeIf { it > 0 }?.toString() ?: "") }
    var baseCyc by remember { mutableStateOf(store.baseCycles.takeIf { it > 0 }?.toString() ?: "") }
    var baseDays by remember {
        mutableStateOf(if (store.baseSince > 0) ((store.baseUntil - store.baseSince) / 86_400_000L).toString() else "")
    }
    var saved by remember { mutableStateOf(false) }

    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Section("Charge alarm") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Alert me while charging", Modifier.weight(1f))
                Switch(alarmOn, { alarmOn = it; store.alarmEnabled = it })
            }
            Text("Alert at ${alarm.toInt()}%", color = Muted)
            Slider(alarm, { alarm = it }, valueRange = 50f..100f, steps = 49,
                onValueChangeFinished = { store.alarmLevel = alarm.toInt() }, enabled = alarmOn)
        }
        Section("Heat alarm") {
            Text("Alert above ${temp.toInt()} °C", color = Muted)
            Slider(temp, { temp = it }, valueRange = 35f..55f, steps = 19,
                onValueChangeFinished = { store.tempAlarmC = temp.toInt() })
        }
        Section("Design capacity") {
            Text("Detected: ${detected?.let { "$it mAh" } ?: "not available on this phone"}", color = Muted, fontSize = 13.sp)
            OutlinedTextField(
                design, { v -> design = v.filter(Char::isDigit).take(5); store.designCapacityOverride = design.toIntOrNull() ?: 0 },
                label = { Text("Override (mAh)") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            )
        }
        Section("Import from AccuBattery") {
            Text("Copy these from AccuBattery's Health tab. VoltWise starts from them, then replaces them with its own measurements.",
                color = Muted, fontSize = 13.sp)
            NumField("Estimated capacity (mAh)", baseCap) { baseCap = it }
            NumField("Percent charged it was based on (%)", basePct) { basePct = it }
            NumField("Battery wear (cycles)", baseCyc, decimal = true) { baseCyc = it }
            NumField("Tracked for how many days", baseDays) { baseDays = it }
            Button({
                store.baseCapacityMah = baseCap.toIntOrNull() ?: 0
                store.basePercentCharged = basePct.toIntOrNull() ?: 0
                store.baseCycles = baseCyc.toFloatOrNull() ?: 0f
                val now = System.currentTimeMillis()
                store.baseUntil = now
                store.baseSince = now - (baseDays.toLongOrNull() ?: 0) * 86_400_000L
                saved = true
            }) { Text(if (saved) "Saved" else "Save import") }
        }
        Section("Data") {
            OutlinedButton({ confirmClear = true }) { Text("Clear history") }
        }
    }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear all history?") },
            text = { Text("Every recorded charge and discharge, and the health estimate built from them, will be deleted. This can't be undone.") },
            confirmButton = { TextButton({ store.clearHistory(); confirmClear = false }) { Text("Clear", color = Bad) } },
            dismissButton = { TextButton({ confirmClear = false }) { Text("Cancel") } },
        )
    }
}

// ---------- Building blocks ----------

@Composable
private fun NumField(label: String, value: String, decimal: Boolean = false, onChange: (String) -> Unit) {
    OutlinedTextField(
        value,
        { v -> onChange(v.filter { it.isDigit() || (decimal && it == '.') }.take(7)) },
        label = { Text(label) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun Ring(level: Int, label: String) {
    Box(Modifier.fillMaxWidth().height(220.dp), contentAlignment = Alignment.Center) {
        val color = when { level <= 15 -> Bad; level <= 30 -> Warn; else -> Accent }
        Canvas(Modifier.size(200.dp)) {
            val st = Stroke(width = 18.dp.toPx(), cap = StrokeCap.Round)
            drawArc(Card, 135f, 270f, false, style = st)
            drawArc(color, 135f, 270f * level / 100f, false, style = st)
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("$level%", fontSize = 52.sp, fontWeight = FontWeight.Bold)
            Text(label, color = Muted, fontSize = 14.sp)
        }
    }
}

@Composable
private fun Stat(label: String, value: String, modifier: Modifier, color: Color = Color.White) {
    Column(modifier.background(Card, RoundedCornerShape(16.dp)).padding(16.dp)) {
        Text(label, color = Muted, fontSize = 13.sp)
        Text(value, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = color)
    }
}

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().background(Card, RoundedCornerShape(16.dp)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(title, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
        content()
    }
}

@Composable
private fun Line(label: String, value: String, color: Color = Color.White) {
    Row(Modifier.fillMaxWidth()) {
        Text(label, color = Muted, modifier = Modifier.weight(1f))
        Text(value, color = color, textAlign = TextAlign.End)
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, color = Muted, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 4.dp))
}

@Composable
private fun Spark(values: List<Int>) {
    val min = values.min().toFloat()
    val max = values.max().toFloat().let { if (it == min) min + 1 else it }
    Canvas(Modifier.fillMaxWidth().height(80.dp)) {
        val path = Path()
        values.forEachIndexed { i, v ->
            val x = size.width * i / (values.size - 1).coerceAtLeast(1)
            val y = size.height * (1 - (v - min) / (max - min))
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, Accent, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round))
        if (min < 0 && max > 0) {
            val y0 = size.height * (1 - (0 - min) / (max - min))
            drawLine(Muted, Offset(0f, y0), Offset(size.width, y0), 1f)
        }
    }
    Row(Modifier.fillMaxWidth()) {
        Text("min ${min.toInt()}", color = Muted, fontSize = 12.sp, modifier = Modifier.weight(1f))
        Text("max ${max.toInt()}", color = Muted, fontSize = 12.sp)
    }
}

private fun mins(m: Long): String = if (m < 60) "$m min" else "${m / 60} h ${m % 60} min"
private fun time(t: Long) = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(t))
private fun date(t: Long) = SimpleDateFormat("d MMM, HH:mm", Locale.getDefault()).format(Date(t))
