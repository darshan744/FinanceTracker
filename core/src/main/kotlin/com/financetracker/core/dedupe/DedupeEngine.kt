package com.financetracker.core.dedupe

import com.financetracker.core.model.Direction
import com.financetracker.core.model.ParsedTransaction
import java.time.LocalDate

/**
 * Lightweight projection of an already-stored transaction used for duplicate detection.
 *
 * Matching is intentionally scoped to one [accountId] so identical transactions
 * across two different bank accounts are never collapsed together.
 */
data class ExistingTransactionKey(
    val id: Long,
    val accountId: Long,
    val date: LocalDate,
    val amountPaise: Long,
    val direction: Direction,
    val referenceNumber: String,
    val closingBalancePaise: Long,
)

/**
 * Outcome for a single parsed statement row during import planning.
 */
sealed interface DedupeDecision {
    /** Safe to insert as a new transaction. */
    data class NewTransaction(val transaction: ParsedTransaction) : DedupeDecision

    /** Already stored — do not insert again; only link it to the new import batch. */
    data class ExactDuplicate(
        val transaction: ParsedTransaction,
        val existingTransactionId: Long,
    ) : DedupeDecision

    /** Partial or conflicting match — import flagged for manual review. */
    data class AmbiguousMatch(
        val transaction: ParsedTransaction,
        val candidateTransactionIds: List<Long>,
        val reason: String,
    ) : DedupeDecision
}

/**
 * Full duplicate-detection plan for one statement import.
 */
data class ImportPlan(
    val decisions: List<DedupeDecision>,
) {
    val newTransactions: List<DedupeDecision.NewTransaction>
        get() = decisions.filterIsInstance<DedupeDecision.NewTransaction>()

    val exactDuplicates: List<DedupeDecision.ExactDuplicate>
        get() = decisions.filterIsInstance<DedupeDecision.ExactDuplicate>()

    val ambiguousMatches: List<DedupeDecision.AmbiguousMatch>
        get() = decisions.filterIsInstance<DedupeDecision.AmbiguousMatch>()
}

/**
 * Pure Kotlin duplicate detector following the rules in `docs/Design.md`:
 * - Match on account, date, amount, direction, reference number, and closing balance.
 * - Never dedupe on date + amount alone (two ₹20 chai payments on one day are both real).
 * - Send partial or conflicting matches to review instead of guessing.
 */
class DedupeEngine {

    fun planImport(
        accountId: Long,
        incoming: List<ParsedTransaction>,
        existing: List<ExistingTransactionKey>,
    ): ImportPlan {
        val accountExisting = existing.filter { it.accountId == accountId }

        val byStrongKey = accountExisting.groupBy {
            StrongKey(it.date, it.amountPaise, it.direction, it.closingBalancePaise)
        }
        val byReference = accountExisting
            .filter { normalizeRef(it.referenceNumber).isNotEmpty() }
            .groupBy { normalizeRef(it.referenceNumber) }

        val incomingStrongCounts = incoming.groupingBy {
            StrongKey(it.date, it.amountPaise, it.direction, it.closingBalancePaise)
        }.eachCount()

        val consumedExistingIds = mutableSetOf<Long>()
        val decisions = mutableListOf<DedupeDecision>()

        for (txn in incoming) {
            val strongKey = StrongKey(txn.date, txn.amountPaise, txn.direction, txn.closingBalancePaise)
            val incomingRef = normalizeRef(txn.referenceNumber)

            val availableCandidates = byStrongKey[strongKey]
                .orEmpty()
                .filterNot { it.id in consumedExistingIds }

            if (availableCandidates.isNotEmpty()) {
                val decision = resolveStrongCandidates(
                    txn = txn,
                    incomingRef = incomingRef,
                    candidates = availableCandidates,
                    incomingSameKeyCount = incomingStrongCounts[strongKey] ?: 1,
                )
                if (decision is DedupeDecision.ExactDuplicate) {
                    consumedExistingIds.add(decision.existingTransactionId)
                }
                decisions.add(decision)
                continue
            }

            // No exact closing-balance match. Still flag a conflict if the same
            // non-blank reference already exists on this account with matching date/amount/direction.
            val refMatches = if (incomingRef.isNotEmpty()) {
                byReference[incomingRef]
                    .orEmpty()
                    .filter {
                        it.id !in consumedExistingIds &&
                            it.date == txn.date &&
                            it.amountPaise == txn.amountPaise &&
                            it.direction == txn.direction
                    }
            } else {
                emptyList()
            }

            if (refMatches.isNotEmpty()) {
                decisions.add(
                    DedupeDecision.AmbiguousMatch(
                        transaction = txn,
                        candidateTransactionIds = refMatches.map { it.id },
                        reason = "Same reference, date, and amount already exist with a different closing balance.",
                    )
                )
            } else {
                decisions.add(DedupeDecision.NewTransaction(txn))
            }
        }

        return ImportPlan(decisions)
    }

    private fun resolveStrongCandidates(
        txn: ParsedTransaction,
        incomingRef: String,
        candidates: List<ExistingTransactionKey>,
        incomingSameKeyCount: Int,
    ): DedupeDecision {
        if (incomingRef.isNotEmpty()) {
            val exactRefMatches = candidates.filter { normalizeRef(it.referenceNumber) == incomingRef }
            return when (exactRefMatches.size) {
                1 -> DedupeDecision.ExactDuplicate(txn, exactRefMatches.single().id)
                0 -> DedupeDecision.AmbiguousMatch(
                    transaction = txn,
                    candidateTransactionIds = candidates.map { it.id },
                    reason = "Same date, amount, and closing balance exist with a different or missing reference.",
                )
                else -> DedupeDecision.AmbiguousMatch(
                    transaction = txn,
                    candidateTransactionIds = exactRefMatches.map { it.id },
                    reason = "Multiple existing rows match date, amount, closing balance, and reference.",
                )
            }
        }

        // Incoming reference is blank: only treat as an exact duplicate when both sides
        // have a unique blank-reference row with the exact same closing balance.
        val blankRefCandidates = candidates.filter { normalizeRef(it.referenceNumber).isEmpty() }
        return if (
            blankRefCandidates.size == 1 &&
            candidates.size == 1 &&
            incomingSameKeyCount == 1
        ) {
            DedupeDecision.ExactDuplicate(txn, blankRefCandidates.single().id)
        } else {
            DedupeDecision.AmbiguousMatch(
                transaction = txn,
                candidateTransactionIds = candidates.map { it.id },
                reason = "Missing reference number with an existing row at the same date, amount, and closing balance.",
            )
        }
    }

    private fun normalizeRef(raw: String): String = raw.trim().uppercase()

    private data class StrongKey(
        val date: LocalDate,
        val amountPaise: Long,
        val direction: Direction,
        val closingBalancePaise: Long,
    )
}
