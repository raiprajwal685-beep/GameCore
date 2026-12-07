package com.gamecore.data.models
data class DetectedApp(val packageName:String,val label:String,val isGame:Boolean,val manuallyClassified:Boolean=false)
