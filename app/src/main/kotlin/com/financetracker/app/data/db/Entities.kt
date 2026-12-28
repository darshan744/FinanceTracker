package com.financetracker.app.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.financetracker.core.model.Direction
import com.financetracker.core.model.PaymentChannel

/**
 * Bank account types used with UPI (no cash or credit cards per project scope).
 */
enum class AccountType {
    SAVINGS,
    CURRENT,
    SALARY,
}

enum class ImportBatchStatus {
    COMPLETED,
    UNDONE,
}

@Entity(tableName = "account")
data class AccountEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val bankName: String,
    val nickname: String,
    val lastFourDigits: String,
    val accountType: AccountType,
    val openingBalancePaise: Long? = null,
)

@Entity(
    tableName = "import_batch",
    foreignKeys = [
        ForeignKey(
            entity = AccountEntity::class,
            parentColumns = ["id"],
            childColumns = ["accountId"],
            onDelete = ForeignKey.RESTRICT,
        ),
    ],
    indices = [
        Index(value = ["accountId"]),
        Index(value = ["accountId", "fileHash"]),
    ],
)
data class ImportBatchEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val accountId: Long,
    val fileName: String,
    val fileHash: String,
    val periodStartEpochDay: Long,
    val periodEndEpochDay: Long,
    val importedAtEpochMillis: Long,
    val totalRows: Int,
    val newCount: Int,
    val duplicateCount: Int,
    val ambiguousCount: Int,
    val status: ImportBatchStatus,
)

/**
 * Stored bank transaction.
 *
 * [originalNarration] is never edited after import.
 * All money values are integer paise (`Long`).
 */
@Entity(
    tableName = "txn",
    foreignKeys = [
        ForeignKey(
            entity = AccountEntity::class,
            parentColumns = ["id"],
            childColumns = ["accountId"],
            onDelete = ForeignKey.RESTRICT,
        ),
    ],
    indices = [
        Index(value = ["accountId", "dateEpochDay"]),
        Index(value = ["accountId", "dateEpochDay", "amountPaise", "direction", "closingBalancePaise"]),
    ],
)
data class TxnEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val accountId: Long,
    val dateEpochDay: Long,
    val valueDateEpochDay: Long,
    val amountPaise: Long,
    val direction: Direction,
    val originalNarration: String,
    val referenceNumber: String,
    val closingBalancePaise: Long,
    val channel: PaymentChannel,
    val needsReview: Boolean = false,
)

/**
 * Join table connecting transactions and import batches.
 *
 * Overlapping statements can include a row that was already imported.
 * Undoing one batch deletes only rows that no other import batch references.
 */
@Entity(
    tableName = "txn_import_batch",
    primaryKeys = ["txnId", "batchId"],
    foreignKeys = [
        ForeignKey(
            entity = TxnEntity::class,
            parentColumns = ["id"],
            childColumns = ["txnId"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = ImportBatchEntity::class,
            parentColumns = ["id"],
            childColumns = ["batchId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["batchId"]),
    ],
)
data class TxnImportBatchEntity(
    val txnId: Long,
    val batchId: Long,
)
