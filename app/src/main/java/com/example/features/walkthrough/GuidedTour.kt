package com.example.features.walkthrough

import com.example.ui.theme.AppShapes

import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.example.ui.theme.FilterSelectionBlue

/** Where the narrated guided tour is. Navigation follows [current] (see MainContainerScreen). */
object GuidedTourManager {
    var stops by mutableStateOf<List<TourStop>>(emptyList())
        private set
    var index by mutableStateOf<Int?>(null)
        private set

    val current: TourStop? get() = index?.let { stops.getOrNull(it) }
    val isActive: Boolean get() = current != null

    fun start(aiEnabled: Boolean) {
        SpotlightTourManager.dismissTour()
        stops = GuidedTourScript.stopsFor(aiEnabled)
        index = 0
    }

    fun next() {
        val i = index ?: return
        index = if (i + 1 < stops.size) i + 1 else null
    }

    fun back() {
        val i = index ?: return
        index = (i - 1).coerceAtLeast(0)
    }

    /** Jumps to the first stop of the next section; ends the tour after the last one. */
    fun skipSection() {
        val i = index ?: return
        val section = stops[i].section
        val nextIndex = (i + 1 until stops.size).firstOrNull { stops[it].section != section }
        index = nextIndex
    }

    fun exit() {
        index = null
    }

    /** 1-based position of the current stop within its section, and the section's size. */
    fun positionInSection(): Pair<Int, Int> {
        val stop = current ?: return 0 to 0
        val inSection = stops.filter { it.section == stop.section }
        return (inSection.indexOf(stop) + 1) to inSection.size
    }
}

/**
 * Speaks [text] whenever [key] changes, unless [muted] or [paused]. The voice stops when the text
 * goes away, when the app leaves the screen (backgrounded or screen off), and on dispose.
 */
@Composable
fun TourVoice(
    key: String?,
    text: String?,
    muted: Boolean,
    paused: Boolean,
    onSpeakingChanged: (Boolean) -> Unit = {},
    onAvailability: (Boolean) -> Unit = {},
    onBackgrounded: () -> Unit = {}
) {
    val context = LocalContext.current
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val latestSpeaking by rememberUpdatedState(onSpeakingChanged)
    val narrator = remember {
        TourNarrator(context) { speaking -> mainHandler.post { latestSpeaking(speaking) } }
    }
    DisposableEffect(Unit) {
        onDispose { narrator.shutdown() }
    }
    LaunchedEffect(key, text, muted, paused) {
        if (key == null || text.isNullOrBlank() || muted || paused) {
            narrator.stop()
        } else {
            narrator.speak(text, key)
        }
        // The engine reports availability once it has started up
        kotlinx.coroutines.delay(1200)
        onAvailability(narrator.isAvailable)
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    val latestBackgrounded by rememberUpdatedState(onBackgrounded)
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                narrator.stop()
                latestBackgrounded()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
}

/**
 * What to highlight for [stop]: its own anchor as soon as it is on screen. If it still isn't
 * after a moment (no records yet, a card switched off), its fallback, then the section's tab.
 */
@Composable
fun rememberTourHighlight(stop: TourStop): Rect? {
    var settled by remember(stop.id) { mutableStateOf(false) }
    LaunchedEffect(stop.id) {
        kotlinx.coroutines.delay(1500)
        settled = true
    }
    val own = TourAnchors.boundsOf(stop.anchor)
    if (own != null || stop.anchor == null || !settled) return own
    return TourAnchors.boundsOf(stop.fallbackAnchor) ?: TourAnchors.boundsOf(stop.section.tabAnchor)
}

/** The narrated tour's overlay: optional spotlight, caption card and playback controls. */
@Composable
fun GuidedTourOverlay(
    stop: TourStop,
    stopNumber: Int,
    stopCount: Int,
    positionInSection: Pair<Int, Int>,
    targetBounds: Rect?,
    isPlaying: Boolean,
    isMuted: Boolean,
    voiceAvailable: Boolean,
    onTogglePlay: () -> Unit,
    onToggleMute: () -> Unit,
    onBack: () -> Unit,
    onNext: () -> Unit,
    onSkipSection: () -> Unit,
    onExit: () -> Unit
) {
    val density = LocalDensity.current
    val configuration = LocalConfiguration.current
    val screenHeightPx = with(density) { configuration.screenHeightDp.dp.toPx() }
    val isLast = stopNumber == stopCount
    // Anchors report bounds in root coordinates; draw them relative to this overlay
    var origin by remember { mutableStateOf(Offset.Zero) }
    val targetBounds = targetBounds?.translate(-origin.x, -origin.y)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onGloballyPositioned { origin = it.positionInRoot() }
            .testTag("guided_tour_overlay")
            .clickable(indication = null, interactionSource = remember { MutableInteractionSource() }) { }
    ) {
        // Lighter dimming without a target, so the screen being described stays readable
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
        ) {
            drawRect(Color.Black.copy(alpha = if (targetBounds != null) 0.62f else 0.38f))
            targetBounds?.let { raw ->
                val pad = 8.dp.toPx()
                val r = Rect(
                    (raw.left - pad).coerceAtLeast(4f), (raw.top - pad).coerceAtLeast(4f),
                    (raw.right + pad).coerceAtMost(size.width - 4f), (raw.bottom + pad).coerceAtMost(size.height - 4f)
                )
                drawRoundRect(Color.Black, Offset(r.left, r.top), Size(r.width, r.height), CornerRadius(16.dp.toPx()), blendMode = BlendMode.Clear)
                drawRoundRect(FilterSelectionBlue, Offset(r.left, r.top), Size(r.width, r.height), CornerRadius(16.dp.toPx()), style = Stroke(2.5.dp.toPx()))
            }
        }

        val cardAtTop = targetBounds != null && targetBounds.top > screenHeightPx * 0.5f
        Card(
            modifier = Modifier
                .align(if (cardAtTop) Alignment.TopCenter else Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = if (cardAtTop) 48.dp else 24.dp)
                .navigationBarsPadding()
                .testTag("guided_tour_card"),
            shape = AppShapes.Card,
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            elevation = CardDefaults.cardElevation(defaultElevation = 10.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                // Sections, current one highlighted, and exit
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Row(modifier = Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TourSection.entries.forEach { section ->
                            val selected = section == stop.section
                            Surface(
                                color = if (selected) FilterSelectionBlue.copy(alpha = 0.16f) else Color.Transparent,
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                Text(
                                    section.label,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                    color = if (selected) FilterSelectionBlue else MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                                )
                            }
                        }
                    }
                    IconButton(onClick = onExit, modifier = Modifier.size(32.dp).testTag("guided_tour_exit")) {
                        Icon(Icons.Default.Close, contentDescription = "Exit tour", modifier = Modifier.size(18.dp))
                    }
                }
                Spacer(modifier = Modifier.height(4.dp))
                LinearProgressIndicator(
                    progress = { stopNumber.toFloat() / stopCount },
                    color = FilterSelectionBlue,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    "${stop.section.label} · ${positionInSection.first} of ${positionInSection.second}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(stop.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Spacer(modifier = Modifier.height(4.dp))
                // Caption: the same words the voice reads
                Text(
                    stop.narration,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("guided_tour_caption")
                )
                if (!voiceAvailable) {
                    Text(
                        "Voice isn't available on this phone, so the tour shows captions only.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                }
                Spacer(modifier = Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onBack, enabled = stopNumber > 1, modifier = Modifier.testTag("guided_tour_back")) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Previous")
                    }
                    IconButton(onClick = onTogglePlay, enabled = voiceAvailable && !isMuted, modifier = Modifier.testTag("guided_tour_play")) {
                        Icon(
                            if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = if (isPlaying) "Pause voice" else "Play voice"
                        )
                    }
                    IconButton(onClick = onToggleMute, enabled = voiceAvailable, modifier = Modifier.testTag("guided_tour_mute")) {
                        Icon(
                            if (isMuted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                            contentDescription = if (isMuted) "Turn voice on" else "Mute voice"
                        )
                    }
                    Spacer(modifier = Modifier.weight(1f))
                    if (!isLast) {
                        TextButton(onClick = onSkipSection, modifier = Modifier.testTag("guided_tour_skip")) {
                            Text("Skip section")
                        }
                    }
                    Button(
                        onClick = onNext,
                        shape = AppShapes.Card,
                        colors = ButtonDefaults.buttonColors(containerColor = FilterSelectionBlue),
                        modifier = Modifier.testTag("guided_tour_next")
                    ) { Text(if (isLast) "Finish" else "Next", color = Color.White, fontWeight = FontWeight.SemiBold) }
                }
            }
        }
    }
}
