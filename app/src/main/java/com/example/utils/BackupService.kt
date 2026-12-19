package com.example.utils

import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import androidx.room.withTransaction
import com.example.data.local.AppDatabase
import com.example.data.local.entity.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.*

data class RestoreResult(
    val success: Boolean,
    val message: String,
    val accountsCount: Int = 0,
    val transactionsCount: Int = 0,
    val loansCount: Int = 0,
    val companyExpensesCount: Int = 0,
    val pinProblem: Boolean = false
)

object BackupService {

    fun calculateChecksum(data: String): String {
        return try {
            val md = java.security.MessageDigest.getInstance("SHA-256")
            val bytes = md.digest(data.toByteArray(Charsets.UTF_8))
            bytes.joinToString("") { "%02x".format(it) }
        } catch (_: Exception) {
            UUID.randomUUID().toString().replace("-", "")
        }
    }

    /**
     * The backup sent to the Yosan server when Google Drive isn't connected: locked with the user's
     * backup PIN, in the same format as Drive and file backups, so the server only ever holds an
     * opaque blob. Null when there is no PIN: nothing is uploaded unencrypted.
     */
    fun serverBackupPayload(rawJson: String, backupPin: String?): String? {
        if (backupPin.isNullOrBlank()) return null
        return BackupEncryptionUtil.encryptWithPin(rawJson, backupPin)
    }

    suspend fun generateBackupJsonObject(database: AppDatabase, backupVersion: Int = 1): JSONObject {
        val root = JSONObject()
        val isoFormat = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val nowIso = isoFormat.format(Date())

        root.put("application", "Yosan Finance")
        root.put("appName", "Yosan")
        root.put("backup_id", UUID.randomUUID().toString())
        root.put("backup_version", backupVersion)
        root.put("schema_version", 1)
        root.put("version", backupVersion)
        root.put("createdAt", System.currentTimeMillis())
        root.put("created_at", nowIso)
        root.put("updated_at", nowIso)
        try {
            val userProfile = database.userProfileDao().getUserProfileOnce()
            val email = userProfile?.email?.ifBlank { "user" } ?: "user"
            val prefix = email.substringBefore("@").replace(Regex("[^a-zA-Z0-9_-]"), "").ifBlank { "user" }
            val timePart = SimpleDateFormat("HH:mm;dd:MM", Locale.US).format(Date())
            root.put("backup_file_name", "$prefix$timePart")
        } catch (_: Exception) {
            root.put("backup_file_name", "backup")
        }

        // 1. User Profile
        try {
            val userProfile = database.userProfileDao().getUserProfileOnce()
            if (userProfile != null) {
                val pObj = JSONObject()
                pObj.put("id", userProfile.id)
                pObj.put("googleSub", userProfile.googleSub)
                pObj.put("name", userProfile.name)
                pObj.put("email", userProfile.email)
                pObj.put("profilePictureUrl", userProfile.profilePictureUrl)
                pObj.put("emailVerified", userProfile.emailVerified)
                pObj.put("currencySymbol", userProfile.currencySymbol)
                pObj.put("isDarkMode", userProfile.isDarkMode)
                pObj.put("isBiometricEnabled", userProfile.isBiometricEnabled)
                pObj.put("isPrivacyBlurEnabled", userProfile.isPrivacyBlurEnabled)
                pObj.put("blurTimeoutSeconds", userProfile.blurTimeoutSeconds)
                pObj.put("isOnboardingCompleted", userProfile.isOnboardingCompleted)
                pObj.put("dashboardCardsConfig", userProfile.dashboardCardsConfig)
                pObj.put("createdAt", userProfile.createdAt)
                pObj.put("updatedAt", userProfile.updatedAt)
                pObj.put("lastLoginAt", userProfile.lastLoginAt)
                pObj.put("isActive", userProfile.isActive)
                root.put("userProfile", pObj)
            }
        } catch (e: Exception) {
            android.util.Log.e("BackupService", "Error serializing user profile", e)
        }

        // 2. Accounts
        try {
            val accounts = database.accountDao().getAllAccountsList()
            val accArray = JSONArray()
            accounts.forEach { acc ->
                val obj = JSONObject()
                obj.put("id", acc.id)
                obj.put("accountName", acc.accountName)
                obj.put("accountNumberMasked", acc.accountNumberMasked)
                obj.put("bankName", acc.bankName)
                obj.put("accountType", acc.accountType.name)
                obj.put("openingBalance", acc.openingBalance)
                obj.put("currentBalance", acc.currentBalance)
                obj.put("isDefault", acc.isDefault)
                obj.put("createdAt", acc.createdAt)
                obj.put("updatedAt", acc.updatedAt)
                accArray.put(obj)
            }
            root.put("accounts", accArray)
        } catch (e: Exception) {
            android.util.Log.e("BackupService", "Error serializing accounts", e)
        }

        // 3. Categories
        try {
            val categories = database.categoryDao().getAllCategoriesList()
            val catArray = JSONArray()
            categories.forEach { cat ->
                val obj = JSONObject()
                obj.put("id", cat.id)
                obj.put("name", cat.name)
                obj.put("type", cat.type.name)
                obj.put("iconName", cat.iconName)
                obj.put("colorHex", cat.colorHex)
                obj.put("isSystem", cat.isSystem)
                if (cat.parentCategoryId != null) obj.put("parentCategoryId", cat.parentCategoryId)
                obj.put("createdAt", cat.createdAt)
                obj.put("updatedAt", cat.updatedAt)
                catArray.put(obj)
            }
            root.put("categories", catArray)
        } catch (e: Exception) {
            android.util.Log.e("BackupService", "Error serializing categories", e)
        }

        // 4. Rules
        try {
            val rules = database.categorizationRuleDao().getAllRulesList()
            val ruleArray = JSONArray()
            rules.forEach { rule ->
                val obj = JSONObject()
                obj.put("id", rule.id)
                obj.put("keyword", rule.keyword)
                obj.put("categoryId", rule.categoryId)
                obj.put("categoryName", rule.categoryName)
                if (rule.subcategoryId != null) obj.put("subcategoryId", rule.subcategoryId)
                if (rule.subcategoryName != null) obj.put("subcategoryName", rule.subcategoryName)
                obj.put("matchType", rule.matchType.name)
                obj.put("priority", rule.priority)
                obj.put("isActive", rule.isActive)
                obj.put("transactionType", rule.transactionType.name)
                obj.put("createdAt", rule.createdAt)
                obj.put("updatedAt", rule.updatedAt)
                ruleArray.put(obj)
            }
            root.put("rules", ruleArray)
        } catch (e: Exception) {
            android.util.Log.e("BackupService", "Error serializing rules", e)
        }

        // 5. Transactions
        try {
            val transactions = database.transactionDao().getAllTransactionsList()
            val txArray = JSONArray()
            transactions.forEach { tx ->
                val obj = JSONObject()
                obj.put("id", tx.id)
                obj.put("syncId", tx.syncId)
                obj.put("accountId", tx.accountId)
                obj.put("transactionDate", tx.transactionDate)
                obj.put("description", tx.description)
                obj.put("debitAmount", tx.debitAmount)
                obj.put("creditAmount", tx.creditAmount)
                obj.put("amount", tx.amount)
                obj.put("transactionType", tx.transactionType.name)
                if (tx.balanceAfterTransaction != null) obj.put("balanceAfterTransaction", tx.balanceAfterTransaction)
                if (tx.categoryId != null) obj.put("categoryId", tx.categoryId)
                obj.put("categoryName", tx.categoryName)
                if (tx.subcategoryId != null) obj.put("subcategoryId", tx.subcategoryId)
                if (tx.subcategoryName != null) obj.put("subcategoryName", tx.subcategoryName)
                obj.put("source", tx.source)
                obj.put("referenceNumber", tx.referenceNumber)
                obj.put("notes", tx.notes)
                obj.put("isManual", tx.isManual)
                obj.put("isCategorized", tx.isCategorized)
                obj.put("categorizationConfidence", tx.categorizationConfidence.toDouble())
                if (tx.transferId != null) obj.put("transferId", tx.transferId)
                if (tx.linkedLoanId != null) obj.put("linkedLoanId", tx.linkedLoanId)
                if (tx.advanceId != null) obj.put("advanceId", tx.advanceId)
                if (tx.importId != null) obj.put("importId", tx.importId)
                obj.put("createdAt", tx.createdAt)
                obj.put("updatedAt", tx.updatedAt)
                txArray.put(obj)
            }
            root.put("transactions", txArray)
            root.put("transaction_count", txArray.length())
            root.put("checksum", calculateChecksum(txArray.toString()))
        } catch (e: Exception) {
            android.util.Log.e("BackupService", "Error serializing transactions", e)
            if (!root.has("transaction_count")) root.put("transaction_count", 0)
            if (!root.has("checksum")) root.put("checksum", "")
        }

        // 6. Loans
        try {
            val loans = database.loanDao().getAllLoansList()
            val loanArray = JSONArray()
            loans.forEach { loan ->
                val obj = JSONObject()
                obj.put("id", loan.id)
                obj.put("personName", loan.personName)
                obj.put("personPhone", loan.personPhone)
                obj.put("amount", loan.amount)
                obj.put("lentDate", loan.lentDate)
                if (loan.expectedRepaymentDate != null) obj.put("expectedRepaymentDate", loan.expectedRepaymentDate)
                obj.put("amountRepaid", loan.amountRepaid)
                obj.put("remainingAmount", loan.remainingAmount)
                obj.put("status", loan.status.name)
                obj.put("notes", loan.notes)
                obj.put("createdAt", loan.createdAt)
                obj.put("updatedAt", loan.updatedAt)
                loanArray.put(obj)
            }
            root.put("loans", loanArray)
        } catch (e: Exception) {
            android.util.Log.e("BackupService", "Error serializing loans", e)
        }

        // 7. Loan Repayments
        try {
            val repayments = database.loanRepaymentDao().getAllRepaymentsList()
            val repArray = JSONArray()
            repayments.forEach { rep ->
                val obj = JSONObject()
                obj.put("id", rep.id)
                obj.put("loanId", rep.loanId)
                obj.put("amount", rep.amount)
                obj.put("repaymentDate", rep.repaymentDate)
                obj.put("paymentMethod", rep.paymentMethod)
                obj.put("notes", rep.notes)
                obj.put("createdAt", rep.createdAt)
                repArray.put(obj)
            }
            root.put("loanRepayments", repArray)
        } catch (e: Exception) {
            android.util.Log.e("BackupService", "Error serializing repayments", e)
        }

        // 8. Company Expenses
        try {
            val companyExpenses = database.companyExpenseDao().getAllCompanyExpensesList()
            val compArray = JSONArray()
            companyExpenses.forEach { comp ->
                val obj = JSONObject()
                obj.put("id", comp.id)
                obj.put("date", comp.date)
                obj.put("amount", comp.amount)
                obj.put("reason", comp.reason)
                obj.put("companyName", comp.companyName)
                obj.put("category", comp.category)
                obj.put("paymentMethod", comp.paymentMethod)
                obj.put("isReimbursed", comp.isReimbursed)
                obj.put("claimStatus", comp.claimStatus)
                if (comp.submittedDate != null) obj.put("submittedDate", comp.submittedDate)
                if (comp.approvedAmount != null) obj.put("approvedAmount", comp.approvedAmount)
                obj.put("reimbursedAmount", comp.reimbursedAmount)
                if (comp.advanceId != null) obj.put("advanceId", comp.advanceId)
                obj.put("notes", comp.notes)
                obj.put("createdAt", comp.createdAt)
                obj.put("updatedAt", comp.updatedAt)
                compArray.put(obj)
            }
            root.put("companyExpenses", compArray)
        } catch (e: Exception) {
            android.util.Log.e("BackupService", "Error serializing company expenses", e)
        }

        // 9. Statement Imports
        try {
            val statementImports = database.statementImportDao().getAllImportsList()
            val stmtArray = JSONArray()
            statementImports.forEach { stmt ->
                val obj = JSONObject()
                obj.put("id", stmt.id)
                obj.put("fileName", stmt.fileName)
                obj.put("bankName", stmt.bankName)
                obj.put("importTimestamp", stmt.importTimestamp)
                obj.put("totalParsed", stmt.totalParsed)
                obj.put("importedCount", stmt.importedCount)
                obj.put("duplicateCount", stmt.duplicateCount)
                obj.put("auditStatus", stmt.auditStatus)
                if (stmt.openingBalance != null) obj.put("openingBalance", stmt.openingBalance)
                if (stmt.closingBalance != null) obj.put("closingBalance", stmt.closingBalance)
                obj.put("totalDebits", stmt.totalDebits)
                obj.put("totalCredits", stmt.totalCredits)
                obj.put("discrepancyCount", stmt.discrepancyCount)
                obj.put("notes", stmt.notes)
                stmtArray.put(obj)
            }
            root.put("statementImports", stmtArray)
        } catch (e: Exception) {
            android.util.Log.e("BackupService", "Error serializing statement imports", e)
        }

        // 10. Budgets
        try {
            val budgets = database.budgetDao().getAllBudgetsList()
            val budgetArray = JSONArray()
            budgets.forEach { b ->
                val obj = JSONObject()
                obj.put("id", b.id)
                obj.put("categoryId", b.categoryId)
                if (b.subcategoryId != null) obj.put("subcategoryId", b.subcategoryId)
                obj.put("monthYear", b.monthYear)
                obj.put("budgetAmount", b.budgetAmount)
                obj.put("alertThresholdPercent", b.alertThresholdPercent)
                obj.put("isRolloverEnabled", b.isRolloverEnabled)
                obj.put("createdAt", b.createdAt)
                obj.put("updatedAt", b.updatedAt)
                budgetArray.put(obj)
            }
            root.put("budgets", budgetArray)
        } catch (e: Exception) {
            android.util.Log.e("BackupService", "Error serializing budgets", e)
        }

        // 11. Pending Transactions
        try {
            val pending = database.pendingTransactionDao().getAllPendingTransactionsList()
            val pendingArray = JSONArray()
            pending.forEach { p ->
                val obj = JSONObject()
                obj.put("id", p.id)
                obj.put("amount", p.amount)
                obj.put("transactionType", p.transactionType.name)
                obj.put("description", p.description)
                if (p.merchant != null) obj.put("merchant", p.merchant)
                if (p.categoryId != null) obj.put("categoryId", p.categoryId)
                obj.put("categoryName", p.categoryName)
                if (p.subcategoryId != null) obj.put("subcategoryId", p.subcategoryId)
                if (p.subcategoryName != null) obj.put("subcategoryName", p.subcategoryName)
                obj.put("accountId", p.accountId)
                if (p.accountOrCardMask != null) obj.put("accountOrCardMask", p.accountOrCardMask)
                if (p.referenceNumber != null) obj.put("referenceNumber", p.referenceNumber)
                if (p.runningBalance != null) obj.put("runningBalance", p.runningBalance)
                obj.put("transactionDate", p.transactionDate)
                obj.put("timestamp", p.timestamp)
                obj.put("source", p.source)
                obj.put("rawMessage", p.rawMessage)
                obj.put("deduplicationKey", p.deduplicationKey)
                obj.put("status", p.status.name)
                obj.put("createdAt", p.createdAt)
                pendingArray.put(obj)
            }
            root.put("pendingTransactions", pendingArray)
        } catch (e: Exception) {
            android.util.Log.e("BackupService", "Error serializing pending transactions", e)
        }

        return root
    }

    suspend fun createBackupJson(context: Context, database: AppDatabase, passphrase: String? = null): File {
        val root = generateBackupJsonObject(database)
        val backupDir = File(context.cacheDir, "backups")
        if (!backupDir.exists()) {
            backupDir.mkdirs()
        }
        val timeTag = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
        val backupFile = File(backupDir, "yosan_backup_$timeTag.json")
        val content = if (!passphrase.isNullOrBlank()) {
            BackupEncryptionUtil.encryptWithPin(root.toString(2), passphrase)
        } else {
            root.toString(2)
        }
        backupFile.writeText(content, Charsets.UTF_8)
        return backupFile
    }

    suspend fun saveBackupToStorageUri(context: Context, uri: Uri, database: AppDatabase, passphrase: String? = null): Boolean {
        return try {
            val root = generateBackupJsonObject(database)
            val content = if (!passphrase.isNullOrBlank()) {
                BackupEncryptionUtil.encryptWithPin(root.toString(2), passphrase)
            } else {
                root.toString(2)
            }
            context.contentResolver.openOutputStream(uri)?.use { out ->
                out.writer(Charsets.UTF_8).use { writer ->
                    writer.write(content)
                }
            }
            true
        } catch (e: Exception) {
            android.util.Log.e("BackupService", "Error writing backup to URI", e)
            false
        }
    }

    suspend fun saveBackupToDownloads(context: Context, database: AppDatabase, passphrase: String? = null): String? {
        val root = generateBackupJsonObject(database)
        val timeTag = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
        val fileName = "yosan_backup_$timeTag.json"
        val content = if (!passphrase.isNullOrBlank()) {
            BackupEncryptionUtil.encryptWithPin(root.toString(2), passphrase)
        } else {
            root.toString(2)
        }

        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                    put(MediaStore.MediaColumns.MIME_TYPE, "application/json")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Yosan")
                }
                val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(content.toByteArray(Charsets.UTF_8))
                    }
                    "Downloads/Yosan/$fileName"
                } else null
            } else {
                val downloadDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Yosan")
                if (!downloadDir.exists()) downloadDir.mkdirs()
                val targetFile = File(downloadDir, fileName)
                FileOutputStream(targetFile).use { out ->
                    out.write(content.toByteArray(Charsets.UTF_8))
                }
                targetFile.absolutePath
            }
        } catch (e: Exception) {
            android.util.Log.e("BackupService", "Error saving to Downloads", e)
            null
        }
    }

    /**
     * Opens a PIN-locked backup: the PIN saved on this phone first, then (when [interactive])
     * asks the user. Returns the plain JSON, or null and a message. Never touches the database.
     */
    /**
     * The PINs the user typed in the last restore that failed with a wrong PIN. A Drive restore uses
     * them to look for an older backup they do open: before 1.1.62 another phone could overwrite the
     * newest backup with one locked by a different PIN, so the user's own PIN only opens older ones.
     */
    @Volatile
    var lastRejectedPins: List<String> = emptyList()
        private set

    private suspend fun unlockPinBackup(context: Context?, json: String, interactive: Boolean): Pair<String?, String> {
        lastRejectedPins = emptyList()
        val userKey = context?.let { BackupPinStore.activeUserKey(it) }
        val saved = if (context != null && userKey != null) BackupPinStore.get(context, userKey) else null
        if (saved != null) {
            try {
                return BackupEncryptionUtil.decryptWithPin(json, saved) to ""
            } catch (_: BackupEncryptionUtil.WrongBackupPinException) {
            }
        }
        if (!interactive) {
            return null to "This backup is locked with a backup PIN. Restore it from Settings to enter the PIN."
        }
        var error: String? = null
        val rejected = mutableListOf<String>()
        repeat(5) {
            val pin = BackupPinPrompter.askPin(error) ?: run {
                lastRejectedPins = rejected.toList()
                return null to "Restore cancelled. Nothing was changed."
            }
            try {
                val plain = BackupEncryptionUtil.decryptWithPin(json, pin)
                // Keep the PIN that opened it: this phone's next backups then open with the same PIN as the
                // phone that made this one, instead of a different PIN typed here earlier
                if (context != null && userKey != null && pin.trim() != saved) BackupPinStore.set(context, userKey, pin)
                return plain to ""
            } catch (_: BackupEncryptionUtil.WrongBackupPinException) {
                rejected += pin.trim()
                error = "That PIN didn't unlock this backup. It may have been made on another phone with a different PIN. Try again, or tap Cancel and Yosan will look for an older backup your PIN opens."
            }
        }
        lastRejectedPins = rejected.toList()
        return null to "Wrong backup PIN. Nothing was changed."
    }

    suspend fun restoreBackupJson(
        jsonString: String,
        database: AppDatabase,
        clearExisting: Boolean = true,
        passphrase: String? = null,
        context: Context? = null,
        interactive: Boolean = false
    ): RestoreResult {
        return try {
            val decryptedJson = try {
                if (BackupEncryptionUtil.isPinProtected(jsonString)) {
                    val (plain, failure) = unlockPinBackup(context, jsonString, interactive)
                    plain ?: return RestoreResult(false, failure, pinProblem = true)
                } else if (BackupEncryptionUtil.isEncrypted(jsonString)) {
                    val candidateKeys = mutableListOf<String>()
                    if (!passphrase.isNullOrBlank()) {
                        val splitKeys = passphrase.split(":::").map { it.trim() }.filter { it.isNotBlank() }
                        candidateKeys.addAll(splitKeys)
                        candidateKeys.addAll(splitKeys.map { it.lowercase() })
                        candidateKeys.add(passphrase.trim())
                        candidateKeys.add(passphrase.trim().lowercase())
                    }
                    try {
                        val prof = database.userProfileDao().getUserProfileOnce()
                        prof?.googleSub?.takeIf { it.isNotBlank() }?.let {
                            candidateKeys.add(it.trim())
                            candidateKeys.add(it.trim().lowercase())
                        }
                        prof?.email?.takeIf { it.isNotBlank() }?.let {
                            candidateKeys.add(it.trim())
                            candidateKeys.add(it.trim().lowercase())
                        }
                    } catch (_: Exception) {}
                    candidateKeys.add("yosan_secure_drive_backup")
                    candidateKeys.add("yosan_secure_backup")

                    var decrypted: String? = null
                    var lastErr: Exception? = null
                    for (key in candidateKeys.distinct()) {
                        try {
                            val res = BackupEncryptionUtil.decrypt(jsonString, key)
                            if (res.isNotBlank() && (res.contains("\"transactions\"") || res.contains("\"accounts\"") || res.contains("\"application\""))) {
                                decrypted = res
                                break
                            }
                        } catch (e: Exception) {
                            lastErr = e
                        }
                    }
                    val legacyPlain = decrypted ?: throw (lastErr ?: IllegalArgumentException("Failed to decrypt backup"))
                    // One-time step: after opening an old email-key backup, ask for a PIN so the next backups use it
                    if (interactive && context != null) {
                        BackupPinStore.pinForNewBackup(context, BackupPinStore.activeUserKey(context), interactive = true)
                    }
                    legacyPlain
                } else {
                    jsonString
                }
            } catch (e: Exception) {
                return RestoreResult(false, "Decryption failed: ${e.message}")
            }
            val cleanJson = decryptedJson.trim().removePrefix("\uFEFF")
            if (cleanJson.isBlank()) {
                return RestoreResult(false, "Backup file is empty")
            }

            val root = JSONObject(cleanJson)
            val appName = root.optString("application", root.optString("appName", ""))
            if (appName.isBlank() && !root.has("transactions") && !root.has("accounts")) {
                return RestoreResult(false, "Unrecognized or corrupted backup file format")
            }

            val expectedChecksum = root.optString("checksum")
            if (expectedChecksum.isNotBlank() && root.has("transactions")) {
                val actual = calculateChecksum(root.getJSONArray("transactions").toString())
                if (actual != expectedChecksum) {
                    android.util.Log.w("BackupService", "Backup checksum warning: expected $expectedChecksum, computed $actual")
                }
            }

            var accCount = 0
            var txCount = 0
            var loanCount = 0
            var compCount = 0

            database.withTransaction {
                // Purge tables only if clearExisting is true
                if (clearExisting) {
                    if (root.has("transactions")) database.transactionDao().deleteAllTransactions()
                    if (root.has("loans")) database.loanDao().deleteAllLoans()
                    if (root.has("loanRepayments")) database.loanRepaymentDao().deleteAllRepayments()
                    if (root.has("companyExpenses")) database.companyExpenseDao().deleteAllCompanyExpenses()
                    if (root.has("accounts")) database.accountDao().deleteAllAccounts()
                    if (root.has("categories")) database.categoryDao().deleteAllCategories()
                    if (root.has("rules")) database.categorizationRuleDao().deleteAllRules()
                    if (root.has("statementImports")) database.statementImportDao().deleteAllImports()
                    if (root.has("budgets")) database.budgetDao().deleteAllBudgets()
                    if (root.has("pendingTransactions")) database.pendingTransactionDao().deleteAll()
                }

                // 1. User Profile
            if (root.has("userProfile")) {
                try {
                    val pObj = root.getJSONObject("userProfile")
                    val profile = UserProfileEntity(
                        id = pObj.optLong("id", 1L),
                        googleSub = pObj.optString("googleSub", ""),
                        name = pObj.optString("name", "User"),
                        email = pObj.optString("email", ""),
                        profilePictureUrl = pObj.optString("profilePictureUrl", ""),
                        emailVerified = pObj.optBoolean("emailVerified", true),
                        currencySymbol = pObj.optString("currencySymbol", "₹"),
                        isDarkMode = pObj.optBoolean("isDarkMode", false),
                        isBiometricEnabled = pObj.optBoolean("isBiometricEnabled", false),
                        isPrivacyBlurEnabled = pObj.optBoolean("isPrivacyBlurEnabled", true),
                        blurTimeoutSeconds = pObj.optInt("blurTimeoutSeconds", 5),
                        isOnboardingCompleted = pObj.optBoolean("isOnboardingCompleted", true),
                        dashboardCardsConfig = pObj.optString("dashboardCardsConfig", "BALANCE:true,OFFICIAL:true,SPENDING:true,MONTHLY:true,INSIGHTS:true,LOANS:true,RECENT:true"),
                        createdAt = pObj.optLong("createdAt", System.currentTimeMillis()),
                        updatedAt = pObj.optLong("updatedAt", System.currentTimeMillis()),
                        lastLoginAt = pObj.optLong("lastLoginAt", System.currentTimeMillis()),
                        isActive = pObj.optBoolean("isActive", true)
                    )
                    if (clearExisting) {
                        database.userProfileDao().insertOrUpdateProfile(profile)
                    } else {
                        val localProfile = database.userProfileDao().getUserProfileOnce()
                        if (localProfile == null || (localProfile.email.isBlank() && profile.email.isNotBlank())) {
                            database.userProfileDao().insertOrUpdateProfile(profile)
                        }
                    }
                } catch (e: Exception) {
                    android.util.Log.e("BackupService", "Error restoring profile", e)
                }
            }

            // 2. Accounts
            if (root.has("accounts")) {
                try {
                    val accArray = root.getJSONArray("accounts")
                    val accList = mutableListOf<AccountEntity>()
                    for (i in 0 until accArray.length()) {
                        val obj = accArray.getJSONObject(i)
                        val typeStr = obj.optString("accountType", "BANK")
                        val accType = try { AccountType.valueOf(typeStr) } catch (_: Exception) { AccountType.BANK }
                        accList.add(
                            AccountEntity(
                                id = obj.optLong("id", 0L),
                                accountName = obj.optString("accountName", "Account"),
                                accountNumberMasked = obj.optString("accountNumberMasked", ""),
                                bankName = obj.optString("bankName", "Bank"),
                                accountType = accType,
                                openingBalance = obj.optDouble("openingBalance", 0.0),
                                currentBalance = obj.optDouble("currentBalance", 0.0),
                                isDefault = obj.optBoolean("isDefault", false),
                                createdAt = obj.optLong("createdAt", System.currentTimeMillis()),
                                updatedAt = obj.optLong("updatedAt", System.currentTimeMillis())
                            )
                        )
                    }
                    if (accList.isNotEmpty()) {
                        if (clearExisting) {
                            database.accountDao().insertAccounts(accList)
                            accCount = accList.size
                        } else {
                            val existingAccounts = database.accountDao().getAllAccountsList()
                            val existingKeys = existingAccounts.map { "${it.accountName.trim().lowercase()}_${it.bankName.trim().lowercase()}" }.toSet()
                            val newAccounts = accList.filter { "${it.accountName.trim().lowercase()}_${it.bankName.trim().lowercase()}" !in existingKeys }
                                .map { it.copy(id = 0L) }
                            if (newAccounts.isNotEmpty()) {
                                database.accountDao().insertAccounts(newAccounts)
                            }
                            accCount = newAccounts.size
                        }
                    }
                } catch (e: Exception) {
                    android.util.Log.e("BackupService", "Error restoring accounts", e)
                }
            }

            // 3. Categories
            if (root.has("categories")) {
                try {
                    val catArray = root.getJSONArray("categories")
                    val catList = mutableListOf<CategoryEntity>()
                    for (i in 0 until catArray.length()) {
                        val obj = catArray.getJSONObject(i)
                        val typeStr = obj.optString("type", "EXPENSE")
                        val catType = try { CategoryType.valueOf(typeStr) } catch (_: Exception) { CategoryType.EXPENSE }
                        catList.add(
                            CategoryEntity(
                                id = obj.optLong("id", 0L),
                                name = obj.optString("name", "General"),
                                type = catType,
                                iconName = obj.optString("iconName", "category"),
                                colorHex = obj.optString("colorHex", "#10B981"),
                                isSystem = obj.optBoolean("isSystem", false),
                                parentCategoryId = if (obj.has("parentCategoryId") && !obj.isNull("parentCategoryId")) obj.optLong("parentCategoryId") else null,
                                createdAt = obj.optLong("createdAt", System.currentTimeMillis()),
                                updatedAt = obj.optLong("updatedAt", System.currentTimeMillis())
                            )
                        )
                    }
                    if (catList.isNotEmpty()) {
                        database.categoryDao().insertCategories(catList)
                    }
                } catch (e: Exception) {
                    android.util.Log.e("BackupService", "Error restoring categories", e)
                }
            }

            // 4. Rules
            if (root.has("rules")) {
                try {
                    val ruleArray = root.getJSONArray("rules")
                    val ruleList = mutableListOf<CategorizationRuleEntity>()
                    for (i in 0 until ruleArray.length()) {
                        val obj = ruleArray.getJSONObject(i)
                        val mTypeStr = obj.optString("matchType", "CONTAINS")
                        val matchType = try { MatchType.valueOf(mTypeStr) } catch (_: Exception) { MatchType.CONTAINS }
                        val txTypeStr = obj.optString("transactionType", "EXPENSE")
                        val txType = try { TransactionType.valueOf(txTypeStr) } catch (_: Exception) { TransactionType.EXPENSE }
                        ruleList.add(
                            CategorizationRuleEntity(
                                id = obj.optLong("id", 0L),
                                keyword = obj.optString("keyword", ""),
                                categoryId = obj.optLong("categoryId", 0L),
                                categoryName = obj.optString("categoryName", "Uncategorized"),
                                subcategoryId = if (obj.has("subcategoryId") && !obj.isNull("subcategoryId")) obj.optLong("subcategoryId") else null,
                                subcategoryName = if (obj.has("subcategoryName") && !obj.isNull("subcategoryName")) obj.optString("subcategoryName") else null,
                                matchType = matchType,
                                priority = obj.optInt("priority", 0),
                                isActive = obj.optBoolean("isActive", true),
                                transactionType = txType,
                                createdAt = obj.optLong("createdAt", System.currentTimeMillis()),
                                updatedAt = obj.optLong("updatedAt", System.currentTimeMillis())
                            )
                        )
                    }
                    if (ruleList.isNotEmpty()) {
                        database.categorizationRuleDao().insertRules(ruleList)
                    }
                } catch (e: Exception) {
                    android.util.Log.e("BackupService", "Error restoring rules", e)
                }
            }

            // 5. Transactions
            if (root.has("transactions")) {
                try {
                    val txArray = root.getJSONArray("transactions")
                    val txList = mutableListOf<TransactionEntity>()
                    for (i in 0 until txArray.length()) {
                        val obj = txArray.getJSONObject(i)
                        val txTypeStr = obj.optString("transactionType", "EXPENSE")
                        val txType = try { TransactionType.valueOf(txTypeStr) } catch (_: Exception) { TransactionType.EXPENSE }
                        val syncId = obj.optString("syncId").ifBlank { UUID.randomUUID().toString() }
                        txList.add(
                            TransactionEntity(
                                id = obj.optLong("id", 0L),
                                syncId = syncId,
                                accountId = obj.optLong("accountId", 1L),
                                transactionDate = obj.optString("transactionDate", ""),
                                description = obj.optString("description", ""),
                                debitAmount = obj.optDouble("debitAmount", 0.0),
                                creditAmount = obj.optDouble("creditAmount", 0.0),
                                amount = obj.optDouble("amount", 0.0),
                                transactionType = txType,
                                balanceAfterTransaction = if (obj.has("balanceAfterTransaction") && !obj.isNull("balanceAfterTransaction")) obj.optDouble("balanceAfterTransaction") else null,
                                categoryId = if (obj.has("categoryId") && !obj.isNull("categoryId")) obj.optLong("categoryId") else null,
                                categoryName = obj.optString("categoryName", "Uncategorized"),
                                subcategoryId = if (obj.has("subcategoryId") && !obj.isNull("subcategoryId")) obj.optLong("subcategoryId") else null,
                                subcategoryName = if (obj.has("subcategoryName") && !obj.isNull("subcategoryName")) obj.optString("subcategoryName") else null,
                                source = obj.optString("source", "MANUAL"),
                                referenceNumber = obj.optString("referenceNumber", ""),
                                notes = obj.optString("notes", ""),
                                isManual = obj.optBoolean("isManual", true),
                                isCategorized = obj.optBoolean("isCategorized", false),
                                categorizationConfidence = obj.optDouble("categorizationConfidence", 0.0).toFloat(),
                                transferId = if (obj.has("transferId") && !obj.isNull("transferId")) obj.optString("transferId") else null,
                                linkedLoanId = if (obj.has("linkedLoanId") && !obj.isNull("linkedLoanId")) obj.optLong("linkedLoanId") else null,
                                advanceId = if (obj.has("advanceId") && !obj.isNull("advanceId")) obj.optString("advanceId") else null,
                                importId = if (obj.has("importId") && !obj.isNull("importId")) obj.optLong("importId") else null,
                                createdAt = obj.optLong("createdAt", System.currentTimeMillis()),
                                updatedAt = obj.optLong("updatedAt", System.currentTimeMillis())
                            )
                        )
                    }
                    if (txList.isNotEmpty()) {
                        if (clearExisting) {
                            database.transactionDao().insertTransactions(txList)
                            txCount = txList.size
                        } else {
                            val existingTxs = database.transactionDao().getAllTransactionsList()
                            val existingSyncIds = existingTxs.mapNotNull { it.syncId.takeIf { s -> s.isNotBlank() } }.toSet()
                            val existingFingerprints = existingTxs.map { "${it.transactionDate}_${it.amount}_${it.description.trim().lowercase()}" }.toSet()
                            val newTxs = txList.filter { tx ->
                                tx.syncId !in existingSyncIds && "${tx.transactionDate}_${tx.amount}_${tx.description.trim().lowercase()}" !in existingFingerprints
                            }.map { it.copy(id = 0L) }
                            if (newTxs.isNotEmpty()) {
                                database.transactionDao().insertTransactions(newTxs)
                            }
                            txCount = newTxs.size
                        }
                    }
                } catch (e: Exception) {
                    android.util.Log.e("BackupService", "Error restoring transactions", e)
                }
            }

            // 6. Loans
            if (root.has("loans")) {
                try {
                    val loanArray = root.getJSONArray("loans")
                    val loanList = mutableListOf<LoanEntity>()
                    for (i in 0 until loanArray.length()) {
                        val obj = loanArray.getJSONObject(i)
                        val statusStr = obj.optString("status", "ACTIVE")
                        val status = try { LoanStatus.valueOf(statusStr) } catch (_: Exception) { LoanStatus.ACTIVE }
                        loanList.add(
                            LoanEntity(
                                id = obj.optLong("id", 0L),
                                personName = obj.optString("personName", "Contact"),
                                personPhone = obj.optString("personPhone", ""),
                                amount = obj.optDouble("amount", 0.0),
                                lentDate = obj.optString("lentDate", ""),
                                expectedRepaymentDate = if (obj.has("expectedRepaymentDate") && !obj.isNull("expectedRepaymentDate")) obj.optString("expectedRepaymentDate") else null,
                                amountRepaid = obj.optDouble("amountRepaid", 0.0),
                                remainingAmount = obj.optDouble("remainingAmount", 0.0),
                                status = status,
                                notes = obj.optString("notes", ""),
                                createdAt = obj.optLong("createdAt", System.currentTimeMillis()),
                                updatedAt = obj.optLong("updatedAt", System.currentTimeMillis())
                            )
                        )
                    }
                    if (loanList.isNotEmpty()) {
                        if (clearExisting) {
                            database.loanDao().insertLoans(loanList)
                            loanCount = loanList.size
                        } else {
                            val existingLoans = database.loanDao().getAllLoansList()
                            val existingLoanKeys = existingLoans.map { "${it.personName.trim().lowercase()}_${it.amount}_${it.lentDate}" }.toSet()
                            val newLoans = loanList.filter { "${it.personName.trim().lowercase()}_${it.amount}_${it.lentDate}" !in existingLoanKeys }
                                .map { it.copy(id = 0L) }
                            if (newLoans.isNotEmpty()) {
                                database.loanDao().insertLoans(newLoans)
                            }
                            loanCount = newLoans.size
                        }
                    }
                } catch (e: Exception) {
                    android.util.Log.e("BackupService", "Error restoring loans", e)
                }
            }

            // 7. Loan Repayments
            if (root.has("loanRepayments")) {
                try {
                    val repArray = root.getJSONArray("loanRepayments")
                    val repList = mutableListOf<LoanRepaymentEntity>()
                    for (i in 0 until repArray.length()) {
                        val obj = repArray.getJSONObject(i)
                        repList.add(
                            LoanRepaymentEntity(
                                id = obj.optLong("id", 0L),
                                loanId = obj.optLong("loanId", 0L),
                                amount = obj.optDouble("amount", 0.0),
                                repaymentDate = obj.optString("repaymentDate", ""),
                                paymentMethod = obj.optString("paymentMethod", "UPI"),
                                notes = obj.optString("notes", ""),
                                createdAt = obj.optLong("createdAt", System.currentTimeMillis())
                            )
                        )
                    }
                    if (repList.isNotEmpty()) {
                        database.loanRepaymentDao().insertRepayments(repList)
                    }
                } catch (e: Exception) {
                    android.util.Log.e("BackupService", "Error restoring loan repayments", e)
                }
            }

            // 8. Company Expenses
            if (root.has("companyExpenses")) {
                try {
                    val compArray = root.getJSONArray("companyExpenses")
                    val compList = mutableListOf<CompanyExpenseEntity>()
                    for (i in 0 until compArray.length()) {
                        val obj = compArray.getJSONObject(i)
                        val isReimbursed = obj.optBoolean("isReimbursed", false)
                        val claimStatus = obj.optString("claimStatus", if (isReimbursed) ClaimStatus.APPROVED else ClaimStatus.PENDING)
                        val submittedDate = if (obj.has("submittedDate") && !obj.isNull("submittedDate")) obj.optString("submittedDate") else null
                        val approvedAmount = if (obj.has("approvedAmount") && !obj.isNull("approvedAmount")) obj.optDouble("approvedAmount") else (if (isReimbursed) obj.optDouble("amount", 0.0) else null)
                        val reimbursedAmount = obj.optDouble("reimbursedAmount", if (isReimbursed) obj.optDouble("amount", 0.0) else 0.0)
                        val advanceId = if (obj.has("advanceId") && !obj.isNull("advanceId")) obj.optString("advanceId") else null
                        compList.add(
                            CompanyExpenseEntity(
                                id = obj.optLong("id", 0L),
                                date = obj.optString("date", ""),
                                amount = obj.optDouble("amount", 0.0),
                                reason = obj.optString("reason", ""),
                                companyName = obj.optString("companyName", "Corporate"),
                                category = obj.optString("category", "Official Expense"),
                                paymentMethod = obj.optString("paymentMethod", "UPI"),
                                isReimbursed = isReimbursed,
                                claimStatus = claimStatus,
                                submittedDate = submittedDate,
                                approvedAmount = approvedAmount,
                                reimbursedAmount = reimbursedAmount,
                                advanceId = advanceId,
                                notes = obj.optString("notes", ""),
                                createdAt = obj.optLong("createdAt", System.currentTimeMillis()),
                                updatedAt = obj.optLong("updatedAt", System.currentTimeMillis())
                            )
                        )
                    }
                    if (compList.isNotEmpty()) {
                        database.companyExpenseDao().insertCompanyExpenses(compList)
                        compCount = compList.size
                    }
                } catch (e: Exception) {
                    android.util.Log.e("BackupService", "Error restoring company expenses", e)
                }
            }

            // 9. Statement Imports
            if (root.has("statementImports")) {
                try {
                    val stmtArray = root.getJSONArray("statementImports")
                    val stmtList = mutableListOf<StatementImportEntity>()
                    for (i in 0 until stmtArray.length()) {
                        val obj = stmtArray.getJSONObject(i)
                        stmtList.add(
                            StatementImportEntity(
                                id = obj.optLong("id", 0L),
                                fileName = obj.optString("fileName", ""),
                                bankName = obj.optString("bankName", ""),
                                importTimestamp = obj.optLong("importTimestamp", System.currentTimeMillis()),
                                totalParsed = obj.optInt("totalParsed", 0),
                                importedCount = obj.optInt("importedCount", 0),
                                duplicateCount = obj.optInt("duplicateCount", 0),
                                auditStatus = obj.optString("auditStatus", StatementAuditStatus.PASS),
                                openingBalance = if (obj.has("openingBalance") && !obj.isNull("openingBalance")) obj.optDouble("openingBalance") else null,
                                closingBalance = if (obj.has("closingBalance") && !obj.isNull("closingBalance")) obj.optDouble("closingBalance") else null,
                                totalDebits = obj.optDouble("totalDebits", 0.0),
                                totalCredits = obj.optDouble("totalCredits", 0.0),
                                discrepancyCount = obj.optInt("discrepancyCount", 0),
                                notes = obj.optString("notes", "")
                            )
                        )
                    }
                    if (stmtList.isNotEmpty()) {
                        for (stmt in stmtList) {
                            database.statementImportDao().insertImport(stmt)
                        }
                    }
                } catch (e: Exception) {
                    android.util.Log.e("BackupService", "Error restoring statement imports", e)
                }
            }

            // 10. Budgets
            if (root.has("budgets")) {
                try {
                    val budgetArray = root.getJSONArray("budgets")
                    val budgetList = mutableListOf<BudgetEntity>()
                    for (i in 0 until budgetArray.length()) {
                        val obj = budgetArray.getJSONObject(i)
                        budgetList.add(
                            BudgetEntity(
                                id = obj.optLong("id", 0L),
                                categoryId = obj.optLong("categoryId", 0L),
                                subcategoryId = if (obj.has("subcategoryId") && !obj.isNull("subcategoryId")) obj.optLong("subcategoryId") else null,
                                monthYear = obj.optString("monthYear", ""),
                                budgetAmount = obj.optDouble("budgetAmount", 0.0),
                                alertThresholdPercent = obj.optInt("alertThresholdPercent", 80),
                                isRolloverEnabled = obj.optBoolean("isRolloverEnabled", false),
                                createdAt = obj.optLong("createdAt", System.currentTimeMillis()),
                                updatedAt = obj.optLong("updatedAt", System.currentTimeMillis())
                            )
                        )
                    }
                    if (budgetList.isNotEmpty()) {
                        if (clearExisting) {
                            database.budgetDao().insertBudgets(budgetList)
                        } else {
                            val existingKeys = database.budgetDao().getAllBudgetsList()
                                .map { "${it.categoryId}_${it.subcategoryId}_${it.monthYear}" }.toSet()
                            val newBudgets = budgetList
                                .filter { "${it.categoryId}_${it.subcategoryId}_${it.monthYear}" !in existingKeys }
                                .map { it.copy(id = 0L) }
                            if (newBudgets.isNotEmpty()) {
                                database.budgetDao().insertBudgets(newBudgets)
                            }
                        }
                    }
                } catch (e: Exception) {
                    android.util.Log.e("BackupService", "Error restoring budgets", e)
                }
            }

            // 11. Pending Transactions
            if (root.has("pendingTransactions")) {
                try {
                    val pendingArray = root.getJSONArray("pendingTransactions")
                    val pendingList = mutableListOf<PendingTransactionEntity>()
                    for (i in 0 until pendingArray.length()) {
                        val obj = pendingArray.getJSONObject(i)
                        val txType = try {
                            TransactionType.valueOf(obj.optString("transactionType", "EXPENSE"))
                        } catch (_: Exception) {
                            TransactionType.EXPENSE
                        }
                        val status = try {
                            PendingStatus.valueOf(obj.optString("status", "PENDING"))
                        } catch (_: Exception) {
                            PendingStatus.PENDING
                        }
                        pendingList.add(
                            PendingTransactionEntity(
                                id = obj.optLong("id", 0L),
                                amount = obj.optDouble("amount", 0.0),
                                transactionType = txType,
                                description = obj.optString("description", ""),
                                merchant = if (obj.has("merchant") && !obj.isNull("merchant")) obj.optString("merchant") else null,
                                categoryId = if (obj.has("categoryId") && !obj.isNull("categoryId")) obj.optLong("categoryId") else null,
                                categoryName = obj.optString("categoryName", "Uncategorized"),
                                subcategoryId = if (obj.has("subcategoryId") && !obj.isNull("subcategoryId")) obj.optLong("subcategoryId") else null,
                                subcategoryName = if (obj.has("subcategoryName") && !obj.isNull("subcategoryName")) obj.optString("subcategoryName") else null,
                                accountId = obj.optLong("accountId", 0L),
                                accountOrCardMask = if (obj.has("accountOrCardMask") && !obj.isNull("accountOrCardMask")) obj.optString("accountOrCardMask") else null,
                                referenceNumber = if (obj.has("referenceNumber") && !obj.isNull("referenceNumber")) obj.optString("referenceNumber") else null,
                                runningBalance = if (obj.has("runningBalance") && !obj.isNull("runningBalance")) obj.optDouble("runningBalance") else null,
                                transactionDate = obj.optString("transactionDate", ""),
                                timestamp = obj.optLong("timestamp", System.currentTimeMillis()),
                                source = obj.optString("source", ""),
                                rawMessage = obj.optString("rawMessage", ""),
                                deduplicationKey = obj.optString("deduplicationKey", ""),
                                status = status,
                                createdAt = obj.optLong("createdAt", System.currentTimeMillis())
                            )
                        )
                    }
                    if (pendingList.isNotEmpty()) {
                        if (clearExisting) {
                            database.pendingTransactionDao().insertAll(pendingList)
                        } else {
                            val existingKeys = database.pendingTransactionDao().getAllPendingTransactionsList()
                                .map { it.deduplicationKey }.toSet()
                            val newPending = pendingList
                                .filter { it.deduplicationKey !in existingKeys }
                                .map { it.copy(id = 0L) }
                            if (newPending.isNotEmpty()) {
                                database.pendingTransactionDao().insertAll(newPending)
                            }
                        }
                    }
                } catch (e: Exception) {
                    android.util.Log.e("BackupService", "Error restoring pending transactions", e)
                }
            }
            }

            // Recalculate all account balances from restored transactions
            try {
                val allAccounts = database.accountDao().getAllAccountsList()
                val allTransactions = database.transactionDao().getAllTransactionsList()
                for (acc in allAccounts) {
                    val accTxs = allTransactions.filter { it.accountId == acc.id }
                    var bal = acc.openingBalance
                    for (tx in accTxs.sortedBy { it.transactionDate }) {
                        when (tx.transactionType) {
                            TransactionType.INCOME, TransactionType.REFUND -> bal += tx.amount
                            TransactionType.EXPENSE, TransactionType.LENDING, TransactionType.INVESTMENT -> bal -= tx.amount
                            TransactionType.TRANSFER -> {
                                if (tx.creditAmount > 0) bal += tx.creditAmount else bal -= tx.debitAmount
                            }
                            else -> {}
                        }
                    }
                    database.accountDao().updateBalance(acc.id, bal)
                }
            } catch (e: Exception) {
                android.util.Log.w("BackupService", "Balance recalculation non-fatal failure", e)
            }

            RestoreResult(
                success = true,
                message = "Restored: $accCount accounts, $txCount transactions, $loanCount loans, $compCount official expenses",
                accountsCount = accCount,
                transactionsCount = txCount,
                loansCount = loanCount,
                companyExpensesCount = compCount
            )
        } catch (e: Exception) {
            android.util.Log.e("BackupService", "Error parsing backup JSON", e)
            RestoreResult(false, "Invalid backup format: ${e.localizedMessage ?: "Unknown error"}")
        }
    }

    fun shareBackupFile(context: Context, backupFile: File) {
        try {
            com.example.utils.AppPreferences(context).isExternalIntentActive = true
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                backupFile
            )
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "application/json"
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = ClipData.newRawUri("Yosan Backup", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(intent, "Share / Save Yosan Backup").apply {
                clipData = ClipData.newRawUri("Yosan Backup", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(chooser)
        } catch (e: Exception) {
            android.util.Log.e("BackupService", "Error sharing backup", e)
            android.widget.Toast.makeText(context, "Error sharing backup: ${e.message}", android.widget.Toast.LENGTH_LONG).show()
        }
    }
}
