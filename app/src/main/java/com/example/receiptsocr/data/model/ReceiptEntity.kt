package com.example.receiptsocr.data.model

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

@Entity(tableName = "receipts")
data class ReceiptEntity(
    @PrimaryKey
    val id: String = UUID.randomUUID().toString(),
    val merchantName: String?,
    val date: String?,
    val totalAmount: Double?,
    val currency: String = "€",
    val category: String,
    val itemsJson: String, // JSON serialized list of ReceiptItem
    val rawText: String,
    val imagePath: String?,
    val timestamp: Long = System.currentTimeMillis(),
    @ColumnInfo(defaultValue = "[]")
    val tagsJson: String = "[]" // JSON serialized list of user tags
)

private val jsonCodec = Json { ignoreUnknownKeys = true }

/** User tags decoded from [ReceiptEntity.tagsJson]; empty on malformed content. */
fun ReceiptEntity.decodeTags(): List<String> {
    return try {
        jsonCodec.decodeFromString(tagsJson)
    } catch (e: Exception) {
        emptyList()
    }
}

fun encodeTags(tags: List<String>): String = jsonCodec.encodeToString(tags)

/** Line items decoded from [ReceiptEntity.itemsJson]; empty on malformed content. */
fun ReceiptEntity.decodeItems(): List<ReceiptItem> {
    return try {
        jsonCodec.decodeFromString(itemsJson)
    } catch (e: Exception) {
        emptyList()
    }
}
