package com.financetracker.app.ui.screens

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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.financetracker.app.data.db.CategoryEntity
import com.financetracker.app.ui.components.CategoryKindBadge
import com.financetracker.app.ui.components.SectionHeader
import com.financetracker.app.ui.theme.FinanceTheme
import com.financetracker.core.model.CategoryKind

@Composable
fun CategoriesScreen(
    categories: List<CategoryEntity>,
    onBack: () -> Unit,
    onCreateCategory: (name: String, kind: CategoryKind) -> Unit,
    onUpdateCategory: (id: Long, name: String, kind: CategoryKind) -> Unit,
    onDeleteCategory: (oldId: Long, replacementId: Long, oldName: String) -> Unit,
) {
    var showAddDialog by remember { mutableStateOf(false) }
    var editingCategory by remember { mutableStateOf<CategoryEntity?>(null) }
    var deletingCategory by remember { mutableStateOf<CategoryEntity?>(null) }

    val grouped = remember(categories) {
        categories.groupBy { it.kind }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onBack) { Text("← Back") }
                Button(onClick = { showAddDialog = true }) { Text("Add category") }
            }
        }

        CategoryKind.entries.forEach { kind ->
            val kindCategories = grouped[kind].orEmpty()
            if (kindCategories.isNotEmpty()) {
                item(key = "kind_${kind.name}") {
                    SectionHeader(title = "${kind.label} (${kindCategories.size})")
                }
                items(items = kindCategories, key = { it.id }) { category ->
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = FinanceTheme.semantic.card),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(category.name, style = MaterialTheme.typography.titleSmall)
                                CategoryKindBadge(category.kind)
                            }
                            Row {
                                TextButton(onClick = { editingCategory = category }) {
                                    Text("Edit")
                                }
                                if (categories.size > 1) {
                                    TextButton(onClick = { deletingCategory = category }) {
                                        Text("Delete", color = FinanceTheme.semantic.debit)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        item { Spacer(modifier = Modifier.height(16.dp)) }
    }

    if (showAddDialog) {
        CategoryEditorDialog(
            title = "New category",
            initialName = "",
            initialKind = CategoryKind.EXPENSE,
            onDismiss = { showAddDialog = false },
            onSave = { name, kind ->
                onCreateCategory(name, kind)
                showAddDialog = false
            },
        )
    }

    val toEdit = editingCategory
    if (toEdit != null) {
        CategoryEditorDialog(
            title = "Edit category",
            initialName = toEdit.name,
            initialKind = toEdit.kind,
            onDismiss = { editingCategory = null },
            onSave = { name, kind ->
                onUpdateCategory(toEdit.id, name, kind)
                editingCategory = null
            },
        )
    }

    val toDelete = deletingCategory
    if (toDelete != null) {
        val alternatives = categories.filter { it.id != toDelete.id }
        var replacementId by remember(toDelete.id) {
            mutableStateOf(
                alternatives.firstOrNull { it.kind == toDelete.kind }?.id
                    ?: alternatives.firstOrNull()?.id
            )
        }
        AlertDialog(
            onDismissRequest = { deletingCategory = null },
            title = { Text("Delete \"${toDelete.name}\"?") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        "Pick a replacement category for any merchants and transaction splits currently using it.",
                        style = MaterialTheme.typography.bodySmall,
                        color = FinanceTheme.semantic.subtleText,
                    )
                    alternatives.forEach { alt ->
                        val selected = replacementId == alt.id
                        if (selected) {
                            Button(
                                onClick = { replacementId = alt.id },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("${alt.name} (${alt.kind.label})")
                            }
                        } else {
                            OutlinedButton(
                                onClick = { replacementId = alt.id },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("${alt.name} (${alt.kind.label})")
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = replacementId != null,
                    onClick = {
                        replacementId?.let { onDeleteCategory(toDelete.id, it, toDelete.name) }
                        deletingCategory = null
                    },
                ) {
                    Text("Move & Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { deletingCategory = null }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun CategoryEditorDialog(
    title: String,
    initialName: String,
    initialKind: CategoryKind,
    onDismiss: () -> Unit,
    onSave: (String, CategoryKind) -> Unit,
) {
    var name by remember { mutableStateOf(initialName) }
    var kind by remember { mutableStateOf(initialKind) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Category name") },
                    singleLine = true,
                )
                Text("Kind", style = MaterialTheme.typography.labelLarge)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    CategoryKind.entries.forEach { entry ->
                        FilterChip(
                            selected = kind == entry,
                            onClick = { kind = entry },
                            label = { Text(entry.label) },
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(enabled = name.isNotBlank(), onClick = { onSave(name, kind) }) {
                Text("Save")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
