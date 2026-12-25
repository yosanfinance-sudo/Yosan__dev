package com.example.features.import

import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition

/**
 * PDF text extraction that knows where a statement's description column wraps.
 *
 * Banks such as Indian Bank wrap a long description inside its column, cutting a word in two at
 * the column edge ("/UPI/634212185772/compa" + "ny"). Plain extraction gives two lines, and
 * joining them with a space produced "compa ny". This stripper ends every line whose description
 * text fills the column up to its right edge with [WRAP_JOIN]: the parser then joins the next
 * line to it without a space. Lines that wrapped at a space (the next word didn't fit) end with
 * room to spare and keep the space.
 *
 * The column edge comes from the table header: the description column ends where the
 * Debit/Withdrawal column starts. Pages without such a header are left as plain extraction.
 */
class WrapAwarePdfTextStripper : PDFTextStripper() {

    private data class Word(val text: String, val xStart: Float, val xEnd: Float)

    private val pageLines = mutableListOf<List<Word>>()
    private val currentLine = mutableListOf<Word>()

    override fun writeString(text: String, textPositions: MutableList<TextPosition>?) {
        val positions = textPositions.orEmpty()
        if (positions.isEmpty()) {
            if (text.isNotBlank()) currentLine += Word(text, Float.NaN, Float.NaN)
            return
        }
        val first = positions.first()
        val last = positions.last()
        currentLine += Word(text, first.xDirAdj, last.xDirAdj + last.widthDirAdj)
    }

    // Spaces and line breaks are written by writePageEnd, once the column edge is known
    override fun writeWordSeparator() {}

    override fun writeLineSeparator() {
        pageLines += currentLine.toList()
        currentLine.clear()
    }

    override fun writePageEnd() {
        if (currentLine.isNotEmpty()) writeLineSeparator()
        val lines = pageLines.map { words -> words.map { WrapLayout.Word(it.text, it.xStart, it.xEnd) } }
        output.write(WrapLayout.render(lines, lineSeparator))
        pageLines.clear()
        super.writePageEnd()
    }

    companion object {
        /** Invisible mark at the end of a line that continues, without a space, on the next line. */
        const val WRAP_JOIN = '\u2060'
    }
}

/** The column logic of [WrapAwarePdfTextStripper], free of PDFBox so it can be unit tested. */
object WrapLayout {

    data class Word(val text: String, val xStart: Float, val xEnd: Float)

    private val DESCRIPTION_HEADER = Regex("^(transaction|description|narration|particulars|details|remarks)$", RegexOption.IGNORE_CASE)
    private val DEBIT_HEADER = Regex("^(debits?|withdrawals?|withdrawal\\s*amt\\.?|dr\\.?|debit\\s*amount)$", RegexOption.IGNORE_CASE)

    private val STARTS_WITH_DATE = Regex("^(\\d{1,2}[\\s\\-/.](\\d{1,2}|[A-Za-z]{3,9})[\\s\\-/.,]+\\d{2,4}|\\d{4}-\\d{2}-\\d{2})")

    /** Lines whose last character may continue a word cut at the column edge. */
    private fun continuesWord(c: Char) = c.isLetterOrDigit() || c == '/' || c == '.' || c == '@' || c == '-' || c == '_'

    fun render(lines: List<List<Word>>, lineSeparator: String): String {
        val sb = StringBuilder()
        val fullLines = findFullDescriptionLines(lines)
        lines.forEachIndexed { index, words ->
            sb.append(words.joinToString(" ") { it.text })
            if (index in fullLines) sb.append(WrapAwarePdfTextStripper.WRAP_JOIN)
            sb.append(lineSeparator)
        }
        return sb.toString()
    }

    /** Indexes of lines whose description reaches the column's right edge (the text wrapped there). */
    fun findFullDescriptionLines(lines: List<List<Word>>): Set<Int> {
        val headerIndex = lines.indexOfFirst { words ->
            words.any { DEBIT_HEADER.matches(it.text.trim()) } && words.any { it.text.contains("balance", ignoreCase = true) }
        }
        if (headerIndex == -1) return emptySet()
        val debitX = lines[headerIndex].first { DEBIT_HEADER.matches(it.text.trim()) }.xStart
        if (debitX.isNaN()) return emptySet()
        // Where descriptions start (left of it: the date column); unknown means the whole left side
        val descX = lines[headerIndex].firstOrNull { DESCRIPTION_HEADER.matches(it.text.trim()) }?.xStart
            ?.takeIf { !it.isNaN() && it < debitX } ?: Float.NEGATIVE_INFINITY

        // Lines with nothing in the amount columns, and the description words on each
        val ends = mutableMapOf<Int, Word>()
        val singleWord = mutableSetOf<Int>()
        for (i in headerIndex + 1 until lines.size) {
            val words = lines[i]
            if (words.isEmpty() || words.any { it.xStart.isNaN() }) continue
            if (words.all { it.xStart < debitX - 1f }) {
                ends[i] = words.last()
                val desc = words.filter { it.xStart >= descX - 1f }
                if (desc.size == 1 && !desc[0].text.trim().contains(' ')) singleWord += i
            }
        }
        if (ends.size < 2) return emptySet()
        val edge = ends.values.maxOf { it.xEnd }

        return ends.filter { (index, last) ->
            // A word is cut only when it is longer than the column: then it fills the line alone.
            // A line with several words wrapped at a space, even when it happens to be full.
            if (index !in singleWord) return@filter false
            val text = last.text.trimEnd()
            if (text.isEmpty() || !continuesWord(text.last())) return@filter false
            // The next line must continue the description: not amounts, not a new dated row
            if (index + 1 !in ends) return@filter false
            val next = lines[index + 1].joinToString(" ") { it.text }.trimStart()
            if (next.isEmpty() || !continuesWord(next.first()) || STARTS_WITH_DATE.containsMatchIn(next)) return@filter false
            // Ends at the edge (within about a character and a half, as the edge itself is the
            // fullest line): the next character didn't fit, so the word was cut there
            val charWidth = ((last.xEnd - last.xStart) / text.length.coerceAtLeast(1)).coerceAtLeast(0.5f)
            edge - last.xEnd <= charWidth * 1.5f
        }.keys
    }
}
