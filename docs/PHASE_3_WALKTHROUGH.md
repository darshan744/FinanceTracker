# Phase 3 Walkthrough: Merchants, Categories, Splits, Review Queue & Redesigned UI

Phase 3 implements **Merchants and categories** from [`docs/Design.md`](Design.md) along with a complete Material 3 UI upgrade focused on **clarity, visual polish, and maintainability**.

> **Done-when criteria (Phase 3):** A second month needs far less review because assigning a UPI ID or name once teaches FinanceTracker to recognize future imports automatically.

---

## 1. What Was Added

### Pure Kotlin `:core` Additions (no Android imports)

| File | Purpose |
| --- | --- |
| [`CategoryModels.kt`](../core/src/main/kotlin/com/financetracker/core/model/CategoryModels.kt) | `CategoryKind` (`EXPENSE`, `INCOME`, `INVESTMENT`, `TRANSFER`), `AliasType` (`VPA`, `CLEANED_NAME`), and `DefaultSeeds` (starter categories including **Loan EMI** and **Chai & Snacks**, plus built-in Indian brands like Swiggy, DMart, Zerodha, Jio, Uber, etc.). |
| [`UpiIdentityExtractor.kt`](../core/src/main/kotlin/com/financetracker/core/merchant/UpiIdentityExtractor.kt) | Extracts exact UPI ID (`vpa`) and cleaned display name from HDFC UPI, AutoPay, ACH, and NEFT narrations. Prefers VPA for review grouping and never treats bank handles (`@okaxis`) or payment aggregators (`RAZORPAY`, `PAYTM`) alone as a merchant. |
| [`MerchantMatcher.kt`](../core/src/main/kotlin/com/financetracker/core/merchant/MerchantMatcher.kt) | Strict matching order: **Manual → exact VPA alias → exact cleaned name alias → built-in known merchants → Review queue**. Fuzzy matching is exposed strictly as user-confirmed suggestions. |
| [`SplitValidator.kt`](../core/src/main/kotlin/com/financetracker/core/split/SplitValidator.kt) | Validates that every transaction has 1+ positive splits summing exactly to its integer-paise amount, plus `parseRupeesToPaise()` with zero floating-point math. |
| Tests ([`UpiIdentityExtractorTest.kt`](../core/src/test/kotlin/com/financetracker/core/merchant/UpiIdentityExtractorTest.kt), [`MerchantMatcherTest.kt`](../core/src/test/kotlin/com/financetracker/core/merchant/MerchantMatcherTest.kt), [`SplitValidatorTest.kt`](../core/src/test/kotlin/com/financetracker/core/split/SplitValidatorTest.kt)) | 13 new JUnit 5 tests (bringing `:core` to **44 tests total**). |

### Room Database v2 & Safe Migration (`:app`)

- **Schema upgraded from v1 → v2** via [`FinanceTrackerDatabase.MIGRATION_1_2`](../app/src/main/kotlin/com/financetracker/app/data/db/FinanceTrackerDatabase.kt) (no destructive wipe — Phase 2 data is preserved and automatically backfilled with 1 unsplit `txn_split` row per transaction plus cached UPI identities).
- **New tables & columns** ([`Entities.kt`](../app/src/main/kotlin/com/financetracker/app/data/db/Entities.kt)):
  - `category` (`name`, `kind`, unique index on `(name, kind)`)
  - `merchant` (`name`, `businessType`, `defaultCategoryId`, `mergedIntoMerchantId` for **Unmerge**)
  - `merchant_alias` (`merchantId`, `type`, `value`, `previousMerchantId` for **Unmerge**, unique index on `(type, value)`)
  - `txn_split` (1+ splits per transaction so analytics always has one query path)
  - `txn` adds `merchantId`, `isMerchantManual`, `extractedVpa`, `extractedName`, and `notes`.
- **Upgraded repository** ([`FinanceRepository.kt`](../app/src/main/kotlin/com/financetracker/app/data/repository/FinanceRepository.kt)):
  - Auto-seeds starter categories & backfills v1 UPI IDs on first launch.
  - Auto-matches incoming imports using `UpiIdentityExtractor` + `MerchantMatcher` (and caches built-in brands' VPAs automatically).
  - `countPastAutoMatchesForRule()` previews **how many unedited past transactions** will change before saving a rule — manual overrides are never overwritten.
  - Atomic **Merge** & **Unmerge** merchants.
  - Atomic **Delete category with mandatory replacement**.
  - Exact integer-paise split validation inside `saveTransactionEdits()`.

### Attractive, Maintainable Material 3 UI (`:app`)

The UI is now split cleanly into **theme → reusable components → focused screens**, with custom 24×24 vector icons (zero extra icon-library bloat) and both tuned **Light** and **Dark** emerald fintech palettes:

```text
app/src/main/kotlin/com/financetracker/app/ui/
  theme/
    Color.kt                Light & dark emerald palette + semantic debit/credit/review/investment/transfer colors
    Type.kt                 Clean typography hierarchy
    Theme.kt                Material 3 theme + FinanceTheme.semantic tokens
  components/
    CommonComponents.kt     MonogramAvatar, PillBadge, CategoryKindBadge, SectionHeader, EmptyStateCard
  screens/
    TransactionsScreen.kt   Overview banner (Spent vs Received excluding investments/transfers), search, filter chips, grouped-by-date cards
    TransactionDetailSheet.kt Read-only bank narration, merchant picker, manual-edit lock switch, live balanced split editor, notes
    ReviewScreen.kt         Grouped by exact UPI ID (with live nav badge count), fuzzy suggestions, rule-preview switch before applying to past rows
    MerchantsScreen.kt      Searchable active merchants, alias manager, edit sheet, Merge dialog, Merged section with Unmerge
    CategoriesScreen.kt     Grouped by Expense / Income / Investment / Transfer, Add/Edit, Delete with mandatory replacement picker
    MoreScreen.kt           Offline & SQLCipher privacy card, HDFC accounts, Import history with one-tap Undo
  FinanceViewModel.kt       Combined StateFlow driving all screens cleanly
  FinanceApp.kt             4-tab NavigationBar shell + modal dialogs
```

---

## 2. Commit in Small Steps & Push

```powershell
git add core/src/main/kotlin/com/financetracker/core/model/CategoryModels.kt core/src/main/kotlin/com/financetracker/core/merchant/ core/src/main/kotlin/com/financetracker/core/split/
git commit -m "feat(core): add UPI extractor, merchant matcher, category seeds, and split validator"

git add core/src/test/kotlin/com/financetracker/core/merchant/ core/src/test/kotlin/com/financetracker/core/split/
git commit -m "test(core): add unit tests for UPI extraction, merchant matching, and splits"

git add app/src/main/kotlin/com/financetracker/app/data/db/ app/src/main/kotlin/com/financetracker/app/data/repository/
git commit -m "feat(app): upgrade Room DB to v2 with migration and merchant/category repository"

git add app/src/main/res/drawable/ app/src/main/kotlin/com/financetracker/app/ui/theme/ app/src/main/kotlin/com/financetracker/app/ui/components/
git commit -m "feat(ui): add fintech Material 3 theme, vector icons, and reusable components"

git add app/src/main/kotlin/com/financetracker/app/ui/screens/ app/src/main/kotlin/com/financetracker/app/ui/FinanceViewModel.kt app/src/main/kotlin/com/financetracker/app/ui/FinanceApp.kt
git commit -m "feat(ui): build Transactions, Review, Merchants, Categories, and More screens"

git add docs/PHASE_3_WALKTHROUGH.md
git commit -m "docs: add Phase 3 walkthrough and commit guide"

git push origin main
```

---

## 3. What to Test on Your Phone

1. Install the updated `app-debug.apk` from **Actions → CI → Artifacts** right **over** your Phase 2 APK to confirm `MIGRATION_1_2` keeps all existing accounts and transactions intact!
2. Open the **Review** tab (notice the live badge count). Tap a group (e.g. `CHAI STALL`), confirm it defaults to **UPI ID (Recommended)**, check the **"Will update X unedited transaction(s)"** preview, assign a merchant + category (**Chai & Snacks**), and watch both ₹20 chai rows update immediately!
3. Tap a transaction in **Transactions** → **Add split** → verify the live **Remaining ₹** indicator prevents saving until splits sum exactly to the transaction amount.
4. Go to **Merchants** → **Merge** two merchants, then verify **Unmerge** restores the original merchant and aliases cleanly.
5. Go to **More → Categories** → try deleting a category and verify it requires choosing a replacement category.
6. Switch your phone to **Dark Mode** and confirm the tuned deep-pine palette looks crisp.

> **Ready for Phase 4?** Next up is the **Dashboard** — monthly income, spending, net cash flow (kept separate from balance), category & merchant breakdowns, trends, and first-N-days month-over-month comparison!
