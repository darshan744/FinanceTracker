package com.financetracker.core.dedupe

import com.financetracker.core.model.Direction
import com.financetracker.core.model.ParsedTransaction
import com.financetracker.core.model.PaymentChannel
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test
import java.time.LocalDate

class DedupeEngineTest {

    private val engine = DedupeEngine()
    private val accountId = 1L

    private fun txn(
        date: LocalDate = LocalDate.of(2026, 12, 2),
        amountPaise: Long = 2_000L,
        direction: Direction = Direction.DEBIT,
        referenceNumber: String = "REF1",
        closingBalancePaise: Long = 9_998_000L,
        narration: String = "UPI-CHAI STALL-chai@okaxis",
    ) = ParsedTransaction(
        date = date,
        valueDate = date,
        narration = narration,
        referenceNumber = referenceNumber,
        amountPaise = amountPaise,
        direction = direction,
        closingBalancePaise = closingBalancePaise,
        channel = PaymentChannel.UPI,
    )

    private fun existing(
        id: Long,
        accountId: Long = this.accountId,
        date: LocalDate = LocalDate.of(2026, 12, 2),
        amountPaise: Long = 2_000L,
        direction: Direction = Direction.DEBIT,
        referenceNumber: String = "REF1",
        closingBalancePaise: Long = 9_998_000L,
    ) = ExistingTransactionKey(
        id = id,
        accountId = accountId,
        date = date,
        amountPaise = amountPaise,
        direction = direction,
        referenceNumber = referenceNumber,
        closingBalancePaise = closingBalancePaise,
    )

    @Test
    fun `treats all rows as new when account has no existing transactions`() {
        val incoming = listOf(
            txn(referenceNumber = "REF1", closingBalancePaise = 9_998_000L),
            txn(referenceNumber = "REF2", closingBalancePaise = 9_996_000L),
        )

        val plan = engine.planImport(accountId, incoming, emptyList())
        assertEquals(2, plan.newTransactions.size)
        assertEquals(0, plan.exactDuplicates.size)
        assertEquals(0, plan.ambiguousMatches.size)
    }

    @Test
    fun `detects overlapping rows as exact duplicates and imports only new rows`() {
        val stored = listOf(
            existing(id = 10L, referenceNumber = "REF1", closingBalancePaise = 9_998_000L),
            existing(id = 11L, referenceNumber = "REF2", closingBalancePaise = 9_996_000L),
        )
        val incoming = listOf(
            txn(referenceNumber = "ref1", closingBalancePaise = 9_998_000L), // case-insensitive match
            txn(referenceNumber = "REF2", closingBalancePaise = 9_996_000L),
            txn(referenceNumber = "REF3", closingBalancePaise = 9_994_000L), // brand new row
        )

        val plan = engine.planImport(accountId, incoming, stored)
        assertEquals(2, plan.exactDuplicates.size)
        assertEquals(10L, plan.exactDuplicates[0].existingTransactionId)
        assertEquals(11L, plan.exactDuplicates[1].existingTransactionId)
        assertEquals(1, plan.newTransactions.size)
        assertEquals("REF3", plan.newTransactions.single().transaction.referenceNumber)
        assertEquals(0, plan.ambiguousMatches.size)
    }

    @Test
    fun `keeps two identical same-day chai payments when balances and refs differ`() {
        val stored = listOf(
            existing(id = 10L, referenceNumber = "CHAI001", closingBalancePaise = 9_998_000L),
        )
        val incoming = listOf(
            txn(referenceNumber = "CHAI002", closingBalancePaise = 9_996_000L),
        )

        val plan = engine.planImport(accountId, incoming, stored)
        assertEquals(1, plan.newTransactions.size)
        assertEquals(0, plan.exactDuplicates.size)
        assertEquals(0, plan.ambiguousMatches.size)
    }

    @Test
    fun `never deduplicates transactions across different accounts`() {
        val stored = listOf(
            existing(id = 10L, accountId = 2L, referenceNumber = "REF1", closingBalancePaise = 9_998_000L),
        )
        val incoming = listOf(
            txn(referenceNumber = "REF1", closingBalancePaise = 9_998_000L),
        )

        val plan = engine.planImport(accountId = 1L, incoming = incoming, existing = stored)
        assertEquals(1, plan.newTransactions.size)
        assertEquals(0, plan.exactDuplicates.size)
    }

    @Test
    fun `flags ambiguous match when reference differs at same closing balance`() {
        val stored = listOf(
            existing(id = 10L, referenceNumber = "REF1", closingBalancePaise = 9_998_000L),
        )
        val incoming = listOf(
            txn(referenceNumber = "REF_DIFFERENT", closingBalancePaise = 9_998_000L),
        )

        val plan = engine.planImport(accountId, incoming, stored)
        val match = assertInstanceOf(DedupeDecision.AmbiguousMatch::class.java, plan.decisions.single())
        assertEquals(listOf(10L), match.candidateTransactionIds)
    }

    @Test
    fun `flags ambiguous match when one reference is blank at same closing balance`() {
        val stored = listOf(
            existing(id = 10L, referenceNumber = "REF1", closingBalancePaise = 9_998_000L),
        )
        val incoming = listOf(
            txn(referenceNumber = "", closingBalancePaise = 9_998_000L),
        )

        val plan = engine.planImport(accountId, incoming, stored)
        assertEquals(1, plan.ambiguousMatches.size)
        assertEquals(listOf(10L), plan.ambiguousMatches.single().candidateTransactionIds)
    }

    @Test
    fun `deduplicates unique blank-reference row on overlapping statement`() {
        val stored = listOf(
            existing(id = 10L, referenceNumber = "", closingBalancePaise = 9_998_000L),
        )
        val incoming = listOf(
            txn(referenceNumber = "", closingBalancePaise = 9_998_000L),
        )

        val plan = engine.planImport(accountId, incoming, stored)
        assertEquals(1, plan.exactDuplicates.size)
        assertEquals(10L, plan.exactDuplicates.single().existingTransactionId)
    }

    @Test
    fun `flags ambiguous match when same reference exists with different closing balance`() {
        val stored = listOf(
            existing(id = 10L, referenceNumber = "UTR999", closingBalancePaise = 9_998_000L),
        )
        val incoming = listOf(
            txn(referenceNumber = "UTR999", closingBalancePaise = 9_990_000L),
        )

        val plan = engine.planImport(accountId, incoming, stored)
        assertEquals(1, plan.ambiguousMatches.size)
        assertEquals(listOf(10L), plan.ambiguousMatches.single().candidateTransactionIds)
    }

    @Test
    fun `does not consume the same existing transaction twice in one batch`() {
        val stored = listOf(
            existing(id = 10L, referenceNumber = "DUPREF", closingBalancePaise = 9_998_000L),
        )
        val incoming = listOf(
            txn(referenceNumber = "DUPREF", closingBalancePaise = 9_998_000L),
            txn(referenceNumber = "DUPREF", closingBalancePaise = 9_998_000L),
        )

        val plan = engine.planImport(accountId, incoming, stored)
        assertEquals(1, plan.exactDuplicates.size)
        assertEquals(1, plan.newTransactions.size)
    }
}
