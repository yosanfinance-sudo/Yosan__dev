package com.example.features.import

import com.example.features.walkthrough.tourAnchor
import com.example.features.walkthrough.spotlightTarget
import com.example.features.walkthrough.SpotlightTourManager
import com.example.features.walkthrough.SpotlightStep
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInRoot

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

import androidx.compose.foundation.verticalScroll
import com.example.data.local.entity.StatementAuditStatus
import com.example.data.local.entity.StatementImportEntity
import com.example.ui.components.CategoryChip
import com.example.ui.theme.*
import com.example.features.transactions.FinanceViewModel
import com.example.utils.CurrencyFormatter
import com.example.utils.DateUtils
import com.example.utils.HapticHelper

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImportStatementScreen(
    viewModel: FinanceViewModel,
    onImportSuccess: () -> Unit,
    initialTab: Int = 0,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val previewResult by viewModel.importPreview.collectAsState()
    val isImporting by viewModel.isImporting.collectAsState()
    val accounts by viewModel.accounts.collectAsState()
    var customText by remember { mutableStateOf("") }
    var skipDuplicates by remember { mutableStateOf(true) }
    var selectedFileName by remember { mutableStateOf<String?>(null) }
    // The bank/account the user picked for this statement. Never defaulted: import stays
    // disabled until the user chooses one (detection only suggests).
    var selectedAccountId by remember { mutableStateOf<Long?>(null) }
    var selectedNewBankName by remember { mutableStateOf<String?>(null) }
    var selectedPdfUri by remember { mutableStateOf<Uri?>(null) }
    var pdfDocPages by remember { mutableStateOf<List<Bitmap>>(emptyList()) }
    var currentPdfPage by remember { mutableIntStateOf(0) }
    var isRenderingPdf by remember { mutableStateOf(false) }
    var uploadProgress by remember { mutableFloatStateOf(0f) }
    var isParsingStatement by remember { mutableStateOf(false) }

    LaunchedEffect(isImporting, isParsingStatement) {
        if (isImporting || isParsingStatement) {
            uploadProgress = 0.08f
            while (uploadProgress < 0.90f) {
                kotlinx.coroutines.delay(100)
                uploadProgress += (0.92f - uploadProgress) * 0.12f
            }
        } else {
            if (uploadProgress > 0f) {
                uploadProgress = 1.0f
                kotlinx.coroutines.delay(400)
                uploadProgress = 0f
            }
        }
    }

    // Detected bank or file name only suggest an account; the user still has to confirm it
    val suggestedAccountId = remember(selectedFileName, previewResult?.detectedBank, accounts) {
        val bank = previewResult?.detectedBank
        val byBank = if (bank != null && bank != SupportedBank.UNKNOWN) {
            accounts.firstOrNull { it.bankName.equals(bank.displayName, ignoreCase = true) }
        } else null
        val name = selectedFileName
        val byFileName = if (name != null) {
            accounts.firstOrNull { acc ->
                (acc.bankName.isNotBlank() && name.contains(acc.bankName, ignoreCase = true)) ||
                    (acc.accountName.isNotBlank() && name.contains(acc.accountName, ignoreCase = true))
            }
        } else null
        (byBank ?: byFileName)?.id
    }
    val statementImports by viewModel.statementImports.collectAsState()
    val isPasswordPromptRequired by viewModel.isPasswordPromptRequired.collectAsState()
    var pdfPasswordInput by remember { mutableStateOf("") }
    var isPasswordVisible by remember { mutableStateOf(false) }
    var selectedScreenTab by remember(initialTab) { mutableIntStateOf(initialTab) }
    var showAuditDetailsDialog by remember { mutableStateOf(false) }
    var importToDelete by remember { mutableStateOf<StatementImportEntity?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            pdfDocPages.forEach { runCatching { if (!it.isRecycled) it.recycle() } }
        }
    }

    LaunchedEffect(selectedPdfUri) {
        val uri = selectedPdfUri
        if (uri != null) {
            isRenderingPdf = true
            val pages = withContext(Dispatchers.IO) {
                val resultList = mutableListOf<Bitmap>()
                try {
                    context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                        PdfRenderer(pfd).use { renderer ->
                            val count = renderer.pageCount.coerceAtMost(3)
                            for (i in 0 until count) {
                                renderer.openPage(i).use { page ->
                                    val width = page.width
                                    val height = page.height
                                    val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.RGB_565)
                                    val canvas = Canvas(bmp)
                                    canvas.drawColor(android.graphics.Color.WHITE)
                                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                    resultList.add(bmp)
                                }
                            }
                        }
                    }
                } catch (_: Exception) {}
                resultList
            }
            pdfDocPages.forEach { runCatching { if (!it.isRecycled) it.recycle() } }
            pdfDocPages = pages
            currentPdfPage = 0
            isRenderingPdf = false
        } else {
            pdfDocPages.forEach { runCatching { if (!it.isRecycled) it.recycle() } }
            pdfDocPages = emptyList()
            isRenderingPdf = false
        }
    }

    // A new file needs its own bank choice
    LaunchedEffect(selectedFileName) {
        selectedAccountId = null
        selectedNewBankName = null
    }

    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        uri?.let {
            val resolved = resolveStatementFileInfo(context, it)
            if (resolved.fileSize > 3 * 1024 * 1024L) {
                viewModel.showMessage("File size exceeds 3 MB limit. Please select a statement under 3 MB.")
                return@rememberLauncherForActivityResult
            }
            if (resolved.isSupported) {
                selectedFileName = resolved.fileName
                if (resolved.fileName.endsWith(".pdf", ignoreCase = true)) {
                    selectedPdfUri = it
                } else {
                    selectedPdfUri = null
                }
                viewModel.parseStatementUri(context, it, resolved.fileName)
            } else {
                viewModel.showMessage("Invalid file format. Please select an Excel (.xlsx, .xls) or PDF (.pdf) statement.")
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .testTag("import_statement_screen")
    ) {
        // Tab Row: 0 = Import Statement, 1 = History
        TabRow(
            selectedTabIndex = selectedScreenTab,
            modifier = Modifier.fillMaxWidth()
        ) {
            Tab(
                selected = selectedScreenTab == 0,
                onClick = { selectedScreenTab = 0 },
                text = { Text("Import statement") },
                icon = { Icon(Icons.Default.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp)) }
            )
            Tab(
                selected = selectedScreenTab == 1,
                onClick = { selectedScreenTab = 1 },
                text = { Text("History (${statementImports.size})") },
                icon = { Icon(Icons.Default.History, contentDescription = null, modifier = Modifier.size(18.dp)) }
            )
        }

        if (selectedScreenTab == 0) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentPadding = PaddingValues(bottom = 24.dp)
            ) {
                // 1. Header with Bank Support Notice
                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp)
                    ) {
                        Text(
                            text = "Upload bank statements in Excel (.xlsx, .xls) or PDF (.pdf) formats with automated mathematical reconciliation.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                // Apple-style Percentage Loading Line Progress
                if (isImporting || isParsingStatement || uploadProgress > 0f) {
                    item(key = "upload_progress_apple_line") {
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 6.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            shape = AppShapes.Card,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                        ) {
                            Column(modifier = Modifier.padding(14.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(16.dp),
                                            strokeWidth = 2.dp,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = if (isImporting) "Importing Transactions..." else "Uploading & Parsing Statement...",
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                    Text(
                                        text = "${(uploadProgress * 100).toInt()}%",
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                                Spacer(modifier = Modifier.height(10.dp))
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(6.dp)
                                        .clip(RoundedCornerShape(3.dp))
                                        .background(MaterialTheme.colorScheme.surfaceVariant)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth(uploadProgress.coerceIn(0f, 1f))
                                            .fillMaxHeight()
                                            .clip(RoundedCornerShape(3.dp))
                                            .background(
                                                Brush.horizontalGradient(
                                                    listOf(
                                                        MaterialTheme.colorScheme.primary,
                                                        MaterialTheme.colorScheme.tertiary
                                                    )
                                                )
                                            )
                                    )
                                }
                            }
                        }
                    }
                }

                // 2. Upload Document Card (PDF, Excel, CSV)
                item {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp)
                            .spotlightTarget(SpotlightStep.IMPORT_STATEMENT)
                            .tourAnchor("import_upload")
                            .clip(AppShapes.Card),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f))
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Default.FileUpload,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "Upload bank statement (Excel / PDF)",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "Select an Excel spreadsheet (.xlsx, .xls) or PDF statement from your device storage.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (selectedFileName != null) {
                                Spacer(modifier = Modifier.height(8.dp))
                                Surface(
                                    color = MaterialTheme.colorScheme.surface,
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Description,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = selectedFileName!!,
                                            style = MaterialTheme.typography.bodySmall,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                }
                            }
                            Spacer(modifier = Modifier.height(12.dp))
                            Button(
                                onClick = {
                                    viewModel.setExternalIntentActive(true)
                                    filePickerLauncher.launch(SUPPORTED_STATEMENT_MIMES)
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Select statement file (.xlsx, .xls, .pdf)")
                            }
                        }
                    }
                }

                // 2b. Document Preview (Multi-page display for uploaded PDF statements)
                if (isRenderingPdf || pdfDocPages.isNotEmpty()) {
                    item {
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 6.dp)
                                .clip(AppShapes.Card),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(16.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(
                                            imageVector = Icons.Default.PictureAsPdf,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(20.dp)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = "Document preview",
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                    if (pdfDocPages.isNotEmpty()) {
                                        Surface(
                                            color = MaterialTheme.colorScheme.primaryContainer,
                                            shape = RoundedCornerShape(8.dp)
                                        ) {
                                            Text(
                                                text = "Page ${currentPdfPage + 1} of ${pdfDocPages.size}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                                fontWeight = FontWeight.Bold,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                            )
                                        }
                                    }
                                }

                                Spacer(modifier = Modifier.height(12.dp))

                                if (isRenderingPdf && pdfDocPages.isEmpty()) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(260.dp)
                                            .clip(AppShapes.Card)
                                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                                    }
                                } else if (pdfDocPages.isNotEmpty()) {
                                    // Multi-page navigation controls
                                    if (pdfDocPages.size > 1) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(bottom = 10.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            FilledTonalButton(
                                                onClick = { if (currentPdfPage > 0) currentPdfPage-- },
                                                enabled = currentPdfPage > 0,
                                                shape = AppShapes.Card,
                                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                                            ) {
                                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Previous page", modifier = Modifier.size(16.dp))
                                                Spacer(modifier = Modifier.width(4.dp))
                                                Text("Previous")
                                            }

                                            Text(
                                                text = "Page ${currentPdfPage + 1} / ${pdfDocPages.size}",
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.Bold,
                                                color = MaterialTheme.colorScheme.primary
                                            )

                                            FilledTonalButton(
                                                onClick = { if (currentPdfPage < pdfDocPages.size - 1) currentPdfPage++ },
                                                enabled = currentPdfPage < pdfDocPages.size - 1,
                                                shape = AppShapes.Card,
                                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                                            ) {
                                                Text("Next")
                                                Spacer(modifier = Modifier.width(4.dp))
                                                Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "Next page", modifier = Modifier.size(16.dp))
                                            }
                                        }
                                    }

                                    val currentBmp = pdfDocPages.getOrNull(currentPdfPage) ?: pdfDocPages.first()
                                    Card(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(AppShapes.Card),
                                        colors = CardDefaults.cardColors(containerColor = Color.White),
                                        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                                    ) {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(6.dp)
                                        ) {
                                            Image(
                                                bitmap = currentBmp.asImageBitmap(),
                                                contentDescription = "Statement Document Page ${currentPdfPage + 1}",
                                                contentScale = ContentScale.FillWidth,
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clip(RoundedCornerShape(8.dp))
                                            )
                                        }
                                    }

                                    // Multi-page thumbnail strip for fast page switching
                                    if (pdfDocPages.size > 1) {
                                        Spacer(modifier = Modifier.height(12.dp))
                                        Text(
                                            text = "All Document Pages (${pdfDocPages.size})",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Spacer(modifier = Modifier.height(6.dp))
                                        LazyRow(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                                        ) {
                                            itemsIndexed(pdfDocPages) { idx, bmp ->
                                                val isSelected = idx == currentPdfPage
                                                Column(
                                                    horizontalAlignment = Alignment.CenterHorizontally,
                                                    modifier = Modifier
                                                        .clip(RoundedCornerShape(8.dp))
                                                        .clickable { currentPdfPage = idx }
                                                        .border(
                                                            width = if (isSelected) 2.dp else 1.dp,
                                                            color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                                                            shape = RoundedCornerShape(8.dp)
                                                        )
                                                        .padding(4.dp)
                                                ) {
                                                    Image(
                                                        bitmap = bmp.asImageBitmap(),
                                                        contentDescription = "Thumbnail Page ${idx + 1}",
                                                        modifier = Modifier
                                                            .height(80.dp)
                                                            .width(56.dp)
                                                            .clip(RoundedCornerShape(4.dp)),
                                                        contentScale = ContentScale.Fit
                                                    )
                                                    Spacer(modifier = Modifier.height(2.dp))
                                                    Text(
                                                        text = "Page ${idx + 1}",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        fontSize = 10.sp,
                                                        color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // 3. Custom Paste Input Area
                item {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                            .clip(AppShapes.Card),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Text(
                                text = "Or paste statement text",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            OutlinedTextField(
                                value = customText,
                                onValueChange = { customText = it },
                                placeholder = { Text("Txn Date,Description,Debit,Credit,Balance\n2026-02-01,STORE PURCHASE,340,0,45000") },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(100.dp),
                                shape = AppShapes.Card
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Button(
                                onClick = { viewModel.previewStatement(customText, "pasted_statement.csv") },
                                enabled = customText.isNotBlank(),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Parse & preview text")
                            }
                        }
                    }
                }

                // 4. Preview & Validation Section
                if (previewResult != null) {
                    val preview = previewResult!!
                    item {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp)
                        ) {
                            // 4a. Detected Bank & Override Selector
                            Card(
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                shape = AppShapes.Card,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(12.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "Bank: ${preview.detectedBank.displayName}",
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                        Text(
                                            text = "Bank override",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Spacer(modifier = Modifier.height(8.dp))
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .horizontalScroll(rememberScrollState()),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        listOf(
                                            SupportedBank.INDIAN_BANK to "Indian Bank",
                                            SupportedBank.STATE_BANK to "State Bank",
                                            SupportedBank.CANARA_BANK to "Canara Bank",
                                            SupportedBank.YES_BANK to "YES Bank",
                                            SupportedBank.INDUSIND_BANK to "IndusInd Bank"
                                        ).forEach { (bankEnum, bankLabel) ->
                                            val isSelected = preview.detectedBank == bankEnum
                                            FilterChip(
                                                selected = isSelected,
                                                onClick = {
                                                    HapticHelper.vibrateClick(context)
                                                    viewModel.setManualBankOverride(bankEnum)
                                                    val matched = accounts.firstOrNull {
                                                        it.bankName.equals(bankLabel, ignoreCase = true) ||
                                                            it.bankName.equals(bankEnum.displayName, ignoreCase = true)
                                                    }
                                                    selectedAccountId = matched?.id
                                                    selectedNewBankName = if (matched == null) bankEnum.displayName else null
                                                },
                                                label = { Text(bankLabel) },
                                                leadingIcon = if (isSelected) {
                                                    { Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                                                } else null
                                            )
                                        }
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.height(10.dp))

                            // 4b. Bank account the statement belongs to (required, never defaulted)
                            val hasBankChoice = selectedAccountId != null || selectedNewBankName != null
                            Card(
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                shape = AppShapes.Card,
                                border = BorderStroke(
                                    1.dp,
                                    if (hasBankChoice) MaterialTheme.colorScheme.outlineVariant else MaterialTheme.colorScheme.error.copy(alpha = 0.6f)
                                ),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(12.dp)) {
                                    Text(
                                        text = "Select bank account *",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = if (hasBankChoice) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error
                                    )
                                    val suggested = accounts.firstOrNull { it.id == suggestedAccountId }
                                    Text(
                                        text = when {
                                            hasBankChoice -> "Transactions will be imported into the selected account."
                                            suggested != null -> "Suggested: ${suggested.bankName.ifBlank { suggested.accountName }}. Tap it to confirm."
                                            else -> "Choose which bank this statement is from before importing."
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Spacer(modifier = Modifier.height(8.dp))
                                    val detected = preview.detectedBank
                                    val detectedHasAccount = detected == SupportedBank.UNKNOWN ||
                                        accounts.any { it.bankName.equals(detected.displayName, ignoreCase = true) }
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .horizontalScroll(rememberScrollState()),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        accounts.forEach { acc ->
                                            val isChosen = selectedAccountId == acc.id
                                            val label = acc.bankName.ifBlank { acc.accountName }
                                            FilterChip(
                                                selected = isChosen,
                                                onClick = {
                                                    HapticHelper.vibrateClick(context)
                                                    selectedAccountId = if (isChosen) null else acc.id
                                                    selectedNewBankName = null
                                                },
                                                label = { Text(if (acc.id == suggestedAccountId && !isChosen) "$label (suggested)" else label) },
                                                leadingIcon = if (isChosen) {
                                                    { Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                                                } else null
                                            )
                                        }
                                        if (!detectedHasAccount) {
                                            val isChosen = selectedNewBankName.equals(detected.displayName, ignoreCase = true)
                                            FilterChip(
                                                selected = isChosen,
                                                onClick = {
                                                    HapticHelper.vibrateClick(context)
                                                    selectedAccountId = null
                                                    selectedNewBankName = if (isChosen) null else detected.displayName
                                                },
                                                label = { Text("New account: ${detected.displayName}") },
                                                leadingIcon = {
                                                    Icon(if (isChosen) Icons.Default.Check else Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                                }
                                            )
                                        }
                                        val pendingNewBank = selectedNewBankName
                                        if (pendingNewBank != null && !pendingNewBank.equals(detected.displayName, ignoreCase = true)) {
                                            FilterChip(
                                                selected = true,
                                                onClick = { selectedNewBankName = null },
                                                label = { Text("New account: $pendingNewBank") },
                                                leadingIcon = { Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                                            )
                                        }
                                    }
                                    if (accounts.isEmpty() && detectedHasAccount && selectedNewBankName == null) {
                                        Text(
                                            text = "No bank accounts yet: pick the bank format above to create one.",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.error
                                        )
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.height(10.dp))

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Checkbox(
                                    checked = skipDuplicates,
                                    onCheckedChange = { skipDuplicates = it }
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(text = "Skip duplicate transactions", style = MaterialTheme.typography.bodyMedium)
                            }

                            Spacer(modifier = Modifier.height(10.dp))

                            Button(
                                onClick = {
                                    val chosenAccount = accounts.firstOrNull { it.id == selectedAccountId }
                                    val newBank = selectedNewBankName
                                    if (chosenAccount != null) {
                                        viewModel.confirmImport(
                                            skipDuplicates = skipDuplicates,
                                            targetAccountId = chosenAccount.id,
                                            bankName = chosenAccount.bankName.ifBlank { chosenAccount.accountName },
                                            onComplete = onImportSuccess
                                        )
                                    } else if (newBank != null) {
                                        viewModel.ensureAccountForBank(newBank) { newAccId ->
                                            viewModel.confirmImport(
                                                skipDuplicates = skipDuplicates,
                                                targetAccountId = newAccId,
                                                bankName = newBank,
                                                onComplete = onImportSuccess
                                            )
                                        }
                                    }
                                },
                                enabled = !isImporting && preview.validRows.isNotEmpty() && hasBankChoice,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
                            ) {
                                if (isImporting) {
                                    CircularProgressIndicator(color = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(20.dp))
                                } else {
                                    Icon(Icons.Default.Check, contentDescription = null)
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        if (hasBankChoice) "Confirm & Import ${preview.validRows.size} Transactions" else "Select a bank account to import",
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(14.dp))
                            Text(
                                text = "Transactions Preview (${preview.validRows.size})",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    items(preview.validRows) { row ->
                        ImportRowPreviewCard(row = row, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
                    }
                }
            }
        } else {
            // Tab 1: Statement Import History
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                item {
                    Text(
                        text = "Statement import history & audits",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Review previously parsed statements, audit outcomes, or safely delete an imported batch and its transactions.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (statementImports.isEmpty()) {
                    item {
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 24.dp)
                                .spotlightTarget(SpotlightStep.IMPORT_HISTORY)
                                .tourAnchor("import_history"),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Icon(
                                    imageVector = Icons.Default.ReceiptLong,
                                    contentDescription = null,
                                    modifier = Modifier.size(48.dp),
                                    tint = MaterialTheme.colorScheme.outline
                                )
                                Spacer(modifier = Modifier.height(12.dp))
                                Text(
                                    text = "No imported statements yet",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = "Statements imported from Indian Bank, State Bank, Canara Bank, YES Bank, or IndusInd Bank will appear here along with mathematical audit logs.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                                )
                            }
                        }
                    }
                } else {
                    items(statementImports, key = { it.id }) { item ->
                        StatementImportHistoryCard(
                            item = item,
                            onDeleteClick = { importToDelete = item },
                            modifier = if (item == statementImports.firstOrNull()) {
                                Modifier.spotlightTarget(SpotlightStep.IMPORT_HISTORY).tourAnchor("import_history")
                            } else Modifier
                        )
                    }
                }
            }
        }
    }



    // Dialog 2: Delete Import Confirmation Dialog
    if (importToDelete != null) {
        val target = importToDelete!!
        AlertDialog(
            onDismissRequest = { importToDelete = null },
            icon = {
                Icon(
                    imageVector = Icons.Default.Warning,
                    contentDescription = null,
                    tint = ExpenseRed
                )
            },
            title = {
                Text(
                    text = "Delete imported transactions?",
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "You are about to delete ${target.importedCount} transactions associated with this import:",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Text(text = "File: ${target.fileName}", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodySmall)
                            Text(text = "Bank: ${target.bankName}", style = MaterialTheme.typography.bodySmall)
                            Text(text = "Imported: ${DateUtils.formatDateTime(target.importTimestamp)}", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    Text(
                        text = "This action will remove all ${target.importedCount} imported transactions from your account and automatically recalculate running balances. You can undo this from Undo & action history.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val id = target.id
                        importToDelete = null
                        viewModel.deleteStatementImport(id)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = ExpenseRed)
                ) {
                    Text("Delete transactions")
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { importToDelete = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    if (isPasswordPromptRequired) {
        AlertDialog(
            onDismissRequest = {
                viewModel.dismissStatementPasswordPrompt()
                pdfPasswordInput = ""
            },
            icon = {
                Icon(
                    imageVector = Icons.Default.Lock,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(28.dp)
                )
            },
            title = {
                Text("Password protected PDF", fontWeight = FontWeight.Bold)
            },
            text = {
                Column {
                    Text(
                        text = "This bank statement PDF is encrypted. Enter your document password (commonly Date of Birth in DDMMYYYY or registered phone/PAN number).",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    OutlinedTextField(
                        value = pdfPasswordInput,
                        onValueChange = { pdfPasswordInput = it },
                        label = { Text("Statement password") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        visualTransformation = if (isPasswordVisible) androidx.compose.ui.text.input.VisualTransformation.None else androidx.compose.ui.text.input.PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(onClick = { isPasswordVisible = !isPasswordVisible }) {
                                Icon(
                                    imageVector = if (isPasswordVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                    contentDescription = if (isPasswordVisible) "Hide password" else "Show password"
                                )
                            }
                        }
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (pdfPasswordInput.isNotBlank()) {
                            com.example.utils.HapticHelper.vibrateClick(context)
                            viewModel.submitStatementPassword(context, pdfPasswordInput)
                            pdfPasswordInput = ""
                        }
                    },
                    enabled = pdfPasswordInput.isNotBlank()
                ) {
                    Text("Unlock & import")
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    com.example.utils.HapticHelper.vibrateClick(context)
                    viewModel.dismissStatementPasswordPrompt()
                    pdfPasswordInput = ""
                }) {
                    Text("Cancel")
                }
            }
        )
    }
}

data class ResolvedStatementFile(
    val fileName: String,
    val isSupported: Boolean,
    val fileSize: Long = 0L
)

private val SUPPORTED_STATEMENT_MIMES = arrayOf(
    "application/pdf",
    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
    "application/vnd.ms-excel",
    "application/x-excel",
    "application/msexcel",
    "application/excel",
    "text/csv",
    "text/comma-separated-values",
    "text/plain",
    "application/octet-stream"
)

private fun resolveStatementFileInfo(context: Context, uri: Uri): ResolvedStatementFile {
    var fileName = ""
    var fileSize = 0L

    // 1. Try OpenableColumns.DISPLAY_NAME & SIZE
    try {
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (nameIndex != -1) {
                    fileName = cursor.getString(nameIndex) ?: ""
                }
                val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (sizeIndex != -1 && !cursor.isNull(sizeIndex)) {
                    fileSize = cursor.getLong(sizeIndex)
                }
            }
        }
    } catch (_: Exception) {}

    if (fileSize <= 0L) {
        try {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                fileSize = afd.length
            }
        } catch (_: Exception) {}
    }

    // 2. Fallback to URI lastPathSegment
    if (fileName.isBlank()) {
        val lastSegment = uri.lastPathSegment
        if (!lastSegment.isNullOrBlank()) {
            fileName = lastSegment.substringAfterLast('/').substringAfterLast(':')
        }
    }
    if (fileName.isBlank()) {
        fileName = "statement"
    }

    val lower = fileName.lowercase()
    val hasValidExt = lower.endsWith(".xlsx") || lower.endsWith(".xls") || lower.endsWith(".pdf") || lower.endsWith(".csv")
    if (hasValidExt) {
        return ResolvedStatementFile(fileName, true, fileSize)
    }

    // 3. Inspect ContentResolver MIME type
    val mimeType = try {
        context.contentResolver.getType(uri)?.lowercase()
    } catch (_: Exception) { null }

    when {
        mimeType == "application/pdf" -> return ResolvedStatementFile("$fileName.pdf", true, fileSize)
        mimeType == "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" -> return ResolvedStatementFile("$fileName.xlsx", true, fileSize)
        mimeType == "application/vnd.ms-excel" || mimeType == "application/x-excel" || mimeType == "application/msexcel" || mimeType == "application/excel" -> return ResolvedStatementFile("$fileName.xls", true, fileSize)
        mimeType == "text/csv" || mimeType == "text/comma-separated-values" -> return ResolvedStatementFile("$fileName.csv", true, fileSize)
    }

    // 4. Magic bytes inspection from stream
    try {
        context.contentResolver.openInputStream(uri)?.use { stream ->
            val header = ByteArray(16)
            val read = stream.read(header)
            if (read >= 4) {
                // PDF: %PDF
                if (header[0] == 0x25.toByte() && header[1] == 0x50.toByte() && header[2] == 0x44.toByte() && header[3] == 0x46.toByte()) {
                    return ResolvedStatementFile("$fileName.pdf", true, fileSize)
                }
                // ZIP / XLSX: PK\x03\x04
                if (header[0] == 0x50.toByte() && header[1] == 0x4B.toByte() && header[2] == 0x03.toByte() && header[3] == 0x04.toByte()) {
                    return ResolvedStatementFile("$fileName.xlsx", true, fileSize)
                }
                // OLE2 / XLS: 0xD0, 0xCF, 0x11, 0xE0
                if (read >= 8 && header[0] == 0xD0.toByte() && header[1] == 0xCF.toByte() && header[2] == 0x11.toByte() && header[3] == 0xE0.toByte()) {
                    return ResolvedStatementFile("$fileName.xls", true, fileSize)
                }
            }
        }
    } catch (_: Exception) {}

    return ResolvedStatementFile(fileName, false, fileSize)
}

@Composable
fun ImportRowPreviewCard(row: ParsedImportRow, modifier: Modifier = Modifier) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .clip(AppShapes.Card),
        colors = CardDefaults.cardColors(
            containerColor = if (row.isDuplicate) OutstandingAmber.copy(alpha = 0.1f) else MaterialTheme.colorScheme.surface
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp)
        ) {
            // Line 1: Description on left, Amount on right
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = row.description,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )

                Spacer(modifier = Modifier.width(8.dp))

                val isIncome = row.creditAmount > 0
                Text(
                    text = "${if (isIncome) "+" else "-"}${CurrencyFormatter.formatInr(row.amount)}",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                    color = if (isIncome) IncomeGreen else ExpenseRed
                )
            }

            // Line 2: Reference number on left, Running Balance on right
            if (row.referenceNumber.isNotBlank() || row.balance != null) {
                Spacer(modifier = Modifier.height(2.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (row.referenceNumber.isNotBlank()) {
                        Text(
                            text = "Ref: ${row.referenceNumber}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                    } else {
                        Spacer(modifier = Modifier.weight(1f))
                    }

                    if (row.balance != null) {
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Bal: ${CurrencyFormatter.formatInrCompact(row.balance)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 10.sp
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            // Line 3: Category Chip + Date + Duplicate Tag
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CategoryChip(
                    categoryName = row.suggestedCategory,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (!row.suggestedSubcategoryName.isNullOrBlank()) {
                    Spacer(modifier = Modifier.width(4.dp))
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f),
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        Text(
                            text = row.suggestedSubcategoryName,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            fontSize = 10.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = DateUtils.formatShortDisplay(row.date),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 11.sp,
                    maxLines = 1
                )
                if (row.isDuplicate) {
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Duplicate",
                        color = OutstandingAmber,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        fontSize = 10.sp
                    )
                }
                if (row.hasDiscrepancy) {
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Audit flag",
                        color = ExpenseRed,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        fontSize = 10.sp
                    )
                }
            }
        }
    }
}

@Composable
fun StatementAuditDetailsDialog(
    audit: StatementAuditReport,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = when (audit.status) {
                        StatementAuditStatus.PASS -> Icons.Default.CheckCircle
                        StatementAuditStatus.REVIEW_REQUIRED -> Icons.Default.Warning
                        else -> Icons.Default.Info
                    },
                    contentDescription = null,
                    tint = when (audit.status) {
                        StatementAuditStatus.PASS -> IncomeGreen
                        StatementAuditStatus.REVIEW_REQUIRED -> OutstandingAmber
                        else -> MaterialTheme.colorScheme.primary
                    }
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("Statement audit report", fontWeight = FontWeight.Bold)
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    color = when (audit.status) {
                        StatementAuditStatus.PASS -> IncomeGreen.copy(alpha = 0.12f)
                        StatementAuditStatus.REVIEW_REQUIRED -> OutstandingAmber.copy(alpha = 0.12f)
                        else -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.3f)
                    },
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        Text(
                            text = "Audit Outcome: ${audit.status}",
                            fontWeight = FontWeight.Bold,
                            style = MaterialTheme.typography.titleSmall,
                            color = when (audit.status) {
                                StatementAuditStatus.PASS -> IncomeGreen
                                StatementAuditStatus.REVIEW_REQUIRED -> OutstandingAmber
                                else -> MaterialTheme.colorScheme.primary
                            }
                        )
                        Text(
                            text = "Detected Bank: ${audit.detectedBank.displayName}",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }

                HorizontalDivider()

                Text("Audit summary", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Total parsed transactions:", style = MaterialTheme.typography.bodySmall)
                    Text("${audit.validCount}", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodySmall)
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Duplicate transactions:", style = MaterialTheme.typography.bodySmall)
                    Text("${audit.duplicateCount}", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodySmall)
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Total withdrawals (debits):", style = MaterialTheme.typography.bodySmall)
                    Text("-${CurrencyFormatter.formatInr(audit.totalDebits)}", fontWeight = FontWeight.SemiBold, color = ExpenseRed, style = MaterialTheme.typography.bodySmall)
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Total deposits (credits):", style = MaterialTheme.typography.bodySmall)
                    Text("+${CurrencyFormatter.formatInr(audit.totalCredits)}", fontWeight = FontWeight.SemiBold, color = IncomeGreen, style = MaterialTheme.typography.bodySmall)
                }

                if (audit.openingBalance != null || audit.closingBalance != null) {
                    HorizontalDivider()
                    Text("Balance reconciliation", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
                    if (audit.openingBalance != null) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("Opening balance:", style = MaterialTheme.typography.bodySmall)
                            Text(CurrencyFormatter.formatInr(audit.openingBalance), fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    if (audit.closingBalance != null) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("Statement closing balance:", style = MaterialTheme.typography.bodySmall)
                            Text(CurrencyFormatter.formatInr(audit.closingBalance), fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    if (audit.calculatedClosingBalance != null) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("Reconciled balance:", style = MaterialTheme.typography.bodySmall)
                            Text(
                                CurrencyFormatter.formatInr(audit.calculatedClosingBalance),
                                fontWeight = FontWeight.Bold,
                                color = if (audit.balanceReconciliationPassed == true) IncomeGreen else ExpenseRed,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Reconciliation check:", style = MaterialTheme.typography.bodySmall)
                        Text(
                            text = if (audit.balanceReconciliationPassed == true) "PASSED" else if (audit.balanceReconciliationPassed == false) "FAILED" else "INCOMPLETE",
                            fontWeight = FontWeight.Bold,
                            color = if (audit.balanceReconciliationPassed == true) IncomeGreen else if (audit.balanceReconciliationPassed == false) ExpenseRed else MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }

                if (audit.discrepancies.isNotEmpty()) {
                    HorizontalDivider()
                    Text("Flagged Discrepancies (${audit.discrepancies.size})", fontWeight = FontWeight.Bold, color = OutstandingAmber, style = MaterialTheme.typography.bodyMedium)
                    audit.discrepancies.forEach { disc ->
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                            shape = RoundedCornerShape(6.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(8.dp)) {
                                Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                                    Text(
                                        text = "${disc.field}${if (disc.rowIndex > 0) " (Row ${disc.rowIndex})" else ""}",
                                        fontWeight = FontWeight.Bold,
                                        style = MaterialTheme.typography.labelMedium
                                    )
                                    Text(
                                        text = "${disc.actual}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = disc.reason,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontSize = 11.sp
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Close")
            }
        }
    )
}

@Composable
fun StatementImportHistoryCard(
    item: StatementImportEntity,
    onDeleteClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    var expanded by remember { mutableStateOf(false) }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .clip(AppShapes.Card)
            .clickable { expanded = !expanded },
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.fileName,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${item.bankName} • ${DateUtils.formatDateTime(item.importTimestamp)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Surface(
                    color = IncomeGreen.copy(alpha = 0.15f),
                    shape = AppShapes.Card
                ) {
                    Text(
                        text = "Imported",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = IncomeGreen,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "${item.importedCount} txns imported (${item.totalParsed} parsed)",
                    style = MaterialTheme.typography.bodySmall
                )
                if (item.duplicateCount > 0) {
                    Text(
                        text = "${item.duplicateCount} duplicates",
                        style = MaterialTheme.typography.bodySmall,
                        color = OutstandingAmber
                    )
                }
            }

            if (expanded) {
                Spacer(modifier = Modifier.height(10.dp))
                HorizontalDivider()
                Spacer(modifier = Modifier.height(8.dp))

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Total debits:", style = MaterialTheme.typography.bodySmall)
                    Text("-${CurrencyFormatter.formatInr(item.totalDebits)}", color = ExpenseRed, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Total credits:", style = MaterialTheme.typography.bodySmall)
                    Text("+${CurrencyFormatter.formatInr(item.totalCredits)}", color = IncomeGreen, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                }
                if (item.openingBalance != null) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Opening balance:", style = MaterialTheme.typography.bodySmall)
                        Text(CurrencyFormatter.formatInr(item.openingBalance), style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (item.closingBalance != null) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Closing balance:", style = MaterialTheme.typography.bodySmall)
                        Text(CurrencyFormatter.formatInr(item.closingBalance), style = MaterialTheme.typography.bodySmall)
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))
                OutlinedButton(
                    onClick = onDeleteClick,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = ExpenseRed),
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Icon(Icons.Default.Delete, contentDescription = "Delete", modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Delete import & transactions")
                }
            }
        }
    }
}
