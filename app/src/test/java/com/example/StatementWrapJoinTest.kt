package com.example

import com.example.features.import.StatementImportService
import com.example.features.import.WrapLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Words a statement wrapped inside its description column are joined back without a space. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StatementWrapJoinTest {

    private val cw = 5f

    private fun words(x: Float, text: String): List<WrapLayout.Word> {
        var cx = x
        return text.split(" ").map { w -> WrapLayout.Word(w, cx, cx + w.length * cw).also { cx += (w.length + 1) * cw } }
    }

    /** A description line filling the column up to [end] (proportional fonts: width isn't char count). */
    private fun full(x: Float, text: String, end: Float): List<WrapLayout.Word> {
        val step = (end - x) / text.length
        var cx = x
        return text.split(" ").map { w -> WrapLayout.Word(w, cx, cx + w.length * step).also { cx += (w.length + 1) * step } }
    }

    private fun parse(lines: List<List<WrapLayout.Word>>): String =
        StatementImportService.joinWrappedLines(WrapLayout.render(lines, "\n").lines()).joinToString("\n")

    @Test
    fun cutWordsAreJoinedAndSpaceWrapsKept() {
        val d = 80f
        val debit = 220f
        val text = parse(listOf(
            words(10f, "Date") + words(d, "Transaction Details") + words(debit, "Debits") + words(300f, "Credits") + words(380f, "Balance"),
            words(10f, "08 Dec 2026") + words(d, "YESB0YBLUPI/KAKATIYA"),
            words(d, "q033242952@ybl"),
            full(d, "/UPI/634212185772/compa", 197f),
            full(d, "ny /BRANCH : ATM SERVICE", 200f),
            words(d, "BRANCH company"),
            words(debit, "INR 635.00 - INR 297.27"),
            full(d, "/UPI/669462069507/shop", 186f),
            words(d, "egg"),
            words(debit, "INR 30.00 - INR 15.27")
        ))
        assertTrue(text, text.contains("/UPI/634212185772/company /BRANCH : ATM SERVICE\nBRANCH company"))
        assertTrue(text, text.contains("\nINR 635.00 - INR 297.27"))
        assertFalse(text, text.contains("shopegg"))
        assertFalse(text, text.contains(com.example.features.import.WrapAwarePdfTextStripper.WRAP_JOIN))
    }

    @Test
    fun withoutATableHeaderNothingIsJoined() {
        val lines = listOf(full(80f, "/UPI/634212185772/compa", 197f), full(80f, "ny /BRANCH", 200f))
        assertTrue(WrapLayout.findFullDescriptionLines(lines).isEmpty())
    }

    @Test
    fun reimportDuplicateCheckIgnoresOldSplitSpaces() {
        assertTrue(StatementImportService.sameDescription("UPI/634212185772/compa ny /BRANCH", "UPI/634212185772/company /BRANCH"))
        assertFalse(StatementImportService.sameDescription("Tea", "Coffee"))
        assertEquals(listOf("abcdef", "x"), StatementImportService.joinWrappedLines(listOf("abc\u2060", "def", "x")))
    }
}
