# ADR-0013: Mitigating 60-day deactivation of the scheduled sync

- Status: accepted
- Date: 2026-11-20

## Context

GitHub automatically disables scheduled workflows in public repositories when no repository activity has occurred for 60 days ("disabled_inactivity"). GitHub's docs do not define "activity"; community evidence consistently indicates scheduled runs do not count as repository activity (not contractual). `PKCPablo/bank2sheets` is public (default branch `master`), so `.github/workflows/sync.yml` is subject to the rule.

The real cadence is monthly, not daily as issue #6 originally stated: `- cron: '0 6 1 * *'` (1st, 06:00 UTC) plus `- cron: '0 6 2 * *'` (automatic next-day retry after a bank allowance `429`) and `workflow_dispatch:` (see `.github/workflows/sync.yml:3-12`; the monthly change is recorded in `plans/2026-11-14_125540-run-scheduled-sync-monthly.md` and `docs/ai/logs/2026-11.md`). Monthly cadence lengthens the blind window: a silently disabled schedule can go unnoticed for up to a month before the first missed run is even observable.

Late detection is destructive: the Enable Banking provider window observed in this project is ~90 days (`docs/ai/logs/2026-11.md`). A schedule disabled and unnoticed for more than ~3 months permanently loses older transactions — "detect eventually" is not enough.

Re-enable is not limited to the UI: `gh workflow enable`, `PUT /repos/{owner}/{repo}/actions/workflows/{workflow_id}/enable`, or a commit that changes the `cron` line also reactivates it (docs/community-reported). Both the `enable` endpoint and `POST .../dispatches` require fine-grained **Actions: write**. GitHub's dispatch API rejects disabled workflows with an explicit error ("Cannot trigger a `workflow_dispatch` on a disabled workflow"); the HTTP status varies by report (409/422) and is undocumented.

## Decision

**Option B — external scheduler calling `workflow_dispatch`, with the `schedule` trigger removed.** Removing `schedule` means the 60-day inactivity rule has nothing to disable; `workflow_dispatch` via a scoped PAT is a documented, normal use of the API (unlike keepalive circumvention); it is free; it preserves the existing 1st + 2nd retry semantics; `sync` is idempotent, so a redundant dispatch appends 0 rows but still spends one bank access (same as the current 2nd cron).

Exact owner steps:

1. **Fine-grained PAT**: repository access "Only select repositories" → `PKCPablo/bank2sheets`; Repository permissions → **Actions: Read and write**; no other permissions; short expiry (e.g. 90 days) with a rotation reminder. A classic `repo`-scoped token would be over-privileged and must not be used.
2. **cron-job.org**: two jobs (1st and 2nd, 06:00 UTC) or one job plus retry; `POST https://api.github.com/repos/PKCPablo/bank2sheets/actions/workflows/sync.yml/dispatches`; headers `Accept: application/vnd.github+json`, `Authorization: Bearer <PAT>`, `Content-Type: application/json`; body `{"ref":"master"}`; enable failure notifications; store the token only in the job header (never in the repository).
3. **Follow-up implementation** (separate issue): remove the `schedule:` block from `.github/workflows/sync.yml`; keep `workflow_dispatch`, `permissions: contents: read`, `concurrency`, job steps, and secrets unchanged; update the `README.md` scheduled-sync section and AI memory.
4. **Rotation**: build a PAT-expiry reminder; an expired token returns HTTP 401 from GitHub and the sync stops silently — the cron-job.org failure notification is the safety net.
5. **Verification**: after setup, one cron-job.org "Test run" returns HTTP 200 and the Actions run completes; the workflow state never becomes `disabled_inactivity` because no schedule trigger remains.

## Alternatives considered

| Option | Cost | Security surface | ToS risk | Maintenance | Verdict |
| --- | --- | --- | --- | --- | --- |
| A. Periodic activity / keepalive | 0 | ~none (no token) | **High** | High (must keep running) | Rejected |
| B. External scheduler dispatch | 0 (free tier) | PAT `Actions: Read and write`, one repo, stored only in cron-job.org job header | Low (documented API use) | PAT rotation + failure notifications | **Chosen** |
| C. Private repository | ≥ $4/month (GitHub Pro) + migration | Unchanged | None (rule covers public repos only) | Low | Rejected |
| D. Official setting / API opt-out | 0 | n/a | n/a | n/a | Rejected (does not exist) |
| E. Hybrid watchdog | 0 | PAT with `Actions: write` if auto-enable | High (auto-enable) / Low (notify-only) | Medium | Fallback only |
| F. Self-hosted runner | 0 + hardware | Runner on a personal machine | None | High | Rejected |

- **A. Periodic activity / keepalive commit or API re-enable** — rejected. The canonical implementation (`gautamkrishnar/keepalive-workflow`, dummy commits or API re-enable) was disabled by GitHub in April 2025 for violating the Terms of Service (encouraging excessive usage and bypassing the 60-day inactivity policy, per the maintainer's README). Hand-rolling the same mechanism carries the same risk. Cost 0, security ~none, ToS risk high, maintenance high.
- **B. External scheduler dispatch (chosen)** — free, ToS-safe, and there is no schedule left to disable. Adds a third-party dependency (cron-job.org) and a PAT to rotate; token stored only in cron-job.org; GitHub Actions minutes unchanged.
- **C. Private repository** — the 60-day rule only covers public repositories, so it would work, but it changes the MIT/open-source distribution (ADR-0006), requires GitHub Pro for Pages from a private repo, and risks the production Enable Banking redirect URL `https://pkcpablo.github.io/bank2sheets/callback.html` served from GitHub Pages (`README.md:202`; `docs/ai/logs/2026-11.md`, 2026-11-13 entry; ADR-0005 as provider-decision context). Cost ≥ $4/month plus migration; security unchanged; ToS-safe.
- **D. Official setting / API to opt out** — none exists; the workflow API offers only `enable`/`disable` and `dispatches`. Rejected.
- **E. Hybrid watchdog** — auto-enable is the keepalive pattern again (ToS risk), and a disabled workflow cannot be dispatched, so enable-then-dispatch would be required. **Notify-only monitoring** (external check alerts the owner, who re-enables manually) is recorded as the conservative fallback if B is rejected. Unverified claim, labelled as such: GitHub is reported to send a warning email before deactivation in some cases, but this is not contractual and some users report not receiving it.
- **F. Self-hosted runner** — rejected: the laptop sleeps (missed runs), plus runner security and maintenance on a personal machine.

## Consequences

- **No native schedule.** The external cron-job.org job is the only trigger; if it stops, the sync stops (no GitHub-side fallback).
- **Third-party dependency.** cron-job.org outage or account loss silently halts the sync; failure notifications mitigate but do not eliminate this.
- **PAT expiry failure mode.** An expired token returns HTTP 401 and the sync stops silently; the cron-job.org failure notification is the safety net, and a rotation reminder is required maintenance.
- **No change to sync semantics.** Idempotency, dedupe, month tabs, and append behavior are untouched.
- **2nd-run bank-access cost unchanged.** The 2nd-of-month dispatch still spends one bank access when the 1st already synced; that is existing, accepted behavior, not a new cost.
- **Dispatch acceptance is not run success.** The external job only observes the dispatch response (HTTP 200 with `workflow_run_id`); a run that is accepted and then fails (bank `429`, expired session, missing secret) is visible only in the Actions tab / GitHub failure notifications (actor = the PAT owner).
- **Fork experience changes.** Forks get `workflow_dispatch` only; each fork owner who wants automatic sync must replicate Option B with their own PAT scoped to their fork (one instance/fork per account pattern, `README.md:272`).
- **Transition ordering.** Complete the PAT + cron-job.org setup and verify one dispatched run before the follow-up removes `schedule:`. While both triggers coexist, the 1st-of-month job fires twice; `concurrency: group: scheduled-sync` with `cancel-in-progress: false` queues rather than cancels, so the second run spends one extra bank access.
- **PAT capability surface.** `Actions: write` also permits enabling/disabling workflows and cancelling/deleting runs, not only dispatch; it does not expose secret values.
- **Optional recovery note.** Missed runs are catch-up-safe inside the observed ~90-day provider window (fetch has no date window; sync dedupes), so an outage costs lag, not data, if detected inside the window.

## References

- GitHub docs: "Events that trigger workflows" (schedule trigger; public-repo inactivity note), "Disabling and enabling a workflow" (60-day rule), REST "Enable a workflow" / "Create a workflow dispatch event" (`Actions: write` required)
- Keepalive ToS evidence: `gautamkrishnar/keepalive-workflow` README (GitHub disabled the action in April 2025 for ToS violation)
- Issue #4 (scheduled Actions workflow, verified 2026-11-14 via `workflow_dispatch`)
- Issue #6 (this investigation)
- `.github/workflows/sync.yml` (current `schedule` + `workflow_dispatch` triggers)
- `docs/ai/plans/2026-11-14_125540-run-scheduled-sync-monthly.md` (monthly cadence rationale)
- Related: ADR-0005 (Enable Banking provider, Pages redirect URL), ADR-0006 (MIT / public distribution)

## Follow-up

Implementation issue (to be created if the owner approves Option B): **"Replace scheduled sync trigger with external dispatcher"**. Scope:

- Remove the `schedule:` block from `.github/workflows/sync.yml`; keep `workflow_dispatch`, `permissions: contents: read`, `concurrency`, job steps, and secrets unchanged. **Ordering rule:** remove `schedule:` only after one dispatched run is verified; expect one transitional extra bank access if the cron jobs go live first (both triggers coexist; `concurrency` queues rather than cancels).
- Update the stale docs: the `README.md` scheduled-sync section plus `README.md:135`, `README.md:152`, `README.md:233`, `README.md:272`, and `AGENTS.md:51`; explicitly rewrite/remove the `README.md:252` 60-day caveat (its "manual `workflow_dispatch` run ... re-enables the schedule" wording is inaccurate and becomes moot once `schedule` is removed); update `docs/ai/architecture.md` and the dated log entry.
- Owner-only setup: create the fine-grained PAT (per Decision step 1) and the cron-job.org jobs (per Decision step 2).

## Implementation (2026-11-23)

Implemented via issue #23 and `docs/ai/plans/2026-11-23_105141-external-scheduled-dispatch-trigger.md`: the `schedule:` block was removed from `.github/workflows/sync.yml`, leaving `workflow_dispatch` as the only trigger (permissions, concurrency, steps, and secrets unchanged); the external cron-job.org dispatcher is live with Gate G1 evidence (2026-12-02: HTTP 200, run `46952082493` completed success); sync semantics are unchanged.

**Owner decision (2026-12-02): non-expiring PAT.** The owner chose a non-expiring fine-grained PAT (Actions: Read and write, this repository only) instead of the short expiry (~90 days) recommended in Decision step 1; this supersedes that recommendation. Residual risk accepted: the token cannot read repository secrets/code or reach the bank/Google APIs, so the worst case of a leak is unwanted dispatches (bank-access spend), cancelled/deleted runs, or a disabled workflow; mitigations are the exact scope, MFA on cron-job.org, failure notifications, and manual revocation if compromised.
