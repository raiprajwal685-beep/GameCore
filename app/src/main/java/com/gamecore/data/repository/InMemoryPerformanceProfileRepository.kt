package com.gamecore.data.repository
import com.gamecore.domain.interfaces.PerformanceProfileRepository
import com.gamecore.domain.models.PerformanceMode
/** Temporary in-memory implementation; replace with DataStore persistence. */
class InMemoryPerformanceProfileRepository:PerformanceProfileRepository { private var selected=PerformanceMode.PERFORMANCE; override suspend fun getSelectedMode()=selected; override suspend fun setSelectedMode(mode:PerformanceMode) { selected=mode } }
