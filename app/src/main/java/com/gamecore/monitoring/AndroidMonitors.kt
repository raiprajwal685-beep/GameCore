package com.gamecore.monitoring

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager

private fun Context.batteryIntent(): Intent? =
    registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))

/** Battery level and charge state from the sticky battery broadcast. No permission needed. */
class AndroidBatteryMonitor(private val context: Context) : BatteryMonitor {
    override fun read(): BatteryReading {
        val intent = context.batteryIntent()
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val percent = if (level >= 0 && scale > 0) level * 100 / scale else -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        return BatteryReading(percent, charging)
    }
}

/**
 * Battery pack temperature (the broadcast reports tenths of a degree Celsius).
 * This is the battery sensor only; it is not CPU or GPU temperature.
 */
class AndroidBatteryThermalMonitor(private val context: Context) : ThermalMonitor {
    override fun read(): ThermalReading {
        val tenths = context.batteryIntent()
            ?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) ?: Int.MIN_VALUE
        return if (tenths == Int.MIN_VALUE || tenths <= 0) {
            ThermalReading(MetricAvailability.UNAVAILABLE)
        } else {
            ThermalReading(MetricAvailability.AVAILABLE, tenths / 10f)
        }
    }
}

/** System memory from ActivityManager. No permission needed. */
class AndroidMemoryMonitor(private val context: Context) : MemoryMonitor {
    override fun read(): MemoryReading {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val info = ActivityManager.MemoryInfo()
        manager.getMemoryInfo(info)
        return MemoryReading(info.totalMem, info.availMem)
    }
}
