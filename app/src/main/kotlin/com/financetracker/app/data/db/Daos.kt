package com.financetracker.app.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.financetracker.core.model.Direction
import kotlinx.coroutines.flow.Flow

/**
 * Lightweight SQL projection fed into `:core`'s `DedupeEngine`.
 */
data class TxnKeyRow(
    val id: Long,
    val accountId: Long,
    val dateEpochDay: Long,
    val amountPaise: Long,
    val direction: Direction,
    val referenceNumber: String,
    val closingBalancePaise: Long,
)

@Dao
interface AccountDao {
    @Query("SELECT * FROM account ORDER BY id ASC")
    fun observeAll(): Flow<List<AccountEntity>>

    @Query("SELECT * FROM account WHERE id = :accountId LIMIT 1")
    suspend fun getById(accountId: Long): AccountEntity?

    @Insert
    suspend fun insert(account: AccountEntity): Long
}

@Dao
interface ImportBatchDao {
    @Query("SELECT * FROM import_batch ORDER BY importedAtEpochMillis DESC, id DESC")
    fun observeAll(): Flow<List<ImportBatchEntity>>

    @Query("SELECT * FROM import_batch WHERE id = :batchId LIMIT 1")
    suspend fun getById(batchId: Long): ImportBatchEntity?

    @Query(
        """
        SELECT * FROM import_batch
        WHERE accountId = :accountId AND fileHash = :fileHash AND status = 'COMPLETED'
        LIMIT 1
        """
    )
    suspend fun findCompletedByHash(accountId: Long, fileHash: String): ImportBatchEntity?

    @Insert
    suspend fun insert(batch: ImportBatchEntity): Long

    @Query("UPDATE import_batch SET status = 'UNDONE' WHERE id = :batchId")
    suspend fun markUndone(batchId: Long)
}

@Dao
interface TxnDao {
    @Query("SELECT * FROM txn ORDER BY dateEpochDay DESC, id DESC")
    fun observeAll(): Flow<List<TxnEntity>>

    @Query("SELECT * FROM txn WHERE accountId = :accountId ORDER BY dateEpochDay DESC, id DESC")
    fun observeByAccount(accountId: Long): Flow<List<TxnEntity>>

    @Query(
        """
        SELECT id, accountId, dateEpochDay, amountPaise, direction, referenceNumber, closingBalancePaise
        FROM txn
        WHERE accountId = :accountId
        """
    )
    suspend fun getKeysForAccount(accountId: Long): List<TxnKeyRow>

    @Insert
    suspend fun insert(txn: TxnEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertBatchJoin(join: TxnImportBatchEntity)

    @Query(
        """
        SELECT COUNT(*) FROM txn_import_batch
        WHERE batchId = :batchId
        AND txnId IN (SELECT txnId FROM txn_import_batch WHERE batchId != :batchId)
        """
    )
    suspend fun countSharedTxnsInBatch(batchId: Long): Int

    @Query(
        """
        DELETE FROM txn
        WHERE id IN (SELECT txnId FROM txn_import_batch WHERE batchId = :batchId)
        AND id NOT IN (SELECT txnId FROM txn_import_batch WHERE batchId != :batchId)
        """
    )
    suspend fun deleteOrphanTxnsForBatch(batchId: Long): Int

    @Query("DELETE FROM txn_import_batch WHERE batchId = :batchId")
    suspend fun deleteJoinRowsForBatch(batchId: Long)
}
