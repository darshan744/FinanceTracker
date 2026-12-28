package com.financetracker.app.ui.screens

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.financetracker.app.data.db.CategoryEntity
import com.financetracker.app.data.db.MerchantEntity
import com.financetracker.app.data.db.TxnEntity
import com.financetracker.app.data.db.TxnSplitEntity
import com.financetracker.app.data.repository.SaveSplitsResult
import com.financetracker.app.ui.components.PillBadge
import com.financetracker.app.ui.components.channelDisplayLabel
import com.financetracker.app.ui.components.formatDateHeading
import com.financetracker.app.ui.theme.FinanceTheme
import com.financetracker.core.model.Direction
import com.financetracker.core.split.SplitDraft
import com.financetracker.core.split.SplitValidator
import com.financetracker.core.util.MoneyFormat

private data class EditableSplitRow(
    val id: Int,
    val categoryId: Long?,
    val amountText: String,
)

private fun paiseToPlainInput(paise: Long): String {
    val rupees = paise / 100L
    val frac = paise % 100L
    return if (frac == 0L) rupees.toString() else "$rupees.${frac.toString().padStart(2, '0')}"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TransactionDetailSheet(
    txn: TxnEntity,
    initialSplits: List<TxnSplitEntity>,
    merchants: List<MerchantEntity>,
    categories: List<CategoryEntity>,
    onDismiss: () -> Unit,
    onSave: (
        merchantId: Long?,
        markMerchantManual: Boolean,
        notes: String,
        splits: List<SplitDraft>,
        onResult: (SaveSplitsResult) -> Unit,
    ) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val semantic = FinanceTheme.semantic

    var selectedMerchantId by remember(txn.id) { mutableStateOf(txn.merchantId) }
    var markManual by remember(txn.id) { mutableStateOf(true) }
    var notes by remember(txn.id) { mutableStateOf(txn.notes) }
    var errorMessage by remember(txn.id) { mutableStateOf<String?>(null) }
    var nextRowId by remember(txn.id) { mutableStateOf(100) }

    val splitRows = remember(txn.id) {
        mutableStateListOf<EditableSplitRow>().apply {
            if (initialSplits.isEmpty()) {
                add(EditableSplitRow(0, null, paiseToPlainInput(txn.amountPaise)))
            } else {
                initialSplits.forEachIndexed { idx, s ->
                    add(EditableSplitRow(idx, s.categoryId, paiseToPlainInput(s.amountPaise)))
                }
            }
        }
    }

    val currentSumPaise = splitRows.sumOf { SplitValidator.parseRupeesToPaise(it.amountText) ?: 0L }
    val remainingPaise = txn.amountPaise - currentSumPaise

    val amountText = MoneyFormat.formatInrPaise(txn.amountPaise)
    val signedAmount = if (txn.direction == Direction.DEBIT) "-$amountText" else "+$amountText"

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
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text(
                        text = formatDateHeading(txn.dateEpochDay),
                        style = MaterialTheme.typography.labelMedium,
                        color = semantic.subtleText,
                    )
                    Text(
                        text = signedAmount,
                        style = MaterialTheme.typography.headlineMedium,
                        color = if (txn.direction == Direction.DEBIT) semantic.debit else semantic.credit,
                    )
                }
                PillBadge(text = channelDisplayLabel(txn.channel))
            }

            // Immutable bank narration card
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "Original bank narration (read-only)",
                        style = MaterialTheme.typography.labelSmall,
                        color = semantic.subtleText,
                    )
                    Text(text = txn.originalNarration, style = MaterialTheme.typography.bodySmall)
                    if (!txn.extractedVpa.isNullOrBlank()) {
                        Text(
                            text = "UPI ID: ${txn.extractedVpa}",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    if (txn.referenceNumber.isNotBlank()) {
                        Text(
                            text = "Ref: ${txn.referenceNumber} • Closing ${MoneyFormat.formatInrPaise(txn.closingBalancePaise)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = semantic.subtleText,
                        )
                    }
                }
            }

            // Merchant picker
            Text("Merchant", style = MaterialTheme.typography.titleSmall)
            if (merchants.isEmpty()) {
                Text(
                    "No merchants yet — assign from Review or add one in the Merchants tab.",
                    style = MaterialTheme.typography.bodySmall,
                    color = semantic.subtleText,
                )
            } else {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = selectedMerchantId == null,
                        onClick = { selectedMerchantId = null },
                        label = { Text("None") },
                    )
                    merchants.forEach { merchant ->
                        FilterChip(
                            selected = selectedMerchantId == merchant.id,
                            onClick = {
                                selectedMerchantId = merchant.id
                                // Auto-fill category when unsplit & unset
                                if (splitRows.size == 1 && splitRows[0].categoryId == null && merchant.defaultCategoryId != null) {
                                    splitRows[0] = splitRows[0].copy(categoryId = merchant.defaultCategoryId)
                                }
                            },
                            label = { Text(merchant.name) },
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Lock manual edit", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "Future merchant rules will never overwrite this row.",
                        style = MaterialTheme.typography.labelSmall,
                        color = semantic.subtleText,
                    )
                }
                Switch(checked = markManual, onCheckedChange = { markManual = it })
            }

            HorizontalDivider()

            // Splits section
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Category & Splits", style = MaterialTheme.typography.titleSmall)
                Text(
                    text = when {
                        remainingPaise == 0L -> "Balanced ✓"
                        remainingPaise > 0L -> "Remaining ${MoneyFormat.formatInrPaise(remainingPaise)}"
                        else -> "Over by ${MoneyFormat.formatInrPaise(-remainingPaise)}"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = if (remainingPaise == 0L) semantic.credit else semantic.debit,
                )
            }

            splitRows.forEachIndexed { index, row ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = semantic.card),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = if (splitRows.size == 1) "Category" else "Split #${index + 1}",
                                style = MaterialTheme.typography.labelMedium,
                                color = semantic.subtleText,
                            )
                            if (splitRows.size > 1) {
                                TextButton(onClick = { splitRows.removeAt(index) }) {
                                    Text("Remove")
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            categories.forEach { cat ->
                                FilterChip(
                                    selected = row.categoryId == cat.id,
                                    onClick = { splitRows[index] = row.copy(categoryId = cat.id) },
                                    label = { Text(cat.name) },
                                )
                            }
                        }

                        if (splitRows.size > 1) {
                            OutlinedTextField(
                                value = row.amountText,
                                onValueChange = { value -> splitRows[index] = row.copy(amountText = value) },
                                label = { Text("Amount (₹)") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }

            OutlinedButton(
                onClick = {
                    val prefill = if (remainingPaise > 0L) paiseToPlainInput(remainingPaise) else ""
                    splitRows.add(EditableSplitRow(nextRowId++, null, prefill))
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Add split")
            }

            OutlinedTextField(
                value = notes,
                onValueChange = { notes = it },
                label = { Text("Notes (optional)") },
                modifier = Modifier.fillMaxWidth(),
            )

            errorMessage?.let { msg ->
                Text(
                    text = msg,
                    style = MaterialTheme.typography.bodySmall,
                    color = semantic.debit,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                TextButton(onClick = onDismiss, modifier = Modifier.weight(1f)) {
                    Text("Cancel")
                }
                Button(
                    onClick = {
                        val drafts = mutableListOf<SplitDraft>()
                        for (row in splitRows) {
                            val paise = SplitValidator.parseRupeesToPaise(row.amountText)
                            if (paise == null) {
                                errorMessage = "Invalid split amount '${row.amountText}'."
                                return@Button
                            }
                            drafts.add(SplitDraft(categoryId = row.categoryId, amountPaise = paise))
                        }
                        onSave(selectedMerchantId, markManual, notes, drafts) { result ->
                            when (result) {
                                is SaveSplitsResult.Saved -> onDismiss()
                                is SaveSplitsResult.Invalid -> errorMessage = result.reason
                            }
                        }
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Save changes")
                }
            }
        }
    }
}
