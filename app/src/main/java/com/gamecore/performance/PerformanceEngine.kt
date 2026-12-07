package com.gamecore.performance
import com.gamecore.domain.models.*
interface PerformanceEngine { suspend fun apply(mode:PerformanceMode):OperationResult; suspend fun restore():OperationResult }
