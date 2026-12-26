package com.gamecore.ui.dashboard

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gamecore.runtime.GameCoreSettings
import com.gamecore.runtime.GameMode

private val GcBg = Color(0xFF060508)
private val GcPanel = Color(0xD9160C11)
private val GcCrimson = Color(0xFFFF4D63)
private val GcBright = Color(0xFFFF6B7D)
private val GcText = Color(0xFFF4EEF0)
private val GcMuted = Color(0xFFB9AEB2)

private data class DashboardMode(
    val id: String,
    val title: String,
    val subtitle: String,
    val cpu: Int,
    val gpu: Int,
    val fan: Int,
    val root: Boolean
)

private val dashboardModes = listOf(
    DashboardMode("overclock", "Overclock", "Clocks pushed past stock", 5, 5, 4, true),
    DashboardMode("diablo", "Diablo", "Everything maxed, thermal guard on", 5, 5, 5, true),
    DashboardMode("performance", "Performance", "High clocks, built to last", 4, 4, 3, false),
    DashboardMode("standard", "Standard", "Balanced for everyday play", 3, 3, 2, false),
    DashboardMode("powersaver", "Power Saver", "Lower clocks, longer sessions", 2, 2, 1, false),
    DashboardMode("ultrasaver", "Ultra Power Saver", "Minimum clocks, maximum battery", 1, 1, 1, false)
)

private fun GameMode.dashboardId(): String = when (this) {
    GameMode.OVERCLOCK -> "overclock"
    GameMode.DIABLO -> "diablo"
    GameMode.PERFORMANCE -> "performance"
    GameMode.STANDARD -> "standard"
    GameMode.POWER_SAVER -> "powersaver"
    GameMode.ULTRA_POWER_SAVER -> "ultrasaver"
}

private fun gameModeFor(id: String): GameMode = when (id) {
    "overclock" -> GameMode.OVERCLOCK
    "diablo" -> GameMode.DIABLO
    "performance" -> GameMode.PERFORMANCE
    "powersaver" -> GameMode.POWER_SAVER
    "ultrasaver" -> GameMode.ULTRA_POWER_SAVER
    else -> GameMode.STANDARD
}

/**
 * Compose recreation of the supplied Main.dc.html artboard, with later GameCore layout decisions.
 *
 * [liveStatus] maps PING / TEMP / CPU / GPU to display text; anything missing shows a dash so an
 * unavailable reading is never invented. [overlayOn] is the real state of the overlay service.
 */
@Composable
fun GameCoreDashboard(
    games: List<String>,
    activeGame: String?,
    onRoot: () -> Unit,
    onShizuku: () -> Unit,
    onLibrary: () -> Unit,
    onOverlay: () -> Unit,
    onLaunch: (String?) -> Unit,
    onBooster: () -> Unit = {},
    overlayOn: Boolean = false,
    liveStatus: Map<String, String> = emptyMap()
) {
    val appContext = LocalContext.current
    // The picked mode is saved, so the overlay and the booster read the same choice.
    val settings = remember { GameCoreSettings(appContext) }
    var selectedGame by remember(games) { mutableIntStateOf(0) }
    var selectedModeId by remember { mutableStateOf(settings.load().selectedMode.dashboardId()) }
    var modePanelOpen by remember { mutableStateOf(false) }
    val selectedMode = dashboardModes.first { it.id == selectedModeId }
    val selectedGameName = games.getOrNull(selectedGame) ?: activeGame ?: "NO GAME SELECTED"

    BoxWithConstraints(Modifier.fillMaxSize().background(GcBg)) {
        val scale = minOf(maxWidth / 960f, maxHeight / 432f)
        fun u(value: Int): Dp = (value * scale.value).dp
        val panelHeight = maxHeight - u(96)
        val leftWidth = u(252)
        val rightWidth = u(216)

        // Faceted crimson ambient background from the original artboard.
        Box(Modifier.fillMaxSize().background(
            Brush.radialGradient(listOf(Color(0x553C0717), Color.Transparent), radius = maxWidth.value * 0.72f)
        ))
        Box(Modifier.fillMaxSize().background(
            Brush.radialGradient(listOf(Color(0x333D0617), Color.Transparent), center = androidx.compose.ui.geometry.Offset(maxWidth.value, 0f), radius = maxWidth.value * 0.55f)
        ))
        Box(Modifier.fillMaxSize().background(
            Brush.linearGradient(listOf(Color(0x08FFFFFF), Color.Transparent, Color(0x12C81437)))
        ))

        // Header.
        Row(
            Modifier.fillMaxWidth().height(u(50)).padding(horizontal = u(20)),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier.size(u(27)).clip(OctagonShape).background(Brush.linearGradient(listOf(GcBright, Color(0xFF8D0925)))),
                contentAlignment = Alignment.Center
            ) {
                Box(Modifier.size(u(10)).clip(OctagonShape).background(GcBg))
            }
            Spacer(Modifier.width(u(10)))
            Text("GAME", color = GcText, fontSize = (18 * scale.value).sp, fontWeight = FontWeight.Black, letterSpacing = (3.5 * scale.value).sp)
            Text("CORE", color = GcCrimson, fontSize = (18 * scale.value).sp, fontWeight = FontWeight.Black, letterSpacing = (3.5 * scale.value).sp)
            Spacer(Modifier.weight(1f))
            Column(horizontalAlignment = Alignment.End) {
                Text("MADE BY PRAJWAL", color = GcBright, fontSize = (10 * scale.value).sp, fontWeight = FontWeight.Bold, letterSpacing = (1.4 * scale.value).sp)
                Text("GAMECORE", color = GcMuted, fontSize = (9 * scale.value).sp, letterSpacing = (1.2 * scale.value).sp)
            }
            Spacer(Modifier.width(u(24)))
            TextButton(onClick = onRoot, contentPadding = PaddingValues(horizontal = u(7), vertical = 0.dp)) {
                Text("ROOT", color = GcBright, fontSize = (11 * scale.value).sp, fontWeight = FontWeight.Bold)
            }
            TextButton(onClick = onShizuku, contentPadding = PaddingValues(horizontal = u(7), vertical = 0.dp)) {
                Text("SHIZUKU", color = GcBright, fontSize = (11 * scale.value).sp, fontWeight = FontWeight.Bold)
            }
            TextButton(onClick = onBooster, contentPadding = PaddingValues(horizontal = u(7), vertical = 0.dp)) {
                Text("BOOST", color = GcBright, fontSize = (11 * scale.value).sp, fontWeight = FontWeight.Bold)
            }
            TextButton(onClick = onLibrary, contentPadding = PaddingValues(horizontal = u(7), vertical = 0.dp)) {
                Text("LIBRARY", color = GcBright, fontSize = (10 * scale.value).sp, fontWeight = FontWeight.Bold)
            }
            // Shows the real overlay state and toggles it, with a touch target of at least 48dp.
            Row(
                Modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(u(6)))
                    .clickable(onClick = onOverlay)
                    .padding(horizontal = u(10)),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(u(6))
            ) {
                Box(Modifier.size(u(7)).clip(RoundedCornerShape(50)).background(if (overlayOn) GcCrimson else Color.White.copy(alpha = .28f)))
                Text(
                    if (overlayOn) "OVERLAY ON" else "OVERLAY OFF",
                    color = if (overlayOn) GcBright else GcMuted,
                    fontSize = (10 * scale.value).sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        // Left tapered glass panel: installed games and honest telemetry placeholders.
        Box(
            Modifier.align(Alignment.TopStart).padding(start = 0.dp, top = u(56))
                .width(leftWidth).height(panelHeight - u(40))
                .clip(LeftPanelShape)
                .background(Brush.linearGradient(listOf(Color(0x2BFFFFFF), Color(0x10150A0F), Color(0x22B90D31))))
                .border(1.dp, GcBright.copy(alpha = 0.42f), LeftPanelShape)
        ) {
            Column(Modifier.fillMaxSize().padding(start = u(16), end = u(28), top = u(10), bottom = u(8))) {
                SectionEyebrow("GAMES", scale.value)
                Spacer(Modifier.height(u(5)))
                // Every game is listed; the list scrolls inside the panel and LIVE STATUS stays pinned below.
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
                    if (games.isEmpty()) {
                        Text("No games found", color = GcMuted, fontSize = (11 * scale.value).sp)
                        Text("Open Library to scan apps", color = GcMuted.copy(alpha = .75f), fontSize = (9 * scale.value).sp)
                    } else {
                        games.forEachIndexed { index, name ->
                            Row(
                                Modifier.fillMaxWidth().height(u(48)).clip(RoundedCornerShape(u(5)))
                                    .background(if (selectedGame == index) Color.White.copy(alpha = .10f) else Color.Transparent)
                                    .clickable { selectedGame = index },
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(Modifier.width(u(3)).fillMaxHeight().background(if (selectedGame == index) GcCrimson else Color.Transparent))
                                Spacer(Modifier.width(u(9)))
                                Box(Modifier.size(u(34)).clip(OctagonShape).background(
                                    Brush.linearGradient(if (index == 0) listOf(GcBright, Color(0xFF760D25)) else listOf(Color(0xFF8F1D3C), Color(0xFF260A16)))
                                ), contentAlignment = Alignment.Center) {
                                    Text(name.take(1).uppercase(), color = Color.White, fontSize = (15 * scale.value).sp, fontWeight = FontWeight.Black)
                                }
                                Spacer(Modifier.width(u(9)))
                                Text(name, color = if (selectedGame == index) Color.White else Color(0xFFCBBFC3), fontSize = (12 * scale.value).sp, fontWeight = if (selectedGame == index) FontWeight.Bold else FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(u(8)))
                SectionEyebrow("LIVE STATUS", scale.value)
                Spacer(Modifier.height(u(5)))
                val statusItems = listOf("PING", "TEMP", "CPU", "GPU").map { it to (liveStatus[it] ?: "—") }
                Column(verticalArrangement = Arrangement.spacedBy(u(5))) {
                    statusItems.chunked(2).forEach { rowItems ->
                        Row(horizontalArrangement = Arrangement.spacedBy(u(6))) {
                            rowItems.forEach { (label, value) ->
                                Column(
                                    Modifier.weight(1f).height(u(43))
                                        .clip(CutCornerShapeSmall).background(Color.White.copy(alpha = .055f))
                                        .padding(horizontal = u(7), vertical = u(4)),
                                    verticalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(label, color = GcMuted, fontSize = (8 * scale.value).sp, letterSpacing = (1.1 * scale.value).sp)
                                    Text(value, color = GcText, fontSize = (15 * scale.value).sp, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                    }
                }
            }
        }

        // Centre mode emblem, intentionally leaves the middle visually open.
        Box(
            Modifier.align(Alignment.Center).offset(x = u(-18), y = u(-10))
                .size(u(264)).clip(OctagonShape)
                .background(Brush.radialGradient(listOf(Color(0x553D0A1C), Color(0x11170A10), Color.Transparent)))
                .border(1.dp, GcCrimson.copy(alpha = .45f), OctagonShape)
                .clickable { modePanelOpen = true },
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("ACTIVE PROFILE", color = GcBright, fontSize = (9 * scale.value).sp, fontWeight = FontWeight.Bold, letterSpacing = (2 * scale.value).sp)
                Spacer(Modifier.height(u(7)))
                Text(selectedMode.title.uppercase(), color = GcText, fontSize = (22 * scale.value).sp, fontWeight = FontWeight.Black, fontStyle = FontStyle.Italic, letterSpacing = (1.1 * scale.value).sp)
                Spacer(Modifier.height(u(6)))
                Text(selectedMode.subtitle, color = GcMuted, fontSize = (9 * scale.value).sp)
                Spacer(Modifier.height(u(13)))
                Row(horizontalArrangement = Arrangement.spacedBy(u(18))) {
                    ModePips("CPU", selectedMode.cpu, scale.value)
                    ModePips("GPU", selectedMode.gpu, scale.value)
                    ModePips("FAN", selectedMode.fan, scale.value)
                }
                Spacer(Modifier.height(u(10)))
                Text("TAP TO CHANGE MODE  ⌄", color = GcBright, fontSize = (9 * scale.value).sp, fontWeight = FontWeight.Bold, letterSpacing = (1.2 * scale.value).sp)
            }
        }

        // Right selected game and launch action.
        Column(
            Modifier.align(Alignment.CenterEnd).padding(end = u(22)).width(rightWidth),
            horizontalAlignment = Alignment.Start
        ) {
            Text("SELECTED GAME", color = GcBright, fontSize = (10 * scale.value).sp, fontWeight = FontWeight.Bold, letterSpacing = (2 * scale.value).sp)
            Text(selectedGameName, color = GcText, fontSize = (22 * scale.value).sp, lineHeight = (26 * scale.value).sp, fontWeight = FontWeight.Black, fontStyle = FontStyle.Italic, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text("${selectedMode.title} mode", color = GcMuted, fontSize = (11 * scale.value).sp)
            Spacer(Modifier.height(u(13)))
            Box(
                Modifier.width(u(194)).height(u(49)).shadow(u(12), CutCornerShapeSmall)
                    .clip(LaunchShape)
                    .background(Brush.linearGradient(listOf(Color(0xFFD3182F), Color(0xFFA60D27), Color(0xFF6A0A1B))))
                    .clickable { onLaunch(games.getOrNull(selectedGame) ?: activeGame) },
                contentAlignment = Alignment.Center
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(u(10))) {
                    Text("▶", color = Color.White, fontSize = (16 * scale.value).sp)
                    Text("LAUNCH", color = Color.White, fontSize = (16 * scale.value).sp, fontWeight = FontWeight.Black, letterSpacing = (2.5 * scale.value).sp)
                }
            }
        }

        // Footer rails.
        Row(
            Modifier.align(Alignment.BottomStart).padding(bottom = u(0)).width(u(372)).height(u(40))
                .clip(LeftFooterShape).background(Color.White.copy(alpha = .065f))
                .padding(horizontal = u(18)),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(u(14))
        ) {
            listOf("KERNELSU", "SHIZUKU", "SAFETY GUARD").forEach {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(u(5))) {
                    Box(Modifier.size(u(5)).clip(RoundedCornerShape(50)).background(GcCrimson))
                    Text(it, color = Color(0xFFD8CCD0), fontSize = (8 * scale.value).sp, fontWeight = FontWeight.SemiBold, letterSpacing = (.7 * scale.value).sp)
                }
            }
        }
        Row(
            Modifier.align(Alignment.BottomEnd).width(u(372)).height(u(40))
                .clip(RightFooterShape).background(Color.White.copy(alpha = .065f))
                .padding(horizontal = u(18)),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.End
        ) {
            Text("↶  SYSTEM SETTINGS RESTORE ON EXIT", color = GcMuted, fontSize = (9 * scale.value).sp, letterSpacing = (.6 * scale.value).sp)
        }

        // Anchored six-profile selector, with outside-tap dismissal.
        AnimatedVisibility(
            visible = modePanelOpen,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize()
        ) {
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .42f)).clickable { modePanelOpen = false })
                Column(
                    Modifier.align(Alignment.Center).width(u(360)).clip(CutCornerShapeLarge)
                        .background(Brush.linearGradient(listOf(Color(0xE62B111B), Color(0xE615090F), Color(0xF01B0710))))
                        .border(1.dp, GcBright.copy(alpha = .7f), CutCornerShapeLarge)
                        .padding(u(14)),
                    verticalArrangement = Arrangement.spacedBy(u(10))
                ) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("SELECT MODE", color = GcBright, fontSize = (11 * scale.value).sp, fontWeight = FontWeight.Bold, letterSpacing = (2 * scale.value).sp)
                        Text("6 PROFILES", color = GcMuted, fontSize = (9 * scale.value).sp, letterSpacing = (1 * scale.value).sp)
                    }
                    dashboardModes.chunked(3).forEach { rowModes ->
                        Row(horizontalArrangement = Arrangement.spacedBy(u(8))) {
                            rowModes.forEach { mode ->
                                val selected = mode.id == selectedModeId
                                Column(
                                    Modifier.weight(1f).height(u(78))
                                        .clip(CutCornerShapeSmall)
                                        .background(if (selected) Brush.linearGradient(listOf(Color(0xA8FF4D63), Color(0xB5220A14))) else Brush.linearGradient(listOf(Color(0x442A2024), Color(0x88200D14))))
                                        .border(1.dp, if (selected) GcBright else Color.White.copy(alpha = .18f), CutCornerShapeSmall)
                                        .clickable {
                                            selectedModeId = mode.id
                                            modePanelOpen = false
                                            settings.save(settings.load().copy(selectedMode = gameModeFor(mode.id)))
                                        }
                                        .padding(u(5)),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Center
                                ) {
                                    Text(if (mode.root) "ROOT" else "PROFILE", color = if (mode.root) GcBright else GcMuted, fontSize = (7 * scale.value).sp, fontWeight = FontWeight.Bold, letterSpacing = (.8 * scale.value).sp)
                                    Text(mode.title.uppercase(), color = GcText, fontSize = (9 * scale.value).sp, fontWeight = FontWeight.Bold, maxLines = 2, lineHeight = (11 * scale.value).sp)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionEyebrow(text: String, scale: Float) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        Box(Modifier.width((14 * scale).dp).height(2.dp).background(GcCrimson))
        Text(text, color = GcBright, fontSize = (9 * scale).sp, fontWeight = FontWeight.Bold, letterSpacing = (1.8 * scale).sp)
    }
}

@Composable
private fun ModePips(label: String, count: Int, scale: Float) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, color = GcMuted, fontSize = (8 * scale).sp, fontWeight = FontWeight.Bold)
        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            repeat(5) { index ->
                Box(Modifier.width((8 * scale).dp).height((4 * scale).dp).clip(RoundedCornerShape(2.dp))
                    .background(if (index < count) GcBright else Color.White.copy(alpha = .16f)))
            }
        }
    }
}

private val OctagonShape = object : Shape {
    override fun createOutline(size: Size, layoutDirection: androidx.compose.ui.unit.LayoutDirection, density: androidx.compose.ui.unit.Density) =
        androidx.compose.ui.graphics.Outline.Generic(Path().apply {
            val cut = size.minDimension * .28f
            moveTo(cut, 0f); lineTo(size.width - cut, 0f); lineTo(size.width, cut)
            lineTo(size.width, size.height - cut); lineTo(size.width - cut, size.height)
            lineTo(cut, size.height); lineTo(0f, size.height - cut); lineTo(0f, cut); close()
        })
}
private fun polygonShape(builder: (Float, Float) -> Path): Shape = object : Shape {
    override fun createOutline(size: Size, layoutDirection: androidx.compose.ui.unit.LayoutDirection, density: androidx.compose.ui.unit.Density) =
        androidx.compose.ui.graphics.Outline.Generic(builder(size.width, size.height))
}
private val LeftPanelShape = polygonShape { w, h -> Path().apply { moveTo(0f,0f); lineTo(w,0f); lineTo(w - 20f,h); lineTo(0f,h); close() } }
private val LeftFooterShape = polygonShape { w, h -> Path().apply { moveTo(0f,0f); lineTo(w - 26f,0f); lineTo(w,h); lineTo(0f,h); close() } }
private val RightFooterShape = polygonShape { w, h -> Path().apply { moveTo(26f,0f); lineTo(w,0f); lineTo(w,h); lineTo(0f,h); close() } }
private val LaunchShape = polygonShape { w, h -> Path().apply { moveTo(18f,0f); lineTo(w,0f); lineTo(w,h); lineTo(0f,h); close() } }
private val CutCornerShapeSmall = polygonShape { w, h -> Path().apply { val cut = 9f; moveTo(0f,0f); lineTo(w-cut,0f); lineTo(w,cut); lineTo(w,h); lineTo(cut,h); lineTo(0f,h-cut); close() } }
private val CutCornerShapeLarge = polygonShape { w, h -> Path().apply { val cut = 18f; moveTo(0f,0f); lineTo(w-cut,0f); lineTo(w,cut); lineTo(w,h); lineTo(cut,h); lineTo(0f,h-cut); close() } }
