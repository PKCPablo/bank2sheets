---
status: completed
created: 2026-12-15
task: 2/2
required_gates:
  architect_review: true
  memory_update: true
---

# Narrow month-tab header guard to A1:D1 Implementation plan

**Goal:** The header guard validates only the four canonical cells in `A1:D1`, so month tabs and templates with owner-managed columns in E or later (e.g. `Saldo / Movimiento`) synchronize normally while tabs with missing or wrong `A1:D` headers still fail fast before any write.

**Architecture:** Only `GoogleSheetsClient`'s header probe changes: `HEADER_RANGE_SUFFIX` moves from `!A1:E1` to `!A1:D1`, keeping the strict exact match on the four canonical headers and the reset error. Writes stay `!A1:D` / `!A2:D`; columns E+ are never read or written. Tests/stubs move their header stubs to `!A1:D1`, the five-column rejection test becomes an acceptance test for owner columns, and wrong `A1:D` headers remain rejected. A dated ADR amendment records the superseded "probe wider than layout" rule.

**Tech Stack:** Java 25, JUnit 6, Maven + JaCoCo (80% line gate).

**Scope classification:** `multi-task`

**Task budget rationale:** two reviewable deliverables: (1) the guard + test slice that stays green on its own, and (2) the ADR/docs/memory slice plus the full validation gate and human next-sync check.

## Decisions locked (from intent clarification, 2026-12-15)

- **Narrow probe, keep validation:** the guard reads `!A1:D1` and validates exactly the four canonical headers `Fecha, Movimientos, Descripción, Categoría`; it stops reading column E. Removing header validation entirely was rejected.
- **Owner columns allowed:** tabs and templates with owner-managed content in E or later (e.g. `Saldo / Movimiento`, dashboards, formulas) are accepted; the app never reads or writes columns E+, and all writes remain `!A1:D` / `!A2:D`.
- **Wrong headers still fail fast:** missing, short, mismatched, or reordered `A1:D` headers (e.g. `Importe`-era or flat six-column headers) still throw the same `unexpected header` `Bank2SheetsException` with the reset instruction, before any `repeatCell`, visible append/insert/update, or `_sync` append.
- **Legacy five-column consequence (accepted):** a legacy five-column tab/template `Fecha, Movimientos, Descripción, Categoría, Cuenta` has canonical `A1:D`, so it is now accepted; its column E is left untouched (historical rows keep `Cuenta`, new rows leave E blank). No migration, backfill, or reset is needed for this change.
- **Everything else unchanged:** no layout/classifier/dedupe/payroll/closed-month-protection/date-format/template-duplication change, no new env var or dependency.

## Preconditions / working tree state

At planning time the tracked working tree is clean; the only untracked files are the plan docs:

- untracked: `docs/ai/plans/2026-12-03_083924-ponytail-audit-rungs.md`, `docs/ai/plans/2026-12-14_230204-fixed-fecha-display-format.md`, `docs/ai/plans/2026-12-14_230729-replace-category-catalog-budget-buckets.md` (and this new plan file).

Do not stage unrelated untracked plan files; re-check `git status` before each commit and stage only the files named per task.

## Tasks

### Task 1: Narrow the month-tab header guard probe to A1:D1

**Objective:** The header guard validates only the four canonical cells in `A1:D1`, so tabs/templates with owner-managed columns E+ synchronize normally while wrong `A1:D` headers still fail fast before writes.

**Files:**
- Modify: `src/main/java/bank2sheets/sheets/GoogleSheetsClient.java`
- Modify: `src/test/java/bank2sheets/sheets/SheetsTestSupport.java`
- Modify: `src/test/java/bank2sheets/sheets/GoogleSheetsClientTest.java`
- Modify: `src/test/java/bank2sheets/MainCommandsTest.java`
- Validate: `src/test/java/bank2sheets/sheets/GoogleSheetsClientTest.java`, `src/test/java/bank2sheets/MainCommandsTest.java`

**Step 1: Establish expected behaviour**

- `HEADER_RANGE_SUFFIX` becomes `"!A1:D1"`; the header read requests only `A1:D1`. A response with the four canonical headers passes regardless of any owner content in E or later; no request reads or writes columns E+ (visible writes stay `!A1:D` / `!A2:D`).
- Existing strict validation stays: a short/missing/mismatched/reordered `A1:D` header still throws the same `unexpected header` message listing the four-column layout and reset instruction, before `repeatCell`, visible append/insert/update, or `_sync` append. `headerRow.size() != HEADER_VALUES.size()` and the per-cell `stringAt` comparisons remain; a missing trailing cell fails the size check or cell comparison.
- Javadoc in `GoogleSheetsClient` currently claims the probe is `A1:E1` and that a five-column tab with `Cuenta` is rejected; update those comments to state the `A1:D1` four-cell probe, owner-managed columns beyond D ignored/untouched, and wrong `A1:D` headers rejected. Error message text stays unchanged.
- Consequence to keep in mind for tests: a five-column header payload in a stub is no longer seen for the real probe if the stub returns extra cells; tests must model what the Sheets API returns for `A1:D1` (up to the first four cells) and assert the guard requests `!A1:D1`, not `!A1:E1`.

**Step 2: Add or update validation**

- `SheetsTestSupport.stubExistingMonth` (~line 99): change the header stub path from `!A1:E1` to `!A1:D1`.
- `GoogleSheetsClientTest`:
  - Update every header stub path from `!A1:E1` to `!A1:D1` (e.g. lines ~389–409, ~512, ~670, ~773–786, ~879).
  - Replace `appendRowsRejectsFiveColumnHeaderWithCuenta` (~`:389`) with an acceptance test, e.g. `appendRowsAcceptsOwnerColumnsBeyondCategory`: stub the existing month header at `!A1:D1` with `SheetsTestSupport.HEADER_JSON`, call `appendRows`, assert it succeeds (visible append and `_sync` ledger append are sent, no exception); assert the header read URL ends with `!A1:D1` and no request contains `!A1:E1`; assert the visible append body rows still have four values.
  - Add/keep a four-cell wrong-header rejection test for the append path (e.g. stub `{"values":[["Fecha","Descripción","Importe","Moneda"]]}` at `!A1:D1`) asserting `Bank2SheetsException` mentioning `unexpected header` and that no `repeatCell`, visible append, or ledger append request was sent.
  - Update `prependRowsRejectsLegacyHeader` (~`:773`): use a realistic four-cell non-canonical `A1:D` payload (e.g. `["Fecha","Descripción","Importe","Moneda"]`) and keep the assertions that no `insertDimension`, `PUT`, or `repeatCell` was sent.
- `MainCommandsTest`: update the header stub paths from `!A1:E1` to `!A1:D1` in `stubMonthSheet` (~`:1002`) and `enableBankingSyncInsertsPayrollIntoNewMonthTab` (~`:693`). Keep all other assertions/stubs unchanged. Sweep the whole test tree for any remaining `A1:E1` header references.
- `CategoryClassifierTest`, classifier behavior, and `Main.java` stay untouched.

**Step 3: Write minimal implementation**

- In `GoogleSheetsClient`: change `HEADER_RANGE_SUFFIX` to `"!A1:D1"`. Keep `HEADER_VALUES`, `ensureHeader`, `RANGE_SUFFIX`, `UPDATE_RANGE_SUFFIX`, the error message, and all other logic unchanged.
- Update the affected Javadoc in `GoogleSheetsClient` (class header ~`:56-61`, `appendRows` ~`:172-177`, `prependRows` ~`:202-207`, `ensureHeader` ~`:285-292`) to describe the `A1:D1` probe, owner-managed columns beyond D left untouched, and wrong `A1:D` headers rejected. Do not change production behavior beyond the constant.
- Update tests/stubs exactly as described in Step 2. Do not add new dependencies, test utilities, or files.

**Step 4: Run test to verify pass**

Run: `.\scripts\mvn.ps1 test` (owner: agent)
Expected: `BUILD SUCCESS`, 0 failures/errors/skips, JaCoCo 80% line-coverage gate met (including the new owner-column acceptance test, wrong-header rejection, and all existing sync/payroll/dedupe/idempotency tests).

**Step 5: Commit**

```powershell
git add src/main/java/bank2sheets/sheets/GoogleSheetsClient.java src/test/java/bank2sheets/sheets/SheetsTestSupport.java src/test/java/bank2sheets/sheets/GoogleSheetsClientTest.java src/test/java/bank2sheets/MainCommandsTest.java
git commit -m "fix: narrow month-tab header guard to A1:D1"
```

---

### Task 2: Record the A1:D1 guard rule in ADRs/docs and run the full validation gate

**Objective:** The `A1:D1` guard scope and owner-managed E+ columns are documented as dated ADR amendments and current-state docs, and the full suite, whitespace check, and docs sweep pass.

**Files:**
- Modify: `docs/ai/decisions/ADR-0014-single-account-four-column-tabs.md`
- Modify: `docs/ai/decisions/ADR-0008-four-column-layout-hidden-dedupe-ledger.md`
- Modify: `docs/ai/decisions/ADR-0010-first-sheet-as-month-tab-template.md`
- Modify: `docs/ai/decisions/ADR-0011-payroll-first-row-routing.md`
- Modify: `docs/ai/decisions/ADR-0012-deterministic-keyword-categorization.md`
- Modify: `docs/ai/architecture.md`
- Modify: `docs/ai/README.md`
- Modify: `README.md`
- Modify: `docs/ai/logs/2026-12.md`
- Validate: `README.md`, `docs/ai/architecture.md`, `docs/ai/README.md`, `docs/ai/decisions/ADR-*.md`, `docs/ai/logs/2026-12.md`

**Step 1: Establish expected behaviour**

- `ADR-0014` gains a dated amendment (2026-12-15) preserving the original text as history and superseding only the header-guard probe rule and its five-column rejection wording: the guard reads `!A1:D1` and validates exactly `Fecha, Movimientos, Descripción, Categoría`; owner-managed columns E+ (e.g. `Saldo / Movimiento`, dashboards) are never read or written by the app; writes stay `!A1:D` / `!A2:D`; tabs/templates with canonical `A1:D` pass regardless of E+ content, including legacy five-column `Cuenta` tabs whose E column is left untouched (historical rows keep it, new rows leave it blank); wrong/missing/short `A1:D` headers (e.g. `Importe`-era or six-column) still fail fast with the same reset message before any write; no migration, backfill, or reset is needed for this change. The superseded "guard probe must be at least one column wider than the layout it writes" rule and the 2026-12-14 rejection of five-column tabs/templates are explicitly noted as superseded.
- Add short dated amendments (2026-12-15) in the ADRs whose 2026-12-14 amendments state the `A1:E1` probe or five-column rejection, preserving original text as history and superseding only that wording:
  - `ADR-0008` 2026-12-14 amendment: guard probe is `!A1:D1`; extra columns beyond D are ignored/owner-managed.
  - `ADR-0010`: template requirement is canonical four-cell `A1:D` header; extra owner columns E+ are allowed and copied; a five-column template with canonical `A1:D` is no longer rejected.
  - `ADR-0011`: payroll prepend reuses the same `!A1:D1` header guard.
  - `ADR-0012`: guard probe is `!A1:D1`; the header-only guard caveat (no row-width validation) and no-backfill rule are unchanged.
- `docs/ai/architecture.md` (~`:54`, `:56`, `:59`): update the sheet-layout invariant to state the header guard probes `!A1:D1` and matches exactly the four canonical cells; remove the rule that the probe must be wider than the layout; state owner-managed columns E+ are allowed and never read/written; template requires canonical `A1:D` header (extra columns allowed); wrong `A1:D` headers are rejected with the reset instruction; keep all other layout/classification/dedupe/payroll/protection wording unchanged.
- `README.md` (`Google Sheets layout`, ~`:256` and the reset paragraph ~`:262`): state the app reads/writes only `A:D`, validates the four headers in `A1:D1`, and allows owner-managed extra columns E+ untouched (e.g. a `Saldo / Movimiento` column). Update the reset wording so it no longer says a legacy five-column `Cuenta` tab is rejected when its `A1:D` headers match; tabs with wrong `A1:D` headers (e.g. pre-rename `Importe` or older flat six-column) are still rejected and need the reset. Do not touch unrelated account-label examples (`Cuenta Nóminas`), payroll routing, or legacy-row guidance.
- `docs/ai/README.md`: update the status summary's header-guard wording from the `A1:E1` wider probe/five-column rejection to the `A1:D1` four-cell guard with owner-managed E+ columns allowed/untouched; do not rewrite unrelated history.
- `docs/ai/logs/2026-12.md`: append a short dated entry (2026-12-15) covering shipped behavior, docs updated, validation results, and pending human validation; preserve existing content.

**Step 2: Update validation by review**

- Sweep current-state docs, code comments, and tests for stale claims, e.g.:
  `Select-String -Path README.md,AGENTS.md,docs\ai\architecture.md,docs\ai\README.md,src\main\java\bank2sheets\sheets\GoogleSheetsClient.java,src\test\java\bank2sheets\sheets\GoogleSheetsClientTest.java -Pattern 'A1:E1|five-column|probe wider|one column wider|guard probe must|five-cell|rejected by the strict header guard'`
  Expected: no stale `A1:E1` probe or "probe wider than layout" or five-column-rejection claims in current-state docs, code comments, or tests; hits in historical ADR text/plans/log entries are legitimate history.
- Confirm `CategoryClassifier` and classifier behavior, `Main.java` wiring, writes/ranges (`A1:D`, `A2:D`), dedupe ledger, payroll routing, closed-month protection, date formatting, template duplication, and env-var docs are unchanged by this plan's commits.

**Step 3: Run full validation**

- Run: `.\scripts\mvn.ps1 test` (owner: agent)
- Expected: `BUILD SUCCESS`, 0 failures/errors, JaCoCo 80% line-coverage gate met.
- Run: `git diff --check` (owner: agent)
- Expected: no whitespace errors.

**Step 4: Human validation (real spreadsheet, not run specially by the agent)**

- On the owner's existing spreadsheet where `Diciembre 2026` (and `PLANTILLA`) has the canonical four headers in A:D plus owner columns such as E `Saldo / Movimiento`, run the next normal `sync` once (do not trigger extra dispatches just for validation; each bank access spends allowance): the header error is gone, new rows are appended in A:D with the expected values, E+ columns/formulas are untouched, existing rows are unchanged, and a repeat sync appends 0 new rows with no layout/header errors.

**Step 5: Commit**

```powershell
git add docs/ai/decisions/ADR-0014-single-account-four-column-tabs.md docs/ai/decisions/ADR-0008-four-column-layout-hidden-dedupe-ledger.md docs/ai/decisions/ADR-0010-first-sheet-as-month-tab-template.md docs/ai/decisions/ADR-0011-payroll-first-row-routing.md docs/ai/decisions/ADR-0012-deterministic-keyword-categorization.md docs/ai/architecture.md docs/ai/README.md README.md
git commit -m "docs: record four-column header guard scope"
```

If `docs/ai/logs/2026-12.md` has no unrelated changes at commit time, include it in the commit; otherwise commit only the new log entry after owner confirmation.

## Validation summary

| Validation | Owner | Command / procedure | Expected |
| --- | --- | --- | --- |
| Full suite + JaCoCo gate | agent | `.\scripts\mvn.ps1 test` | BUILD SUCCESS, 0 failures/errors, >= 80 % line coverage |
| Whitespace check | agent | `git diff --check` | clean |
| Stale-claim docs/code sweep | agent | `Select-String` command in Task 2 Step 2 | only historical ADR/plan/log hits |
| Next real-sheet sync with owner columns | human | Run normal `sync` on the spreadsheet with E `Saldo / Movimiento`; inspect header/rows/columns | new rows in A:D, E+ untouched, existing rows unchanged, repeat sync appends 0 rows |
