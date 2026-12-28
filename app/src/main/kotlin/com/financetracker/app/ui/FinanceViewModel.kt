package com.financetracker.app.ui

import android.content.ContentResolver
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.financetracker.app.data.db.AccountEntity
import com.financetracker.app.data.db.AccountType
import com.financetracker.app.data.db.CategoryEntity
import com.financetracker.app.data.db.ImportBatchEntity
import com.financetracker.app.data.db.MerchantAliasEntity
import com.financetracker.app.data.db.MerchantEntity
import com.financetracker.app.data.db.TxnEntity
import com.financetracker.app.data.db.TxnSplitEntity
import com.financetracker.app.data.importing.StatementFileReader
import com.financetracker.app.data.repository.FinanceRepository
import com.financetracker.app.data.repository.ImportOutcome
import com.financetracker.app.data.repository.SaveSplitsResult
import com.financetracker.core.merchant.ExtractedIdentity
import com.financetracker.core.merchant.MerchantMatcher
import com.financetracker.core.merchant.MerchantRef
import com.financetracker.core.model.AliasType
import com.financetracker.core.model.CategoryKind
import com.financetracker.core.split.SplitDraft
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * One grouped item in the Review Queue (grouped by exact UPI ID first, then cleaned name).
 */
data class ReviewGroup(
    val groupKey: String,
    val displayLabel: String,
    val vpa: String?,
    val cleanedName: String?,
    val transactions: List<TxnEntity>,
    val totalAmountPaise: Long,
    val suggestions: List<MerchantRef>,
) {
    val preferredAliasType: AliasType
        get() = if (!vpa.isNullOrBlank()) AliasType.VPA else AliasType.CLEANED_NAME

    val preferredAliasValue: String
        get() = if (!vpa.isNullOrBlank()) vpa else cleanedName.orEmpty()
}

data class FinanceUiState(
    val accounts: List<AccountEntity> = emptyList(),
    val batches: List<ImportBatchEntity> = emptyList(),
    val transactions: List<TxnEntity> = emptyList(),
    val splitsByTxnId: Map<Long, List<TxnSplitEntity>> = emptyMap(),
    val categories: List<CategoryEntity> = emptyList(),
    val merchants: List<MerchantEntity> = emptyList(),
    val aliases: List<MerchantAliasEntity> = emptyList(),
    val reviewGroups: List<ReviewGroup> = emptyList(),
    val isBusy: Boolean = false,
    val statusMessage: String? = null,
    val pendingSharedUri: Uri? = null,
) {
    val activeMerchants: List<MerchantEntity>
        get() = merchants.filter { it.mergedIntoMerchantId == null }

    val mergedMerchants: List<MerchantEntity>
        get() = merchants.filter { it.mergedIntoMerchantId != null }

    val categoriesById: Map<Long, CategoryEntity>
        get() = categories.associateBy { it.id }

    val merchantsById: Map<Long, MerchantEntity>
        get() = merchants.associateBy { it.id }

    val reviewTxnCount: Int
        get() = transactions.count { it.needsReview }
}

private data class CoreDbSnapshot(
    val accounts: List<AccountEntity>,
    val batches: List<ImportBatchEntity>,
    val transactions: List<TxnEntity>,
    val splits: List<TxnSplitEntity>,
    val categories: List<CategoryEntity>,
)

private data class MetaSnapshot(
    val merchants: List<MerchantEntity>,
    val aliases: List<MerchantAliasEntity>,
    val isBusy: Boolean,
    val statusMessage: String?,
    val pendingSharedUri: Uri?,
)

class FinanceViewModel(
    private val repository: FinanceRepository,
    private val merchantMatcher: MerchantMatcher = MerchantMatcher(),
) : ViewModel() {

    private val isBusy = MutableStateFlow(false)
    private val statusMessage = MutableStateFlow<String?>(null)
    private val pendingSharedUri = MutableStateFlow<Uri?>(null)

    init {
        viewModelScope.launch {
            repository.seedDefaultsIfNeeded()
        }
    }

    private val coreFlow = combine(
        repository.observeAccounts(),
        repository.observeImportBatches(),
        repository.observeAllTransactions(),
        repository.observeAllSplits(),
        repository.observeCategories(),
    ) { accounts, batches, transactions, splits, categories ->
        CoreDbSnapshot(accounts, batches, transactions, splits, categories)
    }

    private val metaFlow = combine(
        repository.observeMerchants(),
        repository.observeAliases(),
        isBusy,
        statusMessage,
        pendingSharedUri,
    ) { merchants, aliases, busy, message, sharedUri ->
        MetaSnapshot(merchants, aliases, busy, message, sharedUri)
    }

    val uiState: StateFlow<FinanceUiState> = combine(coreFlow, metaFlow) { core, meta ->
        val activeMerchantRefs = meta.merchants
            .filter { it.mergedIntoMerchantId == null }
            .map { MerchantRef(it.id, it.name, it.defaultCategoryId) }

        val reviewGroups = buildReviewGroups(core.transactions, activeMerchantRefs)

        FinanceUiState(
            accounts = core.accounts,
            batches = core.batches,
            transactions = core.transactions,
            splitsByTxnId = core.splits.groupBy { it.txnId },
            categories = core.categories,
            merchants = meta.merchants,
            aliases = meta.aliases,
            reviewGroups = reviewGroups,
            isBusy = meta.isBusy,
            statusMessage = meta.statusMessage,
            pendingSharedUri = meta.pendingSharedUri,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = FinanceUiState(),
    )

    private fun buildReviewGroups(
        transactions: List<TxnEntity>,
        activeMerchantRefs: List<MerchantRef>,
    ): List<ReviewGroup> {
        return transactions
            .filter { it.needsReview }
            .groupBy { txn ->
                ExtractedIdentity(txn.extractedVpa, txn.extractedName).reviewGroupKey()
            }
            .map { (groupKey, txns) ->
                val sample = txns.first()
                val identity = ExtractedIdentity(sample.extractedVpa, sample.extractedName)
                val suggestions = merchantMatcher.suggestSimilarMerchants(identity, activeMerchantRefs)
                ReviewGroup(
                    groupKey = groupKey,
                    displayLabel = identity.displayLabel(),
                    vpa = sample.extractedVpa,
                    cleanedName = sample.extractedName,
                    transactions = txns,
                    totalAmountPaise = txns.sumOf { it.amountPaise },
                    suggestions = suggestions,
                )
            }
            .sortedWith(
                compareByDescending<ReviewGroup> { it.transactions.size }
                    .thenByDescending { it.totalAmountPaise }
            )
    }

    fun setPendingSharedUri(uri: Uri?) {
        pendingSharedUri.value = uri
    }

    fun clearStatusMessage() {
        statusMessage.value = null
    }

    fun addAccount(
        nickname: String,
        lastFourDigits: String,
        accountType: AccountType,
    ) {
        val cleanNickname = nickname.trim()
        val cleanDigits = lastFourDigits.trim()
        if (cleanNickname.isEmpty()) {
            statusMessage.value = "Account nickname cannot be empty."
            return
        }
        if (cleanDigits.isNotEmpty() && (cleanDigits.length != 4 || !cleanDigits.all(Char::isDigit))) {
            statusMessage.value = "Last four digits must be exactly 4 numbers (or left blank)."
            return
        }

        viewModelScope.launch {
            repository.createAccount(
                nickname = cleanNickname,
                lastFourDigits = cleanDigits,
                accountType = accountType,
            )
            statusMessage.value = "Added account '$cleanNickname'."
        }
    }

    fun importFromUri(
        accountId: Long,
        contentResolver: ContentResolver,
        uri: Uri,
    ) {
        viewModelScope.launch {
            isBusy.value = true
            pendingSharedUri.value = null
            try {
                val payloadResult = StatementFileReader.read(contentResolver, uri)
                val payload = payloadResult.getOrElse { error ->
                    statusMessage.value = error.message ?: "Failed to read statement file."
                    return@launch
                }

                when (val outcome = repository.importHdfcStatement(accountId, payload.fileName, payload.bytes)) {
                    is ImportOutcome.Success -> {
                        val matchedNote = if (outcome.autoMatchedCount > 0) {
                            ", ${outcome.autoMatchedCount} auto-matched"
                        } else {
                            ""
                        }
                        statusMessage.value =
                            "Imported ${outcome.fileName}: ${outcome.newCount} new, ${outcome.duplicateCount} duplicate$matchedNote."
                    }

                    is ImportOutcome.AlreadyImported -> {
                        statusMessage.value = "${outcome.fileName} was already imported."
                    }

                    is ImportOutcome.BalanceMismatchFailure -> {
                        val first = outcome.mismatches.first()
                        statusMessage.value =
                            "Rejected ${outcome.fileName}: balance mismatch on line ${first.lineNumber}."
                    }

                    is ImportOutcome.ParseFailure -> {
                        val detail = outcome.issues.firstOrNull()?.let { " (line ${it.lineNumber}: ${it.reason})" }.orEmpty()
                        statusMessage.value = "Rejected ${outcome.fileName}: ${outcome.reason}$detail"
                    }
                }
            } finally {
                isBusy.value = false
            }
        }
    }

    fun undoImport(batchId: Long, fileName: String) {
        viewModelScope.launch {
            isBusy.value = true
            try {
                val result = repository.undoImport(batchId)
                statusMessage.value = if (result.retainedSharedCount > 0) {
                    "Undid $fileName: removed ${result.removedCount}, kept ${result.retainedSharedCount} shared."
                } else {
                    "Undid $fileName: removed ${result.removedCount} transaction(s)."
                }
            } finally {
                isBusy.value = false
            }
        }
    }

    // ---- Review & Merchants ----

    suspend fun previewRuleCount(aliasType: AliasType, aliasValue: String): Int {
        return repository.countPastAutoMatchesForRule(aliasType, aliasValue)
    }

    fun assignReviewGroup(
        existingMerchantId: Long?,
        newMerchantName: String,
        newBusinessType: String,
        defaultCategoryId: Long?,
        aliasType: AliasType,
        aliasValue: String,
        applyToPast: Boolean,
    ) {
        viewModelScope.launch {
            isBusy.value = true
            try {
                val updated = repository.assignReviewGroup(
                    existingMerchantId = existingMerchantId,
                    newMerchantName = newMerchantName,
                    newBusinessType = newBusinessType,
                    defaultCategoryId = defaultCategoryId,
                    aliasType = aliasType,
                    aliasValue = aliasValue,
                    applyToPast = applyToPast,
                )
                statusMessage.value = if (applyToPast) {
                    "Rule saved • updated $updated transaction(s)."
                } else {
                    "Rule saved for future imports."
                }
            } finally {
                isBusy.value = false
            }
        }
    }

    fun createMerchant(name: String, businessType: String, defaultCategoryId: Long?) {
        if (name.isBlank()) return
        viewModelScope.launch {
            repository.createMerchant(name, businessType, defaultCategoryId)
            statusMessage.value = "Added merchant '${name.trim()}'."
        }
    }

    fun updateMerchant(
        merchantId: Long,
        name: String,
        businessType: String,
        defaultCategoryId: Long?,
        applyToAutoTxns: Boolean,
    ) {
        if (name.isBlank()) return
        viewModelScope.launch {
            val updated = repository.updateMerchant(
                merchantId = merchantId,
                name = name,
                businessType = businessType,
                defaultCategoryId = defaultCategoryId,
                applyCategoryToAutoTxns = applyToAutoTxns,
            )
            statusMessage.value = if (applyToAutoTxns) {
                "Updated '${name.trim()}' • updated $updated unedited transaction(s)."
            } else {
                "Updated merchant '${name.trim()}'."
            }
        }
    }

    fun deleteAlias(aliasId: Long) {
        viewModelScope.launch {
            repository.deleteAlias(aliasId)
            statusMessage.value = "Removed alias."
        }
    }

    fun mergeMerchants(sourceId: Long, targetId: Long, sourceName: String, targetName: String) {
        viewModelScope.launch {
            repository.mergeMerchants(sourceId, targetId)
            statusMessage.value = "Merged '$sourceName' into '$targetName'."
        }
    }

    fun unmergeMerchant(mergedId: Long, name: String) {
        viewModelScope.launch {
            repository.unmergeMerchant(mergedId)
            statusMessage.value = "Restored '$name' as a separate merchant."
        }
    }

    // ---- Categories ----

    fun createCategory(name: String, kind: CategoryKind) {
        if (name.isBlank()) return
        viewModelScope.launch {
            repository.createCategory(name, kind)
            statusMessage.value = "Added category '${name.trim()}'."
        }
    }

    fun updateCategory(id: Long, name: String, kind: CategoryKind) {
        if (name.isBlank()) return
        viewModelScope.launch {
            repository.updateCategory(id, name, kind)
            statusMessage.value = "Updated category '${name.trim()}'."
        }
    }

    fun deleteCategory(categoryId: Long, replacementCategoryId: Long, name: String) {
        viewModelScope.launch {
            repository.deleteCategoryWithReplacement(categoryId, replacementCategoryId)
            statusMessage.value = "Deleted '$name' and reassigned linked records."
        }
    }

    // ---- Transaction Details & Splits ----

    fun saveTransactionEdits(
        txnId: Long,
        merchantId: Long?,
        markMerchantManual: Boolean,
        notes: String,
        splits: List<SplitDraft>,
        onResult: (SaveSplitsResult) -> Unit,
    ) {
        viewModelScope.launch {
            val result = repository.saveTransactionEdits(
                txnId = txnId,
                merchantId = merchantId,
                markMerchantManual = markMerchantManual,
                notes = notes,
                splits = splits,
            )
            if (result is SaveSplitsResult.Saved) {
                statusMessage.value = "Transaction updated."
            }
            onResult(result)
        }
    }

    class Factory(
        private val repository: FinanceRepository,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(modelClass.isAssignableFrom(FinanceViewModel::class.java)) {
                "Unknown ViewModel class: ${modelClass.name}"
            }
            return FinanceViewModel(repository) as T
        }
    }
}
