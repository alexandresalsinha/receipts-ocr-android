package com.example.receiptsocr.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.receiptsocr.R
import com.example.receiptsocr.data.model.CategoryEntity
import com.example.receiptsocr.data.model.ReceiptEntity
import com.example.receiptsocr.data.model.decodeItems
import com.example.receiptsocr.data.model.decodeTags
import com.example.receiptsocr.ui.viewmodel.DriveBackupState
import com.example.receiptsocr.ui.viewmodel.ReceiptViewModel
import com.example.receiptsocr.util.normalizeReceiptDate
import com.example.receiptsocr.util.stripAccents
import java.text.DecimalFormat
import java.text.SimpleDateFormat
import java.util.Locale

// Category configurations
val CATEGORY_COLORS = mapOf(
    "Groceries" to Color(0xFF4CAF50),
    "Food & Dining" to Color(0xFFFF5722),
    "Travel" to Color(0xFF2196F3),
    "Shopping" to Color(0xFF9C27B0),
    "Utilities" to Color(0xFF009688),
    "Fuel" to Color(0xFFFF9800),
    "Health" to Color(0xFFE91E63),
    "Entertainment" to Color(0xFF673AB7),
    "Electronics" to Color(0xFF3F51B5),
    "Clothing" to Color(0xFF795548),
    "Home" to Color(0xFF827717),
    "Habits" to Color(0xFF00BCD4),
    "Miscellaneous" to Color(0xFF757575)
)

val CATEGORIES = CATEGORY_COLORS.keys.toList()

/** Swatches offered when the user creates a new category, as packed ARGB values. */
val NEW_CATEGORY_PALETTE = listOf(
    0xFFEF5350, 0xFFEC407A, 0xFFAB47BC, 0xFF7E57C2, 0xFF5C6BC0,
    0xFF42A5F5, 0xFF26C6DA, 0xFF26A69A, 0xFF66BB6A, 0xFFD4E157,
    0xFFFFCA28, 0xFFFF7043, 0xFF8D6E63, 0xFF78909C
)

/** Built-in category colors plus the user's custom categories, keyed by name. */
fun mergedCategoryColors(custom: List<CategoryEntity>): Map<String, Color> =
    CATEGORY_COLORS + custom.associate { it.name to Color(it.color) }

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun DashboardScreen(
    viewModel: ReceiptViewModel,
    onScanClick: () -> Unit,
    onCalendarClick: () -> Unit,
    onReceiptClick: (ReceiptEntity) -> Unit,
    modifier: Modifier = Modifier
) {
    val receipts by viewModel.receipts.collectAsState()
    val searchQuery by viewModel.searchQuery.collectAsState()
    val selectedCategory by viewModel.selectedCategoryFilter.collectAsState()
    val selectedTag by viewModel.selectedTagFilter.collectAsState()
    val allTags by viewModel.allTags.collectAsState()
    val customCategories by viewModel.customCategories.collectAsState()
    val categoryColors = remember(customCategories) { mergedCategoryColors(customCategories) }
    val categories = remember(categoryColors) { categoryColors.keys.toList() }

    // Google Drive backup: launch the OAuth consent screen when the ViewModel asks for it.
    val driveBackupState by viewModel.driveBackupState.collectAsState()
    val driveConsentIntent by viewModel.driveConsentIntent.collectAsState()
    val driveBackupError by viewModel.driveBackupError.collectAsState()
    var showDriveMenu by remember { mutableStateOf(false) }
    val driveConsentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        viewModel.onDriveConsentResult(result.data)
    }
    LaunchedEffect(driveConsentIntent) {
        driveConsentIntent?.let { pendingIntent ->
            driveConsentLauncher.launch(IntentSenderRequest.Builder(pendingIntent.intentSender).build())
        }
    }

    // When a month is tapped in the Monthly Totals row, the receipt list is limited to it.
    var selectedMonth by remember { mutableStateOf<String?>(null) }
    
    val formatter = DecimalFormat("€#,##0.00")

    // Today's total (dates are stored as DD/MM/YYYY)
    val today = remember { SimpleDateFormat("dd/MM/yyyy", Locale.getDefault()).format(java.util.Date()) }
    val todayTotal = receipts
        .filter { normalizeReceiptDate(it.date) == today }
        .sumOf { it.totalAmount ?: 0.0 }

    // Current month total. Normalized dates are dd/MM/yyyy, so the month key is MM/yyyy.
    val currentMonthKey = remember { SimpleDateFormat("MM/yyyy", Locale.getDefault()).format(java.util.Date()) }
    val monthReceipts = remember(receipts, selectedMonth) {
        receipts.filter { monthKeyOf(normalizeReceiptDate(it.date)) == (selectedMonth ?: currentMonthKey) }
    }
    val monthTotal = monthReceipts.sumOf { it.totalAmount ?: 0.0 }

    // Totals per month, most recent first, for the "Monthly Totals" section.
    val monthlyTotals = remember(receipts) {
        receipts
            .mapNotNull { r -> monthKeyOf(normalizeReceiptDate(r.date))?.let { it to (r.totalAmount ?: 0.0) } }
            .groupBy({ it.first }, { it.second })
            .map { (month, amounts) -> month to amounts.sum() }
            .sortedByDescending { (month, _) -> monthSortValue(month) }
    }

    // Receipts shown in the list below, optionally narrowed to the month tapped in Monthly Totals.
    val displayedReceipts = remember(receipts, selectedMonth) {
        val month = selectedMonth
        if (month == null) receipts
        else receipts.filter { monthKeyOf(normalizeReceiptDate(it.date)) == month }
    }

    // Sum of the prices of line items whose name matches the search query, accent- and
    // case-insensitively ("café" also totals "cafe"), across the receipts currently shown —
    // so it narrows with the month tapped in Monthly Totals and the category/tag filters.
    val matchingItemsTotal = remember(displayedReceipts, searchQuery) {
        val normQuery = stripAccents(searchQuery.trim())
        if (normQuery.isEmpty()) 0.0
        else displayedReceipts.sumOf { receipt ->
            receipt.decodeItems()
                .filter { stripAccents(it.name).contains(normQuery, ignoreCase = true) }
                .sumOf { it.price }
        }
    }

    // Group receipts by day, day-groups ordered newest date first; receipts within a day
    // stay ordered by when they were added (newest first).
    val receiptsByDay = remember(displayedReceipts) {
        displayedReceipts.sortedByDescending { it.timestamp }
            .groupBy { normalizeReceiptDate(it.date) ?: "Unknown Date" }
            .toList()
            .sortedByDescending { (date, _) -> daySortValue(date) }
            .toMap()
    }

    // Category Breakdown for Chart (current month, matching the headline figure)
    val categoryBreakdown = remember(monthReceipts) {
        val breakdown = mutableMapOf<String, Double>()
        monthReceipts.forEach { receipt ->
            val amt = receipt.totalAmount ?: 0.0
            breakdown[receipt.category] = (breakdown[receipt.category] ?: 0.0) + amt
        }
        breakdown
    }

    if (showDriveMenu) {
        AlertDialog(
            onDismissRequest = { showDriveMenu = false },
            title = { Text("Google Drive backup") },
            text = {
                Text(
                    if (driveBackupState == DriveBackupState.Error)
                        "The last backup failed. You can retry now or disconnect."
                    else
                        "Receipts are backed up to \"Receipts backups/receipts_backup.json\" in your Drive each time a receipt is saved."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showDriveMenu = false
                    viewModel.backupAllReceiptsToDrive()
                }) { Text("Back up now") }
            },
            dismissButton = {
                TextButton(onClick = {
                    showDriveMenu = false
                    viewModel.disconnectDriveBackup()
                }) { Text("Disconnect") }
            }
        )
    }

    driveBackupError?.let { message ->
        AlertDialog(
            onDismissRequest = { viewModel.clearDriveBackupError() },
            title = { Text("Google Drive") },
            text = { Text(message) },
            confirmButton = {
                TextButton(onClick = { viewModel.clearDriveBackupError() }) { Text("OK") }
            }
        )
    }

    Scaffold(
        floatingActionButton = {
            FloatingActionButton(
                onClick = onScanClick,
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                shape = CircleShape
            ) {
                Icon(Icons.Default.Add, contentDescription = "Scan Receipt", modifier = Modifier.size(32.dp))
            }
        },
        modifier = modifier.fillMaxSize()
    ) { paddingValues ->
        // The entire screen is a single scrolling list: the summary, monthly totals, search
        // and filters scroll away with the content so the receipts get the full width/height.
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            MaterialTheme.colorScheme.background,
                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)
                        )
                    )
                )
        ) {
            // Header Area
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Receipts Tracker",
                        fontSize = 28.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        when (driveBackupState) {
                            DriveBackupState.Syncing -> {
                                IconButton(onClick = {}, enabled = false) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(20.dp),
                                        strokeWidth = 2.dp
                                    )
                                }
                            }
                            DriveBackupState.Disconnected -> {
                                IconButton(onClick = { viewModel.connectDriveBackup() }) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_cloud_off),
                                        contentDescription = "Connect Google Drive backup",
                                        tint = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.5f)
                                    )
                                }
                            }
                            DriveBackupState.Idle, DriveBackupState.Error -> {
                                IconButton(onClick = { showDriveMenu = true }) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_cloud_done),
                                        contentDescription = "Google Drive backup options",
                                        tint = if (driveBackupState == DriveBackupState.Error)
                                            MaterialTheme.colorScheme.error
                                        else
                                            MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                        }
                        IconButton(onClick = onCalendarClick) {
                            Icon(
                                imageVector = Icons.Default.DateRange,
                                contentDescription = "Browse receipts by day",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
            }

            // Spent Summary Card
            item {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    shape = RoundedCornerShape(24.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f)
                    ),
                    elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column {
                            Text(
                                text = selectedMonth?.let { monthLabel(it) } ?: "This Month",
                                fontSize = 14.sp,
                                color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.7f)
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = formatter.format(monthTotal),
                                fontSize = 32.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = "Today's Spending",
                                fontSize = 14.sp,
                                color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.7f)
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = formatter.format(todayTotal),
                                fontSize = 20.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                            if (searchQuery.isNotBlank()) {
                                Spacer(modifier = Modifier.height(8.dp))
                                Text(
                                    text = "\"${searchQuery.trim()}\" items",
                                    fontSize = 14.sp,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.7f)
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = formatter.format(matchingItemsTotal),
                                    fontSize = 20.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "${receipts.size} Receipts scanned",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.5f)
                            )
                        }

                        // Mini Donut Chart
                        if (monthTotal > 0) {
                            DonutChart(
                                breakdown = categoryBreakdown,
                                total = monthTotal,
                                categoryColors = categoryColors,
                                modifier = Modifier.size(100.dp)
                            )
                        }
                    }
                }
            }

            // Monthly Totals
            if (monthlyTotals.isNotEmpty()) {
                item {
                    Text(
                        text = "Monthly Totals",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp)
                    )
                }
                item {
                    LazyRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(monthlyTotals) { (month, total) ->
                            MonthTotalCard(
                                label = monthLabel(month),
                                amount = formatter.format(total),
                                highlighted = month == currentMonthKey,
                                selected = month == selectedMonth,
                                onClick = {
                                    selectedMonth = if (selectedMonth == month) null else month
                                }
                            )
                        }
                    }
                }
            }

            // Search Bar
            item {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { viewModel.setSearchQuery(it) },
                    placeholder = { Text("Search merchant, category, items...", color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)) },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = "Search") },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { viewModel.setSearchQuery("") }) {
                                Icon(Icons.Default.Clear, contentDescription = "Clear")
                            }
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    shape = RoundedCornerShape(16.dp),
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = MaterialTheme.colorScheme.primary,
                        unfocusedBorderColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f),
                        focusedContainerColor = MaterialTheme.colorScheme.surface,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.5f)
                    )
                )
            }

            // Category filter chips
            item {
                LazyRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    item {
                        FilterChip(
                            selected = selectedCategory == null,
                            onClick = { viewModel.setCategoryFilter(null) },
                            label = { Text("All") },
                            shape = RoundedCornerShape(12.dp)
                        )
                    }
                    items(categories) { category ->
                        val isSelected = selectedCategory == category
                        val categoryColor = categoryColors[category] ?: Color.Gray
                        FilterChip(
                            selected = isSelected,
                            onClick = { viewModel.setCategoryFilter(if (isSelected) null else category) },
                            label = { Text(category) },
                            shape = RoundedCornerShape(12.dp),
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = categoryColor.copy(alpha = 0.2f),
                                selectedLabelColor = categoryColor,
                                selectedLeadingIconColor = categoryColor
                            )
                        )
                    }
                }
            }

            // Tag filter chips (only shown once at least one receipt is tagged)
            if (allTags.isNotEmpty()) {
                item {
                    LazyRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        item {
                            FilterChip(
                                selected = selectedTag == null,
                                onClick = { viewModel.setTagFilter(null) },
                                label = { Text("All tags") },
                                shape = RoundedCornerShape(12.dp)
                            )
                        }
                        items(allTags) { tag ->
                            val isSelected = selectedTag == tag
                            FilterChip(
                                selected = isSelected,
                                onClick = { viewModel.setTagFilter(if (isSelected) null else tag) },
                                label = { Text("#$tag") },
                                shape = RoundedCornerShape(12.dp)
                            )
                        }
                    }
                }
            }

            // Active month filter indicator
            selectedMonth?.let { month ->
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Showing ${monthLabel(month)}",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = "Clear",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.clickable { selectedMonth = null }
                        )
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(8.dp)) }

            // Receipts List
            if (displayedReceipts.isEmpty()) {
                item {
                    Box(
                        modifier = Modifier
                            .fillParentMaxHeight(0.5f)
                            .fillMaxWidth(),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.padding(32.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Info,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.4f),
                                modifier = Modifier.size(64.dp)
                            )
                            Spacer(modifier = Modifier.height(16.dp))
                            Text(
                                text = if (searchQuery.isNotEmpty() || selectedCategory != null || selectedTag != null || selectedMonth != null) "No matching receipts found" else "No receipts scanned yet",
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f),
                                textAlign = TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = if (searchQuery.isNotEmpty() || selectedCategory != null || selectedTag != null || selectedMonth != null) "Try adjusting your search criteria" else "Tap the '+' button to scan your first receipt",
                                fontSize = 14.sp,
                                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.4f),
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }
            } else {
                receiptsByDay.forEach { (date, dayReceipts) ->
                    stickyHeader {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.95f)
                        ) {
                            Text(
                                text = date,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                    items(dayReceipts, key = { it.id }) { receipt ->
                        Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 5.dp)) {
                            ReceiptItemRow(
                                receipt = receipt,
                                onClick = { onReceiptClick(receipt) },
                                onDelete = { viewModel.deleteReceipt(receipt) },
                                categoryColors = categoryColors
                            )
                        }
                    }
                }
                item {
                    Spacer(modifier = Modifier.height(80.dp)) // Avoid covering by FAB
                }
            }
        }
    }
}

@Composable
fun DonutChart(
    breakdown: Map<String, Double>,
    total: Double,
    categoryColors: Map<String, Color> = CATEGORY_COLORS,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val strokeWidth = 10.dp.toPx()
        val chartSize = size.minDimension - strokeWidth
        val topLeftX = (size.width - chartSize) / 2
        val topLeftY = (size.height - chartSize) / 2
        
        var startAngle = -90f
        
        if (total > 0) {
            breakdown.forEach { (category, amount) ->
                val sweepAngle = (amount / total * 360f).toFloat()
                val color = categoryColors[category] ?: Color.Gray
                
                drawArc(
                    color = color,
                    startAngle = startAngle,
                    sweepAngle = sweepAngle,
                    useCenter = false,
                    topLeft = androidx.compose.ui.geometry.Offset(topLeftX, topLeftY),
                    size = Size(chartSize, chartSize),
                    style = Stroke(width = strokeWidth, cap = StrokeCap.Round)
                )
                startAngle += sweepAngle
            }
        } else {
            drawArc(
                color = Color.LightGray,
                startAngle = startAngle,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = androidx.compose.ui.geometry.Offset(topLeftX, topLeftY),
                size = Size(chartSize, chartSize),
                style = Stroke(width = strokeWidth, cap = StrokeCap.Round)
            )
        }
    }
}

/**
 * Extracts the MM/yyyy month key from a normalized dd/MM/yyyy date, or null if the shape
 * doesn't match.
 */
fun monthKeyOf(normalizedDate: String?): String? {
    val parts = normalizedDate?.split("/") ?: return null
    return if (parts.size == 3 && parts[1].length == 2 && parts[2].length == 4) {
        "${parts[1]}/${parts[2]}"
    } else null
}

/** Chronological sort value (yyyyMM) for an MM/yyyy month key. */
fun monthSortValue(monthKey: String): Int {
    val parts = monthKey.split("/")
    val month = parts.getOrNull(0)?.toIntOrNull() ?: 0
    val year = parts.getOrNull(1)?.toIntOrNull() ?: 0
    return year * 100 + month
}

/** Chronological sort value (yyyyMMdd) for a dd/MM/yyyy day key, or 0 for an unrecognized key. */
fun daySortValue(dayKey: String): Int {
    val parts = dayKey.split("/")
    if (parts.size != 3) return 0
    val day = parts.getOrNull(0)?.toIntOrNull() ?: return 0
    val month = parts.getOrNull(1)?.toIntOrNull() ?: return 0
    val year = parts.getOrNull(2)?.toIntOrNull() ?: return 0
    return (year * 10000) + (month * 100) + day
}

/** Converts an MM/yyyy month key to a readable label such as "August 2026". */
fun monthLabel(monthKey: String): String {
    return try {
        val parsed = SimpleDateFormat("MM/yyyy", Locale.getDefault()).parse(monthKey)
        SimpleDateFormat("MMMM yyyy", Locale.getDefault()).format(parsed!!)
    } catch (e: Exception) {
        monthKey
    }
}

@Composable
fun MonthTotalCard(
    label: String,
    amount: String,
    highlighted: Boolean,
    selected: Boolean,
    onClick: () -> Unit
) {
    Card(
        modifier = Modifier
            .width(150.dp)
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(20.dp),
        border = if (selected) {
            androidx.compose.foundation.BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
        } else null,
        colors = CardDefaults.cardColors(
            containerColor = if (highlighted) {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f)
            } else {
                MaterialTheme.colorScheme.surface
            }
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = label,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = amount,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

@Composable
fun ReceiptItemRow(
    receipt: ReceiptEntity,
    onClick: () -> Unit,
    onDelete: () -> Unit,
    categoryColors: Map<String, Color> = CATEGORY_COLORS
) {
    val categoryColor = categoryColors[receipt.category] ?: Color.Gray
    val formatter = DecimalFormat("€#,##0.00")
    
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                // Category color circle
                Box(
                    modifier = Modifier
                        .size(14.dp)
                        .clip(CircleShape)
                        .background(categoryColor)
                )
                Spacer(modifier = Modifier.width(16.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = receipt.merchantName ?: "Unknown Merchant",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = receipt.category,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = categoryColor
                        )
                        if (!receipt.date.isNullOrEmpty()) {
                            Text(
                                text = " • ${receipt.date}",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
                            )
                        }
                    }
                    val tags = receipt.decodeTags()
                    if (tags.isNotEmpty()) {
                        Text(
                            text = tags.joinToString(" ") { "#$it" },
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = receipt.totalAmount?.let { formatter.format(it) } ?: "€0.00",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.width(12.dp))
                IconButton(onClick = onDelete) {
                    Icon(
                        imageVector = Icons.Default.Delete,
                        contentDescription = "Delete Receipt",
                        tint = MaterialTheme.colorScheme.error.copy(alpha = 0.7f)
                    )
                }
            }
        }
    }
}
