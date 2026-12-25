package com.voltwise.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs
import kotlin.math.max

/** What the screens show live. Filled in by the service, read by the UI. */
data class LiveState(
    val snapshot: Snapshot? = null,
    val sessionStart: Long = 0,
    val sessionStartLevel: Int = 0,
    val mahThisSession: Double = 0.0,
    val sessionWear: Double = 0.0,
    val screenOnMs: Long = 0,
    val screenOffMs: Long = 0,
    val screenOnDrop: Double = 0.0,
    val screenOffDrop: Double = 0.0,
    val recentCurrents: List<Int> = emptyList(),
    val running: Boolean = false,
)

object Live {
    internal val state = MutableStateFlow(LiveState())
    val flow: StateFlow<LiveState> = state.asStateFlow()
}

class MonitorService : Service() {

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var store: Store

    // Session in progress
    private var charging: Boolean? = null
    private var sessionStart = 0L
    private var startLevel = 0
    private var startCounter: Int? = null
    private var mahIn = 0.0
    private var coveredMs = 0L
    private var currentSum = 0L
    private var currentSamples = 0
    private var maxTemp = 0f
    private var lastSampleTime = 0L
    private var lastLevel = -1
    private var screenOn = true
    private var screenChangedAt = 0L
    private var screenOnMs = 0L
    private var screenOffMs = 0L
    private var onDrop = 0.0
    private var offDrop = 0.0
    private var alarmFired = false
    private var tempAlarmFired = false
    private val recent = ArrayDeque<Int>()

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_ON -> setScreen(true)
                Intent.ACTION_SCREEN_OFF -> setScreen(false)
                Intent.ACTION_BATTERY_CHANGED -> sample(Battery.fromIntent(c, intent))
            }
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            Battery.read(this@MonitorService)?.let { sample(it) }
            handler.postDelayed(this, SAMPLE_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        store = Store(this)
        createChannels()
        ServiceCompat.startForeground(
            this, NOTIF_ID, buildStatus(null),
            if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0,
        )
        screenOn = (getSystemService(POWER_SERVICE) as PowerManager).isInteractive
        screenChangedAt = System.currentTimeMillis()
        ContextCompat.registerReceiver(
            this, receiver,
            IntentFilter().apply {
                addAction(Intent.ACTION_BATTERY_CHANGED)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        handler.post(tick)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        handler.removeCallbacks(tick)
        unregisterReceiver(receiver)
        Live.state.value = Live.state.value.copy(running = false)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun setScreen(on: Boolean) {
        val now = System.currentTimeMillis()
        if (screenOn) screenOnMs += now - screenChangedAt else screenOffMs += now - screenChangedAt
        screenOn = on
        screenChangedAt = now
    }

    private fun sample(s: Snapshot) {
        if (charging != s.charging) {
            charging?.let { finishSession(s) }
            startSession(s)
        }

        val dtH = if (lastSampleTime > 0) (s.time - lastSampleTime) / 3_600_000.0 else 0.0
        // Ignore long gaps (deep sleep) so one stale reading isn't stretched over hours.
        if (s.currentMa != null && dtH > 0 && dtH < 0.05) {
            // Net charge into the battery: negative while a weak charger loses to the phone.
            if (s.charging) { mahIn += s.currentMa * dtH; coveredMs += s.time - lastSampleTime }
        }
        lastSampleTime = s.time

        s.currentMa?.let {
            currentSum += it; currentSamples++
            recent.addLast(it); while (recent.size > 120) recent.removeFirst()
        }
        maxTemp = max(maxTemp, s.tempC)

        if (!s.charging && lastLevel >= 0 && s.level < lastLevel) {
            val drop = (lastLevel - s.level).toDouble()
            if (screenOn) onDrop += drop else offDrop += drop
        }
        lastLevel = s.level

        checkAlarms(s)
        publish(s)
    }

    private fun startSession(s: Snapshot) {
        charging = s.charging
        sessionStart = s.time
        startLevel = s.level
        startCounter = s.chargeCounterMah
        mahIn = 0.0; coveredMs = 0; currentSum = 0; currentSamples = 0; maxTemp = s.tempC
        lastSampleTime = 0; lastLevel = s.level
        screenOnMs = 0; screenOffMs = 0; onDrop = 0.0; offDrop = 0.0
        screenChangedAt = s.time
        alarmFired = s.level >= store.alarmLevel
        tempAlarmFired = false
    }

    private fun finishSession(s: Snapshot) {
        if (s.time - sessionStart < 2 * 60_000) return // too short to be useful
        if (charging == true) {
            val gained = s.level - startLevel
            if (gained <= 0) return
            // Prefer integrating the measured current. Some gauges (Samsung) derive the charge
            // counter from the percentage, which hides real capacity loss. Use the counter
            // only when current readings covered too little of the session.
            val coverage = coveredMs.toDouble() / (s.time - sessionStart)
            val counterGain = if (startCounter != null && s.chargeCounterMah != null)
                (s.chargeCounterMah - startCounter!!).toDouble() else null
            val measured = if (coverage >= 0.7 && mahIn > 0) mahIn else counterGain?.takeIf { it > 0 } ?: mahIn
            // Short charges give noisy results; require a 30% gain to count toward health.
            val estCapacity = if (gained >= 30 && measured > 0) (measured * 100 / gained).toInt() else null
            store.add(
                ChargeSession(
                    sessionStart, s.time, startLevel, s.level, measured, estCapacity,
                    Wear.cycles(startLevel, s.level),
                    if (currentSamples > 0) (currentSum / currentSamples).toInt() else 0, maxTemp,
                )
            )
        } else {
            setScreen(screenOn)
            if (startLevel - s.level <= 0) return
            store.add(DischargeSession(sessionStart, s.time, startLevel, s.level, screenOnMs, screenOffMs, onDrop, offDrop))
        }
    }

    private fun publish(s: Snapshot) {
        val now = System.currentTimeMillis()
        val extra = now - screenChangedAt
        Live.state.value = LiveState(
            snapshot = s,
            sessionStart = sessionStart,
            sessionStartLevel = startLevel,
            mahThisSession = if (s.charging) mahIn else 0.0,
            sessionWear = if (s.charging) Wear.cycles(startLevel, s.level) else 0.0,
            screenOnMs = screenOnMs + if (screenOn) extra else 0,
            screenOffMs = screenOffMs + if (!screenOn) extra else 0,
            screenOnDrop = onDrop,
            screenOffDrop = offDrop,
            recentCurrents = recent.toList(),
            running = true,
        )
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildStatus(s))
    }

    private fun checkAlarms(s: Snapshot) {
        if (s.charging && store.alarmEnabled && !alarmFired && s.level >= store.alarmLevel) {
            alarmFired = true
            alert(ALARM_ID, "Battery at ${s.level}%", "Unplug now to reduce battery wear.")
        }
        if (!tempAlarmFired && s.tempC >= store.tempAlarmC) {
            tempAlarmFired = true
            alert(TEMP_ID, "Battery is hot: ${"%.1f".format(s.tempC)} °C", "Heat wears batteries fast. Let the phone cool down.")
        }
    }

    private fun alert(id: Int, title: String, text: String) {
        val n = NotificationCompat.Builder(this, CH_ALARM)
            .setSmallIcon(R.drawable.ic_stat_battery)
            .setContentTitle(title)
            .setContentText(text)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setAutoCancel(true)
            .setContentIntent(openApp())
            .build()
        getSystemService(NotificationManager::class.java).notify(id, n)
    }

    private fun buildStatus(s: Snapshot?): Notification {
        val text = if (s == null) "Starting…" else buildString {
            append("${s.level}% · ")
            s.currentMa?.let { append("${if (it > 0) "+" else ""}$it mA · ") }
            append("${"%.1f".format(s.tempC)} °C")
            if (s.charging) append(" · alarm at ${store.alarmLevel}%")
        }
        return NotificationCompat.Builder(this, CH_STATUS)
            .setSmallIcon(R.drawable.ic_stat_battery)
            .setContentTitle(if (s?.charging == true) "Charging" else "On battery")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(openApp())
            .build()
    }

    private fun openApp() = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
    )

    private fun createChannels() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_STATUS, "Live status", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(
            NotificationChannel(CH_ALARM, "Charge & heat alarms", NotificationManager.IMPORTANCE_HIGH).apply {
                enableVibration(true)
            }
        )
    }

    companion object {
        private const val SAMPLE_MS = 5_000L
        private const val NOTIF_ID = 1
        private const val ALARM_ID = 2
        private const val TEMP_ID = 3
        private const val CH_STATUS = "status"
        private const val CH_ALARM = "alarm"

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, MonitorService::class.java))
        }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        MonitorService.start(context)
    }
}

@Suppress("unused")
private fun Int.absValue() = abs(this)
