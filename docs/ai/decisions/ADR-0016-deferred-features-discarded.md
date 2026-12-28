# ADR-0016: Deferred features discarded (dry-run, Sheets retries, per-year spreadsheet routing)

- Status: accepted
- Date: 2026-12-28

## Context

The 2026-12-16 plan (`docs/ai/plans/2026-12-16_232426-payroll-matching-doctor-sync-summary.md`) intentionally deferred three ideas instead of shipping them: `sync --dry-run`, Google Sheets HTTP retries, and automatic per-year spreadsheet routing. On 2026-12-28 the owner asked for a triage of each deferred point: build it if useful, otherwise discard and record the decision. No code, configuration, or dependency changes were made.

## Decision

All three are discarded. The current manual/operational behavior stays as documented in `README.md` and `docs/ai/architecture.md`.

### `sync --dry-run` — discarded

- It would still perform one live bank fetch, spending one of the ~4 daily bank accesses (the scarce resource), exactly like `fetch`/`sync`.
- `fetch` already prints transactions with their display descriptions (`NÓMINA`/aliases), `doctor` validates config and Sheets headers without spending a bank access, and routing/categorization are deterministic and test-pinned. `sync` is append-only and idempotent (ledger dedupe), so a preview adds little safety.
- A faithful dry-run would need read-only variants of the Sheets write paths (`ensureMonthTab`, header guard, `_sync` ledger read, metadata) and a parallel no-write branch in `Main.sync`; that mirror would drift from the real write path.

### Google Sheets retries — discarded

- Only reads and token issuance are safely retryable. Mutating calls are not uniformly idempotent: `ensureHeader` writes the header with `values.append`, `_sync` ledger appends can duplicate entries, and payroll `insertDimension` duplicates rows on an ambiguous retry (the existing blank-row edge is already documented). Blanket retries would increase duplicate-write risk.
- Rare transient failures are already recoverable: the external dispatcher re-runs the whole workflow on the 2nd at 06:00 UTC, and a manual re-run is safe because the ledger dedupes by transaction id. Personal volume is far below Sheets API quotas.
- If ever revisited: retry only idempotent reads/token (`GET`, token POST), never mutating calls.

### Automatic per-year spreadsheet routing — discarded

- One spreadsheet per year is a manual annual switch (`GOOGLE_SPREADSHEET_ID` in `.env` and the Actions secret). Automatic routing would need a year-to-spreadsheet config map, one `GoogleSheetsClient` per spreadsheet (own token cache, metadata, template, ledger), grouping by spreadsheet, per-spreadsheet protection passes and `doctor` checks, January balance/previous-December routing rules, and defined behavior for unmapped years — a large surface for a once-a-year convenience, and it conflicts with the single-account/single-spreadsheet boundary (ADR-0014).
- The annual operation does not disappear: a new spreadsheet id would still need a config edit every year (with old entries retained while the provider keeps returning prior-year transactions).
- Month tab titles already include the year (`Enero 2027`), so a single spreadsheet can hold every year forever with no switch at all. The manual annual switch stays the only supported workflow; the per-year spreadsheet is an optional manual archival choice.

## Alternatives considered

- **Build all three now:** rejected — each adds code and risk disproportionate to its benefit; the deferred list is closed instead.
- **Keep the triage note under `docs/ai/plans/`:** rejected — plans are for active/executable work; a durable discard decision belongs in `docs/ai/decisions/`.
- **Add a read-only retry layer anyway:** rejected — rare failures are already covered by the next-day dispatch and idempotent re-run; only reads/token are safe to retry if a concrete need appears.
- **Support two scopes in year routing (for example new spreadsheet only for new-year rows):** rejected — still introduces multi-client state and extra config for a manual once-a-year switch, while one spreadsheet already supports multiple years.

## Consequences

- No code, configuration, env var, workflow, or dependency changes; the deferred list from 2026-12-16 is closed and future audits should not reopen these items without a new concrete requirement.
- `README.md` and `docs/ai/architecture.md` state that a single spreadsheet can hold multiple years and that the per-year spreadsheet is an optional manual archival choice (no automatic cross-spreadsheet routing).
- The 2026-12-28 log entry records the decision, the confirmed `BANK2SHEETS_BALANCE_CONCEPT` Actions secret, and the LF line-ending convention.
- Revisit triggers: a concrete need to preview routing before a write without spending a bank access (`sync --dry-run`); repeated transient Sheets failures not recovered by the next-day dispatch (narrow read-only retries); or an owner requirement to automate yearly archival across multiple spreadsheets (per-year routing).

## References

- `docs/ai/logs/2026-12.md` (2026-12-16 deferral, 2026-12-28 triage and decision)
- Plan that deferred the items: `docs/ai/plans/2026-12-16_232426-payroll-matching-doctor-sync-summary.md`
- Invariant: `docs/ai/architecture.md` ("One spreadsheet per year" bullet)
- User docs: `README.md` "One spreadsheet per year" paragraph
- ADR-0014 (single-account four-column tabs)
