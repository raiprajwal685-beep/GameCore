package com.gamecore.performance
import com.gamecore.domain.models.PerformanceMode
class ModeManager { val modes=PerformanceMode.entries.sortedByDescending { it.rank } }
