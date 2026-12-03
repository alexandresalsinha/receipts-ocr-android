package com.example.receiptsocr.data.model

import androidx.room.Entity
import androidx.room.PrimaryKey

/** A user-created spending category; color is stored as a packed ARGB value (0xFFRRGGBB). */
@Entity(tableName = "custom_categories")
data class CategoryEntity(
    @PrimaryKey
    val name: String,
    val color: Long
)
