---
status: completed
created: 2026-12-28
task: 0/0
required_gates:
  architect_review: false
  memory_update: true
---

# Deferred items triage

**Goal:** Decide whether the three intentionally deferred items from the 2026-12-16 plan (`sync --dry-run`, Google Sheets retries, automatic per-year spreadsheet routing) are worth building or should be discarded, and record the rationale so future audits and plans do not reopen them.

**Outcome:** All three are discarded. No code, config, or dependency changes.

**Scope classification:** `single-task` (analysis only)

## 1. `sync --dry-run`

- **What it would take:** still one live bank fetch (unavoidable, same as `fetch`/`sync`) plus read-only variants of the Sheets write paths (`ensureMonthTab`, header guard, `_sync` ledger read, metadata) and a parallel no-write branch in `Main.sync` that groups, routes, and prints what would be appended.
- **Value:** low. `sync` is append-only and idempotent (populated rows are never rewritten; the ledger dedupes by transaction id), so a preview has little safety value. `fetch` already prints transactions with their display description (`NÓMINA`/aliases), `doctor` validates config and Sheets headers without spending a bank access, and routing/categorization are deterministic and covered by tests.
- **Cost/risk:** the read-only mirror of `GoogleSheetsClient` write preparation would drift from the real path, adds a CLI surface, and still spends one of the ~4 daily bank accesses (the scarce resource) with no way to avoid it.
- **Decision:** discarded. Use `fetch` + `doctor` for preflight/preview; re-run `sync` for real since dedupe makes it safe.

## 2. Google Sheets retries

- **What it would take:** a retry/backoff wrapper around `HttpExchange` or `GoogleSheetsClient` for 429/5xx/`IOException`, with tests per call path.
- **Value:** modest. Transient Google 5xx/network failures are rare at personal volume (far below quota) and the failure is already recoverable: the external dispatcher re-runs the whole workflow on the 2nd at 06:00 UTC, and a manual re-run is safe because the `_sync` ledger dedupes by transaction id.
- **Cost/risk:** only reads and token issuance are safely retryable. Mutating calls are not uniformly idempotent: `ensureHeader` writes the header with `values.append` (an ambiguous retry can append a second header), `_sync` ledger appends can duplicate entries, and `insertDimension` duplicates rows on retry (the blank-row edge is already documented). A blanket retry increases duplicate-write risk; a GET/token-only retry adds code and tests for a rare failure.
- **Decision:** discarded. If ever revisited, retry only idempotent reads/token (`GET`, token POST), never mutating calls; rely on the next-day dispatch or an idempotent manual re-run for writes.

## 3. Automatic per-year spreadsheet routing

- **What it would take:** a year-to-spreadsheet config map (new env format), one `GoogleSheetsClient` per spreadsheet (own token cache, sheet metadata, template, `_sync` ledger), grouping rows by spreadsheet as well as by month, per-spreadsheet protection passes and `doctor` checks, workflow secret docs, handling for January balance rows targeting the previous December, and a defined behavior for any target year with no mapping.
- **Value:** removes the once-a-year manual `GOOGLE_SPREADSHEET_ID` update and avoids re-appending the provider's recent (~90-day) prior-year transactions into a fresh spreadsheet whose `_sync` ledger is empty.
- **Cost/risk:** the annual operation does not disappear: a new spreadsheet id still has to be added to the mapping every year (and old entries retained if the provider keeps returning prior-year transactions). It adds a multi-client surface across `Main`, `GoogleSheetsClient`, `AppConfig`, `doctor`, and tests for a once-a-year convenience, widening the single-account/single-spreadsheet boundary (ADR-0014). Month tab titles already include the year (`Enero 2027`), so a single spreadsheet can hold every year forever with no switch at all.
- **Decision:** discarded. Keep the documented manual annual switch; the zero-code alternative for the owner is not switching at all (one spreadsheet across years).

## Memory updates applied (2026-12-28, delivery-owned)

- `docs/ai/logs/2026-12.md`: added the 2026-12-28 entry recording the triage decisions and rationale, the confirmed `BANK2SHEETS_BALANCE_CONCEPT` GitHub Actions secret (the 2026-12-17 "add the secret" step is done; the optional real-sync observation remains), the audit rungs commit `59129d3`, and the LF line-ending decision; resolved the 2026-12-18 commit placeholder and normalized the log file to LF.
- `README.md` "One spreadsheet per year" paragraph and `docs/ai/architecture.md` invariant: note that month tabs carry the year, so a single spreadsheet can hold multiple years; the per-year spreadsheet is an optional manual archival choice and the manual switch remains the only supported workflow.
- `docs/ai/README.md`: latest-change status refreshed.

## Deliberately out of scope

- Any implementation of the three discarded items.
- Reopening the "kept intentionally" ponytail audit items.
- ADR updates: no previously accepted decision changes.
