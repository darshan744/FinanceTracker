package com.financetracker.app.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.financetracker.core.model.AliasType
import com.financetracker.core.model.CategoryKind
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
interface CategoryDao {
    @Query("SELECT * FROM category ORDER BY kind ASC, name ASC")
    fun observeAll(): Flow<List<CategoryEntity>>

    @Query("SELECT * FROM category ORDER BY kind ASC, name ASC")
    suspend fun getAll(): List<CategoryEntity>

    @Query("SELECT COUNT(*) FROM category")
    suspend fun count(): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(category: CategoryEntity): Long

    @Query("UPDATE category SET name = :name, kind = :kind WHERE id = :id")
    suspend fun update(id: Long, name: String, kind: CategoryKind)

    @Query("DELETE FROM category WHERE id = :id")
    suspend fun deleteById(id: Long)
}

@Dao
interface MerchantDao {
    @Query("SELECT * FROM merchant ORDER BY name COLLATE NOCASE ASC")
    fun observeAll(): Flow<List<MerchantEntity>>

    @Query("SELECT * FROM merchant WHERE mergedIntoMerchantId IS NULL ORDER BY name COLLATE NOCASE ASC")
    suspend fun getActive(): List<MerchantEntity>

    @Query("SELECT * FROM merchant WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): MerchantEntity?

    @Query("SELECT * FROM merchant WHERE LOWER(name) = LOWER(:name) AND mergedIntoMerchantId IS NULL LIMIT 1")
    suspend fun findActiveByName(name: String): MerchantEntity?

    @Insert
    suspend fun insert(merchant: MerchantEntity): Long

    @Update
    suspend fun update(merchant: MerchantEntity)

    @Query("UPDATE merchant SET defaultCategoryId = :newCategoryId WHERE defaultCategoryId = :oldCategoryId")
    suspend fun replaceDefaultCategory(oldCategoryId: Long, newCategoryId: Long)

    @Query("UPDATE merchant SET mergedIntoMerchantId = :targetId WHERE id = :sourceId")
    suspend fun markMerged(sourceId: Long, targetId: Long)

    @Query("UPDATE merchant SET mergedIntoMerchantId = NULL WHERE id = :merchantId")
    suspend fun clearMerged(merchantId: Long)

    @Query("UPDATE merchant SET mergedIntoMerchantId = :targetId WHERE mergedIntoMerchantId = :sourceId")
    suspend fun reparentMergedChildren(sourceId: Long, targetId: Long)
}

@Dao
interface MerchantAliasDao {
    @Query("SELECT * FROM merchant_alias ORDER BY id ASC")
    fun observeAll(): Flow<List<MerchantAliasEntity>>

    @Query("SELECT * FROM merchant_alias ORDER BY id ASC")
    suspend fun getAll(): List<MerchantAliasEntity>

    @Query("SELECT * FROM merchant_alias WHERE type = :type AND value = :value LIMIT 1")
    suspend fun findByTypeAndValue(type: AliasType, value: String): MerchantAliasEntity?

    @Query("SELECT * FROM merchant_alias WHERE merchantId = :merchantId")
    suspend fun getForMerchant(merchantId: Long): List<MerchantAliasEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(alias: MerchantAliasEntity): Long

    @Query("DELETE FROM merchant_alias WHERE id = :aliasId")
    suspend fun deleteById(aliasId: Long)

    @Query(
        """
        UPDATE merchant_alias
        SET previousMerchantId = COALESCE(previousMerchantId, merchantId),
            merchantId = :targetMerchantId
        WHERE merchantId = :sourceMerchantId
        """
    )
    suspend fun moveAliasesForMerge(sourceMerchantId: Long, targetMerchantId: Long)

    @Query(
        """
        UPDATE merchant_alias
        SET merchantId = :originalMerchantId,
            previousMerchantId = NULL
        WHERE previousMerchantId = :originalMerchantId
        """
    )
    suspend fun restoreAliasesForUnmerge(originalMerchantId: Long): Int
}

@Dao
interface TxnSplitDao {
    @Query("SELECT * FROM txn_split ORDER BY txnId ASC, id ASC")
    fun observeAll(): Flow<List<TxnSplitEntity>>

    @Query("SELECT * FROM txn_split WHERE txnId = :txnId ORDER BY id ASC")
    suspend fun getForTxn(txnId: Long): List<TxnSplitEntity>

    @Insert
    suspend fun insert(split: TxnSplitEntity): Long

    @Insert
    suspend fun insertAll(splits: List<TxnSplitEntity>)

    @Query("DELETE FROM txn_split WHERE txnId = :txnId")
    suspend fun deleteForTxn(txnId: Long)

    @Query("UPDATE txn_split SET categoryId = :newCategoryId WHERE categoryId = :oldCategoryId")
    suspend fun replaceCategory(oldCategoryId: Long, newCategoryId: Long)

    @Query(
        """
        UPDATE txn_split
        SET categoryId = :categoryId
        WHERE txnId = :txnId AND isManual = 0
        AND (SELECT COUNT(*) FROM txn_split s2 WHERE s2.txnId = :txnId) = 1
        """
    )
    suspend fun updateSingleAutoCategory(txnId: Long, categoryId: Long?)
}

@Dao
interface TxnDao {
    @Query("SELECT * FROM txn ORDER BY dateEpochDay DESC, id DESC")
    fun observeAll(): Flow<List<TxnEntity>>

    @Query("SELECT * FROM txn ORDER BY dateEpochDay DESC, id DESC")
    suspend fun getAll(): List<TxnEntity>

    @Query("SELECT * FROM txn WHERE id = :txnId LIMIT 1")
    suspend fun getById(txnId: Long): TxnEntity?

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

    @Query("UPDATE txn SET merchantId = :merchantId, isMerchantManual = :isManual, needsReview = :needsReview WHERE id = :txnId")
    suspend fun updateMerchant(txnId: Long, merchantId: Long?, isManual: Boolean, needsReview: Boolean)

    @Query("UPDATE txn SET notes = :notes WHERE id = :txnId")
    suspend fun updateNotes(txnId: Long, notes: String)

    @Query("UPDATE txn SET needsReview = :needsReview WHERE id = :txnId")
    suspend fun updateNeedsReview(txnId: Long, needsReview: Boolean)

    @Query("UPDATE txn SET extractedVpa = :vpa, extractedName = :name WHERE id = :txnId")
    suspend fun updateExtractedIdentity(txnId: Long, vpa: String?, name: String?)

    @Query("UPDATE txn SET merchantId = :targetId WHERE merchantId = :sourceId AND isMerchantManual = 0")
    suspend fun moveAutoMerchantTxns(sourceId: Long, targetId: Long)

    @Query("UPDATE txn SET merchantId = :targetId WHERE merchantId = :sourceId")
    suspend fun moveAllMerchantTxns(sourceId: Long, targetId: Long)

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
