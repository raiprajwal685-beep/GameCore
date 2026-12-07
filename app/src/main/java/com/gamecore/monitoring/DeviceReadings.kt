package com.gamecore.monitoring
import com.gamecore.monitoring.MetricAvailability
data class CpuReading(val availability:MetricAvailability,val usagePercent:Float?=null)
data class MemoryReading(val totalBytes:Long,val availableBytes:Long)
data class ThermalReading(val availability:MetricAvailability,val temperatureCelsius:Float?=null)
data class BatteryReading(val levelPercent:Int,val isCharging:Boolean)
data class FrameReading(val availability:MetricAvailability,val framesPerSecond:Float?=null)
