# ADR-0011: Payroll is routed to the next month's tab and inserted as its first data row

- Status: accepted
- Date: 2026-11-19

## Context

The owner's salary is paid at the end of month M but belongs economically to month M+1, so it should appear as the first movement of the `M+1` tab, not buried at the end of the `M` tab. GitHub issue #19 asked for exactly that: a payroll transaction opens the next month's tab at row 2, shifting existing rows down.

The real payroll description is the employer name, not the word "nómina" — an owner-run `fetch` on 2026-11-19 returned 172 transactions for one account (2026-08-25..2026-11-19) with the payroll concept (employer name, amount 1599.80) on 27/08, 29/09 and 29/10, and no transaction description contains "nómina". A hardcoded match would never fire, and the real employer name must not be committed to the repository. The plan `docs/ai/plans/2026-11-19_142527-payroll-first-row-next-month.md` shipped the change (Tasks 1-2: commits `b778f56`, `137c6db`).

## Decision

- **Detection is configured, not hardcoded.** `BANK2SHEETS_PAYROLL_CONCEPT` (environment variable / Actions secret) is an optional case-insensitive substring matched against the normalized `Descripción` (`Transaction.description()`), only for positive credits. Blank or absent = feature off. Docs and tests use a generic placeholder (`ACME S.L.`); the real employer name is never committed.
- **Routing is next month.** A detected payroll dated in month M is grouped by `YearMonth.from(madeOn).plusMonths(1)` (`27/08` -> `Septiembre 2026`), matching the owner's rule that salary paid at the end of month M belongs to M+1. The payroll date precedes every movement of the target month, so the tab stays ascending by `Fecha`.
- **Placement is strictly row 2.** `GoogleSheetsClient.prependRows` inserts the new payroll rows at index 1 with one `insertDimension` batchUpdate (`dimension: ROWS`, `startIndex: 1`, `endIndex: 1+n`, `inheritFromBefore: false`), then writes `A2:D` with `values.update` (`USER_ENTERED`), shifting existing rows down. Existing rows are shifted, never rewritten. The existing header guard (`A1:D1`) runs before any insert; a legacy header throws before any write. The `_sync` ledger is appended only after the visible write succeeds (ledger-after-visible-write, as in `appendRows`).
- **Ordering within a sync:** payroll months are processed before normal months, so the payroll sits at row 2 before any normal rows are appended to the same tab. Normal rows keep the date-month grouping and the unchanged `appendRows` path; `fetch` is unchanged.
- **Idempotency is unchanged:** an id already present in the target tab's `_sync` ledger inserts nothing; a second sync appends 0 rows and does not move the payroll row.
- **Feature off by default:** with no concept configured, behavior and HTTP calls are identical to before.
- **Protection compatibility:** `insertDimension`/`values.update` are ordinary editor writes, so ADR-0009's `warningOnly` protection does not block them and the protection remains in place. A late payroll dated in a completed month shifts the next-month tab's rows.

## Alternatives considered

- **Hardcoded "nómina" match:** rejected — the real payroll description is the employer name; a hardcoded match would never fire.
- **Same-month insertion (row 2 of the `M` tab):** rejected — the owner's rule is that end-of-month salary belongs to M+1.
- **Tab rewrite (read, reorder, rewrite the whole tab):** rejected — it would rewrite every existing row, breaking the append-only contract far more broadly than needed.
- **Automatic migration of historical payroll rows:** rejected — the feature does not move existing rows; the owner deletes the wrongly placed rows manually (their `_sync` ids stay) and the next sync re-inserts them correctly.
- **Full tab/`_sync` reset as the migration path:** rejected — the observed provider window is ~90 days, so a reset could drop older history permanently.

## Consequences

- **Narrow append-only exception (ADR-0008):** the writer remains append-only for normal rows, but `prependRows` reintroduces `PUT`/`values.update` — only for newly inserted payroll rows at `A2:D`. Existing rows are shifted by the insert, never rewritten. Any future broadening needs another supersession.
- **Partial-failure blank row:** an insert that succeeds followed by a failed update leaves a blank row and no ledger entry (the run exits 1); the owner may need to remove the blank row before retrying, and a retry can insert another row.
- **Manual migration:** enabling the feature on an existing sheet requires the one-time surgical cleanup described in the README (delete wrongly placed payroll rows, keep `_sync` ids, then sync).
- **Year-boundary switch timing:** a December payroll routes to `Enero <next year>`, so with the feature enabled the manual `GOOGLE_SPREADSHEET_ID` switch must happen before the January 1 sync (previously before February 1). The first sync against the new spreadsheet can recreate prior-month tabs there during the provider's ~90-day window.
- **Provider window:** payroll rows older than the returned window cannot be retrofitted.
- **Substring false positives:** a generic concept substring could match non-payroll credits; the owner chooses a specific enough concept.

## Validation

- Full suite green with the JaCoCo 80% line gate (Tasks 1-2 carried the code tests: `GoogleSheetsClientTest` prepend cases, `AppConfigTest` config cases, `MainCommandsTest` routing/idempotency/December→January/new-tab cases).
- Docs checks: `BANK2SHEETS_PAYROLL_CONCEPT` present in README table, `.env.example`, workflow env, and architecture config; row-2/next-month/January-1 rules present; no trailing whitespace.
- Human validations pending: real concept in `.env`/Actions secret, one-time cleanup, disposable-sheet smoke, year-boundary switch, Actions `workflow_dispatch` (see the plan's validation table).

## References

- Plan: `docs/ai/plans/2026-11-19_142527-payroll-first-row-next-month.md`
- Issue: GitHub issue #19
- Amends: `docs/ai/decisions/ADR-0007-spanish-month-tab-persistence-key.md` (routing-key exception and January 1 switch, dated amendment)
- Amends: `docs/ai/decisions/ADR-0008-four-column-layout-hidden-dedupe-ledger.md` (narrow append-only/`PUT` exception, dated amendment)
- Related: `docs/ai/decisions/ADR-0009-warning-only-protection-for-closed-month-tabs.md` (protection compatibility, unchanged)
- Invariants: `docs/ai/architecture.md` (payroll routing bullet, append-only exception, yearly-switch timing)
- User docs: `README.md` "Google Sheets layout" (payroll routing, enabling on an existing sheet, year switch)

## Amendment (2026-11-19): five-column prepend range

Implemented by `plans/2026-11-19_190709-categorize-transactions.md` (GitHub issue #15; ADR-0012). The original text above is kept unchanged as history; this amendment supersedes its live `A2:D` and `A1:D1` references.

The payroll prepend now writes the newly inserted cells at `A2:E` (`values.update`, `USER_ENTERED`) because the visible layout is five columns `Fecha, Movimientos, Descripción, Categoría, Cuenta` — the inserted payroll row carries a `Categoría` in column D (the classifier's output or `Otros`) and `Cuenta` in column E. The header guard reads `A1:E1` and expects the five cells. The insert mechanics (`insertDimension` at index 1, rows shifted never rewritten), the ledger-after-visible-write order, routing to `YearMonth.from(madeOn).plusMonths(1)`, protection compatibility, and the January 1 switch timing are unchanged. The "Full tab/`_sync` reset as the migration path" alternative remains rejected for payroll migration; the one-time 2026-11-19 reset is a separate owner-driven layout reset (ADR-0012) and does not reopen resets as a general strategy.

## Amendment (2026-12-14): four-column prepend range — see ADR-0014

Implemented by `plans/2026-12-14_220248-single-account-four-column-tabs.md` (ADR-0014). The 2026-11-19 amendment above is kept unchanged as history; its `A2:E` range and five-cell guard references are superseded.

The payroll prepend now writes the newly inserted cells at `A2:D` (`values.update`, `USER_ENTERED`) because the visible layout is four columns `Fecha, Movimientos, Descripción, Categoría` (no `Cuenta`). The header guard probes `A1:E1` (one column wider than the written `A:D` layout) and expects the four cells. The insert mechanics (`insertDimension` at index 1, rows shifted never rewritten), the ledger-after-visible-write order, routing to `YearMonth.from(madeOn).plusMonths(1)`, protection compatibility, and the January 1 switch timing are unchanged.

## Amendment (2026-12-15): payroll prepend reuses the `A1:D1` header guard — see ADR-0014

Implemented by `plans/2026-12-15_004317-narrow-sheet-header-guard-to-four-columns.md` (ADR-0014 2026-12-15 amendment; Task 1 commit `946c714`). The original text above and the earlier amendments are kept unchanged as history; this amendment supersedes only the header-guard probe wording of the 2026-12-14 amendment immediately above ("The header guard probes `A1:E1` (one column wider than the written `A:D` layout)").

The payroll prepend reuses the same header guard as `appendRows`: it probes `!A1:D1` and validates exactly the four canonical cells `Fecha, Movimientos, Descripción, Categoría`, stopping at column D. Owner-managed columns E+ are never read or written; the prepend still writes only the newly inserted `A2:D` cells. Wrong, missing, short, or reordered `A1:D` headers still throw before any insert. The insert mechanics (`insertDimension` at index 1, rows shifted never rewritten), the ledger-after-visible-write order, routing to `YearMonth.from(madeOn).plusMonths(1)`, protection compatibility, and the January 1 switch timing are unchanged.

## Implementation note (2026-12-16)

Month tabs are now ensured in ascending `YearMonth` order for the union of payroll-target and normal months before any write (`GoogleSheetsClient.ensureMonthTab` called from `Main.sync`), so payroll months no longer create their tabs ahead of earlier normal-only months; newly created tabs appear chronologically. Payroll still writes before normal rows within a tab (row-2 prepend), and existing tab order is never changed.

## Amendment (2026-12-16): direct row-2 write when row 2 is empty

`prependRows` now probes `!A2:D2`: when the first data row is missing or entirely blank, the sorted payroll rows are written directly at `A2:D` with `values.update` (`USER_ENTERED`) and no `insertDimension` (so existing row-2 template formatting/formulas are preserved). Only when row 2 already has data does it insert `rows.size()` rows at index 1 (`insertDimension` with `inheritFromBefore=false`, shifting existing rows down, never rewriting them) before updating `A2:D`. The header guard (`A1:D1`), Fecha format-before-write, and ledger-after-visible-write order are unchanged; the `A2:D2` read is the only new existing-row read.

## Amendment (2026-12-16): payroll display description

A transaction matching `BANK2SHEETS_PAYROLL_CONCEPT` (positive credit) now displays `NÓMINA` in the `Descripción` column and `fetch` JSON. Payroll detection still matches the provider-normalized description, `classifier.categorize` still uses that provider description, and dedupe ids still hash the raw provider description; the real employer name is never committed to the repository.

## Amendment (2026-12-16): accent-insensitive payroll matching

Payroll matching now normalizes both the configured concept and the provider description with the shared `TextNormalizer.normalize` (NFD diacritics stripped, lowercased with `Locale.ROOT`, trimmed), so accent differences no longer prevent matching: a configured `NÓMINA` matches a description like `ACME S.L. Nomina`, and a configured `NOMINA` matches `ACME S.L. NÓMINA`. The match still requires a non-blank concept, a positive amount, and the normalized concept as a substring of the normalized description. Routing to `YearMonth.from(madeOn).plusMonths(1)`, row-2 placement, the `NÓMINA` display, `_sync` dedupe ids, classification/aliases, and the header guard are unchanged. The original text above is kept as history.

## Amendment (2026-12-17): normal rows fill the first free A:D row

Normal rows now use the first-free-`A:D` `values.update` path instead of `values.append` after template rows: `appendRows` reads `A2:D` to locate the first free `A:D` row and writes `A{start}:D{end}` with `USER_ENTERED`, so normal rows start after existing data (row 3 when payroll is at row 2). Payroll routing (`YearMonth.from(madeOn).plusMonths(1)`), row-2 placement (`prependRows` direct `A2:D` update when row 2 is empty, `insertDimension` + `A2:D` update when occupied), the `NÓMINA` display, classification/aliases, `_sync` dedupe ids, the header guard, and ledger-after-visible-write are unchanged. Populated rows are never rewritten and `E+` formulas/formatting are untouched. The original text above stays as history.
