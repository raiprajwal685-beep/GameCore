package com.gamecore.monitoring
/** Must report unavailable unless a real frame-rate source exists. */
interface FrameMonitor { fun read():FrameReading }
