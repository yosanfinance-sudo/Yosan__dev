package com.example.widget

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

enum class VoiceEntryKind { EXPENSE, INCOME, LEND, BORROW }

/** One money entry understood from a spoken or typed phrase such as "yesterday 250 dinner by card". */
data class VoiceEntryItem(
    val amount: Double,
    val description: String,
    val kind: VoiceEntryKind,
    val date: String, // YYYY-MM-DD
    val paymentMethod: String? = null, // "Card", "UPI", "GPay", "PhonePe", "Paytm", "Cash"
    val person: String? = null, // lend / borrow / received-from name
    val suggestedCategoryName: String = ""
)

/**
 * Parses hurried, messy Indian-English money phrases (used for voice and the typed quick-entry field):
 * digits or number words (English, common Hindi and Tamil), "1.5k" / "1 lakh", currency noise ("₹50", "50/-",
 * "Rs.50", "bucks"), fillers ("umm", "like"), several entries in one phrase ("120 on coffee and 80 on snacks"),
 * income / lend / borrow verbs, "yesterday", and the payment method.
 */
object VoiceEntryParser {

    private val UNITS = mapOf(
        "zero" to 0, "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7,
        "eight" to 8, "nine" to 9, "ten" to 10, "eleven" to 11, "twelve" to 12, "thirteen" to 13, "fourteen" to 14,
        "fifteen" to 15, "sixteen" to 16, "seventeen" to 17, "eighteen" to 18, "nineteen" to 19,
        "twenty" to 20, "thirty" to 30, "forty" to 40, "fourty" to 40, "fifty" to 50, "sixty" to 60,
        "seventy" to 70, "eighty" to 80, "ninety" to 90,
        // Hindi ("do" = 2 is left out: it is also an English word)
        "ek" to 1, "teen" to 3, "char" to 4, "chaar" to 4, "paanch" to 5, "panch" to 5, "chhe" to 6, "saat" to 7,
        "aath" to 8, "nau" to 9, "das" to 10, "bees" to 20, "tees" to 30, "chalis" to 40, "pachas" to 50,
        "pachaas" to 50, "saath" to 60, "sattar" to 70, "assi" to 80, "nabbe" to 90,
        // Tamil
        "onnu" to 1, "ondru" to 1, "rendu" to 2, "moonu" to 3, "naalu" to 4, "anju" to 5, "ainthu" to 5,
        "aaru" to 6, "ezhu" to 7, "ettu" to 8, "onbadhu" to 9, "pathu" to 10, "irubadhu" to 20, "muppadhu" to 30,
        "naarpadhu" to 40, "aimbadhu" to 50, "arubadhu" to 60, "ezhubadhu" to 70, "enbadhu" to 80, "thonnooru" to 90
    )
    private val HUNDRED_WORDS = setOf("hundred", "sau", "nooru")
    private val BIG_MULTIPLIERS = mapOf(
        "thousand" to 1_000, "hazaar" to 1_000, "hazar" to 1_000, "aayiram" to 1_000,
        "lakh" to 100_000, "lakhs" to 100_000, "lac" to 100_000, "lacs" to 100_000,
        "crore" to 10_000_000, "crores" to 10_000_000
    )

    private val DIGIT_MULTIPLIER = Regex("""(\d+(?:\.\d+)?)\s*(k|thousand|hazaar|hazar|lakhs?|lacs?|crores?|hundred|sau)\b""")
    private val THOUSANDS_COMMA = Regex("""(\d),(\d{3})\b""")
    private val DIGIT_LETTER = Regex("""(\d)([a-z])""")
    private val LETTER_DIGIT = Regex("""([a-z])(\d)""")
    private val WORD_HYPHEN = Regex("""([a-z])-([a-z])""")
    private val FILLERS = Regex("""\b(?:u+m+|u+h+|h+m+|e+r+m*|like|you know|basically|actually|okay|ok|so|please|just)\b""")
    private val NUMBER = Regex("""\d+(?:\.\d+)?""")
    private val SPLITTER = Regex("""\s*(?:,|;|\band\b|\bthen\b|\balso\b|\bplus\b)\s*""")
    private val SPACES = Regex("""\s+""")

    private val BORROW_WORDS = Regex("""\b(?:borrowed|borrow|took loan|took a loan|loan from)\b""")
    private val LEND_WORDS = Regex("""\b(?:lent|lend|lending|loaned|gave loan|gave a loan)\b""")
    private val INCOME_WORDS = Regex("""\b(?:got|get|received|receive|recieved|credited|earned|salary|income|refund|cashback)\b""")

    private val PAYMENT_PATTERNS = listOf(
        Regex("""\b(?:credit card|debit card|card)\b""") to "Card",
        Regex("""\b(?:gpay|g pay|google pay)\b""") to "GPay",
        Regex("""\bphone ?pe\b""") to "PhonePe",
        Regex("""\bpaytm\b""") to "Paytm",
        Regex("""\bupi\b""") to "UPI",
        Regex("""\b(?:in cash|cash)\b""") to "Cash"
    )
    private val DATE_PATTERNS = listOf(
        Regex("""\bday before yesterday\b""") to -2,
        Regex("""\b(?:yesterday|last night)\b""") to -1,
        Regex("""\b(?:today|tonight|this morning)\b""") to 0
    )
    private val NOISE_WORDS = Regex(
        """\b(?:rs|rupees?|inr|bucks|spent|spend|paid|pay|gave|give|bought|buy|for|on|at|by|via|using|with|in|of|the|a|an|my|i|to|from|towards|lent|lend|lending|loaned|borrowed|borrow|took|loan|got|get|received|receive|recieved|credited|earned|was|is|it|me)\b"""
    )
    private val PERSON_TO = Regex("""\bto\s+([a-z]+)""")
    private val PERSON_FROM = Regex("""\bfrom\s+([a-z]+)""")

    /** Picks the recognizer alternative that yields the most entries with a usable amount. */
    fun parseBest(candidates: List<String>, today: String): List<VoiceEntryItem> {
        var best: List<VoiceEntryItem> = emptyList()
        var bestScore = -1
        candidates.forEach { text ->
            val items = parse(text, today)
            val withAmount = items.count { it.amount > 0.0 }
            val score = if (items.isNotEmpty() && withAmount == items.size) withAmount * 10 + 5 else withAmount * 10
            if (score > bestScore) {
                best = items
                bestScore = score
            }
        }
        return best
    }

    /** All entries in [text]; [today] is YYYY-MM-DD. Items without an amount keep amount 0.0. */
    fun parse(text: String, today: String): List<VoiceEntryItem> {
        val normalized = normalize(text)
        if (normalized.isBlank()) return emptyList()

        val whole = sentenceContext(normalized, today, null)
        val segments = SPLITTER.split(normalized).map { it.trim() }.filter { it.isNotBlank() }

        // Parts without a number belong to a neighbour ("tea and snacks 100" is one entry)
        val parts = mutableListOf<String>()
        var pending = ""
        segments.forEach { seg ->
            if (NUMBER.containsMatchIn(seg)) {
                parts.add(if (pending.isBlank()) seg else "$pending and $seg")
                pending = ""
            } else {
                pending = if (pending.isBlank()) seg else "$pending and $seg"
            }
        }
        if (pending.isNotBlank()) {
            if (parts.isEmpty()) parts.add(pending) else parts[parts.lastIndex] = parts.last() + " and " + pending
        }

        return parts.map { part -> parsePart(part, today, whole) }
    }

    private data class Context(val kind: VoiceEntryKind, val date: String, val payment: String?)

    private fun sentenceContext(text: String, today: String, fallback: Context?): Context {
        val kind = when {
            BORROW_WORDS.containsMatchIn(text) -> VoiceEntryKind.BORROW
            LEND_WORDS.containsMatchIn(text) -> VoiceEntryKind.LEND
            INCOME_WORDS.containsMatchIn(text) -> VoiceEntryKind.INCOME
            else -> fallback?.kind ?: VoiceEntryKind.EXPENSE
        }
        val offset = DATE_PATTERNS.firstOrNull { it.first.containsMatchIn(text) }?.second
        val date = if (offset != null) shiftDate(today, offset) else fallback?.date ?: today
        val payment = PAYMENT_PATTERNS.firstOrNull { it.first.containsMatchIn(text) }?.second ?: fallback?.payment
        return Context(kind, date, payment)
    }

    private fun parsePart(part: String, today: String, whole: Context): VoiceEntryItem {
        val ctx = sentenceContext(part, today, whole)
        val amountMatch = NUMBER.find(part)
        val amount = amountMatch?.value?.toDoubleOrNull() ?: 0.0

        val person = when (ctx.kind) {
            VoiceEntryKind.LEND -> PERSON_TO.find(part)?.groupValues?.get(1)
            VoiceEntryKind.BORROW, VoiceEntryKind.INCOME -> PERSON_FROM.find(part)?.groupValues?.get(1)
            else -> null
        }?.takeIf { it !in setOf("the", "my", "a", "an", "office", "work") }?.let { titleCase(it) }

        var desc = if (amountMatch != null) part.removeRange(amountMatch.range) else part
        DATE_PATTERNS.forEach { desc = desc.replace(it.first, " ") }
        PAYMENT_PATTERNS.forEach { desc = desc.replace(it.first, " ") }
        desc = desc.replace(BORROW_WORDS, " ").replace(LEND_WORDS, " ")
        val keepsSalary = Regex("""\b(?:salary|refund|cashback|income)\b""").find(desc)?.value
        desc = desc.replace(NOISE_WORDS, " ")
        if (person != null) desc = desc.replace(Regex("""\b${Regex.escape(person.lowercase())}\b"""), " ")
        desc = desc.replace(NUMBER, " ").replace(Regex("""[^a-z\s&]"""), " ").replace(SPACES, " ").trim()
        if (desc.isBlank() && keepsSalary != null) desc = keepsSalary

        val description = when {
            desc.isNotBlank() -> titleCase(desc)
            person != null && ctx.kind == VoiceEntryKind.INCOME -> "From $person"
            person != null -> person
            else -> ""
        }
        return VoiceEntryItem(
            amount = amount,
            description = description,
            kind = ctx.kind,
            date = ctx.date,
            paymentMethod = ctx.payment,
            person = person,
            suggestedCategoryName = if (ctx.kind == VoiceEntryKind.EXPENSE || ctx.kind == VoiceEntryKind.INCOME) {
                QuickCashParser.suggestCategoryName(part)
            } else ""
        )
    }

    /** Lowercases, removes currency noise and fillers, and turns number words and "1.5k" into digits. */
    fun normalize(text: String): String {
        var s = text.lowercase(Locale.US)
            .replace("₹", " rs ")
            .replace("/-", " ")
            .replace(Regex("""\brs\.\s*"""), "rs ")
        s = THOUSANDS_COMMA.replace(s) { "${it.groupValues[1]}${it.groupValues[2]}" }
        s = THOUSANDS_COMMA.replace(s) { "${it.groupValues[1]}${it.groupValues[2]}" }
        s = WORD_HYPHEN.replace(s) { "${it.groupValues[1]} ${it.groupValues[2]}" }
        s = DIGIT_LETTER.replace(s) { "${it.groupValues[1]} ${it.groupValues[2]}" }
        s = LETTER_DIGIT.replace(s) { "${it.groupValues[1]} ${it.groupValues[2]}" }
        // "1 . 5 k" style splits from the line above are rejoined by keeping decimals intact
        s = Regex("""(\d)\s*\.\s*(\d)""").replace(s) { "${it.groupValues[1]}.${it.groupValues[2]}" }
        s = FILLERS.replace(s, " ")
        s = DIGIT_MULTIPLIER.replace(s) { m ->
            val base = m.groupValues[1].toDouble()
            val mult = when (m.groupValues[2]) {
                "k", "thousand", "hazaar", "hazar" -> 1_000.0
                "hundred", "sau" -> 100.0
                "crore", "crores" -> 10_000_000.0
                else -> 100_000.0
            }
            formatNumber(base * mult)
        }
        s = wordsToDigits(s.replace(SPACES, " ").trim())
        return s.replace(SPACES, " ").trim()
    }

    private fun wordsToDigits(text: String): String {
        val tokens = text.split(" ")
        val out = mutableListOf<String>()
        var total = 0L
        var current = 0L
        var inNumber = false

        fun flush() {
            if (inNumber) out.add((total + current).toString())
            total = 0L; current = 0L; inNumber = false
        }

        for ((i, token) in tokens.withIndex()) {
            val next = tokens.getOrNull(i + 1)
            val unit = UNITS[token]
            when {
                unit != null -> {
                    // "fifty" right after "two hundred" adds; "five" after "twenty" adds; two plain units start a new number
                    if (inNumber && current % 100 in 1..9 && unit < 10) flush()
                    current += unit
                    inNumber = true
                }
                token in HUNDRED_WORDS -> {
                    current = (if (current == 0L) 1L else current) * 100
                    inNumber = true
                }
                BIG_MULTIPLIERS[token] != null -> {
                    total += (if (current == 0L) 1L else current) * BIG_MULTIPLIERS.getValue(token)
                    current = 0L
                    inNumber = true
                }
                (token == "a" || token == "an") && (next in HUNDRED_WORDS || next in BIG_MULTIPLIERS.keys) -> {
                    inNumber = true
                }
                token == "and" && inNumber && next != null && UNITS.containsKey(next) -> Unit
                else -> {
                    flush()
                    out.add(token)
                }
            }
        }
        flush()
        return out.joinToString(" ")
    }

    private fun formatNumber(value: Double): String =
        if (value % 1.0 == 0.0) value.toLong().toString() else String.format(Locale.US, "%.2f", value)

    private fun titleCase(s: String): String = s.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.US) else it.toString() }

    fun shiftDate(isoDate: String, days: Int): String {
        if (days == 0) return isoDate
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val cal = Calendar.getInstance()
        cal.time = fmt.parse(isoDate) ?: return isoDate
        cal.add(Calendar.DAY_OF_YEAR, days)
        return fmt.format(cal.time)
    }

    fun todayIso(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(java.util.Date())
}
