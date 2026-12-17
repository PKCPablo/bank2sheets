# ADR-0008: Four-column month tabs with DD/MM/YYYY dates and a hidden `_sync` dedupe ledger

- Status: accepted (superseded in part by the dated Amendments (2026-11-18, 2026-11-19, 2026-12-14, 2026-12-15) at the end of this document; the 2026-11-19 five-column amendment below superseded the four-column layout itself, and the first 2026-12-14 amendment below that supersedes the five-column layout in favour of the four-column `Fecha, Movimientos, Descripción, Categoría` layout — see ADR-0014; a second 2026-12-14 amendment fixes the `Fecha` display format; the 2026-12-15 amendment narrows the header guard probe to `A1:D1`)
- Date: 2026-11-16

## Context

Month tabs previously carried six columns (`Fecha`, `Descripción`, `Importe`, `Moneda`, `TransactionId`, `Cuenta`), with dedupe reading ids from the visible `E2:E` range of each month tab. The owner asked for a cleaner visible layout: only the human-relevant columns, with the transaction id kept out of the sheet. Idempotency must stay exact (provider `TransactionId`), and dates should read naturally in Spanish format. The plan `docs/ai/plans/2026-11-16_013743-four-column-sheet-layout-hidden-dedupe-ledger.md` shipped the change (Tasks 1-2: commits `c80cce4`, `cc827f0`).

## Decision

- Every month tab has exactly four columns: `Fecha`, `Importe`, `Descripción`, `Cuenta` (ranges `!A1:D` / `!A1:D1`). The visible `TransactionId` and `Moneda` columns are gone.
- `Fecha` is written as `DD/MM/YYYY` text (`valueInputOption=RAW` keeps it literal, not a date-typed cell). Batch ordering sorts on the underlying `LocalDate`, never on the formatted string.
- Dedupe moves to a hidden helper tab `_sync` (created on demand with a hidden `addSheet`) holding `Tab | TransactionId` pairs. One `'_sync'!A:B` read per client run; ids are appended to `'_sync'!A2:B` only after the visible month-tab append succeeds. The visible append always precedes the ledger append.
- A tab whose existing header does not match the four expected cells is rejected with a `Bank2SheetsException` carrying the reset instruction; no header is appended to a legacy tab and no in-place migration runs. The owner resets before the first post-upgrade sync: delete/archive every existing Spanish month tab **and** the `_sync` tab (or point `GOOGLE_SPREADSHEET_ID` at a fresh spreadsheet). The reset is safe because `EnableBankingClient.fetch` pages all `BOOK` transactions with no date window, so provider history is fully re-fetched.
- The writer is append-only: the `PUT`/`updateValues` path (previously used only for the `F1 = "Cuenta"` backfill) is deleted.

**Partial supersession of ADR-0007:** the manual rename path (ADR-0007 Decision bullet 3, Consequences bullet 1) and the `!A1:F` range example (Decision bullet 2) are void — a renamed tab keeps its six-column header and is now rejected by the header guard. What still stands from ADR-0007: the Spanish tab title as persistence key, no auto-rename, batch-ascending order, and the manual per-year spreadsheet switch.

## Alternatives considered

- **Fingerprint dedupe** (hash of row contents): rejected — provider `TransactionId` is already stable and unique (`eb:`-prefixed); a fingerprint is lossier and harder to reason about.
- **Keep the visible `TransactionId` column**: rejected — the owner wanted the id out of the visible sheet; the hidden ledger preserves exact idempotency without it.
- **In-place migration of existing six-column tabs** (rewrite headers and drop columns): rejected — the writer is append-only by design and never rewrites existing rows; a one-time owner reset is simpler and safe because provider history is fully reproducible.

## Consequences

- The sheet gains a hidden `_sync` tab; owners see it in the spreadsheet UI (it is hidden, not deleted).
- A one-time reset is required before the first sync of this version; a legacy tab makes `sync` fail fast with the reset instruction. The reset must be **full**: delete `_sync` only together with every month tab (or use a fresh spreadsheet). Deleting only the month tabs while keeping `_sync` silently skips every row as an already-recorded duplicate; deleting only `_sync` is safe but may re-append duplicates.
- If the ledger append fails after the visible append, the run throws (exit 1) and a later run may duplicate rows — accepted over losing rows.
- `Moneda` is no longer persisted anywhere in the sheet; currency survives only in the `fetch` JSON output.
- No date-typed cells: `Fecha` is literal `DD/MM/YYYY` text, so Sheets date locale/format settings never affect it.
- The writer is append-only (`PUT` removed); future changes must not reintroduce row rewrites without superseding this ADR.

## Validation

- Full suite: 95 tests, 0 failures/errors; JaCoCo 80% line gate met.
- Docs checks: no stale six-column/`E2:E`/rename claims remain in `README.md`, `AGENTS.md`, or `docs/ai/architecture.md`; the four-column header, `DD/MM/YYYY`, `_sync`, and `Cuenta` are documented.
- The real-spreadsheet smoke test (full reset, `sync` twice → four-column tabs, `DD/MM/YYYY` dates, hidden `_sync`, second run `appended 0 new row(s)`) remains a pending human validation, not a code gate.

## References

- Plan: `docs/ai/plans/2026-11-16_013743-four-column-sheet-layout-hidden-dedupe-ledger.md`
- Supersedes (partially): `docs/ai/decisions/ADR-0007-spanish-month-tab-persistence-key.md`
- Invariants: `docs/ai/architecture.md` (month-tab layout, `_sync` ledger, legacy-header rejection)
- User docs: `README.md` "Google Sheets layout"

## Amendment (2026-11-18) — date-typed `Fecha` cells supersede the text-date decision

Implemented by `plans/2026-11-18_182437-date-typed-fecha-cells.md` (GitHub issue #18). This amendment supersedes exactly two parts of the original text above, which is kept unchanged as history:

- Decision bullet 2, first sentence only: "`Fecha` is written as `DD/MM/YYYY` text (`valueInputOption=RAW` keeps it literal, not a date-typed cell)." The same bullet's second sentence still stands: batch ordering sorts on the underlying `LocalDate`, never on the formatted string.
- Consequences bullet "No date-typed cells": `Fecha` is no longer literal `DD/MM/YYYY` text.

The new append contract: the visible month-row append uses `valueInputOption=USER_ENTERED` with `Fecha` sent as an ISO `yyyy-MM-dd` string, which Sheets parses into a date-typed cell whose display follows the spreadsheet locale (no number format or locale is set in code); `Descripción`/`Cuenta` are prefixed with one leading apostrophe (literal-text escape, not displayed); `Importe` remains a JSON number. The header row and both `_sync` appends (header and data) keep `valueInputOption=RAW`. `SheetRow` owns the cell representation; `GoogleSheetsClient` selects the option per append.

Unchanged and still in force: the append-only writer, the four-column layout, the hidden `_sync` ledger and its append order, the legacy six-column header rejection, and the six-column/`RAW`-era reset guidance. Existing rows written as `DD/MM/YYYY` text by older versions are **not** migrated or rewritten; mixed tabs (text-date rows above typed-date rows) are accepted, and a manual reset remains optional for the owner. The original Validation section's `DD/MM/YYYY` smoke expectation is superseded by the typed-cell human validation in the plan (typed `Fecha` cell, `=ISNUMBER` true, literal `=`-prefixed descriptions, mixed tab not rejected, second run appends 0). The title's `DD/MM/YYYY dates` wording is historical and intentionally unchanged.

## Amendment (2026-11-18) — visible `Importe` column renamed to `Movimientos`

Implemented by `plans/2026-11-18_210831-rename-importe-column-to-movimientos.md` (GitHub issue #20). This amendment supersedes the column name in Decision bullet 1 (`Fecha`, `Importe`, `Descripción`, `Cuenta` → `Fecha`, `Movimientos`, `Descripción`, `Cuenta`) and the amount-column name in the Amendment (2026-11-18) above (`Importe` remains a JSON number → `Movimientos` remains a JSON number); the original text is kept unchanged as history.

Header matching now expects `Movimientos` as the second cell: a tab with no header receives the `Fecha, Movimientos, Descripción, Cuenta` header under `RAW`, and a tab whose header matches appends normally. **No legacy alias exists**: a tab whose second cell is `Importe` is rejected by the existing fail-fast guard with the reset instruction (delete/archive the tab and `_sync`, or use a fresh spreadsheet); no migration code, CLI flag, or option was added. The `SheetRow` record component stays `importe` (internal, not user-visible) and the numeric semantics are unchanged: the amount is still serialized as a JSON number under the new column name.

Scoping of the first 2026-11-18 amendment: its clauses "mixed tabs are accepted" and "a manual reset remains optional" now apply only to tabs that already carry the `Movimientos` header. For pre-rename tabs whose second cell is `Importe`, the reset is required: the header guard rejects them before any row is inspected, and the owner deletes/archives the tab (and `_sync`, or uses a fresh spreadsheet).

## Amendment (2026-11-19): narrow `prependRows` exception for payroll

Implemented by `plans/2026-11-19_142527-payroll-first-row-next-month.md` (GitHub issue #19; ADR-0011). The original text above is kept as history.

The writer remains append-only for normal rows. `GoogleSheetsClient.prependRows` is the one narrow exception, used only for configured payroll rows: it inserts new rows at index 1 (`insertDimension`, `startIndex: 1`, `endIndex: 1+n`, `inheritFromBefore: false`) and `values.update`s only the newly inserted `A2:D` cells (`USER_ENTERED`); existing rows are shifted down by the insert, never value-rewritten. The header guard and the ledger-after-visible-write order are unchanged. This supersedes the "`PUT`/`updateValues` path is deleted" decision bullet and the corresponding "writer is append-only" consequence only for `prependRows`; any future broadening of `PUT`/row mutation requires another supersession. The original reset guidance above predates this feature: the owner's 2026-11-19 `fetch` returned ~90 days, so provider history is not fully re-fetched and a full reset can drop older history; do not use a full reset to migrate payroll rows (ADR-0011). See ADR-0011.

## Amendment (2026-11-19): five-column layout with `Categoría` in column D

Implemented by `plans/2026-11-19_190709-categorize-transactions.md` (GitHub issue #15; ADR-0012). The original text above and the earlier amendments are kept unchanged as history; this amendment supersedes the four-column decision bullets, the four-column header-guard/reset instructions, and the `A1:D` / `A1:D1` / `A2:D` range references throughout.

The visible month-tab layout is now five columns `Fecha, Movimientos, Descripción, Categoría, Cuenta`, with `Categoría` in column D (the deterministic classifier's output or the `Otros` fallback, ADR-0012) and `Cuenta` moved to column E. The ranges are `!A1:E` (append), `!A1:E1` (header guard), and `!A2:E` (payroll prepend). The strict header guard now expects exactly those five cells: a tab with no header receives the five-cell header, a matching tab appends normally, and a legacy four-column tab is rejected with the reset instruction — no legacy alias, no migration. The reset guidance applies to five-column tabs: delete/archive every month tab **and** `_sync` (or use a fresh spreadsheet) before the first sync of this version; if the first sheet is a template, update its header to five columns or delete it. The reset is destructive (the provider returns only ~90 days) and is a one-time owner-driven decision for this layout change, not a general migration strategy (ADR-0012). Everything else stands: `DD/MM/YYYY`→date-typed `Fecha` (per the first amendment), the `Movimientos` name, the hidden `_sync` ledger and its append order, the append-only writer with the narrow `prependRows` payroll exception, and warning-only protection.

## Amendment (2026-12-14): back to four columns, no `Cuenta` — see ADR-0014

Implemented by `plans/2026-12-14_220248-single-account-four-column-tabs.md` (ADR-0014). The original text above and the earlier amendments are kept unchanged as history; this amendment supersedes the 2026-11-19 five-column amendment immediately above.

The visible month-tab layout is again four columns, now `Fecha, Movimientos, Descripción, Categoría` (no `Cuenta`), with ranges `!A1:D` (append), `!A2:D` (payroll prepend) and a header probe at `!A1:E1` — one column wider than the written layout so existing five-column tabs are genuinely detected (the guard probe must always be at least one column wider than the layout it writes). A five-column tab (including a five-column template first sheet) is rejected by the strict header guard with the one-time destructive reset instruction; no migration. The `_sync` ledger ranges (`A1:B` / `A2:B`), the append-only writer with the narrow `prependRows` exception, date-typed `Fecha`, warning-only protection, and the ledger-after-visible-write order are unchanged. See ADR-0014 for the full decision, including the single-account configuration change that removes the `Cuenta` column's reason to exist.

## Amendment (2026-12-14): fixed `dd/mm/yyyy` display format for `Fecha` — second same-day amendment

Implemented by `plans/2026-12-14_230204-fixed-fecha-display-format.md` (commit `fdf5f29`). The original text above and the earlier amendments are kept unchanged as history; this amendment supersedes only the locale-dependent display clause of the first 2026-11-18 amendment ("display follows the spreadsheet locale (no number format or locale is set in code)"). It is distinct from the first 2026-12-14 amendment above (the ADR-0014 four-column layout change).

`Fecha` remains a date-typed cell sent as an ISO `yyyy-MM-dd` string under `USER_ENTERED`; only its display is now fixed. On every visible write to a month tab — normal `appendRows` and payroll `prependRows`, on both newly created and already-existing tabs — `GoogleSheetsClient.prepareWrite` sends one `batchUpdate` with a single `repeatCell` request that sets `userEnteredFormat.numberFormat` to `{type: DATE, pattern: "dd/mm/yyyy"}` on column A data rows (`startRowIndex: 1`, no `endRowIndex`, `endColumnIndex: 1`, `fields: "userEnteredFormat.numberFormat"`). The pattern is the Google Sheets number-format syntax (lowercase `mm` = month, zero-padded day and month, e.g. `05/01/2026`), not a Java `DateTimeFormatter` pattern. This overrides both the spreadsheet locale and any column-A date format inherited from the first-sheet template (ADR-0010 interplay); only `userEnteredFormat.numberFormat` is set, so other template formatting is preserved. There is no caching or dedupe of the format call: one idempotent `repeatCell` per visible write re-enforces the format even if the owner edits it between runs (a payroll tab receiving both prepend and append in one sync gets two calls).

Ordering and failure safety: the format call runs in `prepareWrite` after `ensureHeader` (so a legacy-header rejection sends no formatting write) and before the visible append/prepend (so a format failure writes no row values and no ledger entry). The append-only writer constraint is untouched: `repeatCell` is a fields-mask format write that never rewrites row values, so it does not broaden the narrow `prependRows` exception. Existing rows written as literal `DD/MM/YYYY` text by older versions are unaffected by a number format and are **not** migrated; tabs that receive no visible write are left untouched. One consequence of omitting `endRowIndex`: future column-A rows are pre-formatted, so a stray number typed in column A would render as a date.

## Amendment (2026-12-15): header guard probe narrowed to `A1:D1` — see ADR-0014

Implemented by `plans/2026-12-15_004317-narrow-sheet-header-guard-to-four-columns.md` (ADR-0014 2026-12-15 amendment; Task 1 commit `946c714`). The original text above and the earlier amendments are kept unchanged as history; this amendment supersedes only the header-guard probe wording of the first 2026-12-14 amendment immediately above ("a header probe at `!A1:E1` — one column wider than the written layout so existing five-column tabs are genuinely detected (the guard probe must always be at least one column wider than the layout it writes)") and its five-column rejection sentence.

The header guard now probes `!A1:D1` and validates exactly the four canonical cells `Fecha, Movimientos, Descripción, Categoría`; it stops reading at column D. Extra columns beyond D are owner-managed: the app never reads or writes columns E+, and all writes stay `!A1:D` / `!A2:D`. Tabs and templates with canonical `A1:D` headers pass regardless of their E+ content — including legacy five-column `Cuenta` tabs, whose column E is left untouched (historical rows keep `Cuenta`, new rows leave E blank). Wrong, missing, short, or reordered `A1:D` headers still fail fast with the same reset instruction before any write. No migration, backfill, or reset is needed for this change. Everything else in the first 2026-12-14 amendment stands: the four-column layout, the `_sync` ledger ranges, the append-only writer with the narrow `prependRows` exception, date-typed `Fecha`, warning-only protection, and the ledger-after-visible-write order.

## Amendment (2026-12-17): normal rows fill the first free A:D row instead of appending after template rows

Template month tabs can carry formulas/formatting in columns E and later (`E+`) down through blank `A:D` rows, so appending after the template block would leave visible gaps. `GoogleSheetsClient.appendRows` now reads `A2:D` to find the last non-empty row in `A:D` (blank/empty rows with `E+` formulas count as no data), then writes the sorted batch to `A{start}:D{end}` via `values.update`/`USER_ENTERED` — start row 2 when the tab is empty, 3 after a payroll row at row 2, otherwise after the last populated `A:D` row. Populated rows are never rewritten and `E+` is never read or written. The header row and the `_sync` ledger still use `values.append`; `prependRows` keeps the row-2 payroll path unchanged; ledger-after-visible-write and the `Fecha` format-before-write ordering are unchanged.

This supersedes this ADR's normal-row append-only statements and the `!A1:D` append range for normal rows; the original text above remains as history.
