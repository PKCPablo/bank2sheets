# ADR-0014: Single bank account and four-column month tabs

- Status: accepted
- Date: 2026-12-14

## Context

The project had grown two features the owner no longer wants: multi-account support (`BANK2SHEETS_ACCOUNTS` accepted a comma-separated list, every appended row carried a `Cuenta` source-account label in column E) and the five-column month-tab layout that came with categorization (ADR-0012). The `Cuenta` column existed only to disambiguate rows from multiple accounts in one spreadsheet; with a single account it is dead weight, and the owner prefers the leaner four-column layout `Fecha, Movimientos, Descripción, Categoría`. Implemented by `docs/ai/plans/2026-12-14_220248-single-account-four-column-tabs.md` (Tasks 1-2: commits `bda21c0`, `8fb3fbe`).

## Decision

- **Single account:** `BANK2SHEETS_ACCOUNTS` accepts at most one `enablebanking:<uuid>[:label]` entry. Zero entries keep the existing `connect`/missing-config behaviour; more than one non-empty entry fails fast with an `IllegalArgumentException` saying only one account is supported. Blank/trailing commas parse as no account.
- **Label:** the optional `[:label]` stays in configuration only. It is never written to the sheet. In `fetch`, a non-blank label is the display name and avoids the `/sessions`/`/details` lookups (otherwise the provider display name, falling back to the account id); `sync` never resolves an account name at all.
- **Four-column layout:** every month tab has exactly four columns `Fecha, Movimientos, Descripción, Categoría` (`A:D`). Visible ranges are `!A1:D` (append), `!A2:D` (payroll prepend); the `_sync` ledger ranges are unchanged (`A1:B` / `A2:B`).
- **Header guard probes wider than it writes:** the shipped code reads the header probe at `!A1:E1` — one column wider than the `A:D` layout it writes — so an existing five-column tab (`... | Cuenta`) is genuinely detected against the real Sheets API instead of silently passing a four-cell read. Writes stay `!A1:D` / `!A2:D`. Rule for future changes: the guard probe must be at least one column wider than the layout it writes, so it is never mistaken for a layout width.
- **No migration:** existing five-column month tabs (and a five-column template first sheet) are rejected by the strict header guard with the one-time destructive reset instruction: delete/archive every Spanish month tab **and** the `_sync` tab, or point `GOOGLE_SPREADSHEET_ID` at a fresh spreadsheet; a template first sheet must carry the four-column header. The provider returns only ~90 days of history, so the reset can permanently drop older rows — accepted for this layout change.

## Alternatives considered

- **Keep multi-account + `Cuenta`:** rejected — the owner runs one account; the column and the per-account label maps are unused complexity.
- **Automatic migration (drop column E, rewrite headers):** rejected — the writer is append-only (ADR-0008) and never rewrites existing rows; a one-time owner reset is simpler.
- **Guard probe at `A1:D1` (as the plan body spelled it):** rejected during implementation — a four-cell probe cannot distinguish a five-column tab from a four-column one, so the probe was widened to `A1:E1` while writes stay `A:D`.

## Consequences

- The real spreadsheet needs a one-time destructive reset before the first sync of this version (delete/archive every month tab and `_sync`, or a fresh spreadsheet; template header must be the four columns). Older-than-~90-days history is lost.
- `.env` and the Actions secret `BANK2SHEETS_ACCOUNTS` must be updated to a single entry; a leftover second entry fails fast.
- The `Cuenta` column disappears from all new rows; existing tabs are not migrated.
- Multi-account support and the 2026-11-19 five-column amendment in ADR-0008 are superseded; the earlier layout/setup docs that documented them are historical.

## Validation

- Full suite: `.\scripts\mvn.ps1 test` BUILD SUCCESS, 0 failures/errors, JaCoCo 80% line gate met (Task 3).
- Real-spreadsheet reset and double `sync` (human, pending): four-column tabs, payroll still routed to next month at row 2, second run `appended 0 new row(s)`, no `Cuenta` column, closed-month protection intact.

## References

- Plan: `docs/ai/plans/2026-12-14_220248-single-account-four-column-tabs.md`
- Supersedes: the 2026-11-19 five-column amendment in `docs/ai/decisions/ADR-0008-four-column-layout-hidden-dedupe-ledger.md`, and the multi-account support documented in the earlier layout/setup docs (ADR-0005 2026-11-16 amendment label wording, ADR-0010 five-cell template header, ADR-0011 `A2:E` prepend, ADR-0012 five-cell guard)
- Invariants: `docs/ai/architecture.md` (single-account configuration, four-column layout, `A1:D1` four-cell header guard with owner-managed E+ columns allowed; the earlier guard-probe-wider rule is superseded by the 2026-12-15 amendment)
- User docs: `README.md` "Configuration" and "Google Sheets layout"

## Amendment (2026-12-15): header guard narrowed to `A1:D1` — owner-managed columns E+ allowed

Implemented by `plans/2026-12-15_004317-narrow-sheet-header-guard-to-four-columns.md` (Task 1 commit `946c714`). The original text above is kept unchanged as history; this amendment supersedes exactly four named items:

- The Decision bullet "Header guard probes wider than it writes" — including its "Rule for future changes: the guard probe must be at least one column wider than the layout it writes" sentence — is superseded in full.
- The five-column rejection wording in the "No migration" Decision bullet ("existing five-column month tabs (and a five-column template first sheet) are rejected by the strict header guard") is superseded.
- The Alternatives-considered bullet "Guard probe at `A1:D1` (as the plan body spelled it): rejected during implementation" is superseded.
- The Consequences reset bullet is narrowed: the destructive reset applies only to tabs with wrong/missing/short `A1:D` headers, not to tabs whose `A1:D` headers match.

The new rule: the header guard probes `!A1:D1` and validates exactly the four canonical cells `Fecha, Movimientos, Descripción, Categoría`; it stops reading at column D. Owner-managed columns E and later (e.g. a `Saldo / Movimiento` column, dashboards, formulas) are never read or written by the app; all writes stay `!A1:D` / `!A2:D`. Tabs and templates with canonical `A1:D` headers pass regardless of their E+ content — including legacy five-column `Cuenta` tabs, whose column E is left untouched (historical rows keep `Cuenta`, new rows leave E blank, and the E1 header is left as-is). Wrong, missing, short, or reordered `A1:D` headers (e.g. `Importe`-era or flat six-column headers) still fail fast with the same `unexpected header` `Bank2SheetsException` and reset instruction before any `repeatCell`, visible append/insert/update, or `_sync` append. No migration, backfill, or reset is needed for this change. The 2026-12-14 rejection of five-column tabs/templates is likewise superseded.
