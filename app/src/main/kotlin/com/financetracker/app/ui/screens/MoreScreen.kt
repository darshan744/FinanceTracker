package com.financetracker.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.financetracker.app.R
import com.financetracker.app.data.db.ImportBatchEntity
import com.financetracker.app.data.db.ImportBatchStatus
import com.financetracker.app.ui.FinanceUiState
import com.financetracker.app.ui.components.PillBadge
import com.financetracker.app.ui.components.SectionHeader
import com.financetracker.app.ui.components.formatShortDate
import com.financetracker.app.ui.theme.FinanceTheme

@Composable
fun MoreScreen(
    uiState: FinanceUiState,
    onImportClick: () -> Unit,
    onAddAccountClick: () -> Unit,
    onOpenCategories: () -> Unit,
    onUndoClick: (ImportBatchEntity) -> Unit,
) {
    val semantic = FinanceTheme.semantic
    val accountNames = remember(uiState.accounts) {
        uiState.accounts.associate { it.id to it.nickname }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
            ) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_shield),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(28.dp),
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Text(
                            text = "Private & Fully Offline",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                        Text(
                            text = "SQLCipher encrypted • Keystore protected • No internet permission • Auto-backup off",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f),
                        )
                    }
                }
            }
        }

        // Quick management actions
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Button(onClick = onImportClick, modifier = Modifier.weight(1f)) {
                    Text("Import file")
                }
                OutlinedButton(onClick = onOpenCategories, modifier = Modifier.weight(1f)) {
                    Text("Categories")
                }
            }
        }

        // Accounts section
        item {
            SectionHeader(
                title = "Bank Accounts (UPI)",
                actionLabel = "+ Add",
                onActionClick = onAddAccountClick,
            )
        }
        if (uiState.accounts.isEmpty()) {
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = semantic.card),
                ) {
                    Text(
                        text = "No HDFC accounts added yet.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = semantic.subtleText,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
        } else {
            items(items = uiState.accounts, key = { "acc_${it.id}" }) { account ->
                val digits = if (account.lastFourDigits.isNotBlank()) "•••• ${account.lastFourDigits}" else "No digits"
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = semantic.card),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(account.nickname, style = MaterialTheme.typography.titleSmall)
                            Text(
                                "${account.bankName} • ${account.accountType.name} • $digits",
                                style = MaterialTheme.typography.bodySmall,
                                color = semantic.subtleText,
                            )
                        }
                        PillBadge(text = "UPI")
                    }
                }
            }
        }

        // Import history section
        item { SectionHeader(title = "Import History (${uiState.batches.size})") }
        if (uiState.batches.isEmpty()) {
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = semantic.card),
                ) {
                    Text(
                        text = "Statements you import appear here with counts and one-tap undo.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = semantic.subtleText,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
        } else {
            items(items = uiState.batches, key = { "batch_${it.id}" }) { batch ->
                val accountName = accountNames[batch.accountId].orEmpty()
                val start = formatShortDate(batch.periodStartEpochDay)
                val end = formatShortDate(batch.periodEndEpochDay)
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = semantic.card),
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
                                text = batch.fileName,
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            PillBadge(
                                text = if (batch.status == ImportBatchStatus.COMPLETED) "Active" else "Undone",
                                backgroundColor = if (batch.status == ImportBatchStatus.COMPLETED) {
                                    MaterialTheme.colorScheme.primaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant
                                },
                                contentColor = if (batch.status == ImportBatchStatus.COMPLETED) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        }
                        Text(
                            text = "$accountName • $start – $end",
                            style = MaterialTheme.typography.bodySmall,
                            color = semantic.subtleText,
                        )
                        Text(
                            text = "${batch.newCount} new • ${batch.duplicateCount} duplicate • ${batch.ambiguousCount} conflict",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        if (batch.status == ImportBatchStatus.COMPLETED) {
                            OutlinedButton(onClick = { onUndoClick(batch) }) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_undo),
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Undo import")
                            }
                        }
                    }
                }
            }
        }

        item { Spacer(modifier = Modifier.height(16.dp)) }
    }
}
