---
status: completed
created: 2026-11-19
task: 3/3
required_gates:
  architect_review: true
  memory_update: true
---

# Payroll as first row of its month Implementation plan

**Goal:** A transaction matching the configured payroll concept is routed to the next month's tab and inserted as its first data row (row 2), shifting existing rows, while every other transaction keeps the current date-month routing and append-only ascending behavior (GitHub issue #19).

**Architecture:** `Main.sync` classifies fetched transactions before month grouping: matched positive credits go to `YearMonth.from(madeOn).plusMonths(1)`, the rest to `YearMonth.from(madeOn)`. `GoogleSheetsClient` gains a narrow `prependRows` path (`insertDimension` at index 1 plus `values.update` on `A2:D`) used only for new payroll rows; the existing `appendRows` path and its stable `Fecha` sort stay unchanged. The payroll concept is an optional environment string matched case-insensitively against the already-normalized `Transaction.description()`, so no new dependency, provider change, or database.

**Tech Stack:** Java 21 records, Gson (existing), Google Sheets v4 REST through the `HttpExchange` seam, JUnit 5 with the in-memory `FakeHttp`, JaCoCo 80% line gate.

**Scope classification:** `multi-task`

Task budget: 3 tasks — the client insertion primitive, the sync routing/config slice, and the docs/ADR/ops deliverable. Each task is independently reviewable and has its own tests or docs checks.

## Decisions (resolved during planning)

- **Detection is explicit and configured, not hardcoded.** The owner's real BBVA payroll description is the employer name, not the word "nómina". An owner-run `fetch` on 2026-11-19 returned 172 transactions for one account (2026-08-25..2026-11-19); the payroll concept is the employer name, amount 1599.80, on 27/08, 29/09 and 29/10, and no transaction description contains "nómina". A hardcoded "nómina" match would never fire. Use `BANK2SHEETS_PAYROLL_CONCEPT` (environment variable / Actions secret), matched as a case-insensitive substring against the normalized `Descripción`, only for positive amounts; blank or absent = feature off. The real employer name must not be committed; docs and tests use a synthetic concept.
- **Routing is next month.** A detected payroll dated in month M is routed to the `M+1` tab (`27/08` -> `Septiembre 2026`), matching the owner's rule that salary paid at the end of month M belongs to M+1. The payroll date precedes every movement of the target month, so the tab stays ascending by `Fecha`.
- **Placement is strictly row 2.** The owner chose "always row 2": new payroll rows are inserted at index 1 (`insertDimension`), shifting existing rows down, then written to `A2:D` with `USER_ENTERED`; an id already present in the target tab's `_sync` ledger inserts nothing. This is the narrow exception to the append-only writer.
- **Existing payroll rows are not moved automatically.** The feature does not migrate historical rows. Before the first feature-enabled sync the owner deletes the wrongly placed payroll rows from the previous-month tabs (their `_sync` ids stay); sync then inserts them into the correct tabs. A full tab/ledger reset is **not** recommended here: the observed provider window is ~90 days, so a reset could drop older history.
- **Yearly switch timing changes when the feature is enabled.** A December payroll routes to `Enero <next year>`, so the manual `GOOGLE_SPREADSHEET_ID` switch must happen before the January 1 sync (the current docs say before February 1).
- **Warning-only protection is compatible.** `insertDimension`/`values.update` are ordinary editor writes, so ADR-0009's `warningOnly` protection does not block them and the protection remains.
- **`fetch` is unchanged.** It keeps printing raw provider order and does not mark payroll.
- **Failure policy matches the existing writer.** Header-guard or insert failures abort before writing. An update failure after a successful insert can leave a blank row and no ledger entry (the run exits 1), consistent with the existing "visible write before ledger" trade-off; a retry can insert another row, so the owner may need to remove the blank row.

## Current facts (verified)

- `src/main/java/bank2sheets/model/Transaction.java:13-18` is `(id, description, amount, currency, madeOn)`; there is no category. `description` is already the display-normalized concept (`EnableBankingClient.concept`, `src/main/java/bank2sheets/openbanking/enablebanking/EnableBankingClient.java:210-228`).
- `Main.sync` (`src/main/java/bank2sheets/Main.java:243-294`) groups by `YearMonth.from(transaction.madeOn())` (`:264`), reverses each account's provider list (`:258-259`), dedupes per run (`:261-263`), filters against `existingTransactionIds(month)` and calls `appendRows` (`:271-284`), then `protectCompletedMonths` (`:285`). The `sync` Javadoc is `:224-242`.
- `GoogleSheetsClient.appendRows` (`src/main/java/bank2sheets/sheets/GoogleSheetsClient.java:160-193`) ensures the header (`:169-181`), stable-sorts by `Fecha` (`:182-184`), appends with `USER_ENTERED`, then appends `_sync` ids and caches them (`:187-192`). The class Javadoc is `:37-66`.
- `ensureSheetTitles` (`:210-237`) caches tab titles, the first sheet id/title, and the sheet count, but **not** every tab's sheet id. `createSheet` (`:254-282`) ignores the batchUpdate `replies[]` that carries the new sheet id. There is no `sheetId`-based call and no `PUT`/`values.update` helper today (`:501-523`).
- `prependRows` needs the target tab's `sheetId` for `insertDimension`: existing tabs' ids come from the metadata GET; created tabs' ids must be parsed from `replies[0].addSheet/duplicateSheet.properties.sheetId`.
- `AppConfig` (`src/main/java/bank2sheets/config/AppConfig.java:20-92`) has eight record components; `fromEnv` reads the env map (`:82-92`) and `withProviderState` copies all fields (`:47-51`). Only one test uses the eight-argument canonical constructor (`src/test/java/bank2sheets/MainCommandsTest.java:82-84`); the rest use the five-argument convenience constructor.
- `SheetsTestSupport.stubSheetTitles` (`src/test/java/bank2sheets/sheets/SheetsTestSupport.java:63-74`) assigns `sheetId` = index; `FakeHttp` keys one response per path (`src/test/java/bank2sheets/http/FakeHttp.java:26-40`). New payroll-to-new-tab tests must stub a realistic `batchUpdate` reply with the created `sheetId`.
- Existing tests assert exact request counts/order (`src/test/java/bank2sheets/sheets/GoogleSheetsClientTest.java:213-233,268-276,330-336`; `src/test/java/bank2sheets/MainCommandsTest.java:320-373`), so the `appendRows` refactor must not add or remove calls.
- `README.md` config table is `:198-209`, env example `:215-225`, scheduled secrets `:235-243`, Google Sheets layout `:251-265`. `.env.example` ends at line 22. `.github/workflows/sync.yml:39-46` passes the sync secrets to the JVM.
- Docs to update: `docs/ai/architecture.md:18-35,48-66`; ADR-0007 `:14-18,20-24,33-38` (routing key, ordering, yearly switch); ADR-0008 `:12-18,26-33` (append-only and `PUT` removal); ADR-0009 `:12-16` (warning-only writes); `docs/ai/README.md:9`; `docs/ai/logs/2026-11.md`.
- The owner-run `fetch` spent one bank access; do not run another `fetch` during implementation.

## Tasks

### Task 1: Add `GoogleSheetsClient.prependRows` (insert + write at row 2)

**Objective:** The Sheets client can insert N new rows at index 1 and write their four-column values at `A2:D`, with the existing header guard and ledger-after-visible-write order, without changing `appendRows`.

**Files:**
- Modify: `src/main/java/bank2sheets/sheets/GoogleSheetsClient.java`
- Modify: `src/test/java/bank2sheets/sheets/GoogleSheetsClientTest.java`
- Modify (only if a shared stub helper is useful): `src/test/java/bank2sheets/sheets/SheetsTestSupport.java`
- Validate: `GoogleSheetsClientTest`, full suite

**Step 1: Establish expected behaviour**

- `prependRows(YearMonth, List<SheetRow>)` with an empty list does nothing (no HTTP).
- For a non-empty list: ensure the tab, ensure/validate the header (`A1:D1`), resolve the tab's `sheetId`, POST one `insertDimension` with `range: {sheetId, dimension: "ROWS", startIndex: 1, endIndex: 1+n}` and `inheritFromBefore: false`, PUT `'<tab>'!A2:D?valueInputOption=USER_ENTERED` with the rows sorted by `Fecha` ascending, then append `[tab, id]` pairs to `_sync` and update the in-memory ledger.
- The header is written (RAW `:append` to `A1:D`) before the insertion when missing; a legacy header throws before any insert or update.
- A created tab's id comes from the create reply; an existing tab's id comes from the metadata read. If the id cannot be resolved, throw a clear `Bank2SheetsException` before inserting.
- `appendRows` keeps its exact request sequence (metadata, ledger, header read/append, visible append, ledger append) and its behavior comments.

**Step 2: Add or update validation** (owner: agent)

`GoogleSheetsClientTest`:
- `prependRowsInsertsRowsAtRowTwoAndWritesValues`: existing `Septiembre 2026` (metadata `sheetId` 0), header present, ledger `{}`; call with one payroll row. Assert the `insertDimension` body (`sheetId` 0, `dimension` `ROWS`, `startIndex` 1, `endIndex` 2, `inheritFromBefore` false), the PUT URL/body (`2026-08-27`, numeric amount, apostrophe-escaped text), and the `_sync` append `[["Septiembre 2026","<id>"]]`; assert no `A1:D:append` for the visible row.
- `prependRowsWritesHeaderWhenMissing`: stub `A1:D1` as `{}`; assert the RAW header append happens before `insertDimension`.
- `prependRowsSortsRowsByDateAscending`: two rows with dates 2026-08-29 and 2026-08-27; assert the PUT body order is 27 then 29.
- `prependRowsWithNoRowsDoesNothing`: `http.requests.isEmpty()`.
- `prependRowsRejectsLegacyHeader`: legacy header; assert `Bank2SheetsException` and no `insertDimension`/PUT.
- `prependRowsNonSuccessInsertThrowsBeforeVisibleWrite`: `batchUpdate` 500; assert the error, no PUT, no ledger append.
- `prependRowsNonSuccessUpdateThrowsBeforeLedgerAppend`: PUT 500; assert the error and no `_sync` data append (the insert may have happened; document the accepted blank-row trade-off).
- `prependRowsUsesCreatedSheetIdFromBatchUpdateReply`: metadata `Hoja 1` (template), create reply `{"replies":[{"duplicateSheet":{"properties":{"sheetId":42,"title":"Septiembre 2026"}}}]}`, header stub for the new tab; assert `insertDimension` uses 42.

**Step 3: Write minimal implementation** (owner: agent)

- Add `private final Map<String, Integer> sheetIds = new HashMap<>();` and populate it in `ensureSheetTitles` for every sheet with a `sheetId`; keep the existing `sheetTitles`, `firstSheetId`, `firstSheetTitle`, and `sheetCount` semantics.
- In `createSheet`, after `requireOk`, parse the response body `replies[0]` and record `addSheet`/`duplicateSheet` `properties.sheetId` under the title; leave it absent when the reply lacks it.
- Add `private int sheetIdOf(String title)`: ensure metadata is loaded, return the cached id, else throw `Bank2SheetsException("Google Sheets tab '...' has no sheet id in the metadata/create reply")`.
- Extract `private void ensureHeader(String token, String sheet)` from `appendRows` (`:169-181`) and `private void appendLedger(String token, String sheet, List<SheetRow> rows)` from `:187-190`; use both in `appendRows` and `prependRows`. Preserve the exception text and request order.
- Add `public void prependRows(YearMonth month, List<SheetRow> rows)`; add `private void insertRows(String token, int sheetId, int count)` (POST `:batchUpdate` with `singleRequest("insertDimension", ...)`) and `private void updateValues(String token, String range, String valueInputOption, String body)` (PUT `valuesUrl(range) + "?valueInputOption=..."`).
- Add `UPDATE_RANGE_SUFFIX = "!A2:D"` and use `quoted(sheet) + UPDATE_RANGE_SUFFIX`.
- Update the class Javadoc and the `prependRows` Javadoc: narrow insertion exception, header guard, ledger-after-visible-write, insert/update failure behavior, `inheritFromBefore` false.
- Do not touch `SheetRow`, `Main`, `EnableBankingClient`, or `appendRows` behavior.

**Step 4: Run test to verify pass** (owner: agent)

```powershell
.\scripts\mvn.ps1 test '-Dtest=GoogleSheetsClientTest'
.\scripts\mvn.ps1 test
```

Expected: new prepend tests green, all existing Google Sheets tests green with unchanged request counts, full suite green with the JaCoCo 80% line gate.

**Step 5: Commit** (owner: agent)

```powershell
git add src/main/java/bank2sheets/sheets/GoogleSheetsClient.java src/test/java/bank2sheets/sheets/GoogleSheetsClientTest.java src/test/java/bank2sheets/sheets/SheetsTestSupport.java
git commit -m "feat: prepend rows to month tabs (issue #19)"
```

(Omit `SheetsTestSupport.java` if unchanged.)

### Task 2: Add payroll config and next-month routing in `sync`

**Objective:** `BANK2SHEETS_PAYROLL_CONCEPT` is read from the environment; matched positive credits are routed to `plusMonths(1)` and inserted with `prependRows`; every other transaction keeps the current behavior.

**Files:**
- Modify: `src/main/java/bank2sheets/config/AppConfig.java`
- Modify: `src/main/java/bank2sheets/Main.java:224-294`
- Modify: `src/test/java/bank2sheets/config/AppConfigTest.java`
- Modify: `src/test/java/bank2sheets/MainCommandsTest.java`
- Validate: `AppConfigTest`, `MainCommandsTest`, full suite

**Step 1: Establish expected behaviour**

- `AppConfig.payrollConcept()` defaults to `""`, is read from `BANK2SHEETS_PAYROLL_CONCEPT`, and survives `withProviderState`.
- `Main.sync` normalizes the concept once (`strip().toLowerCase(Locale.ROOT)`); a transaction matches when the concept is non-blank, the amount is positive, and `transaction.description().toLowerCase(Locale.ROOT).contains(concept)`.
- Matched rows are grouped by `YearMonth.from(madeOn).plusMonths(1)` and prepended; unmatched rows keep the date-month grouping and `appendRows`.
- Payroll months are processed before normal months so the payroll is at row 2 before any normal rows are appended; a month appearing in both maps is valid.
- With no concept configured the behavior and HTTP calls are identical to today.
- A second sync inserts nothing (target-tab `_sync` ledger dedupe) and does not move the payroll row.
- A December payroll goes to `Enero <next year>`; `fetch`, the normal writer, and the summary format are unchanged.

**Step 2: Add or update validation** (owner: agent)

`AppConfigTest`:
- `payrollConceptDefaultsToBlank`: `AppConfig.fromEnv(Map.of()).payrollConcept()` is `""`.
- `readsPayrollConceptFromEnvironment`: `BANK2SHEETS_PAYROLL_CONCEPT=ACME S.L.` is returned verbatim.
- `withProviderStatePreservesPayrollConcept`: the concept survives `withProviderState("sess-2")`.

`MainCommandsTest`:
- `enableBankingSyncRoutesPayrollToNextMonthAtRowTwo`: metadata/header/ledger for an existing `Septiembre 2026`; provider payload has a positive `"ACME S.L."` payroll on `2026-08-27` and a normal `2026-09-02` purchase. Assert exit 0, no append to `'Agosto%202026'`, an `insertDimension` with `sheetId` of `Septiembre 2026`, a PUT to `'Septiembre%202026'!A2:D?valueInputOption=USER_ENTERED` containing the payroll row, the normal append to `'Septiembre%202026'!A1:D:append?valueInputOption=USER_ENTERED`, and the ledger row `["Septiembre 2026","<payroll id>"]`; summary `appended 2 new row(s)`.
- `enableBankingSyncPayrollIsIdempotent`: after the first run, re-stub `'_sync'!A:B` with the payroll id under `Septiembre 2026`; run again; assert `appended 0 new row(s), skipped 2 duplicate(s)` and no new `insertDimension`/PUT after the first run's request count.
- `enableBankingSyncWithoutPayrollConceptKeepsDateMonthRouting`: config without the concept; assert the payroll is appended normally to `'Agosto%202026'` and no insert/PUT happens.
- `enableBankingSyncRoutesDecemberPayrollToJanuary`: payroll on `2026-12-30`; assert the PUT targets `'Enero%202027'!A2:D`.
- `enableBankingSyncInsertsPayrollIntoNewMonthTab`: metadata `Hoja 1` (template), create reply with `sheetId` 42, header stub for the new `Septiembre 2026`; assert `insertDimension` uses 42 and the PUT targets the new tab.
- Add a debit with the same concept in the routing payload and assert it is not routed to the next month (positive-amount rule).
- Add `enableBankingConfig(String sessionId, String payrollConcept)` using the nine-argument canonical constructor; keep the existing helper delegating with `""`; update the Santander eight-argument call at `:82-84` with a trailing `""`.
- Use a synthetic concept (e.g. `ACME S.L.`); never use the owner's employer name in tests.

**Step 3: Write minimal implementation** (owner: agent)

- `AppConfig`: add `String payrollConcept` as the last record component; update the five-argument convenience constructor (blank concept), `fromEnv` (`BANK2SHEETS_PAYROLL_CONCEPT`), `withProviderState`, and the class Javadoc.
- `Main.sync`: compute `String payrollConcept = resolved.payrollConcept().strip().toLowerCase(Locale.ROOT);` add `Map<YearMonth, List<SheetRow>> payrollByMonth = new TreeMap<>();`; build each `SheetRow` once and add it to `payrollByMonth` (with `plusMonths(1)`) when `isPayroll(transaction, payrollConcept)`, else to `byMonth`.
- Add `private static boolean isPayroll(Transaction transaction, String concept)` and `private static int appendNew(GoogleSheetsClient sheetsClient, YearMonth month, List<SheetRow> rows, boolean prepend)`; `appendNew` reads `existingTransactionIds(month)`, filters fresh ids, calls `prependRows` or `appendRows`, and returns the count.
- Iterate `payrollByMonth` first with `prepend=true`, then `byMonth` with `prepend=false`; keep the `seen`, `fetched`, summary, and `protectCompletedMonths` semantics.
- Import `java.util.Locale`; update the `sync` Javadoc (`:224-242`) with the concept, routing, row-2 insertion, and feature-off behavior.
- Do not change `fetch`, `EnableBankingClient`, `SheetRow`, or the normal writer.

**Step 4: Run test to verify pass** (owner: agent)

```powershell
.\scripts\mvn.ps1 test '-Dtest=AppConfigTest'
.\scripts\mvn.ps1 test '-Dtest=MainCommandsTest'
.\scripts\mvn.ps1 test
```

Expected: config tests and new payroll CLI tests green; all existing sync tests green (feature off by default); full suite green with the JaCoCo 80% line gate.

**Step 5: Commit** (owner: agent)

```powershell
git add src/main/java/bank2sheets/config/AppConfig.java src/main/java/bank2sheets/Main.java src/test/java/bank2sheets/config/AppConfigTest.java src/test/java/bank2sheets/MainCommandsTest.java
git commit -m "feat: route payroll to the next month tab (issue #19)"
```

### Task 3: Document payroll routing, the append-only exception, and the ops changes

**Objective:** User docs, architecture invariants, ADRs, the Actions workflow, and AI memory record the payroll rule, the narrow writer exception, the one-time cleanup, and the year-boundary switch timing.

**Files:**
- Modify: `README.md:198-209,215-225,235-243,251-265`
- Modify: `.env.example:17-22`
- Modify: `.github/workflows/sync.yml:39-46`
- Modify: `docs/ai/architecture.md:18-35,48-66`
- Create: `docs/ai/decisions/ADR-0011-payroll-first-row-routing.md`
- Modify: `docs/ai/decisions/ADR-0007-spanish-month-tab-persistence-key.md` (dated amendment)
- Modify: `docs/ai/decisions/ADR-0008-four-column-layout-hidden-dedupe-ledger.md` (dated amendment)
- Modify: `docs/ai/README.md:9`
- Modify: `docs/ai/logs/2026-11.md` (new dated entry)
- Modify: `AGENTS.md` (overview: payroll exception and the new env var)
- Modify: `docs/ai/plans/2026-11-19_142527-payroll-first-row-next-month.md` (frontmatter `status: completed`, `task: 3/3`)
- Validate: docs grep checks, `git diff --check`

**Step 1: Establish expected behaviour**

- Users can find `BANK2SHEETS_PAYROLL_CONCEPT`, know it is an optional case-insensitive substring of `Descripción` for positive credits, and know blank = off. The real employer name is not in the repo.
- Docs state: matched payroll dated in month M opens the `M+1` tab at row 2; existing rows shift down; normal rows stay date-month and append-only; `fetch` is unchanged.
- Docs state the one-time migration: delete the wrongly placed payroll rows from the previous-month tabs (their `_sync` ids stay), then sync; do not recommend a full reset (the provider returned only ~90 days in the owner's fetch).
- Docs state the year-boundary change: with the feature enabled, switch `GOOGLE_SPREADSHEET_ID` before the January 1 sync because December payroll routes to January.
- Docs state warning-only protection does not block the insert and remains in place.
- ADR-0011 records the decision and explicitly carves out the narrow append-only/`PUT` exception from ADR-0008; dated amendments in ADR-0007 (routing/year switch) and ADR-0008 (writer exception) point to it.
- The Actions workflow passes `BANK2SHEETS_PAYROLL_CONCEPT` from the optional `BANK2SHEETS_PAYROLL_CONCEPT` secret so the monthly sync uses the rule; an unset secret is empty and safely disables it.

**Step 2: Add or update validation** (owner: agent)

Docs checks:

```powershell
Select-String -Path README.md,.env.example,.github/workflows/sync.yml,docs/ai/architecture.md -Pattern 'BANK2SHEETS_PAYROLL_CONCEPT|row 2|next month|January 1|append-only'
Select-String -Path docs/ai/decisions/ADR-0011-payroll-first-row-routing.md -Pattern 'insertDimension|row 2|plusMonths|append-only'
git diff --check
```

Expected: the new variable appears in the README table, `.env.example`, workflow env, and architecture config; the row-2/next-month/January-1 rules are present; ADR-0011 records the insertion exception; no trailing whitespace.

**Step 3: Write minimal documentation changes** (owner: agent)

- `README.md`: add the `BANK2SHEETS_PAYROLL_CONCEPT` row to the configuration table and the env example; add the optional secret to the scheduled-sync secrets table; extend the Google Sheets layout paragraph with the next-month/row-2 rule, the row-shift behavior, the feature-off default, and the `fetch`-unchanged note; add a short "Enabling payroll routing on an existing sheet" note with the surgical cleanup and the no-full-reset warning; update the one-spreadsheet-per-year note to require the switch before January 1 when the feature is enabled; add a sentence to the protection paragraph that warning-only protection does not block the insert.
- `.env.example`: add `BANK2SHEETS_PAYROLL_CONCEPT=` with a comment (case-insensitive substring of the transaction concept, positive credits only, empty = off; use a generic placeholder, never the real employer).
- `.github/workflows/sync.yml`: add `BANK2SHEETS_PAYROLL_CONCEPT: ${{ secrets.BANK2SHEETS_PAYROLL_CONCEPT }}` under the sync step's `env:`.
- `docs/ai/architecture.md`: add the config contract variable; add an invariant bullet for payroll routing/row-2 insertion and the narrow append-only exception; note the insert is compatible with warning-only protection; update the yearly-switch bullet with the January 1 timing.
- `docs/ai/decisions/ADR-0011-payroll-first-row-routing.md`: context (issue #19, real payroll description evidence, intent decisions), decision (config/match rule, `plusMonths(1)`, `insertDimension` + `values.update` at row 2, header guard, ledger-after-visible-write, feature off, protection), alternatives (hardcoded "nómina", same-month insertion, tab rewrite, automatic migration, full reset), consequences (append-only exception/`PUT` reintroduced only for new rows; partial-failure blank row; manual migration; year switch; provider window), validation, references.
- `ADR-0007`: append a dated amendment: the tab key gains the configured-payroll exception (`plusMonths(1)`), and the per-year switch must happen before January 1 when the feature is enabled; the original text stays as history.
- `ADR-0008`: append a dated amendment: the writer remains append-only for normal rows, but `prependRows` may insert new payroll rows at index 1 and `values.update` only the new `A2:D` row; existing rows are shifted, never rewritten.
- `docs/ai/README.md:9`: move the current "Latest change" to "Earlier:" and prepend this change (plan path, issue #19, the row-2/next-month rule, and the ops note).
- `docs/ai/logs/2026-11.md`: add a `## 2026-11-19 - Payroll as first row of its month` entry with shipped summary, decisions, docs updated, validation results, `Commit: pending (delivery-owned)`, and pending human validations.
- `AGENTS.md`: update the overview sentence so the month-tab rule mentions the configured payroll exception; mention `BANK2SHEETS_PAYROLL_CONCEPT` in the configuration context.
- Update this plan's frontmatter to `status: completed`, `task: 3/3`.

**Step 4: Run verification** (owner: agent)

```powershell
Select-String -Path README.md,.env.example,.github/workflows/sync.yml,docs/ai/architecture.md -Pattern 'BANK2SHEETS_PAYROLL_CONCEPT|row 2|next month|January 1'
Select-String -Path docs/ai/decisions/ADR-0011-payroll-first-row-routing.md -Pattern 'insertDimension|row 2|plusMonths|append-only'
git diff --check
```

Expected: intended wording present; no live claim that every row is always appended at the end or that the yearly switch is always before February 1; no trailing whitespace.

**Step 5: Commit** (owner: agent)

```powershell
git add README.md .env.example .github/workflows/sync.yml docs/ai AGENTS.md
git commit -m "docs: record payroll-first-row routing (issue #19)"
```

## Validation ownership

| Validation | Owner | Command | Expected |
| --- | --- | --- | --- |
| Sheets insertion primitive | agent | `.\scripts\mvn.ps1 test '-Dtest=GoogleSheetsClientTest'` | New `prependRows` tests green; existing client tests green with unchanged request counts |
| Config parsing | agent | `.\scripts\mvn.ps1 test '-Dtest=AppConfigTest'` | Blank default, env read, and `withProviderState` preservation green |
| Sync routing/idempotency | agent | `.\scripts\mvn.ps1 test '-Dtest=MainCommandsTest'` | Next-month row-2 routing, feature-off, December→January, new-tab insertion, and second-run 0 rows green |
| Full suite + coverage | agent | `.\scripts\mvn.ps1 test` | 0 failures/errors, `BUILD SUCCESS`, JaCoCo 80% line gate met |
| Docs cross-check | agent | `Select-String` commands above; `git diff --check` | New variable/row-2/next-month/January-1 wording present; ADR amendments present; no trailing whitespace |
| Real payroll concept | human | Add `BANK2SHEETS_PAYROLL_CONCEPT` to `.env` (and the Actions secret) with the employer concept shown by `fetch` | The next `sync` treats that concept as payroll; leave it unset to disable |
| One-time cleanup | human | In the existing spreadsheet, delete the payroll rows that were written to the previous-month tabs (do not delete their `_sync` entries) | After the first feature-enabled `sync`, each payroll row appears once, at row 2 of the correct next-month tab |
| Real spreadsheet smoke | human | Point `GOOGLE_SPREADSHEET_ID` at a disposable sheet, run `.\scripts\run.ps1 sync` once with a month whose payroll is dated at month end, then once more | Payroll at row 2; existing rows shifted without loss; rows ascending by `Fecha`; second run appends 0. Each sync spends one bank access; at most two runs |
| Year-boundary switch | human | With the feature enabled, update `GOOGLE_SPREADSHEET_ID` before the January 1 sync | The December payroll opens `Enero <next year>` in the new spreadsheet, not the old one |
| Actions secret wiring | human | Add `BANK2SHEETS_PAYROLL_CONCEPT` to the repository secrets and run `workflow_dispatch` | The scheduled run applies the rule; an unset secret leaves the feature off |

## Blocking decisions

None for implementation. The intent resolved detection (configured concept), routing (`plusMonths(1)`), and placement (always row 2). The owner-specific concept string, the one-time cleanup, and the Actions secret are operational prerequisites for the real spreadsheet, not code blockers; tests use a synthetic concept and the feature is off when the variable is blank.

## Out of scope

- Migrating, moving, or deleting historical payroll rows automatically; only the surgical manual cleanup is documented.
- Re-sorting existing tabs or moving non-payroll rows.
- General category classification (issue #15), multiple payroll concepts/employers, back-pay splitting, and mid-month payrolls beyond the documented month-end assumption.
- Automatic yearly spreadsheet switching; the manual switch timing is documented.
- A CLI command, new dependency, database, or frontend.
- Retrofitting payroll rows older than the provider's returned window.

## Risks / assumptions

- **Month-end assumption:** the rule routes every detected payroll to the next month. The owner's payroll was observed at 27-29; a payroll paid early in a month would be misrouted and would require revisiting the rule.
- **Append-only contract:** ADR-0008 said `PUT` was removed and the writer never rewrites rows. This plan reintroduces `values.update` only for newly inserted payroll rows and relies on `insertDimension` to shift existing rows; the ADR-0008 amendment and architect review must approve that narrow exception.
- **Partial failure:** an insert followed by a failed update can leave a blank row and no ledger entry. The run exits 1; the owner may need to remove the blank row before retrying.
- **Year boundary:** December payroll creates `Enero <next year>` in whichever spreadsheet is configured on January 1; the owner must switch earlier than before.
- **Provider window:** the owner's `fetch` returned ~90 days of history, so a full reset is not a safe migration path; the manual row deletion is the recommended one.
