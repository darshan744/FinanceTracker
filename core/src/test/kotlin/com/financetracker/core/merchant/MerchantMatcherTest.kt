package com.financetracker.core.merchant

import com.financetracker.core.model.AliasType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

class MerchantMatcherTest {

    private val matcher = MerchantMatcher()

    private val merchants = listOf(
        MerchantRef(id = 1L, name = "Chai Point", defaultCategoryId = 10L),
        MerchantRef(id = 2L, name = "Local Bakery", defaultCategoryId = 11L),
    )

    private val aliases = listOf(
        MerchantAliasRef(merchantId = 1L, type = AliasType.VPA, value = "chai@okaxis"),
        MerchantAliasRef(merchantId = 2L, type = AliasType.CLEANED_NAME, value = "CHAI STALL"),
    )

    @Test
    fun `manual override always wins over aliases and built-ins`() {
        val identity = UpiIdentityExtractor.extract("UPI-SWIGGY-chai@okaxis-UTIB0000111-123")
        val result = matcher.match(
            identity = identity,
            manualMerchantId = 99L,
            merchants = merchants,
            aliases = aliases,
        )
        val manual = assertInstanceOf(MerchantMatchResult.Manual::class.java, result)
        assertEquals(99L, manual.merchantId)
    }

    @Test
    fun `prefers exact VPA alias over cleaned name alias`() {
        val identity = ExtractedIdentity(vpa = "chai@okaxis", cleanedName = "CHAI STALL")
        val result = matcher.match(identity, null, merchants, aliases)
        val vpaMatch = assertInstanceOf(MerchantMatchResult.VpaAlias::class.java, result)
        assertEquals(1L, vpaMatch.merchant.id)
    }

    @Test
    fun `falls back to exact cleaned name alias when VPA is unknown`() {
        val identity = ExtractedIdentity(vpa = "newvpa@oksbi", cleanedName = "CHAI STALL")
        val result = matcher.match(identity, null, merchants, aliases)
        val nameMatch = assertInstanceOf(MerchantMatchResult.NameAlias::class.java, result)
        assertEquals(2L, nameMatch.merchant.id)
    }

    @Test
    fun `matches built-in Indian merchants when no custom alias exists`() {
        val identity = UpiIdentityExtractor.extract(
            "UPI-SWIGGY-swiggyorders@icici-ICIC0000111-555555"
        )
        val result = matcher.match(identity, null, merchants, aliases)
        val builtIn = assertInstanceOf(MerchantMatchResult.BuiltIn::class.java, result)
        assertEquals("Swiggy", builtIn.builtInMerchant.canonicalName)
        assertEquals("Food & Dining", builtIn.builtInMerchant.defaultCategoryName)
    }

    @Test
    fun `does not match bank handle suffix or partial word accidentally`() {
        val identity = ExtractedIdentity(vpa = "ramukirana@okaxis", cleanedName = "BHAJIO CORNER")
        val result = matcher.match(identity, null, merchants, aliases)
        assertEquals(MerchantMatchResult.Unmatched, result)
    }

    @Test
    fun `returns fuzzy suggestions without auto-applying`() {
        val identity = ExtractedIdentity(vpa = "chaipoint2@okicici", cleanedName = "CHAI POINT BLR")
        val suggestions = matcher.suggestSimilarMerchants(identity, merchants)
        assertEquals(listOf(1L), suggestions.map { it.id })
    }
}
