package com.example.receiptsocr.ui.viewmodel

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.receiptsocr.data.DataRepository
import com.example.receiptsocr.data.model.ReceiptEntity
import com.example.receiptsocr.data.model.ReceiptItem
import com.example.receiptsocr.data.remote.GeminiClient
import com.example.receiptsocr.util.PdfReceiptRenderer
import com.example.receiptsocr.util.ReceiptImageGlue
import com.example.receiptsocr.util.normalizeReceiptDate
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

class ReceiptViewModel(private val repository: DataRepository) : ViewModel() {

    private val itemsJsonCodec = Json { ignoreUnknownKeys = true }

    val searchQuery = MutableStateFlow("")
    val selectedCategoryFilter = MutableStateFlow<String?>(null)
    
    val isProcessing = MutableStateFlow(false)
    val ocrError = MutableStateFlow<String?>(null)
    
    // The currently active receipt being edited / reviewed
    val activeReceipt = MutableStateFlow<ReceiptEntity?>(null)

    // Unfiltered list of all receipts (used by the calendar day view)
    val allReceipts: StateFlow<List<ReceiptEntity>> = repository.receipts
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // Combined list of receipts filtered by search query and category
    val receipts: StateFlow<List<ReceiptEntity>> = combine(
        repository.receipts,
        searchQuery,
        selectedCategoryFilter
    ) { list, query, category ->
        list.filter { receipt ->
            val matchesQuery = query.isEmpty() || 
                    (receipt.merchantName?.contains(query, ignoreCase = true) == true) ||
                    (receipt.category.contains(query, ignoreCase = true)) ||
                    (receipt.rawText.contains(query, ignoreCase = true))
            
            val matchesCategory = category == null || receipt.category == category
            
            matchesQuery && matchesCategory
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun setSearchQuery(query: String) {
        searchQuery.value = query
    }

    fun setCategoryFilter(category: String?) {
        selectedCategoryFilter.value = category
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
            receipt.copy(itemsJson = Json.encodeToString(decodeItems(receipt.itemsJson) + item))
        }
    }

    fun removeActiveReceiptItem(index: Int) {
        activeReceipt.value = activeReceipt.value?.let { receipt ->
            val items = decodeItems(receipt.itemsJson)
            if (index !in items.indices) return@let receipt
            receipt.copy(itemsJson = Json.encodeToString(items.filterIndexed { i, _ -> i != index }))
        }
    }

    private fun decodeItems(itemsJson: String): List<ReceiptItem> {
        return try {
            itemsJsonCodec.decodeFromString(itemsJson)
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun saveActiveReceipt() {
        activeReceipt.value?.let { receipt ->
            viewModelScope.launch {
                repository.insertReceipt(receipt)
                activeReceipt.value = null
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

class ReceiptViewModelFactory(private val repository: DataRepository) : ViewModelProvider.Factory {
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(ReceiptViewModel::class.java)) {
            @Suppress("UNCHECKED_CAST")
            return ReceiptViewModel(repository) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class")
    }
}
