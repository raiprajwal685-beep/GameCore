package com.gamecore.performance
import com.gamecore.domain.models.OperationResult
interface OptimizationExecutor { suspend fun execute(operationId:String):OperationResult }
