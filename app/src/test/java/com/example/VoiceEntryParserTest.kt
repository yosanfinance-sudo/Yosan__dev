package com.example

import com.example.widget.VoiceEntryItem
import com.example.widget.VoiceEntryKind
import com.example.widget.VoiceEntryParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceEntryParserTest {

    private val today = "2026-12-05"

    private fun one(text: String): VoiceEntryItem {
        val items = VoiceEntryParser.parse(text, today)
        assertEquals("entries for '$text': $items", 1, items.size)
        return items.single()
    }

    private fun assertEntry(text: String, amount: Double, description: String, kind: VoiceEntryKind = VoiceEntryKind.EXPENSE) {
        val item = one(text)
        assertEquals("amount for '$text'", amount, item.amount, 0.001)
        assertEquals("description for '$text'", description, item.description)
        assertEquals("kind for '$text'", kind, item.kind)
    }

    @Test fun amountFirst() = assertEntry("50 tea", 50.0, "Tea")
    @Test fun amountLast() = assertEntry("tea 50", 50.0, "Tea")
    @Test fun englishWordsWithRupees() = assertEntry("fifty rupees tea", 50.0, "Tea")
    @Test fun twoHundred() = assertEntry("two hundred petrol", 200.0, "Petrol")
    @Test fun kSuffix() = assertEntry("1.5k groceries", 1500.0, "Groceries")
    @Test fun lakh() = assertEntry("1 lakh rent", 100000.0, "Rent")
    @Test fun rsPrefix() = assertEntry("rs 200 auto", 200.0, "Auto")
    @Test fun bucksFor() = assertEntry("200 bucks for lunch", 200.0, "Lunch")
    @Test fun paidMerchant() = assertEntry("paid 300 swiggy", 300.0, "Swiggy")
    @Test fun rupeeSymbol() = assertEntry("₹50 tea", 50.0, "Tea")
    @Test fun slashDash() = assertEntry("50/- tea", 50.0, "Tea")
    @Test fun rsDot() = assertEntry("Rs.50 chai", 50.0, "Chai")
    @Test fun hyphenatedWords() = assertEntry("fifty-five snacks", 55.0, "Snacks")
    @Test fun hundredAndFifty() = assertEntry("one hundred and fifty juice", 150.0, "Juice")
    @Test fun thousandsComma() = assertEntry("1,500 shoes", 1500.0, "Shoes")
    @Test fun fillers() = assertEntry("umm like 40 uh tea", 40.0, "Tea")
    @Test fun tamilNumber() = assertEntry("aimbadhu tea", 50.0, "Tea")
    @Test fun hindiSau() = assertEntry("sau rupees chai", 100.0, "Chai")
    @Test fun twoThousandWords() = assertEntry("two thousand five hundred rent", 2500.0, "Rent")

    @Test
    fun twoEntriesInOnePhrase() {
        val items = VoiceEntryParser.parse("spent 120 on coffee and 80 on snacks", today)
        assertEquals(2, items.size)
        assertEquals(120.0, items[0].amount, 0.001)
        assertEquals("Coffee", items[0].description)
        assertEquals(80.0, items[1].amount, 0.001)
        assertEquals("Snacks", items[1].description)
    }

    @Test
    fun wordsWithoutAmountJoinTheEntry() = assertEntry("tea and snacks 100", 100.0, "Tea and snacks")

    @Test fun salaryIsIncome() = assertEntry("got 5000 salary", 5000.0, "Salary", VoiceEntryKind.INCOME)

    @Test
    fun receivedFromPerson() {
        val item = one("received 2000 from ravi")
        assertEquals(2000.0, item.amount, 0.001)
        assertEquals(VoiceEntryKind.INCOME, item.kind)
        assertEquals("Ravi", item.person)
        assertEquals("From Ravi", item.description)
    }

    @Test
    fun lentToPerson() {
        val item = one("lent 500 to arun")
        assertEquals(500.0, item.amount, 0.001)
        assertEquals(VoiceEntryKind.LEND, item.kind)
        assertEquals("Arun", item.person)
    }

    @Test
    fun borrowedFromPerson() {
        val item = one("borrowed 1000 from priya")
        assertEquals(1000.0, item.amount, 0.001)
        assertEquals(VoiceEntryKind.BORROW, item.kind)
        assertEquals("Priya", item.person)
    }

    @Test
    fun yesterday() {
        val item = one("yesterday 250 dinner")
        assertEquals(250.0, item.amount, 0.001)
        assertEquals("Dinner", item.description)
        assertEquals("2026-12-04", item.date)
    }

    @Test
    fun cardPayment() {
        val item = one("uber 180 by card")
        assertEquals(180.0, item.amount, 0.001)
        assertEquals("Uber", item.description)
        assertEquals("Card", item.paymentMethod)
        assertEquals("Transportation", item.suggestedCategoryName)
    }

    @Test
    fun gpayPayment() {
        val item = one("gpay 90 chai")
        assertEquals(90.0, item.amount, 0.001)
        assertEquals("Chai", item.description)
        assertEquals("GPay", item.paymentMethod)
        assertEquals("Food & Dining", item.suggestedCategoryName)
    }

    @Test
    fun noAmountIsZeroNotGuessed() {
        val item = one("tea at the canteen")
        assertEquals(0.0, item.amount, 0.001)
    }

    @Test
    fun bestAlternativeWins() {
        val items = VoiceEntryParser.parseBest(listOf("tea fifty fifty", "50 tea", "tee"), today)
        assertTrue(items.isNotEmpty())
        assertTrue(items.all { it.amount > 0.0 })
    }
}
