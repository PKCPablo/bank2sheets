---
status: completed
created: 2026-12-14
task: 3/3
required_gates:
  architect_review: true
  memory_update: true
---

# Single bank account and four-column month tabs Implementation plan

**Goal:** Make bank2sheets a single-bank-account project: `BANK2SHEETS_ACCOUNTS` accepts at most one `enablebanking:<uuid>[:label]` entry, the multi-account code paths are removed, and every month tab uses four columns `Fecha, Movimientos, Descripción, Categoría` (no `Cuenta` column).

**Architecture:** `AppConfig` exposes one optional `AccountConfig` instead of a list, and `Main.fetch`/`Main.sync` read that single account without loops or per-account maps. The optional label is kept in configuration only as a display/hint value: it is no longer written to the sheet; in `fetch` a configured label avoids `listAccounts()` and in `sync` no account display name is resolved at all. `SheetRow` and `GoogleSheetsClient` drop the fifth cell and use `A:D` ranges (`!A1:D`, `!A1:D1`, `!A2:D`); the strict header guard rejects existing five-column tabs with the existing reset instruction. Dedupe (`_sync`), payroll routing (`prependRows`), closed-month protection, template duplication, categorization, and date-typed `Fecha` cells are unchanged.

**Tech Stack:** Java 25, Gson 2.15.0, JUnit 6, Maven + JaCoCo (80% line gate), Google Sheets v4 REST.

**Scope classification:** `multi-task`

**Task budget rationale:** three reviewable deliverables: (1) the single-account configuration/CLI slice, (2) the breaking sheet-layout slice, and (3) the docs/ADR/memory plus full validation gate. Each slice compiles and passes its targeted tests on its own.

## Decisions locked (from intent clarification, 2026-12-14)

- **Config format:** keep `BANK2SHEETS_ACCOUNTS` and `enablebanking:<uuid>[:label]`; accept at most one entry. Zero entries keep the existing `connect`/missing-config behaviour; more than one entry fails fast with a clear `IllegalArgumentException`.
- **Label:** keep the optional `[:label]`. It no longer appears in the sheet; it remains the fast path that avoids `/sessions`/`/details` calls when resolving the account display name (`fetch`), and `sync` needs no name at all.
- **Sheet layout:** four columns `Fecha, Movimientos, Descripción, Categoría` (`A:D`), same order minus `Cuenta`.
- **Existing sheets:** no migration. Five-column month tabs (including a five-column template first sheet) are rejected by the strict header guard with the reset instruction; the owner deletes/archives every month tab and `_sync`, or uses a fresh spreadsheet. The reset is destructive (provider history window is ~90 days), which is accepted for this layout change.

## Tasks

### Task 1: Simplify configuration and commands to a single account

**Objective:** `BANK2SHEETS_ACCOUNTS` holds at most one account and `fetch`/`sync` operate on one account without multi-account lists, loops, or label maps; the sheet still temporarily writes the existing five-column layout until Task 2.

**Files:**
- Modify: `src/main/java/bank2sheets/config/AppConfig.java`
- Modify: `src/main/java/bank2sheets/config/AccountConfig.java` (javadoc only)
- Modify: `src/main/java/bank2sheets/Main.java`
- Modify: `src/test/java/bank2sheets/config/AppConfigTest.java`
- Modify: `src/test/java/bank2sheets/openbanking/ProviderSourcesTest.java`
- Modify: `src/test/java/bank2sheets/MainCommandsTest.java`

**Step 1: Establish expected behaviour**

- `AppConfig` has a single optional `AccountConfig account()` (nullable when `BANK2SHEETS_ACCOUNTS` is empty/blank) instead of `List<AccountConfig> accounts()`. Blank/whitespace-only raw values and trailing commas parse as no account; one valid entry parses to an `AccountConfig`; two or more non-empty entries throw `IllegalArgumentException` mentioning that only one account is supported.
- Existing validation stays: entry must be `provider:accountId[:label]`, provider must be `enablebanking`, label is trimmed, malformed entries fail fast.
- `AppConfig.provider()` returns `account.provider()` when configured, else `"enablebanking"` when `ENABLE_BANKING_APP_ID` is non-blank, else throws the existing configuration error (message must still mention `BANK2SHEETS_ACCOUNTS` and `ENABLE_BANKING_APP_ID`).
- `Main.fetch` and `Main.sync` use `cfg.account()` directly: no `for (AccountConfig ...)` loops, no `Map<String,String> labels`/`accountLabels` multi-account map. The `fetch` header line remains `Account <id> (<name>): N transaction(s)`; name resolution stays: configured label when non-blank, else one `listAccounts()` lookup (provider display name, falling back to the account id). When a label is configured, `fetch` must not call `listAccounts()`. `sync` still resolves the configured/display label to populate the temporary `Cuenta` cell until Task 2.
- `Main` usage text and the missing-account error use singular wording (one `provider:accountId[:label]` entry) while keeping the `BANK2SHEETS_ACCOUNTS` variable name.

**Step 2: Add or update validation**

- `AppConfigTest`: replace `parsesMultipleAccountsAndToleratesWhitespace` with a test asserting multiple entries throw `IllegalArgumentException` with a message mentioning a single account; keep single-entry, label, blank-entry tolerance, malformed-entry, unsupported-provider tests updated to the singular accessor; update empty-config and env-reading assertions to `config.account()` (`null` vs `new AccountConfig(...)`).
- `ProviderSourcesTest`: update `new AppConfig(...)` calls to pass one `AccountConfig` (or `null`) instead of `List.of(...)`.
- `MainCommandsTest`: update all `new AppConfig(...)` constructions and the `enableBankingConfig` helper; replace/remove the two multi-account sync tests `enableBankingSyncLabelsRowsPerAccountAndStaysIdempotent` and `enableBankingSyncReversesOrderPerAccount` with single-account coverage (keep one label test and one same-day ordering test); keep the connect-without-accounts, label/skip-details, and missing-account tests, updating the latter's expected message if it asserts plural wording.

**Step 3: Write minimal implementation**

- In `AppConfig`: change the record component to `AccountConfig account`, copy-normalize in the compact constructor (null stays null), update the convenience constructor and `withProviderState`, and replace `parseAccounts(String)` with `parseAccount(String)` returning `AccountConfig` or `null`. Use `raw.split(",", -1)` (or equivalent) so only a second non-empty trimmed entry triggers the multi-account error; skip empty entries.
- In `Main`: update `USAGE` (`BANK2SHEETS_ACCOUNTS  single provider:accountId[:label] entry (e.g. enablebanking:<uuid>)`), `requireFetchConfig` (`cfg.account() == null`), `fetch`, and `sync`. Collapse `accountLabels`/`accountLabel` into one single-account display-name helper used by `fetch` (and by `sync` only until Task 2). Keep `List<Transaction>` handling, the in-run `Set<String> seen` dedupe, classification, payroll grouping, and sheet calls unchanged.
- `AccountConfig` javadoc: describe one configured account; no signature change.

**Step 4: Run tests to verify pass**

Run: `.\scripts\mvn.ps1 test '-Dtest=AppConfigTest,MainCommandsTest,ProviderSourcesTest'` (owner: agent)
Expected: `BUILD SUCCESS`, all targeted tests green; the rest of the suite still compiles (Task 2 not yet applied, so the five-column assertions still pass).

**Step 5: Commit**

```powershell
git add src/main/java/bank2sheets/config/AppConfig.java src/main/java/bank2sheets/config/AccountConfig.java src/main/java/bank2sheets/Main.java src/test/java/bank2sheets/config/AppConfigTest.java src/test/java/bank2sheets/openbanking/ProviderSourcesTest.java src/test/java/bank2sheets/MainCommandsTest.java
git commit -m "refactor: support a single bank account in config and commands"
```

---

### Task 2: Switch month tabs to the four-column layout without Cuenta

**Objective:** New rows and headers use `Fecha, Movimientos, Descripción, Categoría` in columns A:D; the header guard rejects five-column tabs; sync no longer resolves an account label.

**Files:**
- Modify: `src/main/java/bank2sheets/sheets/SheetRow.java`
- Modify: `src/main/java/bank2sheets/sheets/GoogleSheetsClient.java`
- Modify: `src/main/java/bank2sheets/Main.java`
- Modify: `src/test/java/bank2sheets/sheets/SheetsTestSupport.java`
- Modify: `src/test/java/bank2sheets/sheets/GoogleSheetsClientTest.java`
- Modify: `src/test/java/bank2sheets/MainCommandsTest.java`

**Step 1: Establish expected behaviour**

- `SheetRow` has no `cuenta` component; `values()` returns four cells: ISO `fecha`, numeric `importe`, apostrophe-escaped `descripcion`, apostrophe-escaped `categoria`.
- `GoogleSheetsClient` constants become `RANGE_SUFFIX = "!A1:D"`, `UPDATE_RANGE_SUFFIX = "!A2:D"`, `HEADER_RANGE_SUFFIX = "!A1:D1"`, and `HEADER_VALUES = List.of("Fecha", "Movimientos", "Descripción", "Categoría")`; the mismatch message says this version writes the four-column layout and keeps the delete/archive tab + `_sync` (or fresh spreadsheet) reset instruction.
- A tab with the canonical four-cell header appends/prepends normally; a five-column tab (`Fecha, Movimientos, Descripción, Categoría, Cuenta`) fails fast before any visible append/update/insert, with the reset instruction; older six-column/legacy headers are still rejected.
- Template duplication logic, `_sync` ledger ranges (`A1:B` / `A2:B`), payroll row-2 insert, closed-month protection, and `Fecha` typing are unchanged except for the visible range widths.
- `Main.sync` constructs `SheetRow` with four values and never calls `listAccounts()`/account details for a label: the configured `[:label]` remains meaningful only in `fetch` (display name / skip details lookup). `fetch` behaviour is unchanged.

**Step 2: Add or update validation**

- `SheetsTestSupport`: `HEADER_JSON` becomes `{"values":[["Fecha","Movimientos","Descripción","Categoría"]]}`; stub ranges become `'<tab>'!A1:D1` and `'<tab>'!A1:D:append?valueInputOption=USER_ENTERED`.
- `GoogleSheetsClientTest`: update every `new SheetRow(...)` call to drop the `cuenta` argument; update all range strings/URLs (`A1:D`, `A1:D1`, `A2:D`), row-value assertions (4 cells, no `'Cuenta ...` index-4 check), and header fixtures. Replace the legacy-header rejection case that used a four-column header with a five-column header `["Fecha","Movimientos","Descripción","Categoría","Cuenta"]` asserting a failure message mentioning the four-column layout and reset, and that no append/update request was sent; ensure the canonical four-column header is accepted. Keep the older legacy-header rejection coverage (e.g. six-column/`Importe` headers).
- `MainCommandsTest`: update all range stubs/assertions to `A1:D`/`A2:D`/`A1:D1` and appended-row assertions to four values; remove `Cuenta` value assertions. Convert `enableBankingSyncFallsBackToAccountIdWhenNameBlank` into a `fetch` test (sync no longer resolves names); change `enableBankingSyncUsesConfiguredLabelWithoutAccountDetails` to assert that `sync` makes no `/sessions` or `/details` calls regardless of the label (e.g. even with a blank label); update `stubMonthSheet` to the four-cell header.

**Step 3: Write minimal implementation**

- `SheetRow`: remove the `cuenta` component, drop `literal(cuenta)` from `values()`, update javadoc (four columns; apostrophe escaping for `Descripción` and `Categoría`).
- `GoogleSheetsClient`: update the four range/header constants, header error wording, and javadoc references from five columns/`Cuenta` to four columns; no behavioural changes elsewhere.
- `Main.sync`: remove label resolution and `SheetRow` `cuenta` argument; keep `fetch`'s display-name resolution unchanged. Remove helpers that become unused after this change.

**Step 4: Run tests to verify pass**

Run: `.\scripts\mvn.ps1 test '-Dtest=GoogleSheetsClientTest,MainCommandsTest'` (owner: agent)
Expected: `BUILD SUCCESS`, all targeted tests green, including the five-column-header rejection and four-column append/prepend assertions.

**Step 5: Commit**

```powershell
git add src/main/java/bank2sheets/sheets/SheetRow.java src/main/java/bank2sheets/sheets/GoogleSheetsClient.java src/main/java/bank2sheets/Main.java src/test/java/bank2sheets/sheets/SheetsTestSupport.java src/test/java/bank2sheets/sheets/GoogleSheetsClientTest.java src/test/java/bank2sheets/MainCommandsTest.java
git commit -m "feat: drop Cuenta column and write four-column month tabs"
```

---

### Task 3: Update docs, ADR and AI memory; run full validation

**Objective:** User docs and durable memory describe the single-account, four-column project, a new ADR records the supersession, and the full suite passes with the JaCoCo gate.

**Files:**
- Create: `docs/ai/decisions/ADR-0014-single-account-four-column-tabs.md`
- Modify: `docs/ai/decisions/ADR-0008-four-column-layout-hidden-dedupe-ledger.md`
- Modify: `docs/ai/architecture.md`
- Modify: `docs/ai/README.md`
- Modify: `README.md`
- Modify: `AGENTS.md`
- Modify: `.env.example`
- Modify: `docs/ai/logs/2026-12.md`

**Step 1: Establish expected behaviour**

- No current-state doc claims multi-account support, a `Cuenta` column, five-column month tabs, `A1:E`/`A2:E` ranges, or per-account-spreadsheet deployment as the project model.
- `BANK2SHEETS_ACCOUNTS` is documented as exactly one `enablebanking:<uuid>[:label]` entry; label is optional, not written to the sheet, and when present lets `fetch` skip `/sessions`/`/details`; `sync` never resolves the name. More than one entry fails fast.
- Month tabs are documented as four columns `Fecha, Movimientos, Descripción, Categoría`; existing five-column tabs (and a five-column template) are rejected with the one-time destructive reset instruction; no automatic migration.
- A new ADR-0014 records the decision (single account + four-column layout), its consequences (destructive reset, update `.env`/Actions secret to one entry, template header must be four columns), and supersedes the 2026-11-19 five-column amendment in ADR-0008 plus the multi-account support documented in the earlier layout/setup docs.

**Step 2: Update validation by review**

- Write/update the docs above; in particular:
  - `README.md`: setup step 6 and Configuration table row for `BANK2SHEETS_ACCOUNTS`, troubleshooting rows, scheduled-sync secrets row, and the whole `Google Sheets layout` section (four columns, no `Cuenta`, reset guidance for five-column tabs, remove the multi-account/`Cuenta` paragraph and rewrite the "one bank account per spreadsheet" deployment note).
  - `AGENTS.md`: project overview (four columns, single account).
  - `docs/ai/architecture.md`: scope (`one bank account`), configuration contract, provider-selection/boundary wording, invariants for columns/ranges/header guard, and the removed multi-account/`Cuenta` bullet replaced by a single-account invariant.
  - `docs/ai/README.md`: repository status line.
  - `.env.example`: account entry comment (one entry; label role; no sheet column).
  - `ADR-0008`: dated amendment 2026-12-14 pointing to ADR-0014 (layout supersession); keep original text as history.
  - `docs/ai/logs/2026-12.md`: append a short entry with validation results.
- Sweep for stale claims with `Select-String -Path README.md,AGENTS.md,.env.example,docs\ai\README.md,docs\ai\architecture.md -Pattern 'A1:E|A2:E|five-column|Cuenta|multi-account|multiple accounts|one or more bank accounts'` and verify only intentional historical/ADR-reset references remain.

**Step 3: Run full validation**

- Run: `.\scripts\mvn.ps1 test` (owner: agent)
- Expected: `BUILD SUCCESS`, 0 failures/errors, JaCoCo line coverage gate ≥ 80%.
- Run: `.\scripts\mvn.ps1 package` and `.\scripts\run.ps1 help` (owner: agent)
- Expected: fat JAR built, help text shows the single-entry `BANK2SHEETS_ACCOUNTS` wording.
- Run: `git diff --check` (owner: agent)
- Expected: no whitespace errors.

**Step 4: Human validation (real spreadsheet, not run by the agent)**

1. Before the first sync of this version, reset the real spreadsheet: delete or archive every Spanish month tab **and** the `_sync` tab, or point `GOOGLE_SPREADSHEET_ID` at a fresh spreadsheet; if the first sheet is a template, make its header the four columns `Fecha | Movimientos | Descripción | Categoría`. This is destructive: the provider typically returns only ~90 days.
2. Ensure `.env` (and the Actions secret `BANK2SHEETS_ACCOUNTS`) has a single `enablebanking:<uuid>[:label]` entry.
3. Run `.\scripts\run.ps1 sync` twice.
   Expected: first run creates/updates four-column month tabs with payroll still routed to next month at row 2 when configured; second run reports `appended 0 new row(s)`; no `Cuenta` column appears; closed-month protection still applies. Optionally verify `fetch` still prints `Account <id> (<name>): ...`.

**Step 5: Commit**

```powershell
git add docs/ai/decisions/ADR-0014-single-account-four-column-tabs.md docs/ai/decisions/ADR-0008-four-column-layout-hidden-dedupe-ledger.md docs/ai/architecture.md docs/ai/README.md README.md AGENTS.md .env.example docs/ai/logs/2026-12.md
git commit -m "docs: record single-account four-column layout"
```
