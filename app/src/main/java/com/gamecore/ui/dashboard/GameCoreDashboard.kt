package com.gamecore.ui.dashboard

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gamecore.runtime.GameMode

private val GcBg = Color(0xFF060508)
private val GcPanel = Color(0xD9160C11)
private val GcCrimson = Color(0xFFFF4D63)
private val GcActive = Color(0xFF3DDC84)
private val GcBright = Color(0xFFFF6B7D)
private val GcText = Color(0xFFF4EEF0)
private val GcMuted = Color(0xFFB9AEB2)

/** Same colours as the in-game overlay, so a mode looks the same in both places. */
private fun GameMode.tint(): Color = when (this) {
    GameMode.OVERCLOCK -> Color(0xFFFF4558)
    GameMode.DIABLO -> Color(0xFFFF7A1A)
    GameMode.PERFORMANCE -> Color(0xFFFFC41F)
    GameMode.STANDARD -> Color(0xFF3D8BFF)
    GameMode.POWER_SAVER -> Color(0xFF2ED573)
    GameMode.ULTRA_POWER_SAVER -> Color(0xFF19D3C5)
}

/** Plain statement of what each mode does. Overclock and Diablo raise clock floors with root only. */
private fun GameMode.note(): String = when (this) {
    GameMode.OVERCLOCK -> "Game Mode performance. With root: CPU and GPU held at the stock top clock and the highest refresh rate."
    GameMode.DIABLO -> "Game Mode performance. With root: CPU and GPU minimum raised to about 90% of the top clock."
    GameMode.PERFORMANCE -> "Asks Android's Game Mode for performance."
    GameMode.STANDARD -> "System default, nothing is requested."
    GameMode.POWER_SAVER -> "Asks Android's Game Mode to save battery."
    GameMode.ULTRA_POWER_SAVER -> "Same battery request as Power Saver."
}

/**
 * Compose recreation of the supplied Main.dc.html artboard, with later GameCore layout decisions.
 *
 * [liveStatus] maps PING / TEMP / CPU / GPU to display text; anything missing shows a dash so an
 * unavailable reading is never invented. [overlayOn] is the real state of the overlay service.
 * [currentMode] is the saved mode. It is read-only here: the mode is changed from the in-game
 * overlay. [gameDetails] holds the real package data of the selected game; the caller loads it
 * when [onGameSelected] reports a new selection.
 *
 * [background] is the picture or video behind the whole screen: the selected game's own if it has
 * one, else the all-games one. The Background panel reports picks and removals through
 * [onPickBackground] and [onClearBackground] (`forAll` false means the selected game).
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
    rootActive: Boolean = false,
    shizukuActive: Boolean = false,
    onRootDot: () -> Unit = {},
    onShizukuDot: () -> Unit = {},
    overlayOn: Boolean = false,
    liveStatus: Map<String, String> = emptyMap(),
    currentMode: GameMode = GameMode.STANDARD,
    gameDetails: GameDetails? = null,
    hasUsageAccess: Boolean = false,
    onGameSelected: (String?) -> Unit = {},
    background: BackgroundMedia? = null,
    gameHasOwnBackground: Boolean = false,
    allGamesHaveBackground: Boolean = false,
    onPickBackground: (forAll: Boolean) -> Unit = {},
    onClearBackground: (forAll: Boolean) -> Unit = {},
    onPickDashboardAudio: () -> Unit = {},
    onClearDashboardAudio: () -> Unit = {},
    onToggleDashboardAudio: () -> Unit = {},
    onToggleDashboardRepeat: () -> Unit = {},
    dashboardAudioEnabled: Boolean = true,
    dashboardRepeatOne: Boolean = false,
    dashboardAudioCount: Int = 0,
    dashboardAudioNames: List<String> = emptyList()
) {
    var selectedGame by remember(games) { mutableIntStateOf(0) }
    val hasGame = games.getOrNull(selectedGame) != null || activeGame != null
    val selectedGameName = games.getOrNull(selectedGame) ?: activeGame ?: "NO GAME SELECTED"
    // The caller loads the details of whatever is selected.
    LaunchedEffect(selectedGame, games) { onGameSelected(games.getOrNull(selectedGame)) }
    // The tint follows the saved mode and fades to the new one when the overlay changes it.
    val modeTint by animateColorAsState(currentMode.tint(), tween(520), label = "modeTint")
    var backgroundPanelOpen by remember { mutableStateOf(false) }
    var settingsPanelOpen by remember { mutableStateOf(false) }

    BoxWithConstraints(Modifier.fillMaxSize().background(GcBg)) {
        val scale = minOf(maxWidth / 960f, maxHeight / 432f)
        fun u(value: Int): Dp = (value * scale.value).dp
        val panelHeight = maxHeight - u(96)
        val leftWidth = u(252)
        val rightWidth = u(216)

        // Custom picture or video, dimmed so the controls stay readable on top of it.
        BackgroundMediaLayer(background, Modifier.fillMaxSize())
        if (background != null) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .4f)))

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
            Spacer(Modifier.width(u(18)))
            TextButton(
                onClick = { settingsPanelOpen = true },
                contentPadding = PaddingValues(horizontal = u(12), vertical = 0.dp)
            ) {
                Text("⚙ SETTINGS", color = GcBright, fontSize = (11 * scale.value).sp, fontWeight = FontWeight.Bold, letterSpacing = (.8 * scale.value).sp)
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
                .width(leftWidth).height(panelHeight - u(8))
                .clip(LeftPanelShape)
                .background(Brush.linearGradient(listOf(Color(0x2BFFFFFF), Color(0x10150A0F), Color(0x22B90D31))))
                .border(1.dp, GcBright.copy(alpha = 0.42f), LeftPanelShape)
        ) {
            Column(Modifier.fillMaxSize().padding(start = u(16), end = u(28), top = u(10), bottom = u(8))) {
                SectionEyebrow("GAMES", scale.value)
                Spacer(Modifier.height(u(5)))
                // Every game is listed; the list scrolls inside the panel and LIVE STATUS stays pinned below.
                Column(Modifier.weight(0.72f).fillMaxWidth().verticalScroll(rememberScrollState())) {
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
                val statusContext = LocalContext.current
                Column(verticalArrangement = Arrangement.spacedBy(u(5))) {
                    statusItems.chunked(2).forEach { rowItems ->
                        Row(horizontalArrangement = Arrangement.spacedBy(u(6))) {
                            rowItems.forEach { (label, value) ->
                                // A dash with a known reason can be tapped to read it.
                                val note = if (value == "—") liveStatus[label + "_NOTE"] else null
                                Column(
                                    Modifier.weight(1f).height(u(43))
                                        .clip(CutCornerShapeSmall).background(Color.White.copy(alpha = .055f))
                                        .clickable(enabled = note != null) {
                                            android.widget.Toast.makeText(statusContext, "$label: $note", android.widget.Toast.LENGTH_LONG).show()
                                        }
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

        // Centre: the real details of the selected game, and the saved mode (changed in the overlay).
        // No box around them: a soft dark glow behind the text keeps it readable over any background.
        if (background != null) {
            Box(
                Modifier.align(Alignment.Center).offset(x = u(-18), y = u(-4)).size(u(380), u(300))
                    .background(Brush.radialGradient(listOf(Color.Black.copy(alpha = .5f), Color.Transparent)))
            )
        }
        GameDetailsCard(
            name = selectedGameName,
            hasGame = hasGame,
            details = gameDetails,
            hasUsageAccess = hasUsageAccess,
            mode = currentMode,
            tint = modeTint,
            scale = scale.value,
            modifier = Modifier.align(Alignment.Center).offset(x = u(-18), y = u(-4)).width(u(300))
        )

        // Right selected game and launch action.
        Column(
            Modifier.align(Alignment.CenterEnd).padding(end = u(22)).width(rightWidth),
            horizontalAlignment = Alignment.Start
        ) {
            Text("SELECTED GAME", color = GcBright, fontSize = (10 * scale.value).sp, fontWeight = FontWeight.Bold, letterSpacing = (2 * scale.value).sp)
            Text(selectedGameName, color = GcText, fontSize = (22 * scale.value).sp, lineHeight = (26 * scale.value).sp, fontWeight = FontWeight.Black, fontStyle = FontStyle.Italic, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text("${currentMode.label} mode", color = modeTint, fontSize = (11 * scale.value).sp, fontWeight = FontWeight.SemiBold)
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
            // Green: that access works right now. Red: it does not. Tap an entry to see why or to ask for it.
            listOf(
                Triple("KERNELSU", rootActive, onRootDot),
                Triple("SHIZUKU", shizukuActive, onShizukuDot)
            ).forEach { (name, active, onTap) ->
                val dot by animateColorAsState(if (active) GcActive else GcCrimson, tween(300), label = "dot$name")
                Row(
                    Modifier.clip(RoundedCornerShape(u(4))).clickable(onClick = onTap).padding(horizontal = u(4), vertical = u(6)),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(u(5))
                ) {
                    Box(Modifier.size(u(6)).clip(RoundedCornerShape(50)).background(dot))
                    Text(name, color = Color(0xFFD8CCD0), fontSize = (8 * scale.value).sp, fontWeight = FontWeight.SemiBold, letterSpacing = (.7 * scale.value).sp)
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

        // Background panel: a picture or video for the selected game, or for all games. Outside tap closes it.
        AnimatedVisibility(visible = backgroundPanelOpen, enter = fadeIn(tween(160)), exit = fadeOut(tween(120)), modifier = Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .6f)).clickable { backgroundPanelOpen = false })
                val gameName = games.getOrNull(selectedGame)
                Column(
                    Modifier.align(Alignment.Center).width(u(430))
                        .clip(CutCornerShapeLarge)
                        .background(Brush.linearGradient(listOf(Color(0xF2200D15), Color(0xF2120A0E))))
                        .border(1.dp, GcBright.copy(alpha = .5f), CutCornerShapeLarge)
                        .clickable(indication = null, interactionSource = remember { MutableInteractionSource() }) {}
                        .padding(u(18)),
                    verticalArrangement = Arrangement.spacedBy(u(10))
                ) {
                    SectionEyebrow("BACKGROUND", scale.value)
                    Text("Pick a picture or a video. Videos play muted and loop.", color = GcMuted, fontSize = (10 * scale.value).sp)
                    BackgroundRow(
                        title = "THIS GAME",
                        detail = when {
                            gameName == null -> "Select a game on the left first"
                            gameHasOwnBackground -> "$gameName has its own background"
                            allGamesHaveBackground -> "$gameName uses the all-games background"
                            else -> "Nothing set for $gameName"
                        },
                        enabled = gameName != null,
                        hasCustom = gameHasOwnBackground,
                        scale = scale.value,
                        onChoose = { backgroundPanelOpen = false; onPickBackground(false) },
                        onRemove = { onClearBackground(false) }
                    )
                    BackgroundRow(
                        title = "ALL GAMES",
                        detail = if (allGamesHaveBackground) "Shown for every game without its own" else "Nothing set",
                        enabled = true,
                        hasCustom = allGamesHaveBackground,
                        scale = scale.value,
                        onChoose = { backgroundPanelOpen = false; onPickBackground(true) },
                        onRemove = { onClearBackground(true) }
                    )
                    Text(
                        "The file is copied into GameCore's private storage (up to 250 MB), so it still works if you delete the original.",
                        color = GcMuted.copy(alpha = .8f), fontSize = (9 * scale.value).sp
                    )
                }
            }
        }
        AnimatedVisibility(visible = settingsPanelOpen, enter = fadeIn(tween(160)), exit = fadeOut(tween(120)), modifier = Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .72f)).clickable { settingsPanelOpen = false })
                Column(
                    Modifier.align(Alignment.Center).widthIn(min = u(300), max = u(560))
                        .fillMaxWidth(.82f).verticalScroll(rememberScrollState())
                        .clip(CutCornerShapeLarge)
                        .background(Brush.linearGradient(listOf(Color(0xF2221019), Color(0xF20D090D))))
                        .border(1.dp, GcBright.copy(alpha = .58f), CutCornerShapeLarge)
                        .clickable(indication = null, interactionSource = remember { MutableInteractionSource() }) {}
                        .padding(u(20)),
                    verticalArrangement = Arrangement.spacedBy(u(9))
                ) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            SectionEyebrow("CONTROL CENTER", scale.value)
                            Text("GAMECORE SETTINGS", color = GcText, fontSize = (19 * scale.value).sp, fontWeight = FontWeight.Black)
                        }
                        TextButton(onClick = { settingsPanelOpen = false }) { Text("CLOSE", color = GcBright) }
                    }
                    Text("SYSTEM ACCESS", color = GcMuted, fontSize = (9 * scale.value).sp, fontWeight = FontWeight.Bold, letterSpacing = (1.4 * scale.value).sp)
                    SettingsAction("ROOT", "Root permission and shell status", scale.value) { settingsPanelOpen = false; onRoot() }
                    SettingsAction("SHIZUKU", "Service connection and authorization", scale.value) { settingsPanelOpen = false; onShizuku() }
                    Text("GAMECORE", color = GcMuted, fontSize = (9 * scale.value).sp, fontWeight = FontWeight.Bold, letterSpacing = (1.4 * scale.value).sp)
                    SettingsAction("BOOST", "Performance and booster configuration", scale.value) { settingsPanelOpen = false; onBooster() }
                    SettingsAction("BACKGROUND", "Choose a dashboard or game background", scale.value) { settingsPanelOpen = false; backgroundPanelOpen = true }
                    SettingsAction("LIBRARY", "Installed apps and game classification", scale.value) { settingsPanelOpen = false; onLibrary() }
                    Text("DASHBOARD AUDIO", color = GcMuted, fontSize = (9 * scale.value).sp, fontWeight = FontWeight.Bold, letterSpacing = (1.4 * scale.value).sp)
                    Text(
                        if (dashboardAudioCount == 0) "No tracks in playlist" else "$dashboardAudioCount tracks in playlist",
                        color = GcText, fontSize = (10 * scale.value).sp
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(u(6))) {
                        PanelButton("ADD TRACKS", true, true, scale.value) {
                            settingsPanelOpen = false
                            onPickDashboardAudio()
                        }
                        if (dashboardAudioCount > 0) {
                            PanelButton(if (dashboardAudioEnabled) "PAUSE" else "PLAY", true, false, scale.value, onToggleDashboardAudio)
                            PanelButton("CLEAR", true, false, scale.value, onClearDashboardAudio)
                        }
                    }
                    if (dashboardAudioCount > 0) {
                        Text(
                            if (dashboardRepeatOne) "REPEAT ONE · Current track loops"
                            else "REPEAT ALL · Playlist cycles continuously",
                            color = GcBright, fontSize = (9 * scale.value).sp, fontWeight = FontWeight.Bold
                        )
                        PanelButton(if (dashboardRepeatOne) "REPEAT: ONE" else "REPEAT: ALL", true, false, scale.value, onToggleDashboardRepeat)
                        dashboardAudioNames.take(4).forEachIndexed { index, name ->
                            Text(
                                "\${if (index == 0) "♫" else "·"} $name",
                                color = if (index == 0) GcBright else GcMuted,
                                fontSize = (9 * scale.value).sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (dashboardAudioCount > 4) Text("+ \${dashboardAudioCount - 4} more tracks", color = GcMuted, fontSize = (8 * scale.value).sp)
                    }
                    Text(
                        if (dashboardAudioCount == 0) "Select multiple audio files from your phone."
                        else if (dashboardAudioEnabled) "Playing while the dashboard is visible."
                        else "Playback paused. Tap PLAY to resume.",
                        color = GcMuted.copy(alpha = .8f), fontSize = (9 * scale.value).sp
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingsAction(title: String, detail: String, scale: Float, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(CutCornerShapeSmall)
            .background(Color.White.copy(alpha = .055f))
            .clickable(onClick = onClick)
            .padding(horizontal = (12 * scale).dp, vertical = (9 * scale).dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = GcBright, fontSize = (10 * scale).sp, fontWeight = FontWeight.Bold, letterSpacing = (1 * scale).sp)
            Text(detail, color = GcMuted, fontSize = (9 * scale).sp)
        }
        Text("›", color = GcBright, fontSize = (20 * scale).sp)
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
private fun GameDetailsCard(
    name: String,
    hasGame: Boolean,
    details: GameDetails?,
    hasUsageAccess: Boolean,
    mode: GameMode,
    tint: Color,
    scale: Float,
    modifier: Modifier
) {
    fun u(value: Int): Dp = (value * scale).dp
    val textShadow = Shadow(Color.Black.copy(alpha = .9f), Offset(0f, 2f), 7f)
    CompositionLocalProvider(LocalTextStyle provides LocalTextStyle.current.copy(shadow = textShadow)) {
    Column(modifier.padding(horizontal = u(6), vertical = u(6))) {
        SectionEyebrow("GAME DETAILS", scale)
        Spacer(Modifier.height(u(9)))
        if (!hasGame) {
            Text("No game selected", color = GcText, fontSize = (15 * scale).sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(u(4)))
            Text("Open Library to scan your apps, then pick a game on the left.", color = GcMuted, fontSize = (10 * scale).sp)
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val icon = details?.icon
                if (icon != null) {
                    Image(
                        icon.asImageBitmap(),
                        contentDescription = "$name icon",
                        modifier = Modifier.size(u(42)).clip(RoundedCornerShape(u(9)))
                    )
                } else {
                    Box(
                        Modifier.size(u(42)).clip(OctagonShape).background(Brush.linearGradient(listOf(Color(0xFF8F1D3C), Color(0xFF260A16)))),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(name.take(1).uppercase(), color = Color.White, fontSize = (17 * scale).sp, fontWeight = FontWeight.Black)
                    }
                }
                Spacer(Modifier.width(u(11)))
                Column(Modifier.weight(1f)) {
                    Text(name, color = GcText, fontSize = (16 * scale).sp, fontWeight = FontWeight.Black, fontStyle = FontStyle.Italic, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(details?.packageName ?: "", color = GcMuted, fontSize = (9 * scale).sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Spacer(Modifier.height(u(11)))
            val usedAt = details?.lastUsedAt
            val lastPlayed = when {
                !hasUsageAccess -> "Needs Usage Access"
                usedAt == null -> "—"
                else -> formatLastUsed(usedAt)
            }
            val fields = listOf(
                "VERSION" to (details?.versionName ?: "—"),
                "TARGET" to (details?.targetSdk?.let { "API $it" } ?: "—"),
                "APK SIZE" to formatApkSize(details?.apkSizeBytes),
                "INSTALLED" to formatDate(details?.installedAt),
                "UPDATED" to formatDate(details?.updatedAt),
                "LAST PLAYED" to lastPlayed
            )
            Column(verticalArrangement = Arrangement.spacedBy(u(7))) {
                fields.chunked(2).forEach { pair ->
                    Row(horizontalArrangement = Arrangement.spacedBy(u(10))) {
                        pair.forEach { (label, value) ->
                            Column(Modifier.weight(1f)) {
                                Text(label, color = GcMuted, fontSize = (8 * scale).sp, letterSpacing = (1.1 * scale).sp)
                                Text(value, color = GcText, fontSize = (12 * scale).sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(u(11)))
        Box(Modifier.fillMaxWidth().height(1.dp).background(Color.White.copy(alpha = .12f)))
        Spacer(Modifier.height(u(9)))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(u(7))) {
            Box(Modifier.size(u(8)).clip(RoundedCornerShape(50)).background(tint))
            Text("MODE", color = GcMuted, fontSize = (9 * scale).sp, fontWeight = FontWeight.Bold, letterSpacing = (1.6 * scale).sp)
            Text(mode.label.uppercase(), color = tint, fontSize = (13 * scale).sp, fontWeight = FontWeight.Black, fontStyle = FontStyle.Italic, letterSpacing = (1 * scale).sp)
        }
        Spacer(Modifier.height(u(3)))
        Text(mode.note(), color = GcMuted, fontSize = (9 * scale).sp)
        Text("Change it from the in-game overlay.", color = GcMuted.copy(alpha = .75f), fontSize = (9 * scale).sp)
    }
    }
}

/** One line of the Background panel: what is set, and the buttons to change or remove it. */
@Composable
private fun BackgroundRow(
    title: String,
    detail: String,
    enabled: Boolean,
    hasCustom: Boolean,
    scale: Float,
    onChoose: () -> Unit,
    onRemove: () -> Unit
) {
    fun u(value: Int): Dp = (value * scale).dp
    Row(
        Modifier.fillMaxWidth().clip(CutCornerShapeSmall).background(Color.White.copy(alpha = .06f)).padding(horizontal = u(12), vertical = u(8)),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(u(8))
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = GcBright, fontSize = (9 * scale).sp, fontWeight = FontWeight.Bold, letterSpacing = (1.6 * scale).sp)
            Text(detail, color = if (enabled) GcText else GcMuted, fontSize = (11 * scale).sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (hasCustom) PanelButton("REMOVE", true, false, scale, onRemove)
        PanelButton(if (hasCustom) "CHANGE" else "CHOOSE", enabled, true, scale, onChoose)
    }
}

@Composable
private fun PanelButton(label: String, enabled: Boolean, filled: Boolean, scale: Float, onClick: () -> Unit) {
    val shape = RoundedCornerShape((6 * scale).dp)
    Box(
        Modifier.heightIn(min = 48.dp).clip(shape)
            .background(if (filled && enabled) GcCrimson.copy(alpha = .85f) else Color.White.copy(alpha = .08f))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = (12 * scale).dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            label,
            color = if (enabled) Color.White else GcMuted.copy(alpha = .5f),
            fontSize = (10 * scale).sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = (1 * scale).sp
        )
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
