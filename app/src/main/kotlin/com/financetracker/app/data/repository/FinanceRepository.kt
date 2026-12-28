package com.financetracker.app.data.repository

import androidx.room.withTransaction
import com.financetracker.app.data.db.AccountEntity
import com.financetracker.app.data.db.AccountType
import com.financetracker.app.data.db.CategoryEntity
import com.financetracker.app.data.db.FinanceTrackerDatabase
import com.financetracker.app.data.db.ImportBatchEntity
import com.financetracker.app.data.db.ImportBatchStatus
import com.financetracker.app.data.db.MerchantAliasEntity
import com.financetracker.app.data.db.MerchantEntity
import com.financetracker.app.data.db.TxnEntity
import com.financetracker.app.data.db.TxnImportBatchEntity
import com.financetracker.app.data.db.TxnSplitEntity
import com.financetracker.core.dedupe.DedupeDecision
import com.financetracker.core.dedupe.DedupeEngine
import com.financetracker.core.dedupe.ExistingTransactionKey
import com.financetracker.core.merchant.ExtractedIdentity
import com.financetracker.core.merchant.MerchantAliasRef
import com.financetracker.core.merchant.MerchantMatchResult
import com.financetracker.core.merchant.MerchantMatcher
import com.financetracker.core.merchant.MerchantRef
import com.financetracker.core.merchant.UpiIdentityExtractor
import com.financetracker.core.model.AliasType
import com.financetracker.core.model.BalanceMismatch
import com.financetracker.core.model.CategoryKind
import com.financetracker.core.model.DefaultSeeds
import com.financetracker.core.model.StatementParseResult
import com.financetracker.core.model.StatementRowIssue
import com.financetracker.core.parser.hdfc.HdfcDelimitedParser
import com.financetracker.core.split.SplitDraft
import com.financetracker.core.split.SplitValidationResult
import com.financetracker.core.split.SplitValidator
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
        val autoMatchedCount: Int,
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

sealed interface SaveSplitsResult {
    data object Saved : SaveSplitsResult
    data class Invalid(val reason: String) : SaveSplitsResult
}

/**
 * Coordinates statement parsing, dedupe, encrypted Room persistence,
 * merchant/alias rules, categories, splits, and atomic undo.
 *
 * Privacy rule: never logs file contents or transaction narrations.
 */
class FinanceRepository(
    private val database: FinanceTrackerDatabase,
    private val parser: HdfcDelimitedParser = HdfcDelimitedParser(),
    private val dedupeEngine: DedupeEngine = DedupeEngine(),
    private val merchantMatcher: MerchantMatcher = MerchantMatcher(),
) {
    private val accountDao = database.accountDao()
    private val batchDao = database.importBatchDao()
    private val categoryDao = database.categoryDao()
    private val merchantDao = database.merchantDao()
    private val aliasDao = database.merchantAliasDao()
    private val txnDao = database.txnDao()
    private val splitDao = database.txnSplitDao()

    fun observeAccounts(): Flow<List<AccountEntity>> = accountDao.observeAll()
    fun observeImportBatches(): Flow<List<ImportBatchEntity>> = batchDao.observeAll()
    fun observeCategories(): Flow<List<CategoryEntity>> = categoryDao.observeAll()
    fun observeMerchants(): Flow<List<MerchantEntity>> = merchantDao.observeAll()
    fun observeAliases(): Flow<List<MerchantAliasEntity>> = aliasDao.observeAll()
    fun observeAllTransactions(): Flow<List<TxnEntity>> = txnDao.observeAll()
    fun observeAllSplits(): Flow<List<TxnSplitEntity>> = splitDao.observeAll()

    /**
     * Ensures starter categories exist and backfills extracted UPI identity
     * for any transactions created before Phase 3 migration.
     */
    suspend fun seedDefaultsIfNeeded() = withContext(Dispatchers.IO) {
        database.withTransaction {
            if (categoryDao.count() == 0) {
                for (seed in DefaultSeeds.categories) {
                    categoryDao.insertIgnore(
                        CategoryEntity(name = seed.name, kind = seed.kind)
                    )
                }
            }

            // Backfill cached UPI identity for upgraded v1 rows.
            for (txn in txnDao.getAll()) {
                if (txn.extractedVpa == null && txn.extractedName == null) {
                    val identity = UpiIdentityExtractor.extract(txn.originalNarration)
                    if (identity.vpa != null || identity.cleanedName != null) {
                        txnDao.updateExtractedIdentity(txn.id, identity.vpa, identity.cleanedName)
                    }
                }
            }
        }
    }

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
            val categoriesByName = categoryDao.getAll().associateBy { it.name.lowercase() }
            val activeMerchants = merchantDao.getActive().toMutableList()
            val aliases = aliasDao.getAll().toMutableList()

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

            var autoMatchedCount = 0

            for (decision in plan.decisions) {
                when (decision) {
                    is DedupeDecision.ExactDuplicate -> {
                        txnDao.insertBatchJoin(
                            TxnImportBatchEntity(
                                txnId = decision.existingTransactionId,
                                batchId = batchId,
                            )
                        )
                    }

                    is DedupeDecision.NewTransaction,
                    is DedupeDecision.AmbiguousMatch,
                    -> {
                        val isAmbiguous = decision is DedupeDecision.AmbiguousMatch
                        val t = when (decision) {
                            is DedupeDecision.NewTransaction -> decision.transaction
                            is DedupeDecision.AmbiguousMatch -> decision.transaction
                            is DedupeDecision.ExactDuplicate -> error("Unreachable")
                        }

                        val identity = UpiIdentityExtractor.extract(t.narration)
                        val match = merchantMatcher.match(
                            identity = identity,
                            manualMerchantId = null,
                            merchants = activeMerchants.map {
                                MerchantRef(it.id, it.name, it.defaultCategoryId)
                            },
                            aliases = aliases.map {
                                MerchantAliasRef(it.merchantId, it.type, it.value)
                            },
                        )

                        val matchedMerchant = resolveOrCreateMatchedMerchant(
                            match = match,
                            identity = identity,
                            categoriesByName = categoriesByName,
                            activeMerchants = activeMerchants,
                            aliases = aliases,
                        )
                        if (matchedMerchant != null) autoMatchedCount++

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
                                needsReview = isAmbiguous || matchedMerchant == null,
                                merchantId = matchedMerchant?.id,
                                isMerchantManual = false,
                                extractedVpa = identity.vpa,
                                extractedName = identity.cleanedName,
                            )
                        )
                        // Every transaction always has at least one split row.
                        splitDao.insert(
                            TxnSplitEntity(
                                txnId = txnId,
                                categoryId = matchedMerchant?.defaultCategoryId,
                                amountPaise = t.amountPaise,
                                isManual = false,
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
                autoMatchedCount = autoMatchedCount,
            )
        }
    }

    private suspend fun resolveOrCreateMatchedMerchant(
        match: MerchantMatchResult,
        identity: ExtractedIdentity,
        categoriesByName: Map<String, CategoryEntity>,
        activeMerchants: MutableList<MerchantEntity>,
        aliases: MutableList<MerchantAliasEntity>,
    ): MerchantEntity? {
        return when (match) {
            is MerchantMatchResult.VpaAlias -> activeMerchants.firstOrNull { it.id == match.merchant.id }
            is MerchantMatchResult.NameAlias -> activeMerchants.firstOrNull { it.id == match.merchant.id }
            is MerchantMatchResult.Manual -> activeMerchants.firstOrNull { it.id == match.merchantId }
            is MerchantMatchResult.Unmatched -> null
            is MerchantMatchResult.BuiltIn -> {
                val known = match.builtInMerchant
                val existing = activeMerchants.firstOrNull {
                    it.name.equals(known.canonicalName, ignoreCase = true)
                }
                val merchant = existing ?: run {
                    val categoryId = categoriesByName[known.defaultCategoryName.lowercase()]?.id
                    val newId = merchantDao.insert(
                        MerchantEntity(
                            name = known.canonicalName,
                            businessType = known.businessType,
                            defaultCategoryId = categoryId,
                        )
                    )
                    MerchantEntity(
                        id = newId,
                        name = known.canonicalName,
                        businessType = known.businessType,
                        defaultCategoryId = categoryId,
                    ).also { activeMerchants.add(it) }
                }

                // Cache exact VPA alias (preferred) so future runs hit rule #2 directly.
                val vpa = identity.vpa?.let(UpiIdentityExtractor::normalizeVpa)
                if (!vpa.isNullOrEmpty() && aliases.none { it.type == AliasType.VPA && it.value == vpa }) {
                    val alias = MerchantAliasEntity(
                        merchantId = merchant.id,
                        type = AliasType.VPA,
                        value = vpa,
                    )
                    val aliasId = aliasDao.upsert(alias)
                    aliases.add(alias.copy(id = aliasId))
                }
                merchant
            }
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

    // ---- Merchant & Alias Rules ----

    suspend fun countPastAutoMatchesForRule(
        aliasType: AliasType,
        aliasValue: String,
    ): Int = withContext(Dispatchers.IO) {
        val normalized = normalizeAlias(aliasType, aliasValue)
        if (normalized.isEmpty()) return@withContext 0
        txnDao.getAll().count { txn ->
            !txn.isMerchantManual && matchesAlias(txn, aliasType, normalized)
        }
    }

    suspend fun assignReviewGroup(
        existingMerchantId: Long?,
        newMerchantName: String,
        newBusinessType: String,
        defaultCategoryId: Long?,
        aliasType: AliasType,
        aliasValue: String,
        applyToPast: Boolean,
    ): Int = withContext(Dispatchers.IO) {
        database.withTransaction {
            val merchant = if (existingMerchantId != null) {
                val existing = merchantDao.getById(existingMerchantId) ?: error("Merchant not found")
                if (defaultCategoryId != null && existing.defaultCategoryId != defaultCategoryId) {
                    val updated = existing.copy(defaultCategoryId = defaultCategoryId)
                    merchantDao.update(updated)
                    updated
                } else {
                    existing
                }
            } else {
                val cleanName = newMerchantName.trim()
                val alreadyExists = merchantDao.findActiveByName(cleanName)
                if (alreadyExists != null) {
                    alreadyExists
                } else {
                    val newId = merchantDao.insert(
                        MerchantEntity(
                            name = cleanName,
                            businessType = newBusinessType.trim(),
                            defaultCategoryId = defaultCategoryId,
                        )
                    )
                    MerchantEntity(
                        id = newId,
                        name = cleanName,
                        businessType = newBusinessType.trim(),
                        defaultCategoryId = defaultCategoryId,
                    )
                }
            }

            val normalizedAlias = normalizeAlias(aliasType, aliasValue)
            if (normalizedAlias.isNotEmpty()) {
                val existingAlias = aliasDao.findByTypeAndValue(aliasType, normalizedAlias)
                if (existingAlias != null) {
                    aliasDao.upsert(existingAlias.copy(merchantId = merchant.id))
                } else {
                    aliasDao.upsert(
                        MerchantAliasEntity(
                            merchantId = merchant.id,
                            type = aliasType,
                            value = normalizedAlias,
                        )
                    )
                }
            }

            if (!applyToPast || normalizedAlias.isEmpty()) return@withTransaction 0

            // Apply rule only to transactions not edited by hand.
            var updatedCount = 0
            for (txn in txnDao.getAll()) {
                if (txn.isMerchantManual) continue
                if (!matchesAlias(txn, aliasType, normalizedAlias)) continue

                txnDao.updateMerchant(
                    txnId = txn.id,
                    merchantId = merchant.id,
                    isManual = false,
                    needsReview = false,
                )
                splitDao.updateSingleAutoCategory(txn.id, merchant.defaultCategoryId)
                updatedCount++
            }
            updatedCount
        }
    }

    suspend fun createMerchant(
        name: String,
        businessType: String,
        defaultCategoryId: Long?,
    ): Long = withContext(Dispatchers.IO) {
        merchantDao.insert(
            MerchantEntity(
                name = name.trim(),
                businessType = businessType.trim(),
                defaultCategoryId = defaultCategoryId,
            )
        )
    }

    suspend fun updateMerchant(
        merchantId: Long,
        name: String,
        businessType: String,
        defaultCategoryId: Long?,
        applyCategoryToAutoTxns: Boolean,
    ): Int = withContext(Dispatchers.IO) {
        database.withTransaction {
            val current = merchantDao.getById(merchantId) ?: return@withTransaction 0
            merchantDao.update(
                current.copy(
                    name = name.trim(),
                    businessType = businessType.trim(),
                    defaultCategoryId = defaultCategoryId,
                )
            )
            if (!applyCategoryToAutoTxns) return@withTransaction 0

            var count = 0
            for (txn in txnDao.getAll()) {
                if (txn.merchantId == merchantId && !txn.isMerchantManual) {
                    splitDao.updateSingleAutoCategory(txn.id, defaultCategoryId)
                    count++
                }
            }
            count
        }
    }

    suspend fun deleteAlias(aliasId: Long) = withContext(Dispatchers.IO) {
        aliasDao.deleteById(aliasId)
    }

    suspend fun mergeMerchants(
        sourceMerchantId: Long,
        targetMerchantId: Long,
    ) = withContext(Dispatchers.IO) {
        if (sourceMerchantId == targetMerchantId) return@withContext
        database.withTransaction {
            aliasDao.moveAliasesForMerge(sourceMerchantId, targetMerchantId)
            merchantDao.reparentMergedChildren(sourceMerchantId, targetMerchantId)
            txnDao.moveAllMerchantTxns(sourceMerchantId, targetMerchantId)
            merchantDao.markMerged(sourceMerchantId, targetMerchantId)
        }
    }

    suspend fun unmergeMerchant(mergedMerchantId: Long) = withContext(Dispatchers.IO) {
        database.withTransaction {
            val merged = merchantDao.getById(mergedMerchantId) ?: return@withTransaction
            val targetId = merged.mergedIntoMerchantId ?: return@withTransaction

            merchantDao.clearMerged(mergedMerchantId)
            aliasDao.restoreAliasesForUnmerge(mergedMerchantId)

            val restoredAliases = aliasDao.getForMerchant(mergedMerchantId)
            if (restoredAliases.isEmpty()) return@withTransaction

            for (txn in txnDao.getAll()) {
                if (txn.merchantId != targetId || txn.isMerchantManual) continue
                val matchesRestored = restoredAliases.any { alias ->
                    matchesAlias(txn, alias.type, alias.value)
                }
                if (matchesRestored) {
                    txnDao.updateMerchant(
                        txnId = txn.id,
                        merchantId = mergedMerchantId,
                        isManual = false,
                        needsReview = false,
                    )
                    splitDao.updateSingleAutoCategory(txn.id, merged.defaultCategoryId)
                }
            }
        }
    }

    // ---- Categories ----

    suspend fun createCategory(name: String, kind: CategoryKind) = withContext(Dispatchers.IO) {
        categoryDao.insertIgnore(CategoryEntity(name = name.trim(), kind = kind))
    }

    suspend fun updateCategory(id: Long, name: String, kind: CategoryKind) = withContext(Dispatchers.IO) {
        categoryDao.update(id, name.trim(), kind)
    }

    suspend fun deleteCategoryWithReplacement(
        categoryId: Long,
        replacementCategoryId: Long,
    ) = withContext(Dispatchers.IO) {
        if (categoryId == replacementCategoryId) return@withContext
        database.withTransaction {
            merchantDao.replaceDefaultCategory(categoryId, replacementCategoryId)
            splitDao.replaceCategory(categoryId, replacementCategoryId)
            categoryDao.deleteById(categoryId)
        }
    }

    // ---- Transaction editing & splits ----

    suspend fun saveTransactionEdits(
        txnId: Long,
        merchantId: Long?,
        markMerchantManual: Boolean,
        notes: String,
        splits: List<SplitDraft>,
    ): SaveSplitsResult = withContext(Dispatchers.IO) {
        database.withTransaction {
            val txn = txnDao.getById(txnId)
                ?: return@withTransaction SaveSplitsResult.Invalid("Transaction not found.")

            when (val check = SplitValidator.validate(txn.amountPaise, splits)) {
                is SplitValidationResult.Invalid -> return@withTransaction SaveSplitsResult.Invalid(check.reason)
                is SplitValidationResult.Valid -> Unit
            }

            txnDao.updateMerchant(
                txnId = txnId,
                merchantId = merchantId,
                isManual = markMerchantManual,
                needsReview = false,
            )
            txnDao.updateNotes(txnId, notes.trim())

            splitDao.deleteForTxn(txnId)
            splitDao.insertAll(
                splits.map { draft ->
                    TxnSplitEntity(
                        txnId = txnId,
                        categoryId = draft.categoryId,
                        amountPaise = draft.amountPaise,
                        isManual = true,
                    )
                }
            )
            SaveSplitsResult.Saved
        }
    }

    private fun normalizeAlias(type: AliasType, raw: String): String = when (type) {
        AliasType.VPA -> UpiIdentityExtractor.normalizeVpa(raw)
        AliasType.CLEANED_NAME -> UpiIdentityExtractor.normalizeName(raw)
    }

    private fun matchesAlias(txn: TxnEntity, aliasType: AliasType, normalizedValue: String): Boolean {
        return when (aliasType) {
            AliasType.VPA -> txn.extractedVpa?.let(UpiIdentityExtractor::normalizeVpa) == normalizedValue
            AliasType.CLEANED_NAME -> txn.extractedName?.let(UpiIdentityExtractor::normalizeName) == normalizedValue
        }
    }
}
