package com.financetracker.app.data.repository

import androidx.room.withTransaction
import com.financetracker.app.data.db.AccountEntity
import com.financetracker.app.data.db.AccountType
import com.financetracker.app.data.db.FinanceTrackerDatabase
import com.financetracker.app.data.db.ImportBatchEntity
import com.financetracker.app.data.db.ImportBatchStatus
import com.financetracker.app.data.db.TxnEntity
import com.financetracker.app.data.db.TxnImportBatchEntity
import com.financetracker.core.dedupe.DedupeDecision
import com.financetracker.core.dedupe.DedupeEngine
import com.financetracker.core.dedupe.ExistingTransactionKey
import com.financetracker.core.model.BalanceMismatch
import com.financetracker.core.model.StatementParseResult
import com.financetracker.core.model.StatementRowIssue
import com.financetracker.core.parser.hdfc.HdfcDelimitedParser
import com.financetracker.core.util.Sha256
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.time.LocalDate

sealed interface ImportOutcome {
    data class Success(
        val batchId: Long,
        val fileName: String,
        val newCount: Int,
        val duplicateCount: Int,
        val ambiguousCount: Int,
    ) : ImportOutcome

    data class AlreadyImported(val fileName: String) : ImportOutcome

    data class BalanceMismatchFailure(
        val fileName: String,
        val mismatches: List<BalanceMismatch>,
    ) : ImportOutcome

    data class ParseFailure(
        val fileName: String,
        val reason: String,
        val issues: List<StatementRowIssue>,
    ) : ImportOutcome
}

data class UndoOutcome(
    val removedCount: Int,
    val retainedSharedCount: Int,
)

/**
 * Coordinates statement parsing, duplicate detection, encrypted Room persistence,
 * and atomic import undo.
 *
 * Privacy rule: never logs file contents or transaction narrations.
 */
class FinanceRepository(
    private val database: FinanceTrackerDatabase,
    private val parser: HdfcDelimitedParser = HdfcDelimitedParser(),
    private val dedupeEngine: DedupeEngine = DedupeEngine(),
) {
    private val accountDao = database.accountDao()
    private val batchDao = database.importBatchDao()
    private val txnDao = database.txnDao()

    fun observeAccounts(): Flow<List<AccountEntity>> = accountDao.observeAll()

    fun observeImportBatches(): Flow<List<ImportBatchEntity>> = batchDao.observeAll()

    fun observeAllTransactions(): Flow<List<TxnEntity>> = txnDao.observeAll()

    suspend fun createAccount(
        nickname: String,
        lastFourDigits: String,
        accountType: AccountType,
        bankName: String = "HDFC Bank",
    ): Long = withContext(Dispatchers.IO) {
        accountDao.insert(
            AccountEntity(
                bankName = bankName.trim(),
                nickname = nickname.trim(),
                lastFourDigits = lastFourDigits.trim(),
                accountType = accountType,
            )
        )
    }

    suspend fun importHdfcStatement(
        accountId: Long,
        fileName: String,
        rawBytes: ByteArray,
    ): ImportOutcome = withContext(Dispatchers.IO) {
        if (rawBytes.isEmpty()) {
            return@withContext ImportOutcome.ParseFailure(
                fileName = fileName,
                reason = "Selected file is empty.",
                issues = emptyList(),
            )
        }

        val fileHash = Sha256.hex(rawBytes)
        if (batchDao.findCompletedByHash(accountId, fileHash) != null) {
            return@withContext ImportOutcome.AlreadyImported(fileName)
        }

        val content = rawBytes.toString(Charsets.UTF_8)
        if (!parser.canParse(content)) {
            return@withContext ImportOutcome.ParseFailure(
                fileName = fileName,
                reason = "File does not look like an HDFC delimited text statement.",
                issues = emptyList(),
            )
        }

        when (val parsed = parser.parse(content)) {
            is StatementParseResult.ParseFailure -> ImportOutcome.ParseFailure(
                fileName = fileName,
                reason = parsed.reason,
                issues = parsed.issues,
            )

            is StatementParseResult.BalanceMismatchFailure -> ImportOutcome.BalanceMismatchFailure(
                fileName = fileName,
                mismatches = parsed.mismatches,
            )

            is StatementParseResult.Success -> persistStatement(
                accountId = accountId,
                fileName = fileName,
                fileHash = fileHash,
                parsed = parsed,
            )
        }
    }

    private suspend fun persistStatement(
        accountId: Long,
        fileName: String,
        fileHash: String,
        parsed: StatementParseResult.Success,
    ): ImportOutcome.Success {
        val statement = parsed.statement
        val periodStart = statement.transactions.minOf { it.date }
        val periodEnd = statement.transactions.maxOf { it.date }

        return database.withTransaction {
            val existingKeys = txnDao.getKeysForAccount(accountId).map { row ->
                ExistingTransactionKey(
                    id = row.id,
                    accountId = row.accountId,
                    date = LocalDate.ofEpochDay(row.dateEpochDay),
                    amountPaise = row.amountPaise,
                    direction = row.direction,
                    referenceNumber = row.referenceNumber,
                    closingBalancePaise = row.closingBalancePaise,
                )
            }

            val plan = dedupeEngine.planImport(
                accountId = accountId,
                incoming = statement.transactions,
                existing = existingKeys,
            )

            val batchId = batchDao.insert(
                ImportBatchEntity(
                    accountId = accountId,
                    fileName = fileName,
                    fileHash = fileHash,
                    periodStartEpochDay = periodStart.toEpochDay(),
                    periodEndEpochDay = periodEnd.toEpochDay(),
                    importedAtEpochMillis = System.currentTimeMillis(),
                    totalRows = statement.transactions.size,
                    newCount = plan.newTransactions.size,
                    duplicateCount = plan.exactDuplicates.size,
                    ambiguousCount = plan.ambiguousMatches.size,
                    status = ImportBatchStatus.COMPLETED,
                )
            )

            for (decision in plan.decisions) {
                when (decision) {
                    is DedupeDecision.NewTransaction -> {
                        val t = decision.transaction
                        val txnId = txnDao.insert(
                            TxnEntity(
                                accountId = accountId,
                                dateEpochDay = t.date.toEpochDay(),
                                valueDateEpochDay = t.valueDate.toEpochDay(),
                                amountPaise = t.amountPaise,
                                direction = t.direction,
                                originalNarration = t.narration,
                                referenceNumber = t.referenceNumber,
                                closingBalancePaise = t.closingBalancePaise,
                                channel = t.channel,
                                needsReview = false,
                            )
                        )
                        txnDao.insertBatchJoin(TxnImportBatchEntity(txnId = txnId, batchId = batchId))
                    }

                    is DedupeDecision.ExactDuplicate -> {
                        // Do NOT insert a duplicate row; only record that this batch also contained it.
                        txnDao.insertBatchJoin(
                            TxnImportBatchEntity(
                                txnId = decision.existingTransactionId,
                                batchId = batchId,
                            )
                        )
                    }

                    is DedupeDecision.AmbiguousMatch -> {
                        val t = decision.transaction
                        val txnId = txnDao.insert(
                            TxnEntity(
                                accountId = accountId,
                                dateEpochDay = t.date.toEpochDay(),
                                valueDateEpochDay = t.valueDate.toEpochDay(),
                                amountPaise = t.amountPaise,
                                direction = t.direction,
                                originalNarration = t.narration,
                                referenceNumber = t.referenceNumber,
                                closingBalancePaise = t.closingBalancePaise,
                                channel = t.channel,
                                needsReview = true,
                            )
                        )
                        txnDao.insertBatchJoin(TxnImportBatchEntity(txnId = txnId, batchId = batchId))
                    }
                }
            }

            ImportOutcome.Success(
                batchId = batchId,
                fileName = fileName,
                newCount = plan.newTransactions.size,
                duplicateCount = plan.exactDuplicates.size,
                ambiguousCount = plan.ambiguousMatches.size,
            )
        }
    }

    suspend fun undoImport(batchId: Long): UndoOutcome = withContext(Dispatchers.IO) {
        database.withTransaction {
            val batch = batchDao.getById(batchId)
            if (batch == null || batch.status == ImportBatchStatus.UNDONE) {
                return@withTransaction UndoOutcome(removedCount = 0, retainedSharedCount = 0)
            }

            val retainedSharedCount = txnDao.countSharedTxnsInBatch(batchId)
            val removedCount = txnDao.deleteOrphanTxnsForBatch(batchId)
            txnDao.deleteJoinRowsForBatch(batchId)
            batchDao.markUndone(batchId)

            UndoOutcome(
                removedCount = removedCount,
                retainedSharedCount = retainedSharedCount,
            )
        }
    }
}
