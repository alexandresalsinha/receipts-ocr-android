package com.example.receiptsocr.ui.viewmodel

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.receiptsocr.data.DataRepository
import com.example.receiptsocr.data.backup.DriveBackupManager
import com.example.receiptsocr.data.model.CategoryEntity
import com.example.receiptsocr.data.model.ReceiptEntity
import com.example.receiptsocr.data.model.ReceiptItem
import com.example.receiptsocr.data.model.decodeItems
import com.example.receiptsocr.data.model.decodeTags
import com.example.receiptsocr.data.model.encodeTags
import com.example.receiptsocr.data.remote.GeminiClient
import com.example.receiptsocr.util.PdfReceiptRenderer
import com.example.receiptsocr.util.ReceiptImageGlue
import com.example.receiptsocr.util.normalizeReceiptDate
import com.example.receiptsocr.util.stripAccents
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/** Connection/sync state of the Google Drive backup, shown as a cloud icon on the dashboard. */
enum class DriveBackupState { Disconnected, Idle, Syncing, Error }

class ReceiptViewModel(
    private val repository: DataRepository,
    private val driveBackup: DriveBackupManager? = null
) : ViewModel() {

    val searchQuery = MutableStateFlow("")
    val selectedCategoryFilter = MutableStateFlow<String?>(null)
    val selectedTagFilter = MutableStateFlow<String?>(null)
    
    val isProcessing = MutableStateFlow(false)
    val ocrError = MutableStateFlow<String?>(null)
    
    // The currently active receipt being edited / reviewed
    val activeReceipt = MutableStateFlow<ReceiptEntity?>(null)

    // Unfiltered list of all receipts (used by the calendar day view)
    val allReceipts: StateFlow<List<ReceiptEntity>> = repository.receipts
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // User-created categories, shown alongside the built-in ones everywhere categories appear.
    val customCategories: StateFlow<List<CategoryEntity>> = repository.customCategories
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /**
     * Creates a new category. Blank names and names colliding (any case) with an existing
     * custom or built-in category are ignored. [color] is a packed ARGB value (0xFFRRGGBB).
     */
    fun addCategory(name: String, color: Long, builtInNames: List<String>) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch {
            val existing = repository.customCategories.first().map { it.name } + builtInNames
            if (existing.any { it.equals(trimmed, ignoreCase = true) }) return@launch
            repository.insertCategory(CategoryEntity(name = trimmed, color = color))
        }
    }

    /**
     * Deletes a user-created category AND every saved receipt labeled with it (images included).
     * The caller must confirm with the user first. A receipt still being edited falls back to
     * "Miscellaneous" so the selector never points at a category that no longer exists.
     */
    fun deleteCategory(category: CategoryEntity) {
        viewModelScope.launch {
            val doomed = repository.receipts.first().filter { it.category == category.name }
            doomed.forEach { receipt ->
                receipt.imagePath?.let { path ->
                    val file = File(path)
                    if (file.exists()) {
                        file.delete()
                    }
                }
                repository.deleteReceipt(receipt)
            }
            repository.deleteCategory(category)
            if (selectedCategoryFilter.value == category.name) {
                selectedCategoryFilter.value = null
            }
            activeReceipt.value?.let { receipt ->
                if (receipt.category == category.name) {
                    activeReceipt.value = receipt.copy(category = "Miscellaneous")
                }
            }
            if (doomed.isNotEmpty()) {
                backupAllReceiptsToDrive()
            }
        }
    }

    // Every distinct tag currently used by at least one receipt, for the filter chips.
    val allTags: StateFlow<List<String>> = repository.receipts
        .map { list -> list.flatMap { it.decodeTags() }.distinct().sortedBy { it.lowercase() } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    init {
        // Drop an active tag filter once its last receipt is deleted or untagged.
        viewModelScope.launch {
            allTags.collect { tags ->
                val selected = selectedTagFilter.value
                if (selected != null && tags.none { it.equals(selected, ignoreCase = true) }) {
                    selectedTagFilter.value = null
                }
            }
        }
    }

    // Combined list of receipts filtered by search query, category and tag
    val receipts: StateFlow<List<ReceiptEntity>> = combine(
        repository.receipts,
        searchQuery,
        selectedCategoryFilter,
        selectedTagFilter
    ) { list, query, category, tag ->
        // Accent-insensitive matching: "café" and "cafe" find each other.
        val normQuery = stripAccents(query)
        list.filter { receipt ->
            val tags = receipt.decodeTags()
            val matchesQuery = normQuery.isEmpty() ||
                    (receipt.merchantName?.let { stripAccents(it).contains(normQuery, ignoreCase = true) } == true) ||
                    stripAccents(receipt.category).contains(normQuery, ignoreCase = true) ||
                    stripAccents(receipt.rawText).contains(normQuery, ignoreCase = true) ||
                    tags.any { stripAccents(it).contains(normQuery, ignoreCase = true) } ||
                    receipt.decodeItems().any { stripAccents(it.name).contains(normQuery, ignoreCase = true) }

            val matchesCategory = category == null || receipt.category == category
            val matchesTag = tag == null || tags.any { it.equals(tag, ignoreCase = true) }

            matchesQuery && matchesCategory && matchesTag
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun setSearchQuery(query: String) {
        searchQuery.value = query
    }

    fun setCategoryFilter(category: String?) {
        selectedCategoryFilter.value = category
    }

    fun setTagFilter(tag: String?) {
        selectedTagFilter.value = tag
    }

    fun clearOcrError() {
        ocrError.value = null
    }

    fun setActiveReceipt(receipt: ReceiptEntity?) {
        activeReceipt.value = receipt
    }

    /**
     * Starts a blank receipt for manual entry, so the user can fill in the details themselves
     * on the Detail screen instead of scanning a photo.
     */
    fun createManualReceipt() {
        activeReceipt.value = ReceiptEntity(
            id = UUID.randomUUID().toString(),
            merchantName = "",
            date = todayFormatted(),
            totalAmount = null,
            category = "Miscellaneous",
            itemsJson = Json.encodeToString(emptyList<ReceiptItem>()),
            rawText = "",
            imagePath = null,
            timestamp = System.currentTimeMillis()
        )
    }

    fun updateActiveReceiptMerchant(name: String) {
        activeReceipt.value = activeReceipt.value?.copy(merchantName = name)
    }

    fun updateActiveReceiptDate(date: String) {
        activeReceipt.value = activeReceipt.value?.copy(date = date)
    }

    fun updateActiveReceiptTotal(total: Double?) {
        activeReceipt.value = activeReceipt.value?.copy(totalAmount = total)
    }

    fun updateActiveReceiptCategory(category: String) {
        activeReceipt.value = activeReceipt.value?.copy(category = category)
    }

    fun addActiveReceiptItem(item: ReceiptItem) {
        activeReceipt.value = activeReceipt.value?.let { receipt ->
            receipt.copy(itemsJson = Json.encodeToString(receipt.decodeItems() + item))
        }
    }

    fun removeActiveReceiptItem(index: Int) {
        activeReceipt.value = activeReceipt.value?.let { receipt ->
            val items = receipt.decodeItems()
            if (index !in items.indices) return@let receipt
            receipt.copy(itemsJson = Json.encodeToString(items.filterIndexed { i, _ -> i != index }))
        }
    }

    /** Adds a tag to the receipt being edited; blank input and duplicates (any case) are ignored. */
    fun addActiveReceiptTag(tag: String) {
        val trimmed = tag.trim()
        if (trimmed.isEmpty()) return
        activeReceipt.value = activeReceipt.value?.let { receipt ->
            val tags = receipt.decodeTags()
            if (tags.any { it.equals(trimmed, ignoreCase = true) }) receipt
            else receipt.copy(tagsJson = encodeTags(tags + trimmed))
        }
    }

    fun removeActiveReceiptTag(tag: String) {
        activeReceipt.value = activeReceipt.value?.let { receipt ->
            receipt.copy(tagsJson = encodeTags(receipt.decodeTags().filterNot { it.equals(tag, ignoreCase = true) }))
        }
    }

    fun saveActiveReceipt() {
        activeReceipt.value?.let { receipt ->
            viewModelScope.launch {
                repository.insertReceipt(receipt)
                activeReceipt.value = null
                backupAllReceiptsToDrive()
            }
        }
    }

    fun deleteReceipt(receipt: ReceiptEntity) {
        viewModelScope.launch {
            // Delete image file if exists
            receipt.imagePath?.let { path ->
                val file = File(path)
                if (file.exists()) {
                    file.delete()
                }
            }
            repository.deleteReceipt(receipt)
            backupAllReceiptsToDrive()
        }
    }

    // ---- Google Drive backup ------------------------------------------------------------------

    val driveBackupState = MutableStateFlow(
        if (driveBackup?.isEnabled == true) DriveBackupState.Idle else DriveBackupState.Disconnected
    )

    /** When non-null, the UI must launch this intent so the user can approve Drive access. */
    val driveConsentIntent = MutableStateFlow<PendingIntent?>(null)

    val driveBackupError = MutableStateFlow<String?>(null)

    /** Starts connecting Google Drive; may emit a consent intent the UI has to launch. */
    fun connectDriveBackup() {
        val manager = driveBackup ?: return
        viewModelScope.launch {
            try {
                when (val outcome = manager.requestAuthorization()) {
                    is DriveBackupManager.AuthOutcome.Authorized -> {
                        driveBackupState.value = DriveBackupState.Idle
                        backupAllReceiptsToDrive()
                    }
                    is DriveBackupManager.AuthOutcome.ConsentRequired -> {
                        driveConsentIntent.value = outcome.pendingIntent
                    }
                }
            } catch (e: Exception) {
                driveBackupState.value = DriveBackupState.Error
                driveBackupError.value =
                    "Could not connect to Google Drive: ${e.localizedMessage ?: "Unknown error"}"
            }
        }
    }

    /** Called with the activity result of the consent intent emitted by [connectDriveBackup]. */
    fun onDriveConsentResult(data: Intent?) {
        driveConsentIntent.value = null
        val manager = driveBackup ?: return
        val token = manager.handleConsentResult(data)
        if (token != null) {
            driveBackupState.value = DriveBackupState.Idle
            backupAllReceiptsToDrive()
        } else {
            driveBackupState.value = DriveBackupState.Disconnected
        }
    }

    fun disconnectDriveBackup() {
        driveBackup?.disconnect()
        driveBackupState.value = DriveBackupState.Disconnected
    }

    fun clearDriveBackupError() {
        driveBackupError.value = null
    }

    /** Uploads the current full receipt list to Drive. Safe to call anytime; no-op when disconnected. */
    fun backupAllReceiptsToDrive() {
        val manager = driveBackup ?: return
        if (!manager.isEnabled) return
        viewModelScope.launch {
            driveBackupState.value = DriveBackupState.Syncing
            try {
                manager.backup(repository.receipts.first())
                driveBackupState.value = DriveBackupState.Idle
            } catch (e: Exception) {
                driveBackupState.value = DriveBackupState.Error
                driveBackupError.value =
                    "Google Drive backup failed: ${e.localizedMessage ?: "Unknown error"}"
            }
        }
    }

    /**
     * Imports a receipt picked from the device: either an image or a PDF. PDFs are rendered to a
     * single tall JPEG first, so both kinds flow through the same extraction pipeline.
     */
    fun processImportedUri(context: Context, uri: Uri) {
        isProcessing.value = true
        ocrError.value = null

        viewModelScope.launch {
            // Read the file bytes; the resulting JPEG is copied to app storage for display later.
            val fileBytes = withContext(Dispatchers.IO) {
                context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            }
            if (fileBytes == null || fileBytes.isEmpty()) {
                ocrError.value = "Failed to load the selected file. Please try again."
                isProcessing.value = false
                return@launch
            }

            if (PdfReceiptRenderer.isPdf(fileBytes)) {
                try {
                    val imageBytes = withContext(Dispatchers.IO) {
                        PdfReceiptRenderer.renderToJpeg(context, fileBytes)
                    }
                    processImageBytes(context, imageBytes)
                } catch (e: Exception) {
                    ocrError.value = "Could not read the selected PDF: ${e.localizedMessage ?: "Unknown error"}"
                    isProcessing.value = false
                }
            } else {
                processImageBytes(context, fileBytes)
            }
        }
    }

    /**
     * Glues a guided scroll-and-tap sequence of close-up receipt-segment photos into one tall
     * composite image, then runs it through the normal extraction pipeline. [segmentFiles] are
     * deleted once combined, regardless of outcome, since they're pure intermediates.
     */
    fun processCapturedSegments(context: Context, segmentFiles: List<File>) {
        if (segmentFiles.isEmpty()) return
        isProcessing.value = true
        ocrError.value = null

        viewModelScope.launch {
            try {
                val imageBytes = withContext(Dispatchers.Default) {
                    ReceiptImageGlue.glueSegments(segmentFiles)
                }
                processImageBytes(context, imageBytes)
            } catch (e: Exception) {
                ocrError.value = "Could not combine the captured photos: ${e.localizedMessage ?: "Unknown error"}"
                isProcessing.value = false
            } finally {
                segmentFiles.forEach { it.delete() }
            }
        }
    }

    private suspend fun processImageBytes(context: Context, imageBytes: ByteArray) {
        try {
            val persistedImagePath = copyImageToInternalStorage(context, imageBytes)

            // Send the photo to the Gemini vision model and ask it to read the receipt.
            val extraction = GeminiClient.extractReceipt(imageBytes)

            activeReceipt.value = ReceiptEntity(
                id = UUID.randomUUID().toString(),
                merchantName = extraction.merchantName ?: "Unknown Merchant",
                date = normalizeReceiptDate(extraction.date) ?: todayFormatted(),
                totalAmount = extraction.totalAmount,
                category = extraction.category ?: "Miscellaneous",
                itemsJson = Json.encodeToString(extraction.items),
                rawText = extraction.rawResponse,
                imagePath = persistedImagePath,
                timestamp = System.currentTimeMillis()
            )
            isProcessing.value = false
        } catch (e: Exception) {
            ocrError.value = "Could not read the receipt: ${e.localizedMessage ?: "Unknown error"}"
            isProcessing.value = false
        }
    }

    private fun todayFormatted(): String {
        return SimpleDateFormat("dd/MM/yyyy", Locale.US).format(Date())
    }

    private fun copyImageToInternalStorage(context: Context, imageBytes: ByteArray): String? {
        return try {
            val fileName = "receipt_${UUID.randomUUID()}.jpg"
            val file = File(context.filesDir, fileName)
            FileOutputStream(file).use { output ->
                output.write(imageBytes)
            }
            file.absolutePath
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }
}

class ReceiptViewModelFactory(
    private val repository: DataRepository,
    private val driveBackup: DriveBackupManager? = null
) : ViewModelProvider.Factory {
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(ReceiptViewModel::class.java)) {
            @Suppress("UNCHECKED_CAST")
            return ReceiptViewModel(repository, driveBackup) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class")
    }
}
