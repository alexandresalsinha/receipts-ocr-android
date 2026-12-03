package com.example.receiptsocr.data

import com.example.receiptsocr.data.db.CategoryDao
import com.example.receiptsocr.data.db.ReceiptDao
import com.example.receiptsocr.data.model.CategoryEntity
import com.example.receiptsocr.data.model.ReceiptEntity
import kotlinx.coroutines.flow.Flow

interface DataRepository {
    val receipts: Flow<List<ReceiptEntity>>
    val customCategories: Flow<List<CategoryEntity>>
    suspend fun getReceiptById(id: String): ReceiptEntity?
    suspend fun insertReceipt(receipt: ReceiptEntity)
    suspend fun deleteReceipt(receipt: ReceiptEntity)
    suspend fun insertCategory(category: CategoryEntity)
    suspend fun deleteCategory(category: CategoryEntity)
}

class DefaultDataRepository(
    private val receiptDao: ReceiptDao,
    private val categoryDao: CategoryDao
) : DataRepository {
    override val receipts: Flow<List<ReceiptEntity>> = receiptDao.getAllReceipts()

    override val customCategories: Flow<List<CategoryEntity>> = categoryDao.getAllCategories()

    override suspend fun getReceiptById(id: String): ReceiptEntity? {
        return receiptDao.getReceiptById(id)
    }

    override suspend fun insertReceipt(receipt: ReceiptEntity) {
        receiptDao.insertReceipt(receipt)
    }

    override suspend fun deleteReceipt(receipt: ReceiptEntity) {
        receiptDao.deleteReceipt(receipt)
    }

    override suspend fun insertCategory(category: CategoryEntity) {
        categoryDao.insertCategory(category)
    }

    override suspend fun deleteCategory(category: CategoryEntity) {
        categoryDao.deleteCategory(category)
    }
}
