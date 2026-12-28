# Phase 2 Walkthrough: Encrypted Storage, Import, Dedupe & Undo

Phase 2 implements the **Storage and import** milestone from [`docs/Design.md`](Design.md) — still tailored strictly to **UPI transfers + occasional automatic loan payments** (no cash accounts, no credit cards, no categories/merchants/budgets yet; those start in Phase 3).

> **Done-when criteria (Phase 2):** Importing overlapping files twice adds nothing, and undoing one import removes only rows no other import contains.

---

## 1. What Was Added

### Build & Dependencies
- **Version catalog & Gradle** ([`gradle/libs.versions.toml`](../gradle/libs.versions.toml), [`build.gradle.kts`](../build.gradle.kts), [`app/build.gradle.kts`](../app/build.gradle.kts)):
  - **KSP `2.1.20-1.0.32`** — fast Kotlin annotation processor for Room (replaces older `kapt`).
  - **Room `2.7.0`** (`room-runtime`, `room-ktx`, `room-compiler`) with `exportSchema = true` writing schema snapshots to `app/schemas/`.
  - **SQLCipher for Android `4.8.0`** (`net.zetetic:sqlcipher-android`) + `androidx.sqlite:sqlite:2.5.0`.
  - **Lifecycle Compose `2.8.7`** (`lifecycle-runtime-compose`, `lifecycle-viewmodel-compose`) for `ViewModel` + `collectAsStateWithLifecycle()`.

### Pure Kotlin `:core` Additions (no Android imports)

| File | Purpose | Kotlin concepts to notice |
| --- | --- | --- |
| [`DedupeEngine.kt`](../core/src/main/kotlin/com/financetracker/core/dedupe/DedupeEngine.kt) | Classifies each parsed row as `NewTransaction`, `ExactDuplicate`, or `AmbiguousMatch` using account, date, amount, direction, reference, and closing balance. | `sealed interface`, `groupBy`, `groupingBy().eachCount()`, `filterIsInstance<T>()`, `orEmpty()`. |
| [`Sha256.kt`](../core/src/main/kotlin/com/financetracker/core/util/Sha256.kt) | Fingerprints statement file bytes with SHA-256 to catch exact re-imports. | `object` singleton, function overloading, bit ops (`ushr`, `and`). |
| [`MoneyFormat.kt`](../core/src/main/kotlin/com/financetracker/core/util/MoneyFormat.kt) | Formats integer paise into Indian-grouped rupees (`10000000L` → `"₹1,00,000.00"`) with zero floating-point math. | `takeLast`, `dropLast`, `chunked(2)`, `padStart`. |
| [`DedupeEngineTest.kt`](../core/src/test/kotlin/com/financetracker/core/dedupe/DedupeEngineTest.kt) | 9 JUnit 5 tests covering overlapping files, identical same-day ₹20 chai payments, cross-account isolation, conflicting refs, blank refs, and preventing double-consumption within one batch. | Default parameter helper functions (`txn(...)`, `existing(...)`). |
| [`CoreUtilsTest.kt`](../core/src/test/kotlin/com/financetracker/core/util/CoreUtilsTest.kt) | Verifies SHA-256 digest output and Indian paise formatting (including negative values and sub-rupee paise). | Clean unit tests on pure JVM helpers. |

### Encrypted Database & Security (`:app`)

| File | Purpose |
| --- | --- |
| [`DatabaseKeyManager.kt`](../app/src/main/kotlin/com/financetracker/app/data/security/DatabaseKeyManager.kt) | Generates a random 32-byte key once via `SecureRandom`, encrypts it with an **Android Keystore** AES-256-GCM master key, and stores only the IV + ciphertext in private `SharedPreferences` (with Android auto-backup disabled). |
| [`Entities.kt`](../app/src/main/kotlin/com/financetracker/app/data/db/Entities.kt) | Defines `account` (`SAVINGS`, `CURRENT`, `SALARY` only), `import_batch`, `txn` (immutable `originalNarration`), and the `txn_import_batch` join table with `ON DELETE CASCADE` and indexes on every foreign key. |
| [`Converters.kt`](../app/src/main/kotlin/com/financetracker/app/data/db/Converters.kt) | Room `@TypeConverter`s mapping Kotlin enums (`Direction`, `PaymentChannel`, `AccountType`, `ImportBatchStatus`) to SQLite `TEXT`. |
| [`Daos.kt`](../app/src/main/kotlin/com/financetracker/app/data/db/Daos.kt) | Reactive `Flow` queries for UI, lightweight `TxnKeyRow` projection for dedupe, and atomic SQL queries for orphan-only batch undo. |
| [`FinanceTrackerDatabase.kt`](../app/src/main/kotlin/com/financetracker/app/data/db/FinanceTrackerDatabase.kt) | Room singleton calling `System.loadLibrary("sqlcipher")` and `.openHelperFactory(SupportOpenHelperFactory(keyBytes))`. |

### Import, Dedupe, Undo & UI (`:app`)

| File | Purpose |
| --- | --- |
| [`FinanceRepository.kt`](../app/src/main/kotlin/com/financetracker/app/data/repository/FinanceRepository.kt) | Runs SHA-256 check → `HdfcDelimitedParser` → `DedupeEngine` inside a single `database.withTransaction { ... }`. Exact duplicates only add a join row; ambiguous matches import with `needsReview = true`. Undo removes only rows not shared with another batch and marks the batch `UNDONE` (allowing re-import later). Never logs file contents or narrations. |
| [`StatementFileReader.kt`](../app/src/main/kotlin/com/financetracker/app/data/importing/StatementFileReader.kt) | Safely reads a picked or shared `Uri` via `ContentResolver` (10 MB limit, zero broad storage permissions). |
| [`FinanceViewModel.kt`](../app/src/main/kotlin/com/financetracker/app/ui/FinanceViewModel.kt) | Exposes one combined `StateFlow<FinanceUiState>` for Compose, validates new accounts, runs imports/undos on `viewModelScope`, and displays snackbar summaries. |
| [`FinanceApp.kt`](../app/src/main/kotlin/com/financetracker/app/ui/FinanceApp.kt) | Material 3 UI with 3 tabs (**Transactions**, **Imports**, **Accounts**), SAF file picker (`OpenDocument`), account picker for imports/shares, undo confirmation dialog, channel badges (`UPI`, `UPI AutoPay`, `Auto-Debit`, `Other`), and `Review` badge for ambiguous matches. |
| [`MainActivity.kt`](../app/src/main/kotlin/com/financetracker/app/MainActivity.kt) | Connects `FinanceTrackerDatabase` → `FinanceRepository` → `FinanceViewModel` and handles `ACTION_SEND` share intents (`onCreate` + `onNewIntent`) using `IntentCompat.getParcelableExtra`. |
| [`AndroidManifest.xml`](../app/src/main/AndroidManifest.xml) | Adds share-target `<intent-filter>` (`text/plain`, `text/csv`, `text/comma-separated-values`, `application/octet-stream`) and `launchMode="singleTop"`. **Still zero `INTERNET` permission and auto-backup disabled.** |

---

## 2. How Overlapping Imports & Undo Work

1. **Batch A** imports `dec_1_to_15.txt` containing rows `[T1, T2]`.
   - Inserts `T1`, `T2` and join rows `(T1, A)`, `(T2, A)`.
2. **Batch B** imports `dec_10_to_25.txt` containing rows `[T2, T3]` (overlapping!).
   - `T2` matches on account, date, amount, direction, reference, and closing balance → **not inserted again**. Only join row `(T2, B)` is added.
   - `T3` is new → inserted as `T3` with join row `(T3, B)`.
   - Batch B reports: **`1 new • 1 duplicate • 0 review`**.
3. **Re-importing `dec_10_to_25.txt` again:**
   - Caught immediately by SHA-256 `fileHash` among `COMPLETED` batches → returns `"already imported"`, zero changes.
4. **Undo Batch B:**
   - Deletes `T3` (referenced only by Batch B).
   - Keeps `T2` (still referenced by Batch A!).
   - Deletes join row `(T2, B)` and marks Batch B `UNDONE`.
   - Transaction list cleanly shows `[T1, T2]`.

---

## 3. Commit in Small Steps & Push

```powershell
git add gradle/libs.versions.toml build.gradle.kts app/build.gradle.kts
git commit -m "build: add KSP, Room, SQLCipher, and Lifecycle dependencies"

git add core/src/main/kotlin/com/financetracker/core/dedupe/ core/src/main/kotlin/com/financetracker/core/util/
git commit -m "feat(core): add dedupe engine, SHA-256, and INR paise formatter"

git add core/src/test/kotlin/com/financetracker/core/dedupe/ core/src/test/kotlin/com/financetracker/core/util/
git commit -m "test(core): add unit tests for dedupe engine and core helpers"

git add app/src/main/kotlin/com/financetracker/app/data/security/ app/src/main/kotlin/com/financetracker/app/data/db/
git commit -m "feat(app): add Keystore key manager and encrypted Room SQLCipher DB"

git add app/src/main/kotlin/com/financetracker/app/data/repository/ app/src/main/kotlin/com/financetracker/app/data/importing/
git commit -m "feat(app): implement statement import, dedupe, and undo repository"

git add app/src/main/kotlin/com/financetracker/app/ui/FinanceViewModel.kt app/src/main/kotlin/com/financetracker/app/ui/FinanceApp.kt app/src/main/kotlin/com/financetracker/app/MainActivity.kt app/src/main/AndroidManifest.xml
git commit -m "feat(app): add Transactions, Imports, Accounts UI and share target"

git add docs/PHASE_2_WALKTHROUGH.md
git commit -m "docs: add Phase 2 walkthrough and commit guide"

git push origin main
```

---

## 4. What to Test After CI Passes

1. Download `app-debug-apk` from **Actions → CI → Artifacts**, unzip, and install `app-debug.apk`.
2. **Accounts tab:** Add your HDFC account (e.g. `Primary UPI`, last 4 digits, `Savings`).
3. **Import a made-up sample** (for example, copy `hdfc_sample_comma.txt` to your phone or share it from Files into FinanceTracker).
4. **Re-import the exact same file:** confirm you get `"already imported"` and no extra rows appear.
5. **Import an overlapping edited copy** (same rows + 1 new row): confirm the summary reports duplicates skipped and only the new row added.
6. **Imports tab → Undo** the overlapping batch: confirm the new row disappears while the shared rows stay intact!
7. **Bad file check:** import `hdfc_sample_bad_balance.txt` and confirm it's rejected with the exact mismatch line number and nothing is saved.

> **Ready for Phase 3?** Once Phase 2 builds cleanly and handles your real HDFC export format, Phase 3 adds **merchants (UPI VPA matching), categories (`expense` / `income` / `investment` / `transfer`), splits, and the review queue**.
