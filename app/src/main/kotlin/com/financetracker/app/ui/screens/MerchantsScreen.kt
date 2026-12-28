package com.financetracker.app.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.financetracker.app.R
import com.financetracker.app.data.db.CategoryEntity
import com.financetracker.app.data.db.MerchantAliasEntity
import com.financetracker.app.data.db.MerchantEntity
import com.financetracker.app.ui.FinanceUiState
import com.financetracker.app.ui.components.EmptyStateCard
import com.financetracker.app.ui.components.MonogramAvatar
import com.financetracker.app.ui.components.PillBadge
import com.financetracker.app.ui.components.SectionHeader
import com.financetracker.app.ui.theme.FinanceTheme
import com.financetracker.core.model.AliasType

@Composable
fun MerchantsScreen(
    uiState: FinanceUiState,
    onCreateMerchant: (name: String, businessType: String, categoryId: Long?) -> Unit,
    onUpdateMerchant: (id: Long, name: String, businessType: String, categoryId: Long?, applyToAuto: Boolean) -> Unit,
    onDeleteAlias: (aliasId: Long) -> Unit,
    onMergeMerchants: (sourceId: Long, targetId: Long, sourceName: String, targetName: String) -> Unit,
    onUnmergeMerchant: (mergedId: Long, name: String) -> Unit,
    onOpenCategories: () -> Unit,
) {
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var showAddDialog by remember { mutableStateOf(false) }
    var editingMerchant by remember { mutableStateOf<MerchantEntity?>(null) }
    var mergeSourceMerchant by remember { mutableStateOf<MerchantEntity?>(null) }

    val active = uiState.activeMerchants
    val merged = uiState.mergedMerchants
    val categoriesById = uiState.categoriesById

    val txnCounts = remember(uiState.transactions) {
        uiState.transactions.mapNotNull { it.merchantId }.groupingBy { it }.eachCount()
    }
    val aliasesByMerchant = remember(uiState.aliases) {
        uiState.aliases.groupBy { it.merchantId }
    }

    val filtered = remember(active, searchQuery) {
        val q = searchQuery.trim().lowercase()
        if (q.isEmpty()) active
        else active.filter {
            it.name.lowercase().contains(q) || it.businessType.lowercase().contains(q)
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(
                        onClick = onOpenCategories,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Categories (${uiState.categories.size})")
                    }
                    Button(
                        onClick = { showAddDialog = true },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("New merchant")
                    }
                }
            }

            if (active.isNotEmpty()) {
                item {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = { Text("Search merchants…") },
                        leadingIcon = {
                            Icon(painter = painterResource(R.drawable.ic_search), contentDescription = null)
                        },
                        singleLine = true,
                        shape = MaterialTheme.shapes.large,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            if (active.isEmpty()) {
                item {
                    EmptyStateCard(
                        iconRes = R.drawable.ic_store,
                        title = "No merchants yet",
                        subtitle = "Merchants are created automatically when you assign groups in Review or import known brands like Swiggy or DMart.",
                        actionLabel = "Add merchant",
                        onAction = { showAddDialog = true },
                    )
                }
            } else {
                item { SectionHeader(title = "Active Merchants (${filtered.size})") }
                items(items = filtered, key = { it.id }) { merchant ->
                    val defaultCat = merchant.defaultCategoryId?.let { categoriesById[it]?.name } ?: "Uncategorized"
                    val aliasCount = aliasesByMerchant[merchant.id].orEmpty().size
                    val txnCount = txnCounts[merchant.id] ?: 0
                    MerchantRowCard(
                        merchant = merchant,
                        defaultCategoryName = defaultCat,
                        aliasCount = aliasCount,
                        txnCount = txnCount,
                        onClick = { editingMerchant = merchant },
                        onMergeClick = if (active.size >= 2) {
                            { mergeSourceMerchant = merchant }
                        } else {
                            null
                        },
                    )
                }
            }

            if (merged.isNotEmpty()) {
                item { SectionHeader(title = "Merged Merchants (can unmerge)") }
                items(items = merged, key = { "merged_${it.id}" }) { m ->
                    val targetName = m.mergedIntoMerchantId?.let { uiState.merchantsById[it]?.name } ?: "another"
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(m.name, style = MaterialTheme.typography.titleSmall)
                                Text(
                                    "Merged into $targetName",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = FinanceTheme.semantic.subtleText,
                                )
                            }
                            TextButton(onClick = { onUnmergeMerchant(m.id, m.name) }) {
                                Text("Unmerge")
                            }
                        }
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(16.dp)) }
        }
    }

    if (showAddDialog) {
        AddMerchantDialog(
            categories = uiState.categories,
            onDismiss = { showAddDialog = false },
            onSave = { name, businessType, categoryId ->
                onCreateMerchant(name, businessType, categoryId)
                showAddDialog = false
            },
        )
    }

    val toEdit = editingMerchant
    if (toEdit != null) {
        EditMerchantSheet(
            merchant = toEdit,
            aliases = aliasesByMerchant[toEdit.id].orEmpty(),
            categories = uiState.categories,
            onDismiss = { editingMerchant = null },
            onSave = { name, businessType, categoryId, applyToAuto ->
                onUpdateMerchant(toEdit.id, name, businessType, categoryId, applyToAuto)
                editingMerchant = null
            },
            onDeleteAlias = onDeleteAlias,
        )
    }

    val source = mergeSourceMerchant
    if (source != null) {
        MergeMerchantDialog(
            source = source,
            targets = active.filter { it.id != source.id },
            onDismiss = { mergeSourceMerchant = null },
            onConfirmMerge = { target ->
                onMergeMerchants(source.id, target.id, source.name, target.name)
                mergeSourceMerchant = null
            },
        )
    }
}

@Composable
private fun MerchantRowCard(
    merchant: MerchantEntity,
    defaultCategoryName: String,
    aliasCount: Int,
    txnCount: Int,
    onClick: () -> Unit,
    onMergeClick: (() -> Unit)?,
) {
    val semantic = FinanceTheme.semantic
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = semantic.card),
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MonogramAvatar(label = merchant.name)
            Spacer(modifier = Modifier.width(12.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = merchant.name,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    PillBadge(text = defaultCategoryName)
                    PillBadge(
                        text = "$aliasCount alias${if (aliasCount == 1) "" else "es"}",
                        backgroundColor = MaterialTheme.colorScheme.surfaceVariant,
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    PillBadge(
                        text = "$txnCount txn${if (txnCount == 1) "" else "s"}",
                        backgroundColor = MaterialTheme.colorScheme.surfaceVariant,
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (onMergeClick != null) {
                TextButton(onClick = onMergeClick) {
                    Text("Merge")
                }
            }
        }
    }
}

@Composable
private fun AddMerchantDialog(
    categories: List<CategoryEntity>,
    onDismiss: () -> Unit,
    onSave: (String, String, Long?) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var businessType by remember { mutableStateOf("") }
    var categoryId by remember { mutableStateOf(categories.firstOrNull()?.id) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New merchant") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Name") },
                    singleLine = true,
                )
                OutlinedTextField(
                    value = businessType,
                    onValueChange = { businessType = it },
                    label = { Text("Type (optional)") },
                    singleLine = true,
                )
                Text("Default category", style = MaterialTheme.typography.labelLarge)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    categories.forEach { cat ->
                        FilterChip(
                            selected = categoryId == cat.id,
                            onClick = { categoryId = cat.id },
                            label = { Text(cat.name) },
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(enabled = name.isNotBlank(), onClick = { onSave(name, businessType, categoryId) }) {
                Text("Save")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EditMerchantSheet(
    merchant: MerchantEntity,
    aliases: List<MerchantAliasEntity>,
    categories: List<CategoryEntity>,
    onDismiss: () -> Unit,
    onSave: (String, String, Long?, Boolean) -> Unit,
    onDeleteAlias: (Long) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var name by remember(merchant.id) { mutableStateOf(merchant.name) }
    var businessType by remember(merchant.id) { mutableStateOf(merchant.businessType) }
    var categoryId by remember(merchant.id) { mutableStateOf(merchant.defaultCategoryId) }
    var applyToAuto by remember(merchant.id) { mutableStateOf(true) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Edit merchant", style = MaterialTheme.typography.titleLarge)
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("Merchant name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = businessType,
                onValueChange = { businessType = it },
                label = { Text("Business type") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            Text("Default category", style = MaterialTheme.typography.titleSmall)
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                categories.forEach { cat ->
                    FilterChip(
                        selected = categoryId == cat.id,
                        onClick = { categoryId = cat.id },
                        label = { Text(cat.name) },
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Update unedited past rows", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "Manual overrides are never changed.",
                        style = MaterialTheme.typography.labelSmall,
                        color = FinanceTheme.semantic.subtleText,
                    )
                }
                Switch(checked = applyToAuto, onCheckedChange = { applyToAuto = it })
            }

            Text("Saved UPI IDs & aliases", style = MaterialTheme.typography.titleSmall)
            if (aliases.isEmpty()) {
                Text(
                    "No aliases linked yet.",
                    style = MaterialTheme.typography.bodySmall,
                    color = FinanceTheme.semantic.subtleText,
                )
            } else {
                aliases.forEach { alias ->
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = if (alias.type == AliasType.VPA) "UPI ID" else "Cleaned name",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = FinanceTheme.semantic.subtleText,
                                )
                                Text(alias.value, style = MaterialTheme.typography.bodySmall)
                            }
                            TextButton(onClick = { onDeleteAlias(alias.id) }) {
                                Text("Remove")
                            }
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                TextButton(onClick = onDismiss, modifier = Modifier.weight(1f)) { Text("Cancel") }
                Button(
                    enabled = name.isNotBlank(),
                    onClick = { onSave(name, businessType, categoryId, applyToAuto) },
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Save")
                }
            }
        }
    }
}

@Composable
private fun MergeMerchantDialog(
    source: MerchantEntity,
    targets: List<MerchantEntity>,
    onDismiss: () -> Unit,
    onConfirmMerge: (MerchantEntity) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Merge \"${source.name}\" into…") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "All UPI IDs and transactions will move to the chosen merchant. You can unmerge later.",
                    style = MaterialTheme.typography.bodySmall,
                    color = FinanceTheme.semantic.subtleText,
                )
                targets.forEach { target ->
                    OutlinedButton(
                        onClick = { onConfirmMerge(target) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(target.name)
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
