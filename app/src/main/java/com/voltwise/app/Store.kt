package com.voltwise.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class ChargeSession(
    val start: Long,
    val end: Long,
    val startLevel: Int,
    val endLevel: Int,
    val mahIn: Double,            // charge that went in, measured
    val estCapacityMah: Int?,     // full capacity this session implies
    val wearCycles: Double,
    val avgCurrentMa: Int,
    val maxTempC: Float,
) {
    fun toJson() = JSONObject().apply {
        put("start", start); put("end", end); put("startLevel", startLevel); put("endLevel", endLevel)
        put("mahIn", mahIn); put("estCapacityMah", estCapacityMah ?: -1); put("wearCycles", wearCycles)
        put("avgCurrentMa", avgCurrentMa); put("maxTempC", maxTempC.toDouble())
    }

    companion object {
        fun fromJson(o: JSONObject) = ChargeSession(
            o.getLong("start"), o.getLong("end"), o.getInt("startLevel"), o.getInt("endLevel"),
            o.getDouble("mahIn"), o.getInt("estCapacityMah").takeIf { it > 0 }, o.getDouble("wearCycles"),
            o.getInt("avgCurrentMa"), o.getDouble("maxTempC").toFloat(),
        )
    }
}

data class DischargeSession(
    val start: Long,
    val end: Long,
    val startLevel: Int,
    val endLevel: Int,
    val screenOnMs: Long,
    val screenOffMs: Long,
    val screenOnDrop: Double,     // percent used with screen on
    val screenOffDrop: Double,    // percent used with screen off
) {
    val onRate get() = if (screenOnMs > 60_000) screenOnDrop / (screenOnMs / 3_600_000.0) else null
    val offRate get() = if (screenOffMs > 60_000) screenOffDrop / (screenOffMs / 3_600_000.0) else null

    fun toJson() = JSONObject().apply {
        put("start", start); put("end", end); put("startLevel", startLevel); put("endLevel", endLevel)
        put("screenOnMs", screenOnMs); put("screenOffMs", screenOffMs)
        put("screenOnDrop", screenOnDrop); put("screenOffDrop", screenOffDrop)
    }

    companion object {
        fun fromJson(o: JSONObject) = DischargeSession(
            o.getLong("start"), o.getLong("end"), o.getInt("startLevel"), o.getInt("endLevel"),
            o.getLong("screenOnMs"), o.getLong("screenOffMs"), o.getDouble("screenOnDrop"), o.getDouble("screenOffDrop"),
        )
    }
}

/** Settings in SharedPreferences, history as two small JSON files. */
class Store(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("voltwise", Context.MODE_PRIVATE)
    private val chargeFile = File(app.filesDir, "charge_sessions.json")
    private val dischargeFile = File(app.filesDir, "discharge_sessions.json")

    var alarmLevel: Int
        get() = prefs.getInt("alarmLevel", 80)
        set(v) = prefs.edit().putInt("alarmLevel", v).apply()

    var alarmEnabled: Boolean
        get() = prefs.getBoolean("alarmEnabled", true)
        set(v) = prefs.edit().putBoolean("alarmEnabled", v).apply()

    var tempAlarmC: Int
        get() = prefs.getInt("tempAlarmC", 45)
        set(v) = prefs.edit().putInt("tempAlarmC", v).apply()

    /** 0 means "use the value from the system power profile". */
    var designCapacityOverride: Int
        get() = prefs.getInt("designCapacity", 0)
        set(v) = prefs.edit().putInt("designCapacity", v).apply()

    fun designCapacity(): Int? =
        designCapacityOverride.takeIf { it > 0 } ?: Battery.designCapacityMah(app)

    fun chargeSessions(): List<ChargeSession> = readArray(chargeFile).map(ChargeSession::fromJson)
    fun dischargeSessions(): List<DischargeSession> = readArray(dischargeFile).map(DischargeSession::fromJson)

    fun add(s: ChargeSession) = append(chargeFile, s.toJson())
    fun add(s: DischargeSession) = append(dischargeFile, s.toJson())

    fun clearHistory() {
        chargeFile.delete(); dischargeFile.delete()
    }

    // Results carried over from another app (e.g. AccuBattery), entered once.
    var baseCapacityMah: Int
        get() = prefs.getInt("baseCapacity", 0)
        set(v) = prefs.edit().putInt("baseCapacity", v).apply()
    var basePercentCharged: Int      // how much charging that capacity was measured over
        get() = prefs.getInt("basePercent", 0)
        set(v) = prefs.edit().putInt("basePercent", v).apply()
    var baseCycles: Float
        get() = prefs.getFloat("baseCycles", 0f)
        set(v) = prefs.edit().putFloat("baseCycles", v).apply()
    var baseSince: Long             // when the imported tracking began
        get() = prefs.getLong("baseSince", 0L)
        set(v) = prefs.edit().putLong("baseSince", v).apply()
    var baseUntil: Long             // when it was imported
        get() = prefs.getLong("baseUntil", 0L)
        set(v) = prefs.edit().putLong("baseUntil", v).apply()

    /**
     * Health estimate: weighted average of the last 5 valid sessions (each weighted by the
     * percent it charged), blended with any imported baseline until enough sessions exist.
     */
    fun estimatedCapacity(): Int? {
        val good = chargeSessions().filter { it.estCapacityMah != null }.takeLast(5)
        var weight = good.sumOf { (it.endLevel - it.startLevel).toDouble() }
        var sum = good.sumOf { it.estCapacityMah!! * (it.endLevel - it.startLevel).toDouble() }
        if (baseCapacityMah > 0 && good.size < 5) {
            val w = basePercentCharged.coerceAtLeast(100) * (5 - good.size) / 5.0
            weight += w; sum += baseCapacityMah * w
        }
        return if (weight > 0) (sum / weight).toInt() else null
    }

    fun ownValidSessions() = chargeSessions().count { it.estCapacityMah != null }

    fun totalWearCycles(): Double = baseCycles + chargeSessions().sumOf { it.wearCycles }

    /** Wear per day over the last [days] days, counting imported wear spread evenly over its period. */
    fun cyclesPerDay(days: Int): Double? {
        val now = System.currentTimeMillis()
        val from = now - days * 86_400_000L
        var cycles = chargeSessions().filter { it.end >= from }.sumOf { it.wearCycles }
        var start = chargeSessions().firstOrNull()?.start ?: now
        if (baseCycles > 0 && baseSince > 0 && baseUntil > baseSince) {
            val overlap = (minOf(baseUntil, now) - maxOf(baseSince, from)).coerceAtLeast(0)
            cycles += baseCycles * overlap / (baseUntil - baseSince).toDouble()
            start = minOf(start, baseSince)
        }
        val spanDays = (now - maxOf(from, start)) / 86_400_000.0
        return if (spanDays >= 0.5) cycles / spanDays else null
    }

    /** Typical drain in %/h from recent discharges: (screen on, screen off, share of time screen on). */
    fun typicalDrain(): Triple<Double?, Double?, Double> {
        val recent = dischargeSessions().takeLast(10)
        val on = recent.sumOf { it.screenOnMs }; val off = recent.sumOf { it.screenOffMs }
        val onRate = if (on > 30 * 60_000) recent.sumOf { it.screenOnDrop } / (on / 3_600_000.0) else null
        val offRate = if (off > 60 * 60_000) recent.sumOf { it.screenOffDrop } / (off / 3_600_000.0) else null
        val share = if (on + off > 0) on.toDouble() / (on + off) else 0.3
        return Triple(onRate, offRate, share)
    }

    @Synchronized
    private fun append(file: File, o: JSONObject) {
        val arr = JSONArray()
        readArray(file).takeLast(499).forEach { arr.put(it) }
        arr.put(o)
        file.writeText(arr.toString())
    }

    private fun readArray(file: File): List<JSONObject> {
        if (!file.exists()) return emptyList()
        return try {
            val arr = JSONArray(file.readText())
            List(arr.length()) { arr.getJSONObject(it) }
        } catch (_: Exception) {
            emptyList()
        }
    }
}
