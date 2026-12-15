# ADR-0012: Deterministic keyword categorization from a tracked catalog

- Status: accepted
- Date: 2026-11-19

## Context

GitHub issue #15 asked for automatic expense categorization of every synced transaction. The issue's original text is stale: it describes the six-column layout with `Moneda` and a visible `TransactionId`, but the repository has since moved to four columns plus the hidden `_sync` ledger (ADR-0008). The current visible layout before this change is `Fecha, Movimientos, Descripción, Cuenta`.

Enable Banking does expose `merchant_category_code` / `bank_transaction_code` per its API reference, but `EnableBankingClient` discards them and their BBVA population is unverified. The owner wants a deterministic, reviewable classification with no personal data in the repository. The plan `docs/ai/plans/2026-11-19_190709-categorize-transactions.md` shipped the change (Tasks 1-2: commits `a21751a`, `58da446`).

## Decision

- **Classification source:** deterministic keyword rules over the normalized `Descripción` plus the amount sign. MCC/bank codes are explicitly out of scope.
- **Catalog:** one tracked resource file, `src/main/resources/categories.tsv`, with one rule per line in the format `categoría<TAB>signo<TAB>keyword|keyword` (`#` comments and blank lines ignored; `signo` is `+` credits only, `-` debits only, `*` any). The catalog is a closed list; no free-text categories.
- **Matching:** whole-word, case- and accent-insensitive (NFD normalization strips diacritics, lowercase `Locale.ROOT`); rules are matched in file order and the first match wins, so specific categories precede the generic `Transferencias` rule.
- **Fallback:** unmatched transactions get the constant `Otros` — the category is never empty.
- **Scope:** rules are global (not per account); no new environment variable.
- **Column position:** `Categoría` is written in column D, before `Cuenta` in column E: `Fecha, Movimientos, Descripción, Categoría, Cuenta` (ranges `A1:E` / `A1:E1` / `A2:E`).
- **Personal data:** the file is public and versioned; never add an employer name or other personal concept. The payroll concept stays in `BANK2SHEETS_PAYROLL_CONCEPT`; generic merchant keywords live in the tracked catalog, never the reverse.

## Alternatives considered

- **MCC / bank transaction codes:** rejected — Enable Banking exposes them but `EnableBankingClient` discards them and BBVA population is unverified; using them would also couple the sheet layout to provider metadata.
- **Per-account rules:** rejected (YAGNI) — one account per spreadsheet is the deployment pattern; global rules suffice.
- **Free-text categories:** rejected — non-deterministic analytics; a closed list keeps the category column aggregatable.
- **Env-only rules:** rejected — not versioned, not reviewable; a tracked file ships in the JAR and is diffable.

## Consequences

- **One-time destructive reset:** the owner chose a full reset and re-sync over backfill — delete/archive every month tab **and** `_sync` (or use a fresh spreadsheet) before the first sync of this version. The provider returns only ~90 days, so older history is lost permanently; old history is not backfilled.
- **Header guard:** the strict guard now expects five cells (`Fecha, Movimientos, Descripción, Categoría, Cuenta`); a legacy four-column tab fails fast with the reset instruction. No legacy alias, no migration.
- **No new environment variable:** the catalog ships inside the fat JAR, so the scheduled workflow needs no new secret.
- **`_sync` and payroll routing untouched:** dedupe stays on exact `TransactionId` against the hidden ledger; payroll routing (`BANK2SHEETS_PAYROLL_CONCEPT`, next-month tab, row-2 prepend) is unchanged.
- **Eager catalog load (accepted failure mode):** `Main` loads `/categories.tsv` in a field initializer, so a broken or missing catalog fails **all** commands (`help`/`connect`/`fetch`/`sync`) before dispatch. Accepted because the catalog ships in the JAR — only a broken build triggers it.
- **Header-only guard:** `ensureHeader` reads only `A1:E1`; there is no row-width validation. The full reset (not backfill) is the only migration; a tab whose header is hand-edited to the five cells can pass while its existing data rows stay four-wide (misaligned), because the guard never inspects data rows.
- **Reset qualification (does not reopen resets):** ADR-0011 rejected a full tab/`_sync` reset as a payroll-migration path. This reset is a one-time owner-driven spreadsheet reset for the layout change; it permanently drops history older than the provider window and does **not** reopen resets as a general migration strategy — the append-only writer contract is unchanged.
- **Payroll consequence:** real payroll descriptions are employer names, so real salary rows may classify as `Otros`; only the synthetic `NOMINA` payload matches the generic catalog. Personal matching stays in `BANK2SHEETS_PAYROLL_CONCEPT`; generic merchant keywords live in the tracked catalog, never the reverse.
- **ADR-0003 trigger deferred:** ADR-0003 names categorization as the moment to extract a use case from `Main`. `Main` stays the composition root — one field + one call is not concrete pain — so the deferred trigger remains deferred.

## Validation

- Full suite green with the JaCoCo 80% line gate (agent): classifier unit tests (`CategoryClassifierTest`), sheets client tests, and `MainCommandsTest` routing/idempotency cases.
- Real-spreadsheet reset and double sync (human, pending): delete/archive every month tab and `_sync` (or use a fresh spreadsheet), fix/delete a four-column template first sheet, run `sync` twice — rows show the five columns with non-empty categories, second run `appended 0 new row(s)`; older-than-provider-window history is lost.

## References

- Plan: `docs/ai/plans/2026-11-19_190709-categorize-transactions.md`
- Issue: GitHub issue #15
- Amends: `docs/ai/decisions/ADR-0008-four-column-layout-hidden-dedupe-ledger.md` (five-column layout, dated amendment)
- Related: `docs/ai/decisions/ADR-0010-first-sheet-as-month-tab-template.md` (template must carry the five-cell header)
- Related: `docs/ai/decisions/ADR-0011-payroll-first-row-routing.md` (payroll routing unchanged; reset qualification)
- Related: `docs/ai/decisions/ADR-0003-no-formal-hexagonal-architecture.md` (use-case extraction trigger deferred)
- Invariants: `docs/ai/architecture.md` (five-column layout, categorization invariant)
- User docs: `README.md` "Google Sheets layout"

## Amendment (2026-12-14): four-column layout — see ADR-0014

Implemented by `plans/2026-12-14_220248-single-account-four-column-tabs.md` (ADR-0014). The original text above is kept unchanged as history; its five-column layout, five-cell guard, and `A1:E`/`A1:E1`/`A2:E` range references are superseded.

`Categoría` is now the last visible column: the layout is four columns `Fecha, Movimientos, Descripción, Categoría` (ranges `A1:D` / `A2:D`; header guard probe at `A1:E1`, one column wider than the written layout so existing five-column tabs are genuinely detected). The strict guard expects exactly those four cells; a five-column tab (including a five-column template first sheet) fails fast with the destructive reset instruction. The classifier itself, the `Otros` fallback, the header-only guard caveat (no row-width validation), and the no-backfill rule are unchanged.

## Amendment (2026-12-14): closed budget-bucket category catalog

Implemented by `plans/2026-12-14_230729-replace-category-catalog-budget-buckets.md` (Task 1 commit `91016c5`). The original text above and the earlier amendments are kept unchanged as history; this amendment supersedes only the category vocabulary and the rule examples (the old catalog's categories and keyword groupings). The classifier mechanics are unchanged: deterministic first-match rules over the normalized `Descripción` plus the amount sign, whole-word case- and accent-insensitive matching, no env var, no MCC/bank codes, global (not per-account) rules, and the `Otros` fallback for unmatched rows.

The tracked `src/main/resources/categories.tsv` now uses a closed 13-label set — `Trabajo`, `Alquiler`, `Suministros`, `Internet`, `Comida`, `ComFuera`, `Actividades`, `Gym`, `Transporte`, `Peluquero`, `Seguro`, `Puntual`, `Ahorro` — plus the `Otros` fallback. Meanings: `Trabajo` = work income (positive), `Alquiler` = rent paid, `Suministros` = utilities (electricity/gas/water), `Internet` = phone/fiber bills, `Comida` = groceries, `ComFuera` = restaurants/takeaway, `Actividades` = leisure/subscriptions/hobbies, `Gym` = gym, `Transporte` = transport, `Peluquero` = hairdresser/barber, `Seguro` = insurance, `Puntual` = sporadic one-off expenses, `Ahorro` = savings/investment movements (any sign). The old rules were best-fit remapped or dropped: `Suministros` is split into utilities (`Suministros`) vs telecom (`Internet`); `Supermercado` → `Comida`; `Restaurantes` → `ComFuera`; `Suscripciones` → `Actividades`; `Seguros` → `Seguro`; `Nómina` and old `Ingresos` credits → `Trabajo`. The `Impuestos`, `Salud`, `Compras`, `Educación`, and `Transferencias` keyword groups are dropped — their descriptions fall to `Otros` for later refinement. `Puntual` and `Ahorro` gained keyword rules for explicit matching; new keywords can be added later by editing the TSV. No free-text or per-account rules.

**No backfill / no reset:** existing rows keep their old categories; only rows synced after this change use the new labels. No spreadsheet reset, no header-guard change, and no row migration is needed for this change — the header guard and layout are exactly as amended on 2026-12-14 (four columns, `A1:E1` probe).

## Amendment (2026-12-15): header guard probe narrowed to `A1:D1` — see ADR-0014

Implemented by `plans/2026-12-15_004317-narrow-sheet-header-guard-to-four-columns.md` (ADR-0014 2026-12-15 amendment; Task 1 commit `946c714`). The original text above and the earlier amendments are kept unchanged as history; this amendment supersedes exactly two items: (a) the header-guard probe wording of the first 2026-12-14 amendment ("header guard probe at `A1:E1`, one column wider than the written layout so existing five-column tabs are genuinely detected … a five-column tab (including a five-column template first sheet) fails fast with the destructive reset instruction"), and (b) the closing parenthetical of the budget-bucket amendment's "No backfill / no reset" line ("the header guard and layout are exactly as amended on 2026-12-14 (four columns, `A1:E1` probe)").

The header guard now probes `!A1:D1` and validates exactly the four canonical cells `Fecha, Movimientos, Descripción, Categoría`; it stops reading at column D. Owner-managed columns E+ are never read or written, and all writes stay `A1:D` / `A2:D`. Tabs and templates with canonical `A1:D` headers pass regardless of their E+ content — including legacy five-column `Cuenta` tabs, whose column E is left untouched (historical rows keep `Cuenta`, new rows leave E blank). Wrong, missing, short, or reordered `A1:D` headers still fail fast with the reset instruction before any write. The header-only guard caveat (no row-width validation) and the no-backfill rule are unchanged: existing rows keep their old categories and no reset is needed for this change.

## Amendment (2026-12-15): fallback renamed from Otros to Puntual

Implemented by `plans/2026-12-15_011317-rename-fallback-otros-to-puntual.md` (Task 1 commit `dc0e5fd`). The original text above and the earlier amendments are kept unchanged as history; this amendment supersedes only the fallback label and the redundant `Puntual` keyword rule. `CategoryClassifier.FALLBACK_CATEGORY` is now `Puntual`: `Puntual` is the single catch-all (*cajón desastre*) label, and the explicit `Puntual - puntual|imprevisto|extraordinario` rule is removed from `categories.tsv` as redundant (its keywords still resolve to `Puntual` via the fallback). The closed emitted set is the 13 labels `Trabajo, Alquiler, Suministros, Internet, Comida, ComFuera, Actividades, Gym, Transporte, Peluquero, Seguro, Puntual, Ahorro` — 12 dedicated rules plus the `Puntual` fallback; `Otros` is no longer emitted for new rows. Classifier mechanics (deterministic first-match, sign filter, whole-word case- and accent-insensitive matching, no env var, no MCC/bank codes, global rules), the no-backfill/no-reset rule (existing rows keep their old labels, including historical `Otros`), the four-column layout, and `fetch`/dedupe are unchanged.
