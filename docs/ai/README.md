# AI Memory Index

This directory is a **router**, not a summary corpus. Read this file first, then load only the smallest relevant memory file.

Do **not** load all `docs/ai/**` by default.

## Repository Status

v1 MVP is implemented and validated: Enable Banking restricted production is the only provider, Sheets sync is idempotent per month tab (rows go to Spanish month tabs like `Enero 2026`, created on demand, appended in ascending date order; each tab has four columns `Fecha, Movimientos, Descripción, Categoría` with `Fecha` as a date-typed cell written via `USER_ENTERED` (ISO input, display app-enforced as the `dd/mm/yyyy` number format on every visible write to a month tab, new or existing, overriding locale/template column-A formats; the header guard probes `A1:D1` and matches exactly the four canonical cells, so tabs with wrong/missing/short `A1:D` headers (e.g. `Importe`-era or flat six-column) are rejected and require the one-time destructive reset; owner-managed columns E+ (e.g. `Saldo / Movimiento`) are allowed and never read or written). Each new row also carries a non-empty `Categoría` in column D from deterministic first-match rules in the tracked `categories.tsv` — the closed 13-label set `Trabajo, Alquiler, Suministros, Internet, Comida, ComFuera, Actividades, Gym, Transporte, Peluquero, Seguro, Puntual, Ahorro` with `Puntual` as the single catch-all fallback (no env var; ADR-0012 2026-12-15 amendment; new rows only — existing rows keep their old labels, including historical `Otros`), and dedupe runs on exact `TransactionId` via a hidden `_sync` ledger tab; a one-time owner reset of legacy tabs is required), and monthly sync is verified via the external `workflow_dispatch` trigger (no `schedule`; ADR-0013). Test suite green; JaCoCo 80% line gate met. Toolchain baseline: Java 25 LTS / JUnit 6 (2026-12-02); `mvn verify` is the full deterministic gate (Enforcer 3.7.0, JUnit/JaCoCo, Spotless 3.12.0 with Palantir 2.103.0, SpotBugs 4.10.5.0, fat JAR) and push CI `.github/workflows/verify.yml` runs `./mvnw -B -q verify` via the official Maven Wrapper pinned to Maven 3.9.16; text files are LF-normalized by `.gitattributes`. Latest change: payroll is written directly at row 2 when `A2:D2` is empty (no row insert/shift; template formatting preserved) and inserts a row only when row 2 is occupied (log 2026-12-16). Earlier: repeated internal spaces in displayed descriptions are collapsed to one space (log 2026-12-16). Earlier: month tabs are pre-created in ascending chronological order regardless of payroll routing (log 2026-12-16). Earlier: Maven wrapper, push CI, and LF normalization (log 2026-12-15). Earlier: the category fallback was renamed from `Otros` to `Puntual` (ADR-0012 2026-12-15 amendment, plan `2026-12-15_011317-rename-fallback-otros-to-puntual.md`, Task 1 commit `dc0e5fd`): unmatched new rows get `Puntual` (the single catch-all), `Otros` is no longer emitted, and existing rows keep their old labels. Earlier: the project is single-bank-account with four-column month tabs (ADR-0014, plan `2026-12-14_220248-single-account-four-column-tabs.md`, commits `bda21c0`/`8fb3fbe`): `BANK2SHEETS_ACCOUNTS` holds exactly one `enablebanking:<uuid>[:label]` entry (a second entry fails fast; the optional label is never written to the sheet and, when present, lets `fetch` skip the `/sessions`/`/details` accesses; `sync` never resolves an account name), and month tabs are four columns `Fecha, Movimientos, Descripción, Categoría` (visible ranges `A1:D`/`A2:D`, no `Cuenta`; the header guard probes `A1:D1` and matches exactly the four canonical cells, with owner-managed columns E+ allowed and never read or written; wrong/missing/short `A1:D` headers are rejected with the one-time destructive reset — no migration). Earlier: configured payroll credits (`BANK2SHEETS_PAYROLL_CONCEPT`, optional case-insensitive substring of the normalized `Descripción`, positive credits only, blank = off) are routed to the next month's tab (`YearMonth.from(madeOn).plusMonths(1)`) and inserted at row 2 via `GoogleSheetsClient.prependRows` (`insertDimension` + `values.update` on the new `A2:D` cells, shifting existing rows), while normal rows keep date-month append-only routing and `fetch` is unchanged; late payroll shifts existing rows (warning-only protection does not block the insert), and with the feature enabled the yearly `GOOGLE_SPREADSHEET_ID` switch moves to before the January 1 sync because December payroll routes to `Enero <next year>` (recorded via `plans/2026-11-19_142527-payroll-first-row-next-month.md` / GitHub issue #19, `decisions/ADR-0011-payroll-first-row-routing.md`, and the ADR-0007/0008 dated amendments). Earlier: same-date rows in month tabs are written chronologically (oldest movement first) — `Main.sync` reverses the account's fetched list before month grouping because the Enable Banking provider is newest-first (observed, not contractual; if the direction changes the reversal must be revisited), while `appendRows` keeps its stable `Fecha`-ascending sort and `fetch` keeps raw provider order (recorded via `plans/2026-11-19_105115-provider-intraday-order.md` / GitHub issue #22 and the ADR-0007 same-day-ordering amendment). Earlier: a missing month tab is created as a full duplicate of the spreadsheet's first sheet when that first sheet is a dedicated template (neither a month tab nor `_sync`), inserted at the end so the template stays first; when the first sheet is a month tab or `_sync`, creation falls back to a bare `addSheet` tab with the canonical header (recorded via `plans/2026-11-19_015501-duplicate-month-tabs-from-first-sheet.md` / GitHub issue #16 and `decisions/ADR-0010-first-sheet-as-month-tab-template.md`). Earlier: `Descripción` shows the transaction concept — when the provider text contains `//` segments, only the last non-blank trimmed segment is written; text without `//` is verbatim; an all-blank split falls back to the full text — while dedupe ids still hash the raw provider description, so existing `_sync` ids stay valid with no reset (recorded via `plans/2026-11-18_225513-description-concept-normalization.md` / GitHub issue #21). Earlier: the visible amount column is renamed `Importe` → `Movimientos` — the header guard expects `Movimientos` as the second cell, no legacy alias or migration exists, and pre-rename tabs with the old `Importe` header are rejected and require the owner reset (recorded via `plans/2026-11-18_210831-rename-importe-column-to-movimientos.md` / GitHub issue #20 and a dated amendment in `decisions/ADR-0008-four-column-layout-hidden-dedupe-ledger.md`). Earlier: new `sync` rows carry a real date cell in `Fecha` while `Descripción`/`Cuenta` stay literal text and the amount column (now `Movimientos`) stays numeric (visible rows `USER_ENTERED`, header/`_sync` `RAW`), recorded via `plans/2026-11-18_182437-date-typed-fecha-cells.md` / GitHub issue #18 and a dated amendment in `decisions/ADR-0008-four-column-layout-hidden-dedupe-ledger.md`. Earlier: on each `sync`, closed month tabs (month strictly before the run month) are protected as whole sheets with warning-only protection (idempotent, service-account appends unaffected), recorded in `decisions/ADR-0009-warning-only-protection-for-closed-month-tabs.md` via `plans/2026-11-17_211424-protect-closed-month-tabs.md`. Earlier still: the ASPSP rate limit (~4 accesses/24 h) and its `429`/`[HUB046]` recovery rule are documented, and the scheduled sync gained an automatic next-day retry cron (`0 6 2 * *`) via `plans/2026-11-16_094002-aspsp-rate-limit-recovery.md`; durable decision recorded as a dated amendment in `decisions/ADR-0005-bbva-ais-provider.md`.

Details live in `architecture.md`, `decisions/`, `plans/`, and `logs/`; this status changes only when the project status changes, not for every feature.

## Topic Routes

- Planning current work: `plans/<active-plan>.md`
- Repo boundaries/contracts: `architecture.md`
- Durable decisions/tradeoffs: `decisions/*.md`
- Shared task workflow context: `backlog/README.md`
- Historical continuity: `logs/YYYY-MM.md`

## Low-token Load Rules

1. Read this index first.
2. Load one route file at a time.
3. Stop when you have enough context to proceed safely.

## What To Persist

- Approved plans and phase status
- Architecture boundaries/invariants
- Durable decisions (ADRs)
- Short monthly logs

## What Not To Persist

- Full transcripts
- Raw diffs
- Long terminal output
- Ephemeral notes or temporary assumptions

## Ownership

- `planner` is the final memory owner.
- Other agents may propose updates, but `planner` decides what gets persisted.
