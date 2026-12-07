package com.gamecore.performance
import com.gamecore.domain.models.OperationResult
interface RestoreManager { suspend fun restorePreviousState():OperationResult }
