package com.gamecore.domain.models
sealed interface OperationResult { data object Success:OperationResult; data class RequiresPermission(val permission:String):OperationResult; data class Unsupported(val reason:String):OperationResult; data class Failed(val reason:String):OperationResult }
