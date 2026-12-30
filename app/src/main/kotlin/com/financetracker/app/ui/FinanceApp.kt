package com.financetracker.app.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.financetracker.app.R
import com.financetracker.app.data.db.AccountEntity
import com.financetracker.app.data.db.AccountType
import com.financetracker.app.data.db.ImportBatchEntity
import com.financetracker.app.data.db.TxnEntity
import com.financetracker.app.ui.screens.CategoriesScreen
import com.financetracker.app.ui.screens.MerchantsScreen
import com.financetracker.app.ui.screens.MoreScreen
import com.financetracker.app.ui.screens.ReviewScreen
import com.financetracker.app.ui.screens.TransactionDetailSheet
import com.financetracker.app.ui.screens.TransactionsScreen

private enum class AppTab(val label: String, val iconRes: Int) {
    TRANSACTIONS("Transactions", R.drawable.ic_receipt),
    REVIEW("Review", R.drawable.ic_inbox),
    MERCHANTS("Merchants", R.drawable.ic_store),
    MORE("More", R.drawable.ic_tune),
}

private val STATEMENT_MIME_TYPES = arrayOf(
    "text/*",
    "application/vnd.ms-excel",
    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
    "application/octet-stream",
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FinanceApp(viewModel: FinanceViewModel) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }

    var selectedTab by rememberSaveable { mutableStateOf(AppTab.TRANSACTIONS) }
    var showCategories by rememberSaveable { mutableStateOf(false) }

    var showAddAccountDialog by remember { mutableStateOf(false) }
    var pendingPickForAccountId by remember { mutableStateOf<Long?>(null) }
    var showImportAccountPicker by remember { mutableStateOf(false) }
    var pendingUndoBatch by remember { mutableStateOf<ImportBatchEntity?>(null) }
    var editingTxn by remember { mutableStateOf<TxnEntity?>(null) }

    val openDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        val accountId = pendingPickForAccountId
        pendingPickForAccountId = null
        if (uri != null && accountId != null) {
            viewModel.importFromUri(accountId, context.contentResolver, uri)
            selectedTab = AppTab.TRANSACTIONS
            showCategories = false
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
                openDocumentLauncher.launch(STATEMENT_MIME_TYPES)
            }
            else -> showImportAccountPicker = true
        }
    }

    val topBarTitle = if (showCategories) "Categories" else when (selectedTab) {
        AppTab.TRANSACTIONS -> "FinanceTracker"
        AppTab.REVIEW -> "Review Queue"
        AppTab.MERCHANTS -> "Merchants"
        AppTab.MORE -> "More"
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(topBarTitle) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
                actions = {
                    if (!showCategories) {
                        FilledTonalButton(
                            onClick = { startImportFlow() },
                            enabled = !uiState.isBusy,
                            modifier = Modifier.padding(end = 12.dp),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_add),
                                contentDescription = null,
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Import")
                        }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            NavigationBar {
                AppTab.entries.forEach { tab ->
                    val badgeCount = if (tab == AppTab.REVIEW) uiState.reviewGroups.size else 0
                    NavigationBarItem(
                        selected = !showCategories && selectedTab == tab,
                        onClick = {
                            showCategories = false
                            selectedTab = tab
                        },
                        icon = {
                            if (badgeCount > 0) {
                                BadgedBox(
                                    badge = {
                                        Badge { Text(if (badgeCount > 99) "99+" else badgeCount.toString()) }
                                    }
                                ) {
                                    Icon(
                                        painter = painterResource(tab.iconRes),
                                        contentDescription = tab.label,
                                    )
                                }
                            } else {
                                Icon(
                                    painter = painterResource(tab.iconRes),
                                    contentDescription = tab.label,
                                )
                            }
                        },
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

            if (showCategories) {
                CategoriesScreen(
                    categories = uiState.categories,
                    onBack = { showCategories = false },
                    onCreateCategory = viewModel::createCategory,
                    onUpdateCategory = viewModel::updateCategory,
                    onDeleteCategory = viewModel::deleteCategory,
                )
            } else {
                when (selectedTab) {
                    AppTab.TRANSACTIONS -> TransactionsScreen(
                        uiState = uiState,
                        onTransactionClick = { txn -> editingTxn = txn },
                        onImportClick = { startImportFlow() },
                        onAddAccountClick = { showAddAccountDialog = true },
                    )

                    AppTab.REVIEW -> ReviewScreen(
                        reviewGroups = uiState.reviewGroups,
                        activeMerchants = uiState.activeMerchants,
                        categories = uiState.categories,
                        onPreviewRuleCount = viewModel::previewRuleCount,
                        onAssignRule = viewModel::assignReviewGroup,
                    )

                    AppTab.MERCHANTS -> MerchantsScreen(
                        uiState = uiState,
                        onCreateMerchant = viewModel::createMerchant,
                        onUpdateMerchant = viewModel::updateMerchant,
                        onDeleteAlias = viewModel::deleteAlias,
                        onMergeMerchants = viewModel::mergeMerchants,
                        onUnmergeMerchant = viewModel::unmergeMerchant,
                        onOpenCategories = { showCategories = true },
                    )

                    AppTab.MORE -> MoreScreen(
                        uiState = uiState,
                        onImportClick = { startImportFlow() },
                        onAddAccountClick = { showAddAccountDialog = true },
                        onOpenCategories = { showCategories = true },
                        onUndoClick = { batch -> pendingUndoBatch = batch },
                    )
                }
            }
        }
    }

    val txnToEdit = editingTxn
    if (txnToEdit != null) {
        val currentTxn = uiState.transactions.firstOrNull { it.id == txnToEdit.id } ?: txnToEdit
        TransactionDetailSheet(
            txn = currentTxn,
            initialSplits = uiState.splitsByTxnId[currentTxn.id].orEmpty(),
            merchants = uiState.activeMerchants,
            categories = uiState.categories,
            onDismiss = { editingTxn = null },
            onSave = { merchantId, markManual, notes, splits, onResult ->
                viewModel.saveTransactionEdits(
                    txnId = currentTxn.id,
                    merchantId = merchantId,
                    markMerchantManual = markManual,
                    notes = notes,
                    splits = splits,
                    onResult = onResult,
                )
            },
        )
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
                openDocumentLauncher.launch(STATEMENT_MIME_TYPES)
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
                    Button(onClick = { showAddAccountDialog = true }) {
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
                    showCategories = false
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
