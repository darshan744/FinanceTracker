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
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.financetracker.app.R
import com.financetracker.app.data.db.CategoryEntity
import com.financetracker.app.data.db.MerchantEntity
import com.financetracker.app.ui.ReviewGroup
import com.financetracker.app.ui.components.EmptyStateCard
import com.financetracker.app.ui.components.MonogramAvatar
import com.financetracker.app.ui.components.PillBadge
import com.financetracker.app.ui.components.formatShortDate
import com.financetracker.app.ui.theme.FinanceTheme
import com.financetracker.core.model.AliasType
import com.financetracker.core.util.MoneyFormat

@Composable
fun ReviewScreen(
    reviewGroups: List<ReviewGroup>,
    activeMerchants: List<MerchantEntity>,
    categories: List<CategoryEntity>,
    onPreviewRuleCount: suspend (AliasType, String) -> Int,
    onAssignRule: (
        existingMerchantId: Long?,
        newMerchantName: String,
        newBusinessType: String,
        defaultCategoryId: Long?,
        aliasType: AliasType,
        aliasValue: String,
        applyToPast: Boolean,
    ) -> Unit,
) {
    var selectedGroup by remember { mutableStateOf<ReviewGroup?>(null) }

    if (reviewGroups.isEmpty()) {
        EmptyStateCard(
            iconRes = R.drawable.ic_inbox,
            title = "All caught up!",
            subtitle = "Every imported transaction matches a merchant rule. New unknown UPI IDs will appear here grouped for fast review.",
        )
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = FinanceTheme.semantic.reviewContainer),
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text(
                        text = "${reviewGroups.size} group(s) waiting for review",
                        style = MaterialTheme.typography.titleSmall,
                        color = FinanceTheme.semantic.review,
                    )
                    Text(
                        text = "Grouped by exact UPI ID first. Assigning one group teaches future imports automatically.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                    )
                }
            }
        }

        items(items = reviewGroups, key = { it.groupKey }) { group ->
            ReviewGroupCard(
                group = group,
                onClick = { selectedGroup = group },
            )
        }

        item { Spacer(modifier = Modifier.height(16.dp)) }
    }

    val groupToAssign = selectedGroup
    if (groupToAssign != null) {
        AssignReviewGroupSheet(
            group = groupToAssign,
            activeMerchants = activeMerchants,
            categories = categories,
            onPreviewRuleCount = onPreviewRuleCount,
            onDismiss = { selectedGroup = null },
            onSave = { existingId, newName, businessType, catId, aliasType, aliasVal, applyPast ->
                onAssignRule(existingId, newName, businessType, catId, aliasType, aliasVal, applyPast)
                selectedGroup = null
            },
        )
    }
}

@Composable
private fun ReviewGroupCard(
    group: ReviewGroup,
    onClick: () -> Unit,
) {
    val semantic = FinanceTheme.semantic
    val sampleDate = formatShortDate(group.transactions.first().dateEpochDay)
    val countLabel = if (group.transactions.size == 1) "1 txn" else "${group.transactions.size} txns"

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
            MonogramAvatar(
                label = group.displayLabel,
                backgroundColor = semantic.reviewContainer,
                contentColor = semantic.review,
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = group.displayLabel,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = MoneyFormat.formatInrPaise(group.totalAmountPaise),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                    )
                }
                Text(
                    text = group.vpa ?: group.transactions.first().originalNarration,
                    style = MaterialTheme.typography.bodySmall,
                    color = semantic.subtleText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    PillBadge(
                        text = countLabel,
                        backgroundColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                    PillBadge(
                        text = if (group.preferredAliasType == AliasType.VPA) "UPI ID rule" else "Name rule",
                        backgroundColor = MaterialTheme.colorScheme.surfaceVariant,
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    PillBadge(
                        text = sampleDate,
                        backgroundColor = MaterialTheme.colorScheme.surfaceVariant,
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (group.suggestions.isNotEmpty()) {
                    Text(
                        text = "Possible match: ${group.suggestions.joinToString { it.name }}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AssignReviewGroupSheet(
    group: ReviewGroup,
    activeMerchants: List<MerchantEntity>,
    categories: List<CategoryEntity>,
    onPreviewRuleCount: suspend (AliasType, String) -> Int,
    onDismiss: () -> Unit,
    onSave: (
        existingMerchantId: Long?,
        newMerchantName: String,
        newBusinessType: String,
        defaultCategoryId: Long?,
        aliasType: AliasType,
        aliasValue: String,
        applyToPast: Boolean,
    ) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val semantic = FinanceTheme.semantic

    var createNewMode by remember(group.groupKey) {
        mutableStateOf(activeMerchants.isEmpty() || group.suggestions.isEmpty())
    }
    var selectedExistingId by remember(group.groupKey) {
        mutableStateOf(group.suggestions.firstOrNull()?.id ?: activeMerchants.firstOrNull()?.id)
    }
    var newMerchantName by remember(group.groupKey) { mutableStateOf(group.displayLabel) }
    var newBusinessType by remember(group.groupKey) { mutableStateOf("") }
    var selectedCategoryId by remember(group.groupKey) {
        mutableStateOf(
            group.suggestions.firstOrNull()?.defaultCategoryId
                ?: categories.firstOrNull()?.id
        )
    }
    var aliasType by remember(group.groupKey) { mutableStateOf(group.preferredAliasType) }
    var applyToPast by remember(group.groupKey) { mutableStateOf(true) }
    var previewCount by remember(group.groupKey) { mutableIntStateOf(group.transactions.size) }

    val activeAliasValue = when (aliasType) {
        AliasType.VPA -> group.vpa.orEmpty()
        AliasType.CLEANED_NAME -> group.cleanedName.orEmpty()
    }

    LaunchedEffect(aliasType, activeAliasValue) {
        previewCount = onPreviewRuleCount(aliasType, activeAliasValue)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "Assign & Remember",
                style = MaterialTheme.typography.titleLarge,
            )
            Text(
                text = group.transactions.first().originalNarration,
                style = MaterialTheme.typography.bodySmall,
                color = semantic.subtleText,
            )

            // Match key choice (VPA preferred)
            Text("Match rule key", style = MaterialTheme.typography.titleSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!group.vpa.isNullOrBlank()) {
                    FilterChip(
                        selected = aliasType == AliasType.VPA,
                        onClick = { aliasType = AliasType.VPA },
                        label = { Text("UPI ID (Recommended)") },
                    )
                }
                if (!group.cleanedName.isNullOrBlank()) {
                    FilterChip(
                        selected = aliasType == AliasType.CLEANED_NAME,
                        onClick = { aliasType = AliasType.CLEANED_NAME },
                        label = { Text("Cleaned name") },
                    )
                }
            }
            if (activeAliasValue.isNotBlank()) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = activeAliasValue,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(10.dp),
                    )
                }
            }

            // New vs existing merchant
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = createNewMode,
                    onClick = { createNewMode = true },
                    label = { Text("New merchant") },
                )
                if (activeMerchants.isNotEmpty()) {
                    FilterChip(
                        selected = !createNewMode,
                        onClick = { createNewMode = false },
                        label = { Text("Existing merchant") },
                    )
                }
            }

            if (createNewMode) {
                OutlinedTextField(
                    value = newMerchantName,
                    onValueChange = { newMerchantName = it },
                    label = { Text("Merchant name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = newBusinessType,
                    onValueChange = { newBusinessType = it },
                    label = { Text("Business type (e.g. Chai Stall, Loan)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    activeMerchants.forEach { merchant ->
                        FilterChip(
                            selected = selectedExistingId == merchant.id,
                            onClick = {
                                selectedExistingId = merchant.id
                                if (merchant.defaultCategoryId != null) {
                                    selectedCategoryId = merchant.defaultCategoryId
                                }
                            },
                            label = { Text(merchant.name) },
                        )
                    }
                }
            }

            Text("Default category", style = MaterialTheme.typography.titleSmall)
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                categories.forEach { category ->
                    FilterChip(
                        selected = selectedCategoryId == category.id,
                        onClick = { selectedCategoryId = category.id },
                        label = { Text(category.name) },
                    )
                }
            }

            // Preview count before applying to past transactions
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Apply to past transactions",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                        Text(
                            text = "Will update $previewCount unedited transaction(s). Manual edits stay untouched.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f),
                        )
                    }
                    Switch(checked = applyToPast, onCheckedChange = { applyToPast = it })
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                TextButton(onClick = onDismiss, modifier = Modifier.weight(1f)) {
                    Text("Cancel")
                }
                Button(
                    enabled = if (createNewMode) newMerchantName.isNotBlank() else selectedExistingId != null,
                    onClick = {
                        onSave(
                            if (createNewMode) null else selectedExistingId,
                            newMerchantName,
                            newBusinessType,
                            selectedCategoryId,
                            aliasType,
                            activeAliasValue,
                            applyToPast,
                        )
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Save rule")
                }
            }
        }
    }
}
