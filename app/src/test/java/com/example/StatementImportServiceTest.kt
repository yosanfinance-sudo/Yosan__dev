package com.example

import com.example.data.local.entity.CategorizationRuleEntity
import com.example.data.local.entity.MatchType
import com.example.data.local.entity.TransactionType
import com.example.features.import.StatementImportService
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class StatementImportServiceTest {

    @Test
    fun testIndianBankXlsxStatementImport() {
        val excelFile = File("../userinstructions/reference statements/Indian Bank august.xlsx").takeIf { it.exists() }
            ?: File("userinstructions/reference statements/Indian Bank august.xlsx")
        assumeTrue("Indian Bank reference file not found, skipping benchmark test", excelFile.exists())
        val bytes = excelFile.readBytes()
        val result = StatementImportService.parseStatementBytes(
            context = null,
            bytes = bytes,
            fileName = "Indian Bank august.xlsx",
            rules = emptyList(),
            existingTransactions = emptyList()
        )

            assertEquals(151, result.totalRows)
            assertEquals(151, result.validRows.size)

            val totalDebits = result.validRows.sumOf { it.debitAmount }
            val totalCredits = result.validRows.sumOf { it.creditAmount }

            assertEquals(47469.30, totalDebits, 0.05)
            assertEquals(47472.07, totalCredits, 0.05)

            // Check first transaction description
            val first = result.validRows[0]
            assertEquals("2026-08-01", first.date)
            assertTrue(first.description.contains("MANIKANDAN BASKARAN"))
            assertEquals(500.0, first.creditAmount, 0.01)
            assertEquals(TransactionType.INCOME, first.suggestedType)

            // Check sample debit transaction
            val haircut = result.validRows[1]
            assertEquals("2026-08-01", haircut.date)
            assertTrue(haircut.description.contains("FOCUS HAIR SALOON"))
            assertTrue(haircut.description.contains("haircut"))
            assertEquals(180.0, haircut.debitAmount, 0.01)
            assertEquals(TransactionType.EXPENSE, haircut.suggestedType)
    }

    @Test
    fun testYesBankPdfStatementImport() {
        val pdfFile = File("../userinstructions/reference statements/Yesbank August.pdf").takeIf { it.exists() }
            ?: File("userinstructions/reference statements/Yesbank August.pdf")
        assumeTrue("Yes Bank reference file not found, skipping benchmark test", pdfFile.exists())
        val bytes = pdfFile.readBytes()
        val result = StatementImportService.parseStatementBytes(
            context = null,
            bytes = bytes,
            fileName = "Yesbank August.pdf",
            rules = emptyList(),
            existingTransactions = emptyList()
        )

            println("PDF parse totalRows: ${result.totalRows}, validRows: ${result.validRows.size}")
            for ((idx, row) in result.validRows.withIndex()) {
                println("Row #$idx: date=${row.date}, ref=${row.referenceNumber}, desc=${row.description}, debit=${row.debitAmount}, credit=${row.creditAmount}, bal=${row.balance}")
            }

            assertEquals("Expected 43 valid rows, but got ${result.validRows.size}. Parsed: ${result.validRows.mapIndexed { i, r -> "\n#$i: ${r.date} | ${r.description} | debit=${r.debitAmount} | credit=${r.creditAmount} | bal=${r.balance}" }}", 43, result.validRows.size)

            val totalDebits = result.validRows.sumOf { it.debitAmount }
            val totalCredits = result.validRows.sumOf { it.creditAmount }

            assertEquals(17341.29, totalDebits, 0.05)
            assertEquals(20195.00, totalCredits, 0.05)

            // Check salary/NEFT credit
            val first = result.validRows[0]
            assertEquals("2026-08-01", first.date)
            assertEquals("NEFT Cr-ICIC0SF0002-FINSTEIN ADVIZORY SERVICE- RooparajBalasundaram-IN42621355867589", first.description)
            assertEquals("IN42621355867589", first.referenceNumber)
            assertEquals(15000.0, first.creditAmount, 0.01)
            assertEquals(TransactionType.INCOME, first.suggestedType)
            assertEquals(15000.42, first.balance ?: 0.0, 0.01)

            // Check mobile EMI debit
            val emi = result.validRows.firstOrNull { it.description.contains("Mobile EMI") }
            assertNotNull(emi)
            assertEquals(3500.0, emi!!.debitAmount, 0.01)
            assertEquals(TransactionType.EXPENSE, emi.suggestedType)

            // Check friend/mani sent money credit
            val maniMoney = result.validRows.firstOrNull { it.description.contains("mani bro sent money") }
            assertNotNull(maniMoney)
            assertEquals(5000.0, maniMoney!!.creditAmount, 0.01)
            assertEquals(TransactionType.INCOME, maniMoney.suggestedType)
    }

    @Test
    fun testCategorizationRulesAppliedDuringImport() {
        val tsvData = """
            Txn Date	Description	Cheque No	Debit Amount	Credit Amount	Balance
            2026-08-01	YESB0YBLUPI/FOCUS HAIR SALOON/haircut	127210706936	180.00		321.51 CR
            2026-08-01	NEFT Cr-SALARY CREDIT FROM EMPLOYER	IN1234567890		50000.00	50321.51 CR
        """.trimIndent()

        val rules = listOf(
            CategorizationRuleEntity(
                keyword = "haircut",
                categoryId = 10,
                categoryName = "Personal Care",
                transactionType = TransactionType.EXPENSE,
                priority = 10,
                matchType = MatchType.CONTAINS,
                isActive = true
            ),
            CategorizationRuleEntity(
                keyword = "salary",
                categoryId = 1,
                categoryName = "Salary",
                transactionType = TransactionType.INCOME,
                priority = 10,
                matchType = MatchType.CONTAINS,
                isActive = true
            )
        )

        val result = StatementImportService.parseStatementText(tsvData, rules, emptyList(), "sample.tsv")
        assertEquals(2, result.validRows.size)

        val hairRow = result.validRows[0]
        assertEquals("Personal Care", hairRow.suggestedCategory)
        assertEquals(TransactionType.EXPENSE, hairRow.suggestedType)

        val salRow = result.validRows[1]
        assertEquals("Salary", salRow.suggestedCategory)
        assertEquals(TransactionType.INCOME, salRow.suggestedType)
    }

    @Test
    fun testDetectBankHeuristics() {
        // Indian bank by content
        val ibContent = "INDIAN BANK\nCorporate Office: 254-260 Avvai Shanmugam Salai, Royapettah\nTxn Date\tDescription\tDebit\tCredit\tBalance"
        assertEquals(com.example.features.import.SupportedBank.INDIAN_BANK, StatementImportService.detectBank(ibContent, "statement.csv"))

        // Indian bank by filename
        assertEquals(com.example.features.import.SupportedBank.INDIAN_BANK, StatementImportService.detectBank("", "indianbank_august.xlsx"))

        // YES bank by content
        val ybContent = "YES BANK LIMITED\nCIN - L65190MH2003PLC143249\nTxn Date\tDescription\tDebit\tCredit\tBalance"
        assertEquals(com.example.features.import.SupportedBank.YES_BANK, StatementImportService.detectBank(ybContent, "statement.pdf"))

        // YES bank by filename
        assertEquals(com.example.features.import.SupportedBank.YES_BANK, StatementImportService.detectBank("", "yes_bank_statement.pdf"))

        // Unknown / Generic bank
        val genContent = "Some Credit Union\nDate,Description,Amount"
        assertEquals(com.example.features.import.SupportedBank.UNKNOWN, StatementImportService.detectBank(genContent, "records.csv"))
    }

    @Test
    fun testAuditSequentialBalanceReconciliationPass() {
        val rows = listOf(
            com.example.features.import.ParsedImportRow(
                rawLine = "2026-08-01 Txn 1 100 0 900",
                date = "2026-08-01",
                description = "Grocery Store",
                debitAmount = 100.0,
                creditAmount = 0.0,
                amount = 100.0,
                balance = 900.0,
                referenceNumber = "REF001",
                suggestedCategory = "Food",
                suggestedCategoryId = 1L,
                suggestedType = TransactionType.EXPENSE,
                confidence = 0.9f
            ),
            com.example.features.import.ParsedImportRow(
                rawLine = "2026-08-02 Txn 2 0 500 1400",
                date = "2026-08-02",
                description = "Freelance Project",
                debitAmount = 0.0,
                creditAmount = 500.0,
                amount = 500.0,
                balance = 1400.0,
                referenceNumber = "REF002",
                suggestedCategory = "Income",
                suggestedCategoryId = 2L,
                suggestedType = TransactionType.INCOME,
                confidence = 0.9f
            )
        )

        // Opening = 1000, Closing = 1400.
        // Step 1: 1000 - 100 = 900 (Matches!)
        // Step 2: 900 + 500 = 1400 (Matches!)
        // Overall: 1000 - 100 + 500 = 1400 == 1400 (Matches!)
        val audit = StatementImportService.auditParsedStatement(
            detectedBank = com.example.features.import.SupportedBank.INDIAN_BANK,
            sourceRowsCount = 2,
            parsedRows = rows,
            openingBalance = 1000.0,
            closingBalance = 1400.0
        )

        assertEquals(com.example.data.local.entity.StatementAuditStatus.PASS, audit.status)
        assertEquals(true, audit.balanceReconciliationPassed)
        assertTrue(audit.discrepancies.isEmpty())
        assertEquals(100.0, audit.totalDebits, 0.01)
        assertEquals(500.0, audit.totalCredits, 0.01)
        assertEquals(1400.0, audit.calculatedClosingBalance ?: 0.0, 0.01)
    }

    @Test
    fun testAuditSequentialBalanceReconciliationReviewRequiredOnMismatch() {
        val rows = listOf(
            com.example.features.import.ParsedImportRow(
                rawLine = "2026-08-01 Txn 1 100 0 900",
                date = "2026-08-01",
                description = "Grocery Store",
                debitAmount = 100.0,
                creditAmount = 0.0,
                amount = 100.0,
                balance = 900.0,
                referenceNumber = "REF001",
                suggestedCategory = "Food",
                suggestedCategoryId = 1L,
                suggestedType = TransactionType.EXPENSE,
                confidence = 0.9f
            ),
            // Unexplained balance jump: from 900, credit of 200 should be 1100, but statement says 1500
            com.example.features.import.ParsedImportRow(
                rawLine = "2026-08-02 Txn 2 0 200 1500",
                date = "2026-08-02",
                description = "Deposit",
                debitAmount = 0.0,
                creditAmount = 200.0,
                amount = 200.0,
                balance = 1500.0,
                referenceNumber = "REF002",
                suggestedCategory = "Income",
                suggestedCategoryId = 2L,
                suggestedType = TransactionType.INCOME,
                confidence = 0.9f
            )
        )

        val audit = StatementImportService.auditParsedStatement(
            detectedBank = com.example.features.import.SupportedBank.YES_BANK,
            sourceRowsCount = 2,
            parsedRows = rows,
            openingBalance = 1000.0,
            closingBalance = 1100.0
        )

        assertEquals(com.example.data.local.entity.StatementAuditStatus.REVIEW_REQUIRED, audit.status)
        assertTrue(audit.discrepancies.any { it.field == "Running Balance" })
    }

    @Test
    fun testAuditIncompleteWhenNoBalancesPresent() {
        val rows = listOf(
            com.example.features.import.ParsedImportRow(
                rawLine = "2026-08-01 Txn 1 50 0",
                date = "2026-08-01",
                description = "Coffee",
                debitAmount = 50.0,
                creditAmount = 0.0,
                amount = 50.0,
                balance = null,
                referenceNumber = "",
                suggestedCategory = "Food",
                suggestedCategoryId = 1L,
                suggestedType = TransactionType.EXPENSE,
                confidence = 0.9f
            )
        )

        val audit = StatementImportService.auditParsedStatement(
            detectedBank = com.example.features.import.SupportedBank.INDIAN_BANK,
            sourceRowsCount = 1,
            parsedRows = rows,
            openingBalance = null,
            closingBalance = null
        )

        assertEquals(com.example.data.local.entity.StatementAuditStatus.INCOMPLETE, audit.status)
    }

    @Test
    fun testIndianBankPdfStatementTextParsing() {
        val indianBankPdfText = """
ACCOUNT STATEMENT
Last 30 Transactions

ACCOUNT DETAILS
Account Holder Name ROOPARAJ B
Account Type Savings
Account Number 6662439225
Customer's Address 2 911 NETHAJI
STREET MOLACHUR
SUNGUVARCHATHRA
N
Branch Name MICROSATE
TIRUPATTUR
IFSC IDIB000M230
Account Currency INR

ACCOUNT SUMMARY
Opening Balance INR 207.27
Total Credits + INR 1,000.00
Total Debits - INR 1,183.00
Ending Balance INR 24.27

ACCOUNT ACTIVITY
Date Transaction Details Debits Credits Balance
22 Nov 2026 YESB0YESUPI/D S
Hospitality /XXXXX
/yespay.ypbsterm.m000007
467t001@yesbankl/UPI/669
203156430/Tea
INR 25.00 - INR 182.27
23 Nov 2026 YESB0YBLUPI/5050 Tea
Shop /XXXXX
/q415234389@ybl
/UPI/632793314773/Tea
INR 12.00 - INR 170.27
23 Nov 2026 YESB0PTMUPI/DHANDI
RAMASWAMY
SIDDHANTH/XXXXX
/paytmqr6u2hb0@ptys
/UPI/632725767107/snack
INR 20.00 - INR 150.27
23 Nov 2026 SBIN0011718/S R Vijay
/XXXXX47320/vijay3506131
@okicici
/UPI/669373074513/friend
INR 70.00 - INR 80.27
24 Nov 2026 YESB0YESUPI/D S INR 25.00 - INR 55.27
Date Transaction Details Debits Credits Balance
Hospitality /XXXXX
/yespay.ypbsterm.m000007
467t001@yesbankl/UPI/632
819179117/Tea
24 Nov 2026 CNRB0000878/KUNCHAKU
RTHI JAYANTH
KUMAR/XXXXX50269/ppr.0
0878.26062023.00043336
@cnrb
/UPI/669475762101/shop oil
INR 10.00 - INR 45.27
24 Nov 2026 CNRB0000878/KUNCHAKU
RTHI JAYANTH
KUMAR/XXXXX50269/ppr.0
0878.26062023.00043336
@cnrb
/UPI/669462069507/shop
egg
INR 30.00 - INR 15.27
25 Nov 2026 YESB0YBLUPI/5050 Tea
Shop /XXXXX
/q589886250@ybl
/UPI/669583700417/Tea
INR 12.00 - INR 3.27
25 Nov 2026 IDIB000K253/Mr
Tamilselvan
V/XXXXX28005/tamilselvan
422003@okicici/UPI/632905
154907/UPI
 - INR 200.00 INR 203.27
26 Nov 2026 YESB0YBLUPI/5050 Tea
Shop /XXXXX
/q589886250@ybl
/UPI/633043476202/Tea
INR 12.00 - INR 191.27
26 Nov 2026 YESB0000925/ROOPARAJ
B
/XXXXX37582/ragulbalasun
daram-2@okicici/UPI/63305373834
8/self
INR 150.00 - INR 41.27
26 Nov 2026 ICIC0007307/A MULLAI
VENDHAN/XXXXX35699/ve
ndhanamullai-1@okicici
 - INR 200.00 INR 241.27
Date Transaction Details Debits Credits Balance
/UPI/669600214584/UPI
26 Nov 2026 YESB0000925/ROOPARAJ
B
/XXXXX37582/ragulbalasun
daram-2@okicici/UPI/63309828086
3/self
INR 40.00 - INR 201.27
26 Nov 2026 YESB0000925/ROOPARAJ
B
/XXXXX37582/ragulbalasun
daram-2@okicici/UPI/63302328887
8/self
INR 90.00 - INR 111.27
26 Nov 2026 YESB0000925/ROOPARAJ
B
/XXXXX37582/ragulbalasun
daram-2@okicici/UPI/63301317707
7/self
INR 111.00 - INR 0.27
28 Nov 2026 JIOP0000001/MARIDHU
NARENDRA/XXXXX07023/
mn7866513-4@okhdfcbank
/UPI/133444396805/UPI
 - INR 50.00 INR 50.27
28 Nov 2026 YESB0YBLUPI/5050 Tea
Shop /XXXXX
/q415234389@ybl
/UPI/633228735520/Tea
INR 12.00 - INR 38.27
28 Nov 2026 YESB0YBLUPI/SRI
TIRUMALA TEA
POINT/XXXXX
/q076327356@ybl
/UPI/633294682121/Tea
INR 25.00 - INR 13.27
28 Nov 2026 IDIB000K253/Mr
Tamilselvan
V/XXXXX28005/tamilselvan
422003@okicici/UPI/669895
526551/UPI
 - INR 50.00 INR 63.27
28 Nov 2026 YESB0PTMUPI/DHANDI
RAMASWAMY
SIDDHANTH/XXXXX
INR 30.00 - INR 33.27
Date Transaction Details Debits Credits Balance
/paytmqr6u2hb0@ptys
/UPI/669892911403/snacks
29 Nov 2026 YESB0YESUPI/D S
Hospitality /XXXXX
/yespay.ypbsterm.m000007
467t001@yesbankl/UPI/669
969841176/Tea
INR 25.00 - INR 8.27
29 Nov 2026 TMBL0000287/MEGALAN
A
/XXXXX55701/megalan944-
1@oksbi
/UPI/633396666129/UPI
 - INR 300.00 INR 308.27
29 Nov 2026 YESB0MCHUPI/Chalasani
Phani Kumar /XXXXX
/paytm.s3rm8hv@pty/UPI/6
69916761230/Tea
INR 15.00 - INR 293.27
29 Nov 2026 KVBL0004814/MANIKI
BAI/XXXXX90764/9022290
764@axl
/UPI/669999696862/rapido
INR 196.00 - INR 97.27
29 Nov 2026 YESB0YBLUPI/TELANGAN
A STATE ROAD
TRANSPORT/XXXXX
/chalotsrtcdqr@ybl/UPI/633
312501063/Payment for
26k29L57
INR 30.00 - INR 67.27
29 Nov 2026 UTIB0000RZP/ROPPEN
TRANSPORTATION
SERVICES/XXXXX12404/ro
ppentransport187035.rzp@r
xaxis
/UPI/633396704912/UPI
INR 51.00 - INR 16.27
30 Nov 2026 ICIC0007307/A MULLAI
VENDHAN/XXXXX35699/ve
ndhanamullai-1@okicici
/UPI/633336029141/UPI
 - INR 200.00 INR 216.27
Date Transaction Details Debits Credits Balance
30 Nov 2026 SBIN0000847/PULIGA
LAXMI VIDHYACHARAN
/XXXXX42051/starboycherr
y6464-
3@oksbi/UPI/63330675191
8/rapido
INR 50.00 - INR 166.27
30 Nov 2026 YESB0YESUPI/D S
Hospitality /XXXXX
/yespay.ypbsterm.m000007
467t001@yesbankl/UPI/633
339736535/food dosa
INR 130.00 - INR 36.27
30 Nov 2026 YESB0YBLUPI/5050 Tea
Shop /XXXXX
/q415234389@ybl
/UPI/633419633309/Tea
INR 12.00 - INR 24.27
Ending Balance INR 24.27
Total INR 1,183.00 INR 1,000.00
Indian Bank | | 5/5
        """.trimIndent()

        val result = StatementImportService.parseStatementText(
            content = indianBankPdfText,
            rules = emptyList(),
            existingTransactions = emptyList(),
            fileName = "Indian Bank statement.pdf"
        )

        assertEquals(com.example.features.import.SupportedBank.INDIAN_BANK, result.detectedBank)
        assertEquals("Expected 30 transactions, but got ${result.validRows.size}", 30, result.validRows.size)

        result.validRows.forEachIndexed { i, r ->
            println("TestRow #$i: date=${r.date}, debit=${r.debitAmount}, credit=${r.creditAmount}, bal=${r.balance}, desc=${r.description}")
        }

        val totalDebits = result.validRows.sumOf { it.debitAmount }
        val totalCredits = result.validRows.sumOf { it.creditAmount }

        assertEquals(1183.00, totalDebits, 0.01)
        assertEquals(1000.00, totalCredits, 0.01)

        val audit = result.auditReport
        assertNotNull(audit)
        assertEquals(207.27, audit?.openingBalance ?: 0.0, 0.01)
        assertEquals(24.27, audit?.closingBalance ?: 0.0, 0.01)
        assertEquals(com.example.data.local.entity.StatementAuditStatus.PASS, audit?.status)
        assertEquals(true, audit?.balanceReconciliationPassed)

        // Verify categories and subcategories
        val firstTea = result.validRows[0]
        assertEquals("2026-11-22", firstTea.date)
        assertEquals("Uncategorized", firstTea.suggestedCategory)
        assertEquals(null, firstTea.suggestedSubcategoryName)
        assertEquals(TransactionType.EXPENSE, firstTea.suggestedType)
        assertEquals(25.00, firstTea.debitAmount, 0.01)
        assertEquals(182.27, firstTea.balance ?: 0.0, 0.01)

        // Verify Credit row
        val tamilCredit = result.validRows[8]
        assertEquals("2026-11-25", tamilCredit.date)
        assertEquals(TransactionType.INCOME, tamilCredit.suggestedType)
        assertEquals(200.00, tamilCredit.creditAmount, 0.01)
        assertEquals(203.27, tamilCredit.balance ?: 0.0, 0.01)

        // Verify Rapido row
        val rapidoRow = result.validRows[23]
        assertEquals("Uncategorized", rapidoRow.suggestedCategory)
        assertEquals(null, rapidoRow.suggestedSubcategoryName)
        assertEquals(196.00, rapidoRow.debitAmount, 0.01)

        // Verify Food Dosa row
        val dosaRow = result.validRows[28]
        assertEquals("Uncategorized", dosaRow.suggestedCategory)
        assertEquals(null, dosaRow.suggestedSubcategoryName)
        assertEquals(130.00, dosaRow.debitAmount, 0.01)
    }
}
