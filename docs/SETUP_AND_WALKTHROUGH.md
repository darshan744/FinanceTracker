# FinanceTracker: Setup Summary, Kotlin Walkthrough & GitHub CI/CD Guide

This document summarizes everything set up in Phase 0/1, explains every file to help you learn Kotlin, and walks you through configuring and using **GitHub Actions CI/CD** in the GitHub UI (since you don't have JDK, Kotlin, or Android CLI installed locally).

---

## 1. Summary of Changes

Aligned with [`docs/Design.md`](Design.md) and tailored to your workflow:

- **UPI + automatic loan payments only:** Cash accounts and credit cards are intentionally skipped. The parser classifies each row into one of four channels: `UPI`, `UPI_AUTOPAY`, `AUTO_DEBIT` (for bank ACH/NACH/ECS/SI loan EMIs), or `OTHER`.
- **Two-module Gradle setup:**
  - `:core` — pure Kotlin JVM module with **zero Android imports**. Contains the statement models, `StatementParser` interface, `HdfcDelimitedParser`, made-up sample fixtures, and JUnit 5 tests.
  - `:app` — minimal offline Jetpack Compose shell (`compileSdk = 35`, `minSdk = 26` for native `java.time.LocalDate`), linking directly against `:core`. **No `INTERNET` permission** and **Android auto-backup disabled**.
- **Privacy protection:** `.gitignore` blocks real bank statements, PDFs, spreadsheets, databases, APKs, and signing keys, while allowing our made-up fixtures under `core/src/test/resources/`.
- **Strict validation:** Files with invalid dates, malformed amounts, unclosed quotes, both debit & credit populated, or closing balances that don't reconcile are **rejected completely** rather than partially imported.
- **No local compiler needed:** GitHub Actions runs **Gradle 8.11.1 + Temurin JDK 17** in the cloud to execute all JUnit 5 tests, run Android Lint, compile the debug APK, and publish tagged GitHub Releases.

> **Why is there no `gradlew` / `gradle-wrapper.jar` yet?**  
> Because Java and Gradle aren't installed locally, we can't generate the binary `gradle-wrapper.jar`. Both GitHub Actions workflows use `gradle/actions/setup-gradle@v4` with `gradle-version: '8.11.1'` so CI works immediately. Once you install Android Studio or Gradle later, run `gradle wrapper --gradle-version 8.11.1` once and commit the generated wrapper files.

---

## 2. File-by-File Explanation (Kotlin Learning Guide)

### Privacy & Project Configuration

| File | Purpose | What to notice |
| --- | --- | --- |
| [`.gitignore`](../.gitignore) | Blocks real statements, PDFs, CSVs, DBs, signing keys, and build outputs | Ignores `*.txt` everywhere, then un-ignores `!core/src/test/resources/**/*.txt` for made-up fixtures. Common HDFC download names (`*AcctStatement*.*`, `*Delimit*.txt`, etc.) are scoped to data extensions and source files (`!*.kt`, `!*.kts`, etc.) are never ignored. |
| [`settings.gradle.kts`](../settings.gradle.kts) | Declares project name and modules | `.kts` means **Kotlin Script** (Gradle's typed Kotlin DSL). `include(":core")` and `include(":app")` register both modules. |
| [`build.gradle.kts`](../build.gradle.kts) | Root build file | Declares plugins once with `apply false` so `:core` and `:app` opt in using identical versions. |
| [`gradle.properties`](../gradle.properties) | Gradle JVM & Android flags | Enables AndroidX, parallel builds, caching, official Kotlin code style, and non-transitive `R` classes. |
| [`gradle/libs.versions.toml`](../gradle/libs.versions.toml) | **Version Catalog** | Central place for dependency and plugin versions: AGP `8.9.1`, Kotlin `2.1.20`, Compose BOM `2025.04.00`, JUnit BOM `5.11.4`. |

### Pure Kotlin `:core` Module

#### [`core/build.gradle.kts`](../core/build.gradle.kts)
- Applies only `kotlin.jvm` (no Android plugin).
- Targets JVM 17 so it matches `:app`.
- Uses `junit-bom` + `junit-jupiter` + `junit-platform-launcher` with `useJUnitPlatform()` for JUnit 5.

#### [`StatementModels.kt`](../core/src/main/kotlin/com/financetracker/core/model/StatementModels.kt)
Defines all domain types returned by any bank parser:
- **`enum class Direction` (`DEBIT`, `CREDIT`)**: Fixed set of constants, safer than raw strings like `"debit"`.
- **`enum class PaymentChannel` (`UPI`, `UPI_AUTOPAY`, `AUTO_DEBIT`, `OTHER`)**: Reflects your UPI + loan AutoPay workflow (no cash or credit card types).
- **`data class ParsedTransaction`**: Immutable row using `val` (read-only property). Money is stored as `Long` integer **paise** (₹12.50 = `1250L`) to avoid floating-point rounding bugs. `data class` auto-generates `equals`, `hashCode`, `toString`, and `copy`.
- **`init { require(amountPaise > 0L) { ... } }`**: Constructor validation guard. Throws `IllegalArgumentException` if anyone tries to construct a zero/negative transaction.
- **`sealed interface StatementParseResult`**: One of Kotlin's best features. Restricts all possible outcomes to three types:
  1. `Success(statement)`
  2. `BalanceMismatchFailure(mismatches, parsedRowCount)`
  3. `ParseFailure(reason, issues)`
  Because it is `sealed`, any `when (result)` expression is **compiler-checked** to handle every case.

#### [`StatementParser.kt`](../core/src/main/kotlin/com/financetracker/core/parser/StatementParser.kt)
Small interface matching `docs/Design.md`:
- `bankName`, `formatName` (read-only properties)
- `canParse(content: String): Boolean`
- `parse(content: String): StatementParseResult`

Adding HDFC PDF or another bank later means writing a new class implementing `StatementParser` without touching existing parsers.

#### [`HdfcDelimitedParser.kt`](../core/src/main/kotlin/com/financetracker/core/parser/hdfc/HdfcDelimitedParser.kt)
Implements `StatementParser` for HDFC comma- and tab-delimited text exports:
- **Header detection (`findHeader`, `matchHeaderColumns`):** Scans past metadata lines and maps columns by normalized name rather than brittle hardcoded indexes. Supports both common HDFC layouts:
  - `Date, Narration, Value Dat, Debit Amount, Credit Amount, Chq/Ref Number, Closing Balance`
  - `Date, Narration, Chq./Ref.No., Value Dt, Withdrawal Amt., Deposit Amt., Closing Balance`
- **Quote-aware CSV/TSV splitting (`splitDelimitedLine`):** Handles quoted amounts like `"1,250.00"` and escaped double quotes `""`, and rejects unclosed quotes.
- **Unquoted commas in narrations (`alignFields`):** If a comma-delimited row has extra fields, merges only the excess middle tokens back into `narration` with `","` so the trailing date/amount/balance columns stay aligned.
- **Wrapped lines & repeated headers:** Joins continuation lines onto the previous row's narration (with a single space) and skips repeated header rows from concatenated multi-page exports.
- **Money & date parsing (`parseAmountToPaise`, `parseDate`):**
  - Parses rupees & paise strictly into `Long` with overflow protection (no `Double`/`Float`).
  - Handles Indian grouping (`"1,00,000.50"`) and international grouping (`"100,000.50"`).
  - Uses `LocalDate.of(year, month, day)` inside `try/catch (DateTimeException)` so impossible dates like `31/02/26` are rejected instead of silently rolled over.
- **Balance reconciliation (`reconcileBalances`):** Tracks exact 1-based source line numbers via a private `IndexedTransaction` wrapper so mismatches point to the true file line even after blank lines, repeated headers, or wrapped narrations.
- **Channel classification (`classifyChannel`):**
  - `UPI` + AutoPay/Mandate/Recurring keyword -> `UPI_AUTOPAY`
  - `UPI` prefix -> `UPI`
  - `ACH D-` / `ACH` / `NACH` / `ECS` / `SI-` / `AUTO DEBIT` -> `AUTO_DEBIT`
  - Everything else -> `OTHER`
- **Kotlin features worth noticing here:**
  - `internal fun`: Visible inside `:core` (including its tests), hidden from `:app`.
  - Null safety (`?.`, `?: return null`, `takeIf`, `orEmpty()`): Eliminates `NullPointerException` risk at compile time.
  - Raw triple-quoted regex strings (`Regex("""...""")`): No double-escaping backslashes.
  - `private companion object`: Kotlin's clean replacement for Java `static final` constants.
  - `previous.copy(...)`: Creates a modified copy of an immutable `data class` without mutating fields.

### Made-Up Fixtures & Tests

| File | Purpose |
| --- | --- |
| [`hdfc_sample_comma.txt`](../core/src/test/resources/hdfc_sample_comma.txt) | 9 made-up transactions: NEFT salary, two identical ₹20 chai UPI debits on the same day, unquoted comma in narration, quoted amount, UPI AutoPay home loan EMI, repeated header, UPI refund credit, wrapped continuation line (`DINNER SPLIT`), ACH loan EMI, and footer. |
| [`hdfc_sample_tab.txt`](../core/src/test/resources/hdfc_sample_tab.txt) | 3 made-up transactions in the alternate tab-delimited layout (`Withdrawal Amt.`, `Deposit Amt.`, `Chq./Ref.No.`, `Value Dt`), including a `UPI-MANDATE` bike loan payment and `-` ref placeholder. |
| [`hdfc_sample_bad_balance.txt`](../core/src/test/resources/hdfc_sample_bad_balance.txt) | 2 rows where line 3's closing balance is deliberately wrong (`840.00` instead of `850.00`). |
| [`HdfcDelimitedParserTest.kt`](../core/src/test/kotlin/com/financetracker/core/parser/hdfc/HdfcDelimitedParserTest.kt) | 20 JUnit 5 tests using readable backtick function names, covering happy paths, edge cases, exact paise math, channel tagging, and strict rejection rules. |

#### Hand-Check: `hdfc_sample_comma.txt`
- Opening balance (inferred from row 1): **₹50,000.00** (`5_000_000L` paise)
- Credits: `50,000.00 + 250.00 = ₹50,250.00`
- Debits: `20.00 + 20.00 + 145.50 + 1,250.00 + 15,000.00 + 500.00 + 8,500.00 = ₹25,435.50`
- Closing balance: `50,000.00 + 50,250.00 - 25,435.50 = ₹74,814.50` (`7_481_450L` paise)

#### Hand-Check: `hdfc_sample_tab.txt`
- Opening balance: **₹20,000.00** (`2_000_000L` paise)
- Closing balance: `20,000.00 - 320.50 - 4,500.00 + 1,000.00 = ₹16,179.50` (`1_617_950L` paise)

### Android `:app` Module

| File | Purpose |
| --- | --- |
| [`app/build.gradle.kts`](../app/build.gradle.kts) | Android app config (`compileSdk = 35`, `minSdk = 26`, Compose enabled), depends on `project(":core")`. Reads optional signing env vars for CI release builds. |
| [`app/proguard-rules.pro`](../app/proguard-rules.pro) | Placeholder ProGuard/R8 rules for future releases. |
| [`AndroidManifest.xml`](../app/src/main/AndroidManifest.xml) | **No `INTERNET` permission.** Disables backup (`allowBackup="false"`, `fullBackupContent="false"`, `dataExtractionRules`). |
| [`data_extraction_rules.xml`](../app/src/main/res/xml/data_extraction_rules.xml) | Blocks Android 12+ cloud backup and device-to-device transfer. |
| [`strings.xml`](../app/src/main/res/values/strings.xml) | App display name (`FinanceTracker`). |
| [`themes.xml`](../app/src/main/res/values/themes.xml) | Base window theme (`Theme.Material.Light.NoActionBar`). |
| [`ic_app_icon.xml`](../app/src/main/res/drawable/ic_app_icon.xml) | Simple vector launcher icon (no binary PNGs needed). |
| [`Theme.kt`](../app/src/main/kotlin/com/financetracker/app/ui/theme/Theme.kt) | Material 3 light/dark theme using `@Composable` functions. |
| [`MainActivity.kt`](../app/src/main/kotlin/com/financetracker/app/MainActivity.kt) | Minimal Compose screen displaying `HdfcDelimitedParser().bankName` and `formatName` to prove `:app` compiles cleanly against `:core`. |

### GitHub Actions CI/CD

| File | Triggers | What it does |
| --- | --- | --- |
| [`.github/workflows/ci.yml`](../.github/workflows/ci.yml) | Push to `main`, PRs to `main`, manual run | Runs two sequential jobs: **(1)** `core-tests` (`:core:test`, prints full Markdown table to Job Summary, uploads HTML/XML test reports), then only if tests pass, **(2)** `android-check-and-build` (`:app:lintDebug :app:assembleDebug`, uploads Lint reports and `app-debug-apk` for 30 days). |
| [`.github/workflows/release.yml`](../.github/workflows/release.yml) | Tags matching `v*`, manual run (`debug` or `release`) | Re-runs tests & lint, builds APK (signed release if secrets are set; debug fallback on tags if not), uploads APK artifact, and publishes a GitHub Release when triggered by a `v*` tag. |

---

## 3. Committing in Small Steps

When you're ready to commit locally (before pushing to GitHub), set your Git identity once if you haven't already, then run these small commits:

```powershell
# Optional: set your name/email for this repo only
git config user.name "Your Name"
git config user.email "darshan744@users.noreply.github.com"

# 1. Privacy rules
git add .gitignore
git commit -m "chore: add .gitignore excluding real statements and build artifacts"

# 2. Design doc (if not already committed)
git add docs/Design.md
git commit -m "docs: add initial design document"

# 3. Gradle project configuration
git add settings.gradle.kts build.gradle.kts gradle.properties gradle/libs.versions.toml
git commit -m "chore: configure Gradle project and version catalog"

# 4. Core models and parser contract
git add core/build.gradle.kts core/src/main/kotlin/com/financetracker/core/model/ core/src/main/kotlin/com/financetracker/core/parser/StatementParser.kt
git commit -m "feat(core): add statement models and parser interface"

# 5. HDFC delimited parser
git add core/src/main/kotlin/com/financetracker/core/parser/hdfc/
git commit -m "feat(core): implement HDFC delimited statement parser"

# 6. Made-up fixtures and JUnit 5 test suite
git add core/src/test/
git commit -m "test(core): add HDFC parser tests with made-up UPI and loan AutoPay samples"

# 7. Minimal Android Compose app shell
git add app/
git commit -m "feat(app): scaffold offline Android Compose shell"

# 8. GitHub Actions CI/CD workflows
git add .github/
git commit -m "ci: add GitHub Actions workflows for checks and APK releases"

# 9. Walkthrough & setup guide
git add docs/SETUP_AND_WALKTHROUGH.md
git commit -m "docs: add Kotlin walkthrough and GitHub CI/CD setup guide"

# Push to GitHub
git push -u origin main
```

---

## 4. Setting Up CI/CD in the GitHub UI (Step-by-Step)

### Step 1: Enable GitHub Actions & Permissions
1. Open your repository on GitHub: `https://github.com/darshan744/FinanceTracker`.
2. Go to **Settings → Actions → General**.
3. Under **Actions permissions**, select **Allow all actions and reusable workflows** and click **Save**.
4. Scroll down to **Workflow permissions**:
   - Leave default as **Read repository contents and packages permissions** (our `ci.yml` requests `contents: read`, and `release.yml` explicitly requests `contents: write` — least-privilege best practice!).
   - Click **Save** if you changed anything.

### Step 2: Run & Inspect Your First CI Check
1. After you run `git push -u origin main`, click the **Actions** tab at the top of your repo.
2. You should see the **CI** workflow running automatically with two jobs:
   - **Core parser tests (pure Kotlin)**
   - **Android lint and debug APK build**
3. Click into the run:
   - On the **Summary** page, scroll down to **Core Parser Test Results** to see the exact Pass/Fail/Skip count and every single test listed in a table.
   - Under **Artifacts** at the bottom of the Summary page, you can download:
     - `core-test-reports` — unzip and open `index.html` in a browser for Gradle's full test report.
     - `android-lint-report` — unzip and open `lint-results-debug.html` to check Android warnings/issues.
     - `app-debug-apk` — unzip to get `app-debug.apk` you can sideload directly onto your Android phone!
4. To re-run CI anytime without pushing code: **Actions → CI → Run workflow → Run workflow**.

### Step 3: Protect `main` with Branch Protection (Recommended)
This prevents merging broken code in pull requests:
1. Go to **Settings → Rules → Rulesets** (or **Settings → Branches → Add branch protection rule**).
2. Target branch: `main`.
3. Enable:
   - **Require a pull request before merging** (optional for solo work, great habit).
   - **Require status checks to pass before merging**:
     - Search and add:
       - `Core parser tests (pure Kotlin)`
       - `Android lint and debug APK build`
     *(Note: these check names appear in the search box after the CI workflow has run at least once.)*
4. Click **Create / Save**.

### Step 4: Build & Download APKs on Demand (Manual Release Workflow)
1. Go to **Actions → Release**.
2. Click **Run workflow**.
3. Choose `build_type`:
   - `debug` — works immediately with **no secrets required**.
   - `release` — requires the signing secrets in Step 6 below.
4. Click **Run workflow**.
5. Once green, download the APK from the run's **Artifacts** section (`financetracker-apk-debug`).

### Step 5: Publish a Versioned GitHub Release (Optional)
Whenever you reach a milestone (e.g., `v0.1.0`):
1. Run locally:
   ```powershell
   git tag v0.1.0
   git push origin v0.1.0
   ```
   *(Or in the GitHub UI: **Releases → Draft a new release → Choose a tag** → type `v0.1.0` → **Create new tag** → **Publish release**.)*
2. Pushing the `v*` tag triggers the **Release** workflow automatically, runs all tests and lint checks, builds the APK, and attaches `FinanceTracker-v0.1.0-debug.apk` (or `-release.apk` if signing secrets exist) to the **Releases** page.

### Step 6: Optional Signed Release APK Secrets
Skip this until you want a properly signed release APK (for example, so future updates install cleanly over the previous version without uninstalling).

Once you have a `.jks` keystore file (generated with Java `keytool` or Android Studio — **never commit it!**):
1. Encode the `.jks` file to base64 on Windows PowerShell:
   ```powershell
   [Convert]::ToBase64String([IO.File]::ReadAllBytes("path\to\release.jks")) | Set-Clipboard
   ```
2. In GitHub UI, go to **Settings → Secrets and variables → Actions → New repository secret**.
3. Add these **four** repository secrets:
   - `KEYSTORE_BASE64` — pasted base64 string from step 1
   - `KEYSTORE_PASSWORD` — keystore password
   - `KEY_ALIAS` — alias name inside the keystore
   - `KEY_PASSWORD` — key password
4. Now running **Release** with `build_type: release` or pushing a `v*` tag will automatically build, sign, and attach `app-release.apk`, then delete the temporary keystore file from the runner when the job ends.

---

## 5. Troubleshooting First CI Run

| Symptom | What to check |
| --- | --- |
| `core-tests` fails to compile | Open the failed job log in GitHub Actions; Gradle prints the exact file name, line number, and Kotlin compiler error. |
| `android-check-and-build` fails with version/SDK mismatch | Check the exact error in the **Run Android lint and assemble debug APK** step (usually a runner SDK component or plugin version note). |
| `No JUnit XML test reports were generated` | Compilation failed before tests could run — check the `Run core JUnit 5 tests` step output above it. |
| `Release` workflow fails with `403` when publishing | Check **Settings → Actions → General → Workflow permissions** and ensure the repo doesn't restrict `contents: write`. |
| `Release` workflow says signing secrets missing | Choose `debug` in **Run workflow**, or add all four secrets listed in Step 6. |
| `app-debug.apk` blocked on phone when installing | Android prompts to allow "Install unknown apps" for your browser/Files app. This is normal for sideloaded APKs. |

---

## 6. Recommended Next Steps

1. Push this setup and confirm both **CI** jobs turn green on GitHub.
2. Export **one real** HDFC delimited statement (keep it outside the Git folder or inside an ignored folder like `statements/`).
3. Compare its exact header row and a couple of anonymized narration shapes against `HdfcDelimitedParser.kt` (especially your real **UPI AutoPay / loan auto-debit** narration).
4. Once parsing matches real exports cleanly, proceed to **Phase 2** in `docs/Design.md` (Room + SQLCipher encrypted database, duplicate checking, import undo, and transaction list UI).
