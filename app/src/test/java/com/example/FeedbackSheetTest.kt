package com.example

import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import com.example.features.settings.FeedbackDraft
import com.example.features.settings.FeedbackEmail
import com.example.features.settings.FeedbackSheet
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FeedbackSheetTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun starsStartEmptyAndRatingIsOptional() {
        var sent: FeedbackDraft? = null
        composeTestRule.setContent {
            FeedbackSheet(initialCategory = "GENERAL", diagnostics = "v1 • Android", onDismiss = {}, onSend = { sent = it; null })
        }
        composeTestRule.onNodeWithTag("feedback_rating_label").assertTextEquals("Not rated")
        composeTestRule.onNodeWithTag("feedback_send").assertIsNotEnabled()

        composeTestRule.onNodeWithTag("feedback_star_4").performClick()
        composeTestRule.onNodeWithTag("feedback_rating_label").assertTextEquals("4 / 5")
        // Tapping the same star again clears the rating
        composeTestRule.onNodeWithTag("feedback_star_4").performClick()
        composeTestRule.onNodeWithTag("feedback_rating_label").assertTextEquals("Not rated")

        composeTestRule.onNodeWithTag("feedback_subject").performTextInput("Love it")
        composeTestRule.onNodeWithTag("feedback_description").performTextInput("Works great for my budget")
        composeTestRule.onNodeWithTag("feedback_send").performScrollTo().performClick()

        assertEquals(0, sent!!.rating)
        assertEquals("Love it", sent!!.subject)
        composeTestRule.onNodeWithTag("feedback_sent").assertExists()
    }

    @Test
    fun emailSaysNotRatedAndOnlyIncludesDiagnosticsWhenAllowed() {
        val draft = FeedbackDraft("BUG_REPORT", 0, "Crash", "It closes on import", includeDiagnostics = false)
        val body = FeedbackEmail.body(draft, "Device: X")
        assertTrue(body.contains("Rating: Not rated"))
        assertFalse(body.contains("Device: X"))
        assertTrue(FeedbackEmail.body(draft.copy(rating = 5, includeDiagnostics = true), "Device: X").let {
            it.contains("Rating: 5 / 5") && it.contains("Device: X")
        })
        assertEquals("[Yosan Bug - Bug] Crash", FeedbackEmail.subject(draft))
        val uri = FeedbackEmail.mailtoUri(draft, "")
        assertEquals("mailto", uri.scheme)
        assertTrue(uri.toString().startsWith("mailto:yosanfinance@gmail.com?subject="))
        assertFalse(FeedbackEmail.isValid("ab", "long enough"))
        assertTrue(FeedbackEmail.isValid("abc", "hello"))
    }
}
