package com.gamecore.domain.interfaces
import com.gamecore.domain.models.PerformanceMode
interface PerformanceProfileRepository { suspend fun getSelectedMode():PerformanceMode; suspend fun setSelectedMode(mode:PerformanceMode) }
