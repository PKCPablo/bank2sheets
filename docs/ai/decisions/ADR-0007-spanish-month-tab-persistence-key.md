# ADR-0007: Spanish month tab titles are the Google Sheets persistence key

- Status: accepted
- Date: 2026-11-16

## Context

`sync` previously appended transactions to tabs titled `YYYY-MM` (e.g. `2026-11`). The owner asked for Spanish month names (`Enero 2026`, `Febrero 2026`, ...) and ascending `Fecha` order. The tab title is the user-visible persistence key used to locate a month tab and to dedupe its rows, so changing it is a durable compatibility decision, not only a formatting change.

The plan `docs/ai/plans/2026-11-16_010003-spanish-month-tabs-ascending-dates.md` shipped the change. Existing `YYYY-MM` tabs may already contain history, and each spreadsheet is intended to cover one calendar year.

## Decision

- Canonical month-tab identity is `GoogleSheetsClient.tabTitle(YearMonth)` -> `"<Spanish month> <YYYY>"` (e.g. `Agosto 2026`), from an explicit locale-independent Spanish month list. `YearMonth` remains the internal routing/dedupe key.
- A1 ranges percent-encode the space (`'Agosto%202026'!A1:F`); `'`, `!`, `:` stay literal; no `URLEncoder`.
- Existing `YYYY-MM` tabs are not auto-migrated. The owner renames them manually (e.g. `2026-11` -> `Noviembre 2026`) to preserve history and per-tab dedupe; otherwise a new Spanish-named tab is created and provider history may be re-appended.
- One spreadsheet per calendar year is a manual operational switch: the owner updates `GOOGLE_SPREADSHEET_ID` in `.env` and the Actions secret before the first sync that returns new-year transactions (with the monthly cron, before the February 1 run). There is no automatic multi-spreadsheet routing or new environment variable.
- Each append sorts only the incoming batch by `Fecha` ascending (stable; same-day rows keep provider order). Existing rows are never rewritten, so a late-arriving transaction with an older date lands at the end of the tab (accepted).

## Amendment (2026-11-19): same-day ordering

Enable Banking's API reference documents no ordering guarantee for `GET /accounts/{account_id}/transactions`; the owner observed the list is newest-first (Gate H1, 2026-11-19: `fetch` printed 171 transactions with `madeOn` descending). To make same-date rows read chronologically (oldest movement first), `Main.sync` now reverses each account's fetched list (`List.reversed()`) before month grouping; `GoogleSheetsClient.appendRows` keeps its stable `Fecha`-ascending sort, so same-date rows keep the caller's (reversed) input order. Batch-ascending and append-only behavior are unchanged, and `fetch` still prints the raw provider order.

This amendment supersedes Decision bullet 5's parenthetical "(stable; same-day rows keep provider order)" — same-day rows now keep the caller's input order, which is reverse provider order. Consequences bullet 4 ("Ordering is batch-ascending only") is now incomplete: intra-day order is also defined, but only per batch. Risk: the provider direction is observed, not contractual — if Enable Banking changes ordering direction, same-day order flips and the reversal in `Main.sync` must be revisited. The chronological guarantee remains per-batch only: a late-arriving same-day row still lands at the end of the tab, after existing same-day rows. Original text below is kept as history (ADR-0008 amendment precedent).

## Amendment (2026-11-19): configured payroll routing and year switch

Implemented by `plans/2026-11-19_142527-payroll-first-row-next-month.md` (GitHub issue #19; ADR-0011). The original text above is kept as history. This amendment adds one configured exception to the month-tab routing key and changes the yearly switch timing only while that exception is enabled.

- **Payroll routing key exception:** when `BANK2SHEETS_PAYROLL_CONCEPT` is set (non-blank), a positive credit whose normalized `Descripción` contains the concept (case-insensitive) is routed to the `M+1` tab where M = `YearMonth.from(madeOn)`, and inserted at row 2 of that tab. All other rows keep `tab = YearMonth.from(madeOn)`. With the concept blank the routing is exactly the original rule; `fetch` is unchanged.
- **Placement exception:** a payroll row lands at row 2 (existing rows shift down) instead of at the end. This supersedes the "late-arriving rows land at the end" / "existing rows never rewritten" consequence for payroll rows only; existing rows are shifted, never value-rewritten, and normal rows remain append-only and date-ascending.
- **Year switch:** with the feature enabled, switch `GOOGLE_SPREADSHEET_ID` before the January 1 sync, because a December payroll routes to `Enero <next year>`; the original February 1 timing remains the default when the feature is off. The first sync against the new spreadsheet can recreate prior-month tabs there during the provider's ~90-day window.
- **Reference:** `decisions/ADR-0011-payroll-first-row-routing.md` (full decision) and the ADR-0008 dated amendment (narrow writer exception).

## Amendment (2026-12-17): configured balance routing to the previous month end

Implemented by `plans/2026-12-17_115622-balance-concept-previous-month-end-routing.md` (ADR-0015). The original text above is kept as history. This amendment adds a second configured exception to the month-tab routing key, mirroring the payroll exception in the opposite direction.

- **Balance routing key exception:** when `BANK2SHEETS_BALANCE_CONCEPT` is set (non-blank), a non-payroll transaction of **any sign** whose normalized `Descripción` contains the concept (case- and accent-insensitive) is routed to the `M-1` tab where M = `YearMonth.from(madeOn)`, keeping its real `Fecha` (the next-month date is not rewritten). All other rows keep `tab = YearMonth.from(madeOn)`. Payroll matching is evaluated first, so a transaction matching both concepts stays payroll (`M+1`, row 2). With the concept blank the routing is exactly the original rule; `fetch` is unchanged.
- **Placement exception (end, not row 2):** a balance row is appended after the normal-row pass via the regular `appendRows` free-row path, landing at the end of the target month's data (after existing and same-run normal rows); populated rows are never rewritten and template `E+` is untouched. Unlike the payroll exception, this does not shift existing rows.
- **Year switch:** no early-switch requirement is added. A January balance transaction targets the previous December, which is written into the current spreadsheet (the single configured `GOOGLE_SPREADSHEET_ID`); there is no automatic cross-spreadsheet routing.
- **Reference:** `decisions/ADR-0015-balance-concept-previous-month-routing.md` (full decision).

## Alternatives considered

- **Keep `YYYY-MM` titles:** rejected by the owner's requested naming.
- **Auto-rename existing tabs:** rejected to keep the change inside the Sheets writer and follow the existing no-auto-migration precedent for the legacy flat tab; manual rename is documented.
- **Read both old and new titles for dedupe:** rejected as extra complexity; manual rename is the migration path.
- **Automatically select a spreadsheet per year:** rejected; the owner chose a manual switch, so no new configuration or routing logic.

## Consequences

- Old `YYYY-MM` tabs are invisible to the new dedupe until renamed; an un-renamed tab can cause provider history to be re-appended into a new Spanish-named tab.
- If the owner misses the year-end spreadsheet switch, new-year tabs are created in the old spreadsheet.
- `tabTitle` is the single point of change for the title contract; future work must not add auto-rename, title fallbacks, or multi-spreadsheet routing without superseding this ADR.
- Ordering is batch-ascending only; globally re-sorting an existing tab is out of scope.

## Validation

- Full suite: 94 tests, 0 failures/errors; JaCoCo 80% line gate met.
- Docs checks: Spanish naming/order and the manual per-year switch are present; no live `YYYY-MM` naming claim in README/architecture.
- The real-spreadsheet smoke test (rename an old `2026-08` tab, confirm dedupe; verify rows 1 -> 30 and `appended 0` on rerun) remains a recommended human validation, not a code gate.

## References

- Plan: `docs/ai/plans/2026-11-16_010003-spanish-month-tabs-ascending-dates.md`
- Invariants: `docs/ai/architecture.md` (month-tab title/order/rename/per-year switch)
- User docs: `README.md` "Google Sheets layout"
