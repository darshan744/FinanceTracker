# FinanceTracker: Product and Technical Design

Draft for discussion · 28 December 2026

## Recommendation

Build a native Android app in Kotlin with Jetpack Compose, storing everything in an encrypted SQLite database, with no backend and no internet permission. Start with HDFC delimited-text import, then add PDF.

The UI is the easier part. The risk is in reading statements correctly, not double counting, and recognizing merchants, so that logic lives in plain Kotlin that can be tested without a phone.

## Analysis of the requirements

The scope is sound, and keeping merchant separate from category is the right call. Four refinements matter.

- **Automation is limited by statements.** Data is only as fresh as your last import. Making the app a share target (share a file from your mail or Files app straight into it) removes most of the friction. SMS or notification capture can come later.
- **A merchant has a default category, not a fixed one.** The same person or shop can be paid for different things, so each transaction can override the default.
- **“Investments” is not spending.** Each category needs a kind: expense, income, investment or transfer. Totals depend on this.
- **Net cash flow is not your balance.** Show the two separately.

## Missing features

| Feature | Why it matters | Priority |
| --- | --- | --- |
| Undo an import | A parser bug must not leave bad data behind | Version 1 |
| Import report with balance check | Proves rows were not missed or misread | Version 1 |
| Merge and unmerge merchants | One shop often has several UPI IDs | Version 1 |
| Cash account and manual entry | ATM withdrawals otherwise hide where cash went | Version 1.1 |
| Credit card statements | A card bill payment hides the actual purchases | Version 1.1 |
| Reimbursements and shared bills | Money friends return is not income | Version 1.1 |
| Data coverage indicator | A missing week looks like lower spending | Version 1.1 |
| App lock (biometric) | Protects data on an unlocked phone | Version 1.1 |

## Edge cases and rules

- **Duplicates.** Match on account, date, amount, direction, reference number and closing balance. Two identical ₹20 chai payments on one day are both real, so amount and date alone are never enough. Ambiguous matches go to review.
- **UPI identity.** Prefer the UPI ID (VPA) over the displayed name, since names get truncated and two shops can share one. Never match on the bank suffix or a payment aggregator prefix alone.
- **Own transfers.** Pair a debit and a credit of equal amount in two of your accounts within about two days. Auto-link only when account identifiers or references also match; otherwise ask. If only one side is imported, rely on your saved account identifiers.
- **Refunds and reversals.** Net them against the original category and merchant, not income.
- **Card bills.** Count as a transfer once that card’s statements are imported, and as an expense until then.
- **Money.** Store integer paise, never floating point.
- **Splits.** Parts must add up to the transaction amount.
- **Corrections.** New merchant rules may update past transactions, but never ones you edited by hand. Show how many will change first.
- **Deleting a category.** Require a replacement category.
- **Month comparison.** Compare the first N days of this month with the first N days of last month.
- **Files.** Handle password-protected PDFs, wrapped narration lines, repeated page headers, wrong file type and changed layouts. Reject a file that fails validation rather than importing part of it.

## Technology choice

| Option | Strengths | Trade-offs | Verdict |
| --- | --- | --- | --- |
| Kotlin + Jetpack Compose | Direct access to Android storage, security and file sharing; one language; Java knowledge carries over; Compose feels familiar from React | Android first; Kotlin to learn | **Recommended** |
| Flutter | Good UI, easy to add iOS | Dart to learn; encryption and PDF rely on plugins | Choose if iOS becomes a real goal |
| React Native | Reuses React | JavaScript layer plus native modules to maintain | Not preferred |
| Ionic/Capacitor with Angular or React | Fastest if web skills are strongest | Encrypted storage and file handling go through plugins | Reasonable second choice |
| Python (Kivy, BeeWare) | Good PDF libraries on desktop | Weaker Android tooling and UI | No |

### Stack

- **UI:** Compose with Material 3, ViewModel and StateFlow.
- **Database:** Room over SQLite, encrypted with SQLCipher. SQLCipher for Android supports Room 3.
- **Key storage:** a random database key, protected by Android Keystore.
- **PDF:** PdfBox-Android. Its last release listed on GitHub is from January 2023, so keep it behind your own interface.
- **CSV:** a small HDFC-specific parser. Check for unquoted commas inside narrations.
- **Charts:** Vico for line and bar charts.
- **Dependency injection:** pass dependencies by hand at first; add Hilt only if it becomes tedious.
- **Tests:** JUnit for parsers and rules, a few database tests.

Adopting an existing tool such as Actual Budget is the cheaper route if a working tracker matters more than a native app with your own merchant learning. Building is worthwhile for that feature and for the learning.

## Architecture

One app, three layers: UI, domain (rules) and data (database and files). No server, no microservices.

```mermaid
flowchart TD
  A[Statement file] --> B[Parser for bank and format]
  B --> C[Validate balances]
  C --> D[Remove duplicates]
  D --> E[Identify merchant]
  E --> F[Assign category]
  F --> G[Detect transfers and refunds]
  G --> H[(Encrypted database)]
  H --> I[Review queue]
  H --> J[Dashboard]
  I --> H
```

Each bank format implements one small interface (`canParse`, `parse`) and returns the same row shape. Adding a bank then touches nothing else.

Merchant matching runs in this order: your manual choice, then exact UPI ID, then exact cleaned name, then built-in known merchants (Swiggy, DMart and so on), otherwise the review queue. Leave fuzzy matching to suggestions that you confirm. No machine learning is needed.

## Database design

| Table | Holds |
| --- | --- |
| `account` | Bank, nickname, last four digits, type, opening balance |
| `account_identifier` | Your own UPI IDs and masked numbers, for transfer detection |
| `import_batch` | File hash, account, period, counts, status |
| `txn` | Date, amount in paise, direction, original narration, reference, closing balance, merchant, notes, excluded flag, batch |
| `txn_split` | Transaction, category, amount, manual flag |
| `merchant` | Name, business type, default category |
| `merchant_alias` | Identifier type and value, merchant |
| `category` | Name, parent category, kind |
| `txn_link` | Transfer or refund pairs |
| `budget` | Category, month, limit |

Every transaction has at least one split, even if unsplit. Category analytics then needs only one query path. The original narration is never edited.

Overlapping statements can include a row already imported, so keep a small join table between `txn` and `import_batch`. Undoing one import then removes only rows no other import contains.

## Project structure

```
financetracker/
  core/                  pure Kotlin, no Android imports
    model/
    parser/hdfc/
    merchant/
    dedupe/
    transfer/
  app/
    data/db/             Room entities, DAOs, migrations
    data/repository/
    data/backup/
    ui/dashboard/
    ui/transactions/
    ui/review/
    ui/merchants/
    ui/accounts/
    ui/importing/
```

## Privacy and backup

- Declare no internet permission, so the app itself cannot send data out.
- Turn off Android’s automatic cloud backup for the app.
- Export backups as one file encrypted with a passphrase you choose. The Keystore key does not move to a new phone, so backups must not depend on it. A lost passphrase means a lost backup.
- Do not log narrations or store the PDF password. For HDFC it is your Customer ID.
- Treat plain CSV export as sensitive and warn before writing it.
- Never commit real statements to Git. Use made-up sample files in tests.

## Roadmap

| Phase | Deliverable | Done when |
| --- | --- | --- |
| 0. Samples and decisions | A few real HDFC exports, anonymized test copies, open questions settled | Columns and narration patterns are documented |
| 1. Parser | HDFC delimited parser in `core` with tests | Balances reconcile on every sample |
| 2. Storage and import | Encrypted database, accounts, import, dedupe, undo, transaction list | Importing overlapping files twice adds nothing |
| 3. Merchants and categories | Review queue grouped by merchant, aliases, category editing, splits | A second month needs far less review |
| 4. Dashboard | Income, spending, net flow, category and merchant breakdowns, trends | Totals match a hand check for one month |
| 5. Safety | Encrypted backup and restore, app lock | Restore works on a clean install |
| 6. More sources | HDFC PDF, second bank, transfers, cash, cards | No transfer counted as spending |
| 7. Extras | Budgets, alerts, recurring payments, subscriptions | Added as you feel the need |

Version 1 is phases 0 to 5 with one bank. Back up before every schema change once real data is in. If you add a second account before phase 6, mark transfers by hand.

## Installing on your phone

Installing your own builds from Android Studio over USB (ADB) needs no developer verification. Google plans to extend verification for other install routes worldwide in 2027, and no date for India was found. A free limited distribution account is available for hobbyists if you want to share the APK.

## Open questions

1. Which formats does your HDFC NetBanking offer today: delimited, Excel or only PDF? The bank’s FAQ lists delimited, but check your own login.
2. Do you use a credit card or much cash? If so, those move up the roadmap.
3. Which second bank do you expect to add?
4. Is iOS ever a goal?
5. Is manual file import enough for version 1, without SMS capture?

## Sources

- [HDFC NetBanking FAQs](https://www.hdfc.bank.in/need-help/net-banking-faqs)
- [SQLCipher for Android](https://github.com/sqlcipher/sqlcipher-android)
- [PdfBox-Android releases](https://github.com/TomRoush/PdfBox-Android/releases)
- [Android developer verification overview](https://appmama.app/blog/android-developer-verification)
