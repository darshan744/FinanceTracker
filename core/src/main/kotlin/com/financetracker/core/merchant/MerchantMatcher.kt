package com.financetracker.core.merchant

import com.financetracker.core.model.AliasType
import com.financetracker.core.model.BuiltInMerchant
import com.financetracker.core.model.DefaultSeeds

data class MerchantRef(
    val id: Long,
    val name: String,
    val defaultCategoryId: Long?,
)

data class MerchantAliasRef(
    val merchantId: Long,
    val type: AliasType,
    val value: String,
)

sealed interface MerchantMatchResult {
    /** User explicitly chose this merchant by hand; automatic rules must not overwrite it. */
    data class Manual(val merchantId: Long) : MerchantMatchResult

    /** Exact UPI ID (VPA) alias match. */
    data class VpaAlias(val merchant: MerchantRef, val aliasValue: String) : MerchantMatchResult

    /** Exact cleaned display-name alias match. */
    data class NameAlias(val merchant: MerchantRef, val aliasValue: String) : MerchantMatchResult

    /** Matched a built-in well-known Indian merchant (e.g., Swiggy, DMart, Zerodha). */
    data class BuiltIn(val builtInMerchant: BuiltInMerchant) : MerchantMatchResult

    /** No reliable rule matched — send to the Review queue. */
    data object Unmatched : MerchantMatchResult
}

/**
 * Matches a transaction to a merchant in the exact priority order from `docs/Design.md`:
 * 1. Manual choice
 * 2. Exact UPI ID (VPA) alias
 * 3. Exact cleaned name alias
 * 4. Built-in known merchants
 * 5. Otherwise -> Review queue
 *
 * Fuzzy matches are exposed only as suggestions for the user to confirm.
 */
class MerchantMatcher(
    private val builtInMerchants: List<BuiltInMerchant> = DefaultSeeds.builtInMerchants,
) {
    fun match(
        identity: ExtractedIdentity,
        manualMerchantId: Long?,
        merchants: List<MerchantRef>,
        aliases: List<MerchantAliasRef>,
    ): MerchantMatchResult {
        // 1. Respect manual overrides unconditionally.
        if (manualMerchantId != null) {
            return MerchantMatchResult.Manual(manualMerchantId)
        }

        val merchantsById = merchants.associateBy { it.id }

        // 2. Exact UPI ID (VPA) match.
        val vpa = identity.vpa?.let(UpiIdentityExtractor::normalizeVpa)
        if (!vpa.isNullOrEmpty()) {
            val alias = aliases.firstOrNull {
                it.type == AliasType.VPA &&
                    UpiIdentityExtractor.normalizeVpa(it.value) == vpa &&
                    it.merchantId in merchantsById
            }
            if (alias != null) {
                return MerchantMatchResult.VpaAlias(
                    merchant = merchantsById.getValue(alias.merchantId),
                    aliasValue = vpa,
                )
            }
        }

        // 3. Exact cleaned name match.
        val cleanedName = identity.cleanedName?.let(UpiIdentityExtractor::normalizeName)
        if (!cleanedName.isNullOrEmpty()) {
            val alias = aliases.firstOrNull {
                it.type == AliasType.CLEANED_NAME &&
                    UpiIdentityExtractor.normalizeName(it.value) == cleanedName &&
                    it.merchantId in merchantsById
            }
            if (alias != null) {
                return MerchantMatchResult.NameAlias(
                    merchant = merchantsById.getValue(alias.merchantId),
                    aliasValue = cleanedName,
                )
            }
        }

        // 4. Built-in well-known merchants (match against cleaned name or VPA local part only,
        //    never the bank suffix after '@').
        val vpaLocalPart = vpa?.substringBefore('@').orEmpty()
        val haystackName = cleanedName?.lowercase().orEmpty()
        val builtIn = builtInMerchants.firstOrNull { known ->
            known.tokens.any { token ->
                val lowerToken = token.lowercase()
                (haystackName.isNotEmpty() && containsWholeToken(haystackName, lowerToken)) ||
                    (vpaLocalPart.isNotEmpty() && vpaLocalPart.contains(lowerToken))
            }
        }
        if (builtIn != null) {
            return MerchantMatchResult.BuiltIn(builtIn)
        }

        // 5. No confident match -> Review queue.
        return MerchantMatchResult.Unmatched
    }

    /**
     * Returns up to 3 possible existing merchants to suggest in the Review sheet.
     * Suggestions are NEVER auto-applied.
     */
    fun suggestSimilarMerchants(
        identity: ExtractedIdentity,
        merchants: List<MerchantRef>,
        limit: Int = 3,
    ): List<MerchantRef> {
        val query = identity.cleanedName?.lowercase().orEmpty()
        val vpaLocal = identity.vpa?.substringBefore('@')?.lowercase().orEmpty()
        if (query.length < 3 && vpaLocal.length < 3) return emptyList()

        return merchants
            .filter { merchant ->
                val name = merchant.name.lowercase()
                name.length >= 3 && (
                    (query.length >= 3 && (query.contains(name) || name.contains(query))) ||
                        (vpaLocal.length >= 3 && (vpaLocal.contains(name) || name.contains(vpaLocal)))
                    )
            }
            .take(limit)
    }

    private fun containsWholeToken(text: String, token: String): Boolean {
        val regex = Regex("""(?<![a-z0-9])${Regex.escape(token)}(?![a-z0-9])""")
        return regex.containsMatchIn(text)
    }
}
