package com.gamecore.recognition
import android.content.pm.ApplicationInfo
import com.gamecore.data.models.DetectedApp
class AppClassifier { fun classify(info:ApplicationInfo,label:String)=DetectedApp(info.packageName,label,info.category==ApplicationInfo.CATEGORY_GAME) }
