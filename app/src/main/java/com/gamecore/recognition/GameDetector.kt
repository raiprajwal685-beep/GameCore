package com.gamecore.recognition
import com.gamecore.data.models.DetectedApp
interface GameDetector { fun classifyInstalledApps():List<DetectedApp> }
