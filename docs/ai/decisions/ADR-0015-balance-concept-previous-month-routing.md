# ADR-0015: Balance concept routing to the previous month end

- Status: accepted
- Date: 2026-12-17

## Context

Some movements economically belong to the month before their booking date (e.g. a balancing adjustment booked on 05/10 that belongs to September's ledger). The owner wants those rows to appear in the previous month's tab, at the end of its data, without touching the payroll routing introduced by ADR-0011. Like payroll, the real matching text is personal, so it must stay in configuration and never be committed.

The plan `docs/ai/plans/2026-12-17_115622-balance-concept-previous-month-end-routing.md` shipped the change.

## Decision

- **Detection is configured, not hardcoded.** `BANK2SHEETS_BALANCE_CONCEPT` (environment variable / Actions secret) is an optional case- and accent-insensitive substring matched against the normalized `Descripción` (`TextNormalizer.normalize` on both sides, shared `matchesConcept` helper with payroll). Blank or absent = feature off (no extra grouping, no extra writes). Docs and tests use a generic placeholder (`EQUILIBRIO DE CUENTAS`); the real personal concept is never committed.
- **Matching applies to any sign.** Unlike payroll's positive-credit restriction, a balance movement may be a debit or a credit; `isBalance` delegates to the shared helper without a sign check.
- **Payroll precedence.** Payroll is evaluated first: a transaction matching both configured concepts stays payroll (`M+1` tab, row 2, `NÓMINA` display); the balance concept applies only to non-payroll matches.
- **Routing is the previous month.** A matching transaction dated in month M is grouped by `YearMonth.from(madeOn).minusMonths(1)` into `balanceByMonth` and keeps its real `Fecha` (the next-month date is not rewritten).
- **Placement is the end of the target month's data.** The balance pass runs after the payroll and normal-row passes in the same sync, reusing `appendNew(..., false, ...)` and the existing `appendRows` free-row path: the balance row lands in the first free `A:D` row after existing and same-run normal rows (e.g. normal row at `A2:D2`, balance row at `A3:D3`). Populated rows are never rewritten and template `E+` formulas are untouched. No new Sheets client method or write primitive was added.
- **Tab creation, ledger, and summary are unchanged in shape.** `balanceByMonth` keys join the chronologically pre-sorted `monthsToEnsure` set, so a balance-only target month is created from the template; the `_sync` ledger records each balance transaction under the target month tab; the appended-by-month summary counts it under the target month.
- **Display, classification, and dedupe are unchanged.** A balance match keeps the normal description/alias display, the deterministic `Categoría`, and the raw-description-based `TransactionId`; `fetch` is unchanged.

## Alternatives considered

- **Hardcoded concept:** rejected — the real matching text is personal and must not be committed; a hardcoded match would never fire for the owner's data.
- **Positive-credit-only restriction (payroll-style):** rejected — a balancing movement may be either sign; restricting to credits would miss half the use cases.
- **Row-2/prepend placement (payroll-style):** rejected — the owner asked for the balance row at the end of the previous month's data, not above it; prepending would also shift existing rows.
- **Rewriting/reordering existing rows to keep the balance row pinned last:** rejected — violates the append-only writer contract (ADR-0008); a later late-arriving normal row simply lands after the balance row (accepted).
- **Automatic cross-year routing:** rejected — the single configured spreadsheet remains in use; a January balance transaction targeting previous December writes into the current `GOOGLE_SPREADSHEET_ID` (manual year-switch caveat, documented in README/architecture).

## Consequences

- **No migration/backfill:** enabling the feature later does not move existing rows; a balance row previously written to its own month must be corrected manually (ledger entries and existing rows are not rewritten). Because dedupe is per `(tab, TransactionId)`, the first sync after enabling re-appends any balance-matching transaction still inside the provider window to `M-1` while the old date-month copy remains, creating a cross-tab duplicate until the owner deletes the old date-month row manually (keeping its `_sync` ledger entry); transactions aged out of the provider window cannot be recovered after deletion.
- **Later late-row ordering:** if a later sync appends a late normal row to that closed month, it lands after the balance row; persisting the balance row as a permanently pinned last row is out of scope.
- **Manual year-switch caveat:** a January balance transaction targets the previous December in the current spreadsheet; there is no automatic per-year routing.
- **Workflow secret wiring:** the scheduled sync reads the optional `BANK2SHEETS_BALANCE_CONCEPT` Actions secret; unset/empty safely disables the feature.

## Validation

- Focused: `.\scripts\mvn.ps1 test '-Dtest=AppConfigTest,MainCommandsTest'` — 56 tests, 0 failures/errors.
- Full gate: `.\scripts\mvn.ps1 verify` — BUILD SUCCESS, 192 tests, 0 failures/errors/skips, JaCoCo 80% line gate met, Spotless clean, SpotBugs 0 high-priority findings.
- New tests: `balanceConceptDefaultsToBlank`, `readsBalanceConceptFromEnvironment`, `withProviderStatePreservesBalanceConcept`, `enableBankingSyncRoutesBalanceConceptToPreviousMonthEnd` (normal `A2:D2` + balance `A3:D3` via sequential `A2:D` reads), `enableBankingSyncBalanceConceptMatchesDebitsAndCredits`, `enableBankingSyncPayrollTakesPrecedenceOverBalanceConcept`, `enableBankingSyncWithoutBalanceConceptKeepsDateMonthRouting`.
- Human validation pending: add the `BANK2SHEETS_BALANCE_CONCEPT` GitHub secret and optionally verify a real balance row lands at the end of the previous month's tab.

## References

- Plan: `docs/ai/plans/2026-12-17_115622-balance-concept-previous-month-end-routing.md`
- ADR-0007 dated amendment (2026-12-17): second routing-key exception
- Invariants: `docs/ai/architecture.md` (configuration contract, balance routing bullet, year-switch bullet)
- User docs: `README.md` "Google Sheets layout" (Balance routing (optional))
