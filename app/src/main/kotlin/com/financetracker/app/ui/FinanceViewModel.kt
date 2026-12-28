package com.financetracker.app.ui

import android.content.ContentResolver
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.financetracker.app.data.db.AccountEntity
import com.financetracker.app.data.db.AccountType
import com.financetracker.app.data.db.ImportBatchEntity
import com.financetracker.app.data.db.TxnEntity
import com.financetracker.app.data.importing.StatementFileReader
import com.financetracker.app.data.repository.FinanceRepository
import com.financetracker.app.data.repository.ImportOutcome
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class FinanceUiState(
    val accounts: List<AccountEntity> = emptyList(),
    val batches: List<ImportBatchEntity> = emptyList(),
    val transactions: List<TxnEntity> = emptyList(),
    val isBusy: Boolean = false,
    val statusMessage: String? = null,
    val pendingSharedUri: Uri? = null,
)

class FinanceViewModel(
    private val repository: FinanceRepository,
) : ViewModel() {

    private val isBusy = MutableStateFlow(false)
    private val statusMessage = MutableStateFlow<String?>(null)
    private val pendingSharedUri = MutableStateFlow<Uri?>(null)

    val uiState: StateFlow<FinanceUiState> = combine(
        repository.observeAccounts(),
        repository.observeImportBatches(),
        repository.observeAllTransactions(),
        isBusy,
        statusMessage,
    ) { accounts, batches, transactions, busy, message ->
        FinanceUiState(
            accounts = accounts,
            batches = batches,
            transactions = transactions,
            isBusy = busy,
            statusMessage = message,
            pendingSharedUri = pendingSharedUri.value,
        )
    }.combine(pendingSharedUri) { state, sharedUri ->
        state.copy(pendingSharedUri = sharedUri)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = FinanceUiState(),
    )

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
                        val reviewPart = if (outcome.ambiguousCount > 0) {
                            ", ${outcome.ambiguousCount} flagged for review"
                        } else {
                            ""
                        }
                        statusMessage.value =
                            "Imported ${outcome.fileName}: ${outcome.newCount} new, ${outcome.duplicateCount} duplicate$reviewPart."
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
                    "Undid $fileName: removed ${result.removedCount}, kept ${result.retainedSharedCount} shared with another import."
                } else {
                    "Undid $fileName: removed ${result.removedCount} transaction(s)."
                }
            } finally {
                isBusy.value = false
            }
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
