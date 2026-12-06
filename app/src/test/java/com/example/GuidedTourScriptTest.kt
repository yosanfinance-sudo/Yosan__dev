package com.example

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.example.features.walkthrough.GuidedTourManager
import com.example.features.walkthrough.GuidedTourOverlay
import com.example.features.walkthrough.GuidedTourScript
import com.example.features.walkthrough.TourAnchors
import com.example.features.walkthrough.TourSection
import com.example.features.walkthrough.tourAnchor
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GuidedTourScriptTest {

    @get:Rule
    val composeRule = createComposeRule()

    @After
    fun tearDown() = GuidedTourManager.exit()

    @Test
    fun sectionsRunStatementsDashboardReportsSettings() {
        val order = GuidedTourScript.stops.map { it.section }.distinct()
        assertEquals(listOf(TourSection.STATEMENTS, TourSection.DASHBOARD, TourSection.REPORTS, TourSection.SETTINGS), order)
        // Sections are contiguous, and each opens with its overview
        TourSection.entries.forEach { section ->
            val indexes = GuidedTourScript.stops.withIndex().filter { it.value.section == section }.map { it.index }
            assertEquals(indexes.last() - indexes.first() + 1, indexes.size)
            assertTrue(GuidedTourScript.stops[indexes.first()].id.endsWith("_overview"))
        }
    }

    @Test
    fun stopsAreUniqueAndShortEnoughToSpeak() {
        val whitespace = Regex("""\s+""")
        val ids = GuidedTourScript.stops.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        GuidedTourScript.stops.forEach {
            // About 2.5 words a second: keep every line under ~20 seconds
            val words = it.narration.split(Regex("\\s+")).size
            assertTrue("${it.id} has $words words", words <= 48)
        }
    }

    @Test
    fun aiStopsOnlyWithAGeminiKey() {
        val withAi = GuidedTourScript.stopsFor(aiEnabled = true)
        val withoutAi = GuidedTourScript.stopsFor(aiEnabled = false)
        assertTrue(withAi.any { it.requiresAi })
        assertTrue(withoutAi.none { it.requiresAi })
        assertEquals(withAi.size - withAi.count { it.requiresAi }, withoutAi.size)
    }

    @Test
    fun narrationDocMatchesTheScript() {
        val doc = listOf(File("../docs/tour-narration.md"), File("docs/tour-narration.md")).first { it.exists() }.readText()
        GuidedTourScript.stops.forEach {
            assertTrue("docs/tour-narration.md is missing ${it.id}", doc.contains(it.narration))
        }
    }

    @Test
    fun everyStopHighlightsAnAnchorThatExistsOnAScreen() {
        val sources = File("src/main/java").takeIf { it.exists() } ?: File("app/src/main/java")
        val code = sources.walkTopDown()
            .filter { it.extension == "kt" && it.name != "GuidedTourScript.kt" }
            .joinToString("\n") { it.readText() }
        // Only the closing widget tip has nothing to point at: the widget is on the home screen
        assertEquals(listOf("settings_widget"), GuidedTourScript.stops.filter { it.anchor == null }.map { it.id })
        val anchorIds = GuidedTourScript.stops.flatMap { listOfNotNull(it.anchor, it.fallbackAnchor) } +
            TourSection.entries.map { it.tabAnchor }
        anchorIds.distinct().forEach { id ->
            val placed = code.contains("tourAnchor(\"$id\")") || code.contains("-> \"$id\"")
            assertTrue("No screen places the tour anchor $id", placed)
        }
    }

    @Test
    fun anchorsReportTheirBoundsAndForgetThemWhenTheyLeave() {
        var shown by mutableStateOf(true)
        composeRule.setContent {
            if (shown) Box(Modifier.size(40.dp).tourAnchor("test_anchor"))
        }
        composeRule.waitForIdle()
        assertNotNull(TourAnchors.boundsOf("test_anchor"))
        shown = false
        composeRule.waitForIdle()
        assertNull(TourAnchors.boundsOf("test_anchor"))
    }

    @Test
    fun managerMovesSkipsAndEnds() {
        GuidedTourManager.start(aiEnabled = false)
        assertEquals("statements_overview", GuidedTourManager.current?.id)
        GuidedTourManager.back()
        assertEquals(0, GuidedTourManager.index)
        GuidedTourManager.next()
        assertEquals(2 to 9, GuidedTourManager.positionInSection())
        GuidedTourManager.skipSection()
        assertEquals("dashboard_overview", GuidedTourManager.current?.id)
        GuidedTourManager.skipSection()
        assertEquals("reports_overview", GuidedTourManager.current?.id)
        GuidedTourManager.skipSection()
        assertEquals("settings_overview", GuidedTourManager.current?.id)
        GuidedTourManager.skipSection()
        assertFalse(GuidedTourManager.isActive)

        GuidedTourManager.start(aiEnabled = false)
        repeat(GuidedTourManager.stops.size) { GuidedTourManager.next() }
        assertFalse(GuidedTourManager.isActive)
    }

    @Test
    fun overlayShowsTheNarrationAsCaptionAndControlsWork() {
        val stop = GuidedTourScript.stops.first()
        var next = 0
        var mute = 0
        var exit = 0
        composeRule.setContent {
            GuidedTourOverlay(
                stop = stop, stopNumber = 1, stopCount = 41, positionInSection = 1 to 9,
                targetBounds = null, isPlaying = true, isMuted = false, voiceAvailable = true,
                onTogglePlay = {}, onToggleMute = { mute++ }, onBack = {}, onNext = { next++ },
                onSkipSection = {}, onExit = { exit++ }
            )
        }
        composeRule.onNodeWithTag("guided_tour_caption", useUnmergedTree = true).assertTextEquals(stop.narration)
        composeRule.onNodeWithTag("guided_tour_skip", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("guided_tour_next", useUnmergedTree = true).performClick()
        composeRule.onNodeWithTag("guided_tour_mute", useUnmergedTree = true).performClick()
        composeRule.onNodeWithTag("guided_tour_exit", useUnmergedTree = true).performClick()
        assertEquals(1, next)
        assertEquals(1, mute)
        assertEquals(1, exit)
    }
}
