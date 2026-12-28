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
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.financetracker.app.R
import com.financetracker.app.data.db.CategoryEntity
import com.financetracker.app.data.db.MerchantEntity
import com.financetracker.app.data.db.TxnEntity
import com.financetracker.app.data.db.TxnSplitEntity
import com.financetracker.app.ui.FinanceUiState
import com.financetracker.app.ui.components.EmptyStateCard
import com.financetracker.app.ui.components.MonogramAvatar
import com.financetracker.app.ui.components.PillBadge
import com.financetracker.app.ui.components.SectionHeader
import com.financetracker.app.ui.components.channelDisplayLabel
import com.financetracker.app.ui.components.formatDateHeading
import com.financetracker.app.ui.theme.FinanceTheme
import com.financetracker.core.model.CategoryKind
import com.financetracker.core.model.Direction
import com.financetracker.core.model.PaymentChannel
import com.financetracker.core.util.MoneyFormat

private enum class TxnFilter(val label: String) {
    ALL("All"),
    REVIEW("Needs Review"),
    UPI("UPI"),
    AUTOPAY("AutoPay / EMI"),
    SPLITS("Splits"),
}

@Composable
fun TransactionsScreen(
    uiState: FinanceUiState,
    onTransactionClick: (TxnEntity) -> Unit,
    onImportClick: () -> Unit,
    onAddAccountClick: () -> Unit,
) {
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var activeFilter by rememberSaveable { mutableStateOf(TxnFilter.ALL) }

    if (uiState.transactions.isEmpty()) {
        EmptyStateCard(
            iconRes = R.drawable.ic_receipt,
            title = if (uiState.accounts.isEmpty()) "Add your HDFC account" else "No statements yet",
            subtitle = if (uiState.accounts.isEmpty()) {
                "Set up your bank account used with UPI, then import a delimited statement."
            } else {
                "Tap Import or share a statement file straight from Mail or Files into FinanceTracker."
            },
            actionLabel = if (uiState.accounts.isEmpty()) "Add account" else "Import statement",
            onAction = if (uiState.accounts.isEmpty()) onAddAccountClick else onImportClick,
        )
        return
    }

    val categoriesById = uiState.categoriesById
    val merchantsById = uiState.merchantsById

    val filtered = remember(uiState.transactions, uiState.splitsByTxnId, searchQuery, activeFilter, merchantsById, categoriesById) {
        val q = searchQuery.trim().lowercase()
        uiState.transactions.filter { txn ->
            val splits = uiState.splitsByTxnId[txn.id].orEmpty()
            val matchesFilter = when (activeFilter) {
                TxnFilter.ALL -> true
                TxnFilter.REVIEW -> txn.needsReview
                TxnFilter.UPI -> txn.channel == PaymentChannel.UPI
                TxnFilter.AUTOPAY -> txn.channel == PaymentChannel.UPI_AUTOPAY || txn.channel == PaymentChannel.AUTO_DEBIT
                TxnFilter.SPLITS -> splits.size > 1
            }
            if (!matchesFilter) return@filter false
            if (q.isEmpty()) return@filter true

            val merchantName = txn.merchantId?.let { merchantsById[it]?.name }.orEmpty().lowercase()
            val catNames = splits.mapNotNull { it.categoryId?.let { id -> categoriesById[id]?.name?.lowercase() } }
            txn.originalNarration.lowercase().contains(q) ||
                merchantName.contains(q) ||
                txn.extractedVpa.orEmpty().lowercase().contains(q) ||
                txn.referenceNumber.lowercase().contains(q) ||
                catNames.any { it.contains(q) }
        }
    }

    // Separate spending from investments and transfers per docs/Design.md.
    val summary = remember(uiState.transactions, uiState.splitsByTxnId, categoriesById) {
        var expensePaise = 0L
        var incomePaise = 0L
        for (txn in uiState.transactions) {
            val splits = uiState.splitsByTxnId[txn.id].orEmpty()
            if (splits.isEmpty()) {
                if (txn.direction == Direction.DEBIT) expensePaise += txn.amountPaise
                else incomePaise += txn.amountPaise
            } else {
                for (split in splits) {
                    val kind = split.categoryId?.let { categoriesById[it]?.kind }
                    when (kind) {
                        CategoryKind.INVESTMENT, CategoryKind.TRANSFER -> Unit
                        CategoryKind.INCOME -> incomePaise += split.amountPaise
                        CategoryKind.EXPENSE -> expensePaise += split.amountPaise
                        null -> {
                            if (txn.direction == Direction.DEBIT) expensePaise += split.amountPaise
                            else incomePaise += split.amountPaise
                        }
                    }
                }
            }
        }
        expensePaise to incomePaise
    }

    val groupedByDate = remember(filtered) {
        filtered.groupBy { it.dateEpochDay }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            SummaryBannerCard(
                spentPaise = summary.first,
                receivedPaise = summary.second,
                totalCount = uiState.transactions.size,
                reviewCount = uiState.reviewTxnCount,
            )
        }

        item {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("Search merchant, UPI ID, category…") },
                leadingIcon = {
                    Icon(
                        painter = painterResource(R.drawable.ic_search),
                        contentDescription = null,
                    )
                },
                singleLine = true,
                shape = MaterialTheme.shapes.large,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TxnFilter.entries.forEach { filter ->
                    val label = if (filter == TxnFilter.REVIEW && uiState.reviewTxnCount > 0) {
                        "${filter.label} (${uiState.reviewTxnCount})"
                    } else {
                        filter.label
                    }
                    FilterChip(
                        selected = activeFilter == filter,
                        onClick = { activeFilter = filter },
                        label = { Text(label) },
                    )
                }
            }
        }

        if (filtered.isEmpty()) {
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = FinanceTheme.semantic.card),
                ) {
                    Text(
                        text = "No transactions match your current filter.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = FinanceTheme.semantic.subtleText,
                        modifier = Modifier.padding(20.dp),
                    )
                }
            }
        } else {
            groupedByDate.forEach { (epochDay, dayTxns) ->
                item(key = "header_$epochDay") {
                    SectionHeader(title = formatDateHeading(epochDay))
                }
                items(items = dayTxns, key = { it.id }) { txn ->
                    TransactionRowCard(
                        txn = txn,
                        merchant = txn.merchantId?.let { merchantsById[it] },
                        splits = uiState.splitsByTxnId[txn.id].orEmpty(),
                        categoriesById = categoriesById,
                        onClick = { onTransactionClick(txn) },
                    )
                }
            }
        }

        item { Spacer(modifier = Modifier.height(16.dp)) }
    }
}

@Composable
private fun SummaryBannerCard(
    spentPaise: Long,
    receivedPaise: Long,
    totalCount: Int,
    reviewCount: Int,
) {
    val semantic = FinanceTheme.semantic
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Overview • $totalCount entries",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
                if (reviewCount > 0) {
                    PillBadge(
                        text = "$reviewCount to review",
                        backgroundColor = semantic.reviewContainer,
                        contentColor = semantic.review,
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = semantic.card.copy(alpha = 0.85f),
                    modifier = Modifier.weight(1f),
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            text = "Spent",
                            style = MaterialTheme.typography.labelSmall,
                            color = semantic.subtleText,
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = MoneyFormat.formatInrPaise(spentPaise),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = semantic.debit,
                        )
                    }
                }
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = semantic.card.copy(alpha = 0.85f),
                    modifier = Modifier.weight(1f),
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            text = "Received",
                            style = MaterialTheme.typography.labelSmall,
                            color = semantic.subtleText,
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = MoneyFormat.formatInrPaise(receivedPaise),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = semantic.credit,
                        )
                    }
                }
            }
            Text(
                text = "Excludes investments and own transfers once categorized.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.78f),
            )
        }
    }
}

@Composable
private fun TransactionRowCard(
    txn: TxnEntity,
    merchant: MerchantEntity?,
    splits: List<TxnSplitEntity>,
    categoriesById: Map<Long, CategoryEntity>,
    onClick: () -> Unit,
) {
    val semantic = FinanceTheme.semantic
    val title = merchant?.name
        ?: txn.extractedName
        ?: txn.extractedVpa
        ?: txn.originalNarration

    val vpa = txn.extractedVpa?.takeIf { it.isNotBlank() }
    val subtitle = when {
        merchant != null && vpa != null -> vpa
        vpa != null && title != vpa -> vpa
        else -> txn.originalNarration
    }

    val amountText = MoneyFormat.formatInrPaise(txn.amountPaise)
    val signedAmount = if (txn.direction == Direction.DEBIT) "-$amountText" else "+$amountText"
    val amountColor = if (txn.direction == Direction.DEBIT) semantic.debit else semantic.credit

    val avatarBg = if (txn.direction == Direction.DEBIT) semantic.debitContainer else semantic.creditContainer
    val avatarFg = if (txn.direction == Direction.DEBIT) semantic.debit else semantic.credit

    val categoryText = when {
        splits.size > 1 -> "Split (${splits.size})"
        splits.size == 1 -> splits.first().categoryId?.let { categoriesById[it]?.name } ?: "Uncategorized"
        else -> "Uncategorized"
    }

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
                label = title,
                backgroundColor = avatarBg,
                contentColor = avatarFg,
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = signedAmount,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = amountColor,
                    )
                }
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = semantic.subtleText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        PillBadge(text = categoryText)
                        PillBadge(
                            text = channelDisplayLabel(txn.channel),
                            backgroundColor = MaterialTheme.colorScheme.surfaceVariant,
                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (txn.needsReview) {
                            PillBadge(
                                text = "Review",
                                backgroundColor = semantic.reviewContainer,
                                contentColor = semantic.review,
                            )
                        }
                    }
                }
            }
        }
    }
}
