package com.financetracker.app.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.financetracker.app.data.db.AccountEntity
import com.financetracker.app.data.db.AccountType
import com.financetracker.app.data.db.ImportBatchEntity
import com.financetracker.app.data.db.ImportBatchStatus
import com.financetracker.app.data.db.TxnEntity
import com.financetracker.core.model.Direction
import com.financetracker.core.model.PaymentChannel
import com.financetracker.core.util.MoneyFormat
import java.time.LocalDate
import java.time.format.DateTimeFormatter

private enum class AppTab(val label: String) {
    TRANSACTIONS("Transactions"),
    IMPORTS("Imports"),
    ACCOUNTS("Accounts"),
}

private val DATE_DISPLAY_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("dd MMM yyyy")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FinanceApp(viewModel: FinanceViewModel) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }

    var selectedTab by rememberSaveable { mutableStateOf(AppTab.TRANSACTIONS) }
    var showAddAccountDialog by remember { mutableStateOf(false) }
    var pendingPickForAccountId by remember { mutableStateOf<Long?>(null) }
    var showImportAccountPicker by remember { mutableStateOf(false) }
    var pendingUndoBatch by remember { mutableStateOf<ImportBatchEntity?>(null) }

    val openDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        val accountId = pendingPickForAccountId
        pendingPickForAccountId = null
        if (uri != null && accountId != null) {
            viewModel.importFromUri(accountId, context.contentResolver, uri)
            selectedTab = AppTab.TRANSACTIONS
        }
    }

    LaunchedEffect(uiState.statusMessage) {
        val message = uiState.statusMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message)
        viewModel.clearStatusMessage()
    }

    fun startImportFlow() {
        when (uiState.accounts.size) {
            0 -> showAddAccountDialog = true
            1 -> {
                pendingPickForAccountId = uiState.accounts.first().id
                openDocumentLauncher.launch(arrayOf("text/*", "application/octet-stream"))
            }
            else -> showImportAccountPicker = true
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("FinanceTracker") },
                actions = {
                    TextButton(onClick = { startImportFlow() }, enabled = !uiState.isBusy) {
                        Text("Import")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            NavigationBar {
                AppTab.entries.forEach { tab ->
                    NavigationBarItem(
                        selected = selectedTab == tab,
                        onClick = { selectedTab = tab },
                        icon = { Text(tab.label.take(1), fontWeight = FontWeight.Bold) },
                        label = { Text(tab.label) },
                    )
                }
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            if (uiState.isBusy) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            when (selectedTab) {
                AppTab.TRANSACTIONS -> TransactionsScreen(
                    transactions = uiState.transactions,
                    accounts = uiState.accounts,
                    onImportClick = { startImportFlow() },
                    onAddAccountClick = { showAddAccountDialog = true },
                )

                AppTab.IMPORTS -> ImportsScreen(
                    batches = uiState.batches,
                    accounts = uiState.accounts,
                    onImportClick = { startImportFlow() },
                    onUndoClick = { batch -> pendingUndoBatch = batch },
                )

                AppTab.ACCOUNTS -> AccountsScreen(
                    accounts = uiState.accounts,
                    onAddAccountClick = { showAddAccountDialog = true },
                )
            }
        }
    }

    if (showAddAccountDialog) {
        AddAccountDialog(
            onDismiss = { showAddAccountDialog = false },
            onSave = { nickname, digits, type ->
                viewModel.addAccount(nickname, digits, type)
                showAddAccountDialog = false
            },
        )
    }

    if (showImportAccountPicker) {
        SelectAccountDialog(
            title = "Select account to import into",
            accounts = uiState.accounts,
            onDismiss = { showImportAccountPicker = false },
            onSelect = { account ->
                showImportAccountPicker = false
                pendingPickForAccountId = account.id
                openDocumentLauncher.launch(arrayOf("text/*", "application/octet-stream"))
            },
        )
    }

    val sharedUri = uiState.pendingSharedUri
    if (sharedUri != null) {
        if (uiState.accounts.isEmpty()) {
            AlertDialog(
                onDismissRequest = { viewModel.setPendingSharedUri(null) },
                title = { Text("Add an account first") },
                text = { Text("Create your HDFC bank account before importing the shared statement.") },
                confirmButton = {
                    Button(
                        onClick = {
                            showAddAccountDialog = true
                        },
                    ) {
                        Text("Add account")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { viewModel.setPendingSharedUri(null) }) {
                        Text("Cancel")
                    }
                },
            )
        } else {
            SelectAccountDialog(
                title = "Import shared statement into",
                accounts = uiState.accounts,
                onDismiss = { viewModel.setPendingSharedUri(null) },
                onSelect = { account ->
                    viewModel.importFromUri(account.id, context.contentResolver, sharedUri)
                    selectedTab = AppTab.TRANSACTIONS
                },
            )
        }
    }

    val undoBatch = pendingUndoBatch
    if (undoBatch != null) {
        AlertDialog(
            onDismissRequest = { pendingUndoBatch = null },
            title = { Text("Undo import?") },
            text = {
                Text(
                    "Remove transactions imported solely from \"${undoBatch.fileName}\"? " +
                        "Rows also present in another import will be kept.",
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.undoImport(undoBatch.id, undoBatch.fileName)
                        pendingUndoBatch = null
                    },
                ) {
                    Text("Undo import")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingUndoBatch = null }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@Composable
private fun TransactionsScreen(
    transactions: List<TxnEntity>,
    accounts: List<AccountEntity>,
    onImportClick: () -> Unit,
    onAddAccountClick: () -> Unit,
) {
    val accountNames = remember(accounts) {
        accounts.associate { it.id to it.nickname }
    }

    if (transactions.isEmpty()) {
        EmptyState(
            title = if (accounts.isEmpty()) "No bank account yet" else "No transactions yet",
            subtitle = if (accounts.isEmpty()) {
                "Add your HDFC bank account, then import a delimited statement."
            } else {
                "Import an HDFC delimited text statement or share one straight into FinanceTracker."
            },
            actionLabel = if (accounts.isEmpty()) "Add account" else "Import statement",
            onAction = if (accounts.isEmpty()) onAddAccountClick else onImportClick,
        )
        return
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item { Spacer(modifier = Modifier.height(6.dp)) }
        items(items = transactions, key = { it.id }) { txn ->
            TransactionCard(
                txn = txn,
                accountLabel = accountNames[txn.accountId].orEmpty(),
            )
        }
        item { Spacer(modifier = Modifier.height(12.dp)) }
    }
}

@Composable
private fun TransactionCard(
    txn: TxnEntity,
    accountLabel: String,
) {
    val amountText = MoneyFormat.formatInrPaise(txn.amountPaise)
    val signedAmount = if (txn.direction == Direction.DEBIT) "-$amountText" else "+$amountText"
    val amountColor = if (txn.direction == Direction.DEBIT) {
        MaterialTheme.colorScheme.error
    } else {
        MaterialTheme.colorScheme.primary
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = LocalDate.ofEpochDay(txn.dateEpochDay).format(DATE_DISPLAY_FORMAT),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = signedAmount,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = amountColor,
                )
            }

            Text(
                text = txn.originalNarration,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    BadgeLabel(channelDisplayName(txn.channel))
                    if (txn.needsReview) {
                        BadgeLabel("Review", highlight = true)
                    }
                    if (accountLabel.isNotBlank()) {
                        BadgeLabel(accountLabel)
                    }
                }
                Text(
                    text = "Bal ${MoneyFormat.formatInrPaise(txn.closingBalancePaise)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ImportsScreen(
    batches: List<ImportBatchEntity>,
    accounts: List<AccountEntity>,
    onImportClick: () -> Unit,
    onUndoClick: (ImportBatchEntity) -> Unit,
) {
    val accountNames = remember(accounts) { accounts.associate { it.id to it.nickname } }

    if (batches.isEmpty()) {
        EmptyState(
            title = "No imports yet",
            subtitle = "Each imported statement is recorded here so you can verify counts and undo safely.",
            actionLabel = "Import statement",
            onAction = onImportClick,
        )
        return
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item { Spacer(modifier = Modifier.height(6.dp)) }
        items(items = batches, key = { it.id }) { batch ->
            val start = LocalDate.ofEpochDay(batch.periodStartEpochDay).format(DATE_DISPLAY_FORMAT)
            val end = LocalDate.ofEpochDay(batch.periodEndEpochDay).format(DATE_DISPLAY_FORMAT)
            val accountName = accountNames[batch.accountId].orEmpty()

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = batch.fileName,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        BadgeLabel(
                            text = if (batch.status == ImportBatchStatus.COMPLETED) "Active" else "Undone",
                            highlight = batch.status == ImportBatchStatus.UNDONE,
                        )
                    }
                    Text(
                        text = "$accountName • $start – $end",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = "${batch.newCount} new • ${batch.duplicateCount} duplicate • ${batch.ambiguousCount} review",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (batch.status == ImportBatchStatus.COMPLETED) {
                        OutlinedButton(onClick = { onUndoClick(batch) }) {
                            Text("Undo")
                        }
                    }
                }
            }
        }
        item { Spacer(modifier = Modifier.height(12.dp)) }
    }
}

@Composable
private fun AccountsScreen(
    accounts: List<AccountEntity>,
    onAddAccountClick: () -> Unit,
) {
    if (accounts.isEmpty()) {
        EmptyState(
            title = "No accounts added",
            subtitle = "Add your HDFC savings, current, or salary account used for UPI.",
            actionLabel = "Add account",
            onAction = onAddAccountClick,
        )
        return
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item { Spacer(modifier = Modifier.height(6.dp)) }
        items(items = accounts, key = { it.id }) { account ->
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(text = account.nickname, style = MaterialTheme.typography.titleMedium)
                    val digitsText = if (account.lastFourDigits.isNotBlank()) {
                        "•••• ${account.lastFourDigits}"
                    } else {
                        "No digits saved"
                    }
                    Text(
                        text = "${account.bankName} • ${account.accountType.name} • $digitsText",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        item {
            Spacer(modifier = Modifier.height(6.dp))
            Button(
                onClick = onAddAccountClick,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Add another account")
            }
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@Composable
private fun AddAccountDialog(
    onDismiss: () -> Unit,
    onSave: (nickname: String, lastFourDigits: String, type: AccountType) -> Unit,
) {
    var nickname by remember { mutableStateOf("") }
    var lastFour by remember { mutableStateOf("") }
    var selectedType by remember { mutableStateOf(AccountType.SAVINGS) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add HDFC Account") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = nickname,
                    onValueChange = { nickname = it },
                    label = { Text("Nickname (e.g. Primary UPI)") },
                    singleLine = true,
                )
                OutlinedTextField(
                    value = lastFour,
                    onValueChange = { value ->
                        if (value.length <= 4 && value.all(Char::isDigit)) {
                            lastFour = value
                        }
                    },
                    label = { Text("Last 4 digits (optional)") },
                    singleLine = true,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AccountType.entries.forEach { type ->
                        FilterChip(
                            selected = selectedType == type,
                            onClick = { selectedType = type },
                            label = { Text(type.name.lowercase().replaceFirstChar(Char::uppercase)) },
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(nickname, lastFour, selectedType) },
                enabled = nickname.isNotBlank(),
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        },
    )
}

@Composable
private fun SelectAccountDialog(
    title: String,
    accounts: List<AccountEntity>,
    onDismiss: () -> Unit,
    onSelect: (AccountEntity) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                accounts.forEach { account ->
                    OutlinedButton(
                        onClick = { onSelect(account) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        val suffix = if (account.lastFourDigits.isNotBlank()) " (•••• ${account.lastFourDigits})" else ""
                        Text("${account.nickname}$suffix")
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        },
    )
}

@Composable
private fun BadgeLabel(
    text: String,
    highlight: Boolean = false,
) {
    Surface(
        color = if (highlight) {
            MaterialTheme.colorScheme.tertiaryContainer
        } else {
            MaterialTheme.colorScheme.secondaryContainer
        },
        shape = MaterialTheme.shapes.small,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = if (highlight) {
                MaterialTheme.colorScheme.onTertiaryContainer
            } else {
                MaterialTheme.colorScheme.onSecondaryContainer
            },
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun EmptyState(
    title: String,
    subtitle: String,
    actionLabel: String,
    onAction: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(text = title, style = MaterialTheme.typography.titleLarge)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(onClick = onAction) {
                Text(actionLabel)
            }
        }
    }
}

private fun channelDisplayName(channel: PaymentChannel): String = when (channel) {
    PaymentChannel.UPI -> "UPI"
    PaymentChannel.UPI_AUTOPAY -> "UPI AutoPay"
    PaymentChannel.AUTO_DEBIT -> "Auto-Debit"
    PaymentChannel.OTHER -> "Other"
}
