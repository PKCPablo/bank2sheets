---
status: completed
created: 2026-12-17
task: 1/1
required_gates:
  architect_review: true
  memory_update: true
---

# Balance concept previous-month end routing Implementation plan

**Goal:** Add an optional `BANK2SHEETS_BALANCE_CONCEPT` environment variable that matches a configurable transaction concept and routes matching transactions made in month M to the previous month's tab (`M-1`), placing them at the end after existing rows, so a next-month balancing movement appears at the end of the month it balances.

**Architecture:** `AppConfig` gains a `balanceConcept` component read from `BANK2SHEETS_BALANCE_CONCEPT` and passed through the existing configuration/Actions-secret path. `Main.sync` normalizes the concept with the shared `TextNormalizer`, detects a matching non-payroll transaction, groups it into a `balanceByMonth` map keyed by `YearMonth.from(madeOn).minusMonths(1)`, and processes that map after the normal-row pass through the existing `appendNew(..., false, ...)` / `GoogleSheetsClient.appendRows` path, so the row fills the target month's first free `A:D` row after existing data. No new write primitive, dependency, display label, category rule, or dedupe format is added.

**Tech Stack:** Java 25, Maven 3.9.16, Gson 2.15.0, JUnit 6.1.3, JaCoCo 0.8.16, Spotless 3.12.0 (Palantir), SpotBugs 4.10.5.0.

**Scope classification:** `single-task`

## Discovery facts (verified 2026-12-17)

- Baseline: clean working tree at `95bf2f3`; latest full gate was `.\scripts\mvn.ps1 verify` -> BUILD SUCCESS with 185 tests, 0 failures/errors/skips, JaCoCo 80% line gate met, Spotless clean, SpotBugs 0 high-priority findings.
- **Configuration:** `AppConfig` (`src/main/java/bank2sheets/config/AppConfig.java`) is a record whose last component is currently `payrollConcept`; `fromEnv` reads `BANK2SHEETS_PAYROLL_CONCEPT`, `withProviderState` copies it, and the convenience constructor defaults it to blank. `AppConfigTest` has payroll default/read/preserve tests; `MainCommandsTest` has an `enableBankingConfig` helper building a canonical `AppConfig`. Adding a component requires updating the canonical constructor call sites (`git grep "new AppConfig("`).
- **Routing:** `Main.sync` normalizes `config.payrollConcept()` with `TextNormalizer.normalize`, matches with `isPayroll` (blank concept, positive amount, normalized description containing the concept), groups matches into `payrollByMonth` by `YearMonth.from(madeOn).plusMonths(1)` and all other rows into `byMonth`. It ensures all tabs from both key sets in ascending `YearMonth` order, then calls `appendNew` for payroll (prepend at row 2) followed by normal rows (`appendRows`), and aggregates the two passes into `appendedByMonth`.
- **Sheet placement:** `GoogleSheetsClient.appendRows` reads `A2:D` to locate the last populated `A:D` row and writes the next sorted batch to `A{start}:D{end}` via `values.update`; blank template rows with `E+` formulas count as no data, populated rows are never rewritten, and `E+` is never read or written. `prependRows` is the payroll row-2 path. Header and `_sync` ledger use `values.append`.
- **Concept matching:** `TextNormalizer.normalize` is public and shared by payroll, categories, aliases, and keyword rules (NFD diacritics stripped, lowercase, trim). `fetch` uses `isPayroll` only to display `NÓMINA`; it does not route transactions.
- **Environment/CI/docs:** `.env.example` and `.github/workflows/sync.yml` currently expose only `BANK2SHEETS_PAYROLL_CONCEPT` as an optional concept secret. `README.md`, `docs/ai/architecture.md`, and `AGENTS.md` document payroll routing; `docs/ai/decisions/ADR-0007-spanish-month-tab-persistence-key.md` records the payroll routing-key exception. The highest existing ADR is `ADR-0014`, so a new decision can use `ADR-0015`.
- **Test seams:** `MainCommandsTest` uses `FakeHttp`, `SheetsTestSupport`, and `stubMonthSheet`/visible-PUT prefix stubs; `FakeHttp.stubSequence` can model successive `A2:D` reads when a normal row is written before a balance row in the same month. Existing sync tests assert exact PUT ranges and order (`A2:D2`, `A3:D3`, etc.) and should be extended rather than bypassed.

## Decisions (resolved during planning)

- **Variable name:** `BANK2SHEETS_BALANCE_CONCEPT` (optional environment variable and optional GitHub Actions secret `BANK2SHEETS_BALANCE_CONCEPT`); blank or absent means the feature is off. No other new variable is added.
- **Match rule:** Compare `TextNormalizer.normalize(BANK2SHEETS_BALANCE_CONCEPT)` against `TextNormalizer.normalize(transaction.description())` as a case- and accent-insensitive substring. Unlike payroll's positive-credit restriction, balance matching applies to **any sign** (debit or credit); a balancing movement may be either. Cache/share a normalized-concept matching helper with payroll so the normalization logic is not duplicated.
- **Routing key:** A matching transaction made on date `M` is grouped by `YearMonth.from(madeOn).minusMonths(1)` (previous month) instead of its own month. Its displayed `Fecha` remains the real transaction date in the next month; the date is not rewritten to the target month.
- **End placement:** Process the balance pass after the normal-row pass in the same sync, using the existing `appendNew(..., false, ...)`/`appendRows` path. Normal rows fill first; balance rows then fill the next free `A:D` rows after all existing and same-run normal rows, so the balance row appears at the end of the target month tab. Existing populated rows are never rewritten. If a later sync appends a late normal row to that closed month, existing fill-after-data behavior applies and the newer row follows the balance row; persisting balance as a permanent pinned last row is out of scope.
- **Payroll precedence:** Evaluate payroll first. If a transaction matches both configured concepts, payroll wins (routes to `M+1` at row 2 and displays `NÓMINA`); the balance concept applies only to non-payroll matches. With `BANK2SHEETS_PAYROLL_CONCEPT` blank, balance matching works normally.
- **Display, classification, and dedupe:** No special display label is added. A balance match displays through the existing non-payroll description/alias path, classifies with the existing `CategoryClassifier`, keeps its raw-description-based `TransactionId`, and records its `_sync` ledger pair under the target previous-month tab. `fetch` is unchanged.
- **Tab creation:** Include `balanceByMonth` keys in the existing `monthsToEnsure` set so a balance-only target month is created from the template in chronological order. No new Sheets client method or write path is needed.
- **Manual year switch caveat:** The single configured spreadsheet remains in use. A January balance transaction targeting previous December writes to the current `GOOGLE_SPREADSHEET_ID`; automatic per-year/cross-spreadsheet routing is out of scope. Document this alongside the existing payroll January-1 switch note.
- **No migration:** Enabling the feature later does not move existing rows. A balance row previously written to its own month or another tab must be corrected manually; ledger entries and existing rows are not rewritten.
- **Out of scope:** Sign-specific balance matching, hardcoded concepts, special balance display text, category changes, dedupe changes, rewriting/reordering existing rows, automatic per-year routing, new runtime dependencies, and changes to the single-account model.

## Tasks

### Task 1: Add configurable balance-concept routing to the previous month end

**Objective:** `BANK2SHEETS_BALANCE_CONCEPT` is read from the environment, matching transactions are routed to the previous month's tab after normal rows, and the behavior is covered by tests, workflow/CI configuration, docs, ADR memory, and a dated log entry.

**Files:**
- Modify: `src/main/java/bank2sheets/config/AppConfig.java`
- Modify: `src/main/java/bank2sheets/Main.java`
- Modify: `src/test/java/bank2sheets/config/AppConfigTest.java`
- Modify: `src/test/java/bank2sheets/MainCommandsTest.java`
- Modify: `.env.example`
- Modify: `.github/workflows/sync.yml`
- Modify: `README.md`
- Modify: `docs/ai/architecture.md`
- Modify: `AGENTS.md`
- Modify: `docs/ai/decisions/ADR-0007-spanish-month-tab-persistence-key.md`
- Create: `docs/ai/decisions/ADR-0015-balance-concept-previous-month-routing.md`
- Modify: `docs/ai/logs/2026-12.md`
- Validate: `AppConfigTest`, `MainCommandsTest`, full `verify`, documentation checks

**Step 1: Establish expected behaviour**

- `AppConfig.balanceConcept()` defaults to `""`, reads `BANK2SHEETS_BALANCE_CONCEPT` verbatim from the environment, and survives `withProviderState`. Existing `payrollConcept` tests and constructor compatibility remain green.
- `Main.sync` computes a normalized balance concept with `TextNormalizer.normalize`; matching is case- and accent-insensitive substring matching against the normalized provider description and accepts either transaction sign. Blank/absent concept disables the feature with no additional grouping or writes.
- A balance-matching transaction dated in month `M` is grouped for `YearMonth.from(madeOn).minusMonths(1)`, retains its real `Fecha` (next-month date), and is not written to its own month tab. A target month with only balance rows is created from the template as usual.
- Payroll matching remains evaluated first and unchanged: a transaction matching both concepts stays payroll (`M+1`, row 2, `NÓMINA`). A non-payroll balance match keeps the normal description/alias display, effective category, and raw-description dedupe id; `fetch` remains unchanged.
- Pass order is payroll (prepend row 2), normal rows, then balance rows. With existing data or same-run normal rows in the target month, the balance row lands after them in the first free `A:D` row (for example normal row `A2:D2`, balance row `A3:D3`, with template `E+` untouched and populated rows not rewritten). Blank concept leaves all existing behavior and request shapes unchanged.
- `monthsToEnsure` includes balance target months, the `_sync` ledger records each balance transaction under the target month tab, and the synthetic appended-by-month summary counts it under the target month without changing the summary format.

**Step 2: Add or update validation**

- `AppConfigTest`:
  - Add `balanceConceptDefaultsToBlank`: `AppConfig.fromEnv(Map.of()).balanceConcept()` is `""`.
  - Add `readsBalanceConceptFromEnvironment`: `BANK2SHEETS_BALANCE_CONCEPT=EQUILIBRIO DE CUENTAS` is returned verbatim.
  - Add `withProviderStatePreservesBalanceConcept`: `withProviderState("sess-2")` keeps the configured balance concept alongside the existing payroll assertion.
- `MainCommandsTest`:
  - Extend the `enableBankingConfig` helper with a three-argument overload (`sessionId`, `payrollConcept`, `balanceConcept`); keep the existing overloads delegating with blank balance concept, and update canonical `AppConfig` constructor calls in the file.
  - Add `enableBankingSyncRoutesBalanceConceptToPreviousMonthEnd`: provider payload contains a normal transaction in the target month and a transaction matching `BANK2SHEETS_BALANCE_CONCEPT` dated in the next month (use a synthetic accented/case variant to prove normalization); configure a generic concept such as `EQUILIBRIO DE CUENTAS`; stub the target month header/`A2:D` reads and template metadata; run `sync`; assert exit 0, the normal row is written at `A2:D2` in the target month, the balance row is written at `A3:D3` in the target month with its original next-month `Fecha` and normal description/category, no balance row is written to the next month's tab, and the summary/ledger record the row under the target month. Use `FakeHttp.stubSequence` for the successive `A2:D` reads so both writes resolve to distinct free rows.
  - Add `enableBankingSyncBalanceConceptMatchesDebitsAndCredits` or equivalent focused unit/CLI coverage proving the any-sign decision (e.g. one debit and one credit matching the concept both route to `M-1`; or the test payload uses a debit matching the balance concept while payroll coverage keeps its credit-only rule).
  - Add `enableBankingSyncPayrollTakesPrecedenceOverBalanceConcept`: a positive credit matching both configured concepts routes to `M+1` row 2 and is not written to `M-1`; assert `NÓMINA` display remains.
  - Add or extend an off/blank test so existing sync tests (which leave `balanceConcept` blank) continue to assert date-month routing unchanged; verify no extra balance pass or extra requests when the feature is off.
  - Keep existing payroll, template-gap, doctor, protection, idempotency, and summary assertions green; update any request/helper setup affected by the new `AppConfig` component or test payload.
- `.github/workflows/sync.yml` docs check: `Select-String -Path .github/workflows/sync.yml -Pattern 'BANK2SHEETS_BALANCE_CONCEPT'` returns the new secret env line.
- Run focused tests:

```powershell
.\scripts\mvn.ps1 test '-Dtest=AppConfigTest,MainCommandsTest'
```

Then run:

```powershell
.\scripts\mvn.ps1 verify
```

Expected: all tests green above the 185-test baseline, JaCoCo 80% line gate met, Spotless clean, SpotBugs 0 high-priority findings, `BUILD SUCCESS`.

**Step 3: Write minimal implementation**

In `AppConfig`:

- Add `String balanceConcept` as the final record component, update the convenience constructor to default it to `""`, copy it in `withProviderState`, and read it in `fromEnv` with `env.getOrDefault("BANK2SHEETS_BALANCE_CONCEPT", "")`.
- Update the class Javadoc to describe the optional balance concept and its previous-month/end routing.
- Update every canonical `new AppConfig(...)` call site in tests/helpers for the new trailing argument.

In `Main`:

- In `sync`, compute normalized payroll and balance concepts with `TextNormalizer.normalize`; add `Map<YearMonth, List<SheetRow>> balanceByMonth = new TreeMap<>()`.
- In the transaction loop, compute `boolean payroll = isPayroll(transaction, payrollConcept)` and `boolean balance = !payroll && isBalance(transaction, balanceConcept)`. Add a shared helper such as `matchesConcept(Transaction, String)` that checks a non-blank normalized concept is contained in the normalized description; keep `isPayroll` requiring `amount().signum() > 0` and make `isBalance` delegate to the shared helper without a sign restriction.
- Group `payrollByMonth` by `YearMonth.from(madeOn).plusMonths(1)`, `balanceByMonth` by `YearMonth.from(madeOn).minusMonths(1)`, and normal rows in `byMonth` by the transaction month. Build the row with the existing display/classification logic (no special balance label).
- Add `balanceByMonth.keySet()` to `monthsToEnsure`. After the existing payroll and normal passes, call `appendNew(sheetsClient, balanceByMonth, false, appendedByMonth)` so balance rows land after normal rows using the existing template-gap `appendRows` path. Preserve payroll precedence, ledger order, summary line, and breakdown aggregation.
- Update `sync`/helper Javadocs to describe balance routing, any-sign matching, payroll precedence, previous-month target, end placement, and the blank-off behavior. Do not change `fetch` routing or display.
- Add a private normalized-balance helper only if it matches the existing payroll helper style; do not add a new client/write abstraction.

In `.env.example`:

- Add `BANK2SHEETS_BALANCE_CONCEPT=` with a concise comment: optional case- and accent-insensitive substring of the transaction concept; matching transactions dated in month M route to the previous month tab at the end; empty = off; use a generic placeholder, never a real personal concept.

In `.github/workflows/sync.yml`:

- Under the sync step `env:`, add `BANK2SHEETS_BALANCE_CONCEPT: ${{ secrets.BANK2SHEETS_BALANCE_CONCEPT }}` with a comment mirroring the payroll secret: unset/empty safely disables the feature.

In documentation and memory:

- `README.md`: add the configuration table row, local env-example line, scheduled-sync secrets row, and a concise **Balance routing (optional)** / layout explanation covering the variable name, any-sign normalized substring matching, `M-1` target, original next-month `Fecha`, payroll precedence, end placement after existing rows (preserving template `E+` formulas), blank-off behavior, no special display/category/dedupe change, and no automatic migration of existing rows. Update the year-switch note for a January balance transaction targeting previous December in the current spreadsheet.
- `docs/ai/architecture.md`: add `BANK2SHEETS_BALANCE_CONCEPT` to the configuration contract; add a routing invariant bullet documenting `minusMonths(1)`, any-sign matching, payroll precedence, `balanceByMonth` tab creation, post-normal write order, end placement, unchanged display/classification/dedupe/`fetch`, blank-off behavior, and the manual year-switch caveat; replace the stale "Apart from the optional payroll concept above, no new env var or routing logic exists" wording with both optional concepts.
- `AGENTS.md`: update the project-overview payroll exception sentence to mention the optional balance concept and previous-month end routing; keep the configuration/command guidance concise.
- `docs/ai/decisions/ADR-0007-spanish-month-tab-persistence-key.md`: append a dated `2026-12-17` amendment recording the second routing-key exception (`BANK2SHEETS_BALANCE_CONCEPT`, any sign, `minusMonths(1)`, end placement, payroll precedence, blank off, `fetch` unchanged) while preserving original text as history.
- Create `docs/ai/decisions/ADR-0015-balance-concept-previous-month-routing.md` recording context, decision, alternatives considered (hardcoded concept, positive-credit-only restriction, row-2/prepend placement, rewriting/reordering existing rows, automatic cross-year routing), consequences (enablement migration/no backfill, later late-row ordering, manual year-switch caveat, workflow secret wiring), validation, and references to this plan/ADR-0007/architecture.
- Append a dated `2026-12-17` section to `docs/ai/logs/2026-12.md` recording the shipped routing, validation results (actual `verify` test count), human validation pending for adding the GitHub secret and optionally verifying a real balance row, and commit placeholder; do not rewrite prior log entries.

**Step 4: Run test to verify pass**

Run the focused tests and full gate from Step 2, then:

```powershell
Select-String -Path .env.example,README.md,docs/ai/architecture.md,AGENTS.md,.github/workflows/sync.yml -Pattern 'BANK2SHEETS_BALANCE_CONCEPT'
Select-String -Path docs/ai/decisions/ADR-0007-spanish-month-tab-persistence-key.md,docs/ai/decisions/ADR-0015-balance-concept-previous-month-routing.md -Pattern 'BANK2SHEETS_BALANCE_CONCEPT|minusMonths\(1\)|previous month'
git diff --check
git status --short
```

Expected: focused tests and full `verify` pass (`BUILD SUCCESS`, all tests green above 185, JaCoCo 80% gate met, Spotless clean, SpotBugs 0 findings); the balance concept appears in both workflow/config and memory docs; ADR-0007 has a dated second routing exception and ADR-0015 exists; `git diff --check` is clean; only intended files are changed.

**Step 5: Commit**

Do not commit unless the user explicitly asks. If asked:

```powershell
git add src/main/java/bank2sheets/config/AppConfig.java `
        src/main/java/bank2sheets/Main.java `
        src/test/java/bank2sheets/config/AppConfigTest.java `
        src/test/java/bank2sheets/MainCommandsTest.java `
        .env.example .github/workflows/sync.yml `
        README.md docs/ai/architecture.md AGENTS.md `
        docs/ai/decisions/ADR-0007-spanish-month-tab-persistence-key.md `
        docs/ai/decisions/ADR-0015-balance-concept-previous-month-routing.md `
        docs/ai/logs/2026-12.md
git commit -m "feat: route balance concept to previous month end"
```

## Validation summary

After Task 1:

```powershell
.\scripts\mvn.ps1 test '-Dtest=AppConfigTest,MainCommandsTest'
.\scripts\mvn.ps1 verify
git diff --check
git status --short
```

Expected: all tests green above the 185-test baseline, JaCoCo line coverage gate met, Spotless clean, SpotBugs 0 high-priority findings, `BUILD SUCCESS`; clean diff check; only the intended source, test, workflow, and docs files changed.

## Validation ownership

| Validation | Owner | Command / procedure | Expected |
|---|---|---|---|
| Config helper tests | agent | `.\scripts\mvn.ps1 test '-Dtest=AppConfigTest'` | default blank, env read, and `withProviderState` preserve pass |
| Routing/placement tests | agent | `.\scripts\mvn.ps1 test '-Dtest=MainCommandsTest'` | balance routes to `M-1` at end, any sign, payroll precedence, blank off; existing payroll/template/summary/idempotency tests green |
| Full deterministic gate | agent | `.\scripts\mvn.ps1 verify` | all tests green, JaCoCo >= 80%, Spotless clean, SpotBugs 0 high-priority, `BUILD SUCCESS` |
| Workflow/CI config | agent + human | Check `.github/workflows/sync.yml` has the new secret env line; human adds `BANK2SHEETS_BALANCE_CONCEPT` to repository Actions secrets and optionally runs a disposable `workflow_dispatch` sync | unset secret safely disables; configured concept routes the balance row to the previous month end |
| Durable memory | agent | ADR-0007/0015, README, architecture, AGENTS, and log checks in Step 4 | variable/routing/placement documented in live docs and dated ADR/log entries |
| Real balance smoke | human | Optionally run a sync with `BANK2SHEETS_BALANCE_CONCEPT` configured for the owner concept and inspect the target month tab | balance row is at the end of the month it balances, with its real next-month date and `E+` formulas intact |

## Blocking gates and risks

- `architect_review: true` — new config surface, Actions secret wiring, a second routing-key exception, and end-of-month placement; the architect should confirm no conflict with ADR-0007/ADR-0011/ADR-0014 and confirm ADR-0015 plus the ADR-0007 amendment is the right memory shape.
- No blocking functional decisions after the resolved assumptions above. If the owner later wants the balance concept restricted to one sign or permanently pinned as the last row despite future late normal arrivals, treat that as a follow-up change rather than expanding this task.
- The main behavioral risk is pass ordering: balance rows must be processed after normal rows and use the existing `appendRows` free-row logic; test the two-write same-target case with sequential `A2:D` reads.
- The manual per-year spreadsheet switch remains unchanged; document the January/previous-December caveat instead of introducing cross-spreadsheet routing.
- Real bank/Actions secret validation is human-owned; automated tests use `FakeHttp` only.

## Deliberately out of scope

- Automatic per-year/cross-spreadsheet routing or changing the single-account model.
- Sign-specific balance filtering, hardcoded default concepts, new display labels, category rules, dedupe/id changes, or rewriting/reordering existing rows.
- Retroactive migration/backfill of balance rows already synced before this feature.
- Changes to `fetch` output, bank provider calls, or Google Sheets write-contract primitives beyond the existing routing/placement choice.
- New runtime dependencies, a new frontend/database, or unrelated documentation cleanup.

## Required gates

- `architect_review: true` — new environment variable/Actions secret, second routing-key exception (`M-1`), and end-of-month placement.
- `memory_update: true` — README, architecture, AGENTS, ADR-0007 amendment, new ADR-0015, and dated `docs/ai/logs/2026-12.md` entry are updated in Task 1.
