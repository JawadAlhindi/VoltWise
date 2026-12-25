package com.voltwise.app

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import kotlin.math.abs

/** One reading of the battery. Current is in mA: positive while charging, negative while discharging. */
data class Snapshot(
    val time: Long,
    val level: Int,           // 0..100
    val charging: Boolean,
    val plugType: String,
    val currentMa: Int?,
    val chargeCounterMah: Int?,
    val voltageMv: Int,
    val tempC: Float,
    val healthLabel: String,
    val technology: String,
)

object Battery {

    fun read(context: Context): Snapshot? {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return null
        return fromIntent(context, intent)
    }

    /** Every extra in the battery broadcast, including any a phone maker adds. */
    fun allExtras(context: Context): Map<String, String> {
        val i = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return emptyMap()
        val b = i.extras ?: return emptyMap()
        @Suppress("DEPRECATION")
        return b.keySet().sorted().associateWith { b.get(it).toString() }
    }

    fun fromIntent(context: Context, intent: Intent): Snapshot {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val rawLevel = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        val level = if (rawLevel >= 0) rawLevel * 100 / scale else bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
        val charging = plugged != 0 &&
            (status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL)

        return Snapshot(
            time = System.currentTimeMillis(),
            level = level,
            charging = charging,
            plugType = when (plugged) {
                BatteryManager.BATTERY_PLUGGED_AC -> "AC"
                BatteryManager.BATTERY_PLUGGED_USB -> "USB"
                BatteryManager.BATTERY_PLUGGED_WIRELESS -> "Wireless"
                0 -> "Unplugged"
                else -> "Dock"
            },
            currentMa = readCurrentMa(bm, charging),
            chargeCounterMah = readChargeCounterMah(bm),
            voltageMv = intent.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0),
            tempC = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10f,
            healthLabel = when (intent.getIntExtra(BatteryManager.EXTRA_HEALTH, 0)) {
                BatteryManager.BATTERY_HEALTH_GOOD -> "Good"
                BatteryManager.BATTERY_HEALTH_OVERHEAT -> "Overheat"
                BatteryManager.BATTERY_HEALTH_DEAD -> "Dead"
                BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE -> "Over voltage"
                BatteryManager.BATTERY_HEALTH_COLD -> "Cold"
                BatteryManager.BATTERY_HEALTH_UNSPECIFIED_FAILURE -> "Failure"
                else -> "Unknown"
            },
            technology = intent.getStringExtra(BatteryManager.EXTRA_TECHNOLOGY) ?: "Li-ion",
        )
    }

    /**
     * BATTERY_PROPERTY_CURRENT_NOW is meant to be in microamps, but some phones (many Samsungs)
     * report milliamps. Positive means current flowing into the battery. A few phones invert the
     * sign; we detect that when the phone is unplugged yet reports a positive current.
     * Plugged in is not proof of charging: a weak USB port can lose to the phone's own draw.
     */
    private var inverted: Boolean? = null

    private fun readCurrentMa(bm: BatteryManager, charging: Boolean): Int? {
        val raw = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
        if (raw == Int.MIN_VALUE || raw == 0) return null
        val ma = if (abs(raw) > 15_000) raw / 1000 else raw
        if (!charging && abs(ma) > 100) inverted = ma > 0
        return if (inverted == true) -ma else ma
    }

    /** Remaining charge reported by the fuel gauge, in mAh (µAh on most phones). */
    private fun readChargeCounterMah(bm: BatteryManager): Int? {
        val raw = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
        if (raw == Int.MIN_VALUE || raw <= 0) return null
        return if (raw > 100_000) raw / 1000 else raw
    }

    /** Cycle count: public API on Android 14+, else Samsung's sysfs file when readable. */
    fun cycleCount(context: Context): Int? {
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            val i = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val c = i?.getIntExtra(BatteryManager.EXTRA_CYCLE_COUNT, -1) ?: -1
            if (c >= 0) return c
        }
        return readSys("battery_cycle")?.toIntOrNull()
    }

    /** Full capacity learned by the fuel gauge (Samsung), in mAh, when the phone lets apps read it. */
    fun gaugeFullCapacityMah(): Int? = readSys("fg_fullcapnom")?.toIntOrNull()?.takeIf { it > 500 }

    private fun readSys(name: String): String? = try {
        java.io.File("/sys/class/power_supply/battery/$name").readText().trim().ifEmpty { null }
    } catch (_: Throwable) {
        null
    }

    /** The capacity the maker declares for this phone, from the system power profile. */
    fun designCapacityMah(context: Context): Int? = try {
        val cls = Class.forName("com.android.internal.os.PowerProfile")
        val profile = cls.getConstructor(Context::class.java).newInstance(context)
        val mah = cls.getMethod("getBatteryCapacity").invoke(profile) as Double
        if (mah > 500) mah.toInt() else null
    } catch (_: Throwable) {
        null
    }
}

/**
 * Wear model: a full 0→100% charge counts as one cycle. Charging above 80% stresses
 * lithium cells more, so each percent above 80 counts up to twice as much at 100%.
 */
object Wear {
    fun cycles(fromLevel: Int, toLevel: Int): Double {
        if (toLevel <= fromLevel) return 0.0
        var total = 0.0
        for (p in fromLevel until toLevel) {
            val weight = if (p < 80) 1.0 else 1.0 + (p - 80 + 1) / 20.0
            total += weight / 100.0
        }
        return total
    }
}
