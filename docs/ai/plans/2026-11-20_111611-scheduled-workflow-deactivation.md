---
status: completed
created: 2026-11-20
task: 1/1
required_gates:
  architect_review: true
  memory_update: true
---

# Keep scheduled sync alive after 60 days of inactivity - decision plan

**Goal:** Investigate GitHub's 60-day inactivity deactivation of scheduled workflows, evaluate the six options already filed in issue #6, and record a durable, evidence-backed recommendation as `ADR-0013` with exact owner steps (least-privilege token, rotation, storage) and a follow-up implementation issue - without changing product code or `.github/workflows/sync.yml` in this plan.

**Architecture:** Docs-only decision record under `docs/ai/`. The executable surface (`.github/workflows/sync.yml`), Java sources, and tests are read-only reference material here. Any mitigation that changes the trigger model is a separate follow-up issue/plan; this plan only records the decision and the exact steps.

**Tech Stack:** Markdown docs, GitHub Actions YAML (reference only), GitHub REST API + fine-grained PAT, cron-job.org (recommended external scheduler), `gh-issue.ts` shared-task helper for the issue comment/close.

**Scope classification:** `single-task`

## Established facts (planning input, verified 2026-11-20)

Use these in the ADR; do not re-derive them.

- **The issue premise is partly outdated.** Issue #6 says the workflow runs "daily at 06:00 UTC". The current trigger block in `.github/workflows/sync.yml:3-12` is monthly on the 1st and 2nd:
  - `- cron: '0 6 1 * *'`
  - `- cron: '0 6 2 * *'` (automatic next-day retry after a bank `429`; the 2nd run appends 0 rows but still spends one bank access)
  - `workflow_dispatch:`
  The monthly change is `plans/2026-11-14_125540-run-scheduled-sync-monthly.md` and `docs/ai/logs/2026-11.md:88-94`. The ADR must state the real cadence and that a silently disabled schedule can now go unnoticed for up to a month.
- **Repository facts:** `PKCPablo/bank2sheets` is public, default branch `master`, not archived (GitHub REST `GET /repos/PKCPablo/bank2sheets`, 2026-11-20). Public visibility is the trigger for the 60-day rule; if the repo is ever made private, the rule no longer applies (see Option C).
- **The rule (GitHub docs):** "In a public repository, scheduled workflows are automatically disabled when no repository activity has occurred in 60 days." The qualification is public repositories; scheduled runs themselves are not repository activity (practice/reports; docs do not define "activity").
- **Re-enable is manual or via API:** UI "Enable workflow", `gh workflow enable <file>`, or `PUT /repos/{owner}/{repo}/actions/workflows/{workflow_id}/enable`. The REST endpoint requires fine-grained "Actions" repository permission `write`; `POST .../dispatches` (manual run) also requires `Actions: write`.
- **A disabled workflow cannot be dispatched:** dispatch fails on disabled workflows (reports: HTTP 409/422). So an external dispatcher alone only works if the `schedule` trigger is removed, otherwise the workflow can still enter `disabled_inactivity`.
- **Keepalive automation is ToS-risky:** `gautamkrishnar/keepalive-workflow` (dummy commits or API re-enable) was disabled by GitHub in April 2025; the maintainer's README states GitHub disabled it for violating the Terms of Service, specifically encouraging excessive usage and bypassing the 60-day inactivity policy. Do not recommend this pattern.
- **External scheduler is viable and free:** cron-job.org supports custom schedules from minutely to yearly, arbitrary request method, custom headers, JSON body, last-50 execution history, failure notifications, and is free (donation-funded). The recommended pattern is a fine-grained PAT with this repo only and `Actions: Read and write`, sent as an `Authorization: Bearer` header from cron-job.org - never committed and never stored in the repo.
- **Loss window if detection is late:** the Enable Banking provider window observed in this project is ~90 days (`docs/ai/logs/2026-11.md:237`). A schedule disabled and unnoticed for more than ~3 months can permanently lose older transactions, so "detect eventually" is weaker than it sounds.
- **Private-repo option has side effects:** the production Enable Banking redirect is `https://pkcpablo.github.io/bank2sheets/callback.html` served from GitHub Pages (`docs/ai/logs/2026-11.md:41`); the project is MIT-licensed and public (`ADR-0006`). Moving to a private repo changes Pages hosting and defeats the open-source distribution.

## Recommended decision (to record, owner-approvable)

**Option B - external scheduler calling `workflow_dispatch`, with the `schedule` trigger removed.**

Why: removing `schedule` means the 60-day inactivity rule has nothing to disable; `workflow_dispatch` via a scoped PAT is a documented, normal use of the API (unlike keepalive circumvention); it is free; it preserves the existing 1st + 2nd retry semantics; `sync` is idempotent so a redundant dispatch appends 0 rows but still spends one bank access (same as the current 2nd cron).

Exact owner-facing shape to document in the ADR:

1. Fine-grained PAT: repository access "Only select repositories" -> `PKCPablo/bank2sheets`; Repository permissions -> **Actions: Read and write**; no other permissions; short expiry (e.g. 90 days) with a rotation reminder.
2. cron-job.org: two jobs (1st and 2nd, 06:00 UTC) or one job plus retry; `POST https://api.github.com/repos/PKCPablo/bank2sheets/actions/workflows/sync.yml/dispatches`; headers `Accept: application/vnd.github+json`, `Authorization: Bearer <PAT>`, `Content-Type: application/json`; body `{"ref":"master"}`; enable failure notifications; store the token only in the job header.
3. Follow-up implementation (separate issue): remove the `schedule:` block from `.github/workflows/sync.yml`, keep `workflow_dispatch`, `concurrency`, `permissions`, steps and secrets unchanged; update the `README.md` scheduled-sync section and AI memory.
4. Rotation: build a PAT-expiry reminder; an expired token returns 401 from GitHub and the sync stops silently (cron-job.org failure notification is the safety net).
5. Verification: after setup, one cron-job.org "Test run" returns HTTP 200 and the Actions run completes; the workflow state never becomes `disabled_inactivity` because no schedule trigger remains.

## Tasks

### Task 1: Record the decision as ADR-0013 and update memory

**Objective:** Write the option evaluation, recommendation, and exact owner steps into a new ADR, append a dated log entry, and record the recommendation on issue #6 - no product code changes.

**Files:**
- Create: `docs/ai/decisions/ADR-0013-scheduled-workflow-deactivation.md`
- Modify: `docs/ai/logs/2026-11.md` (append a new `## 2026-11-20 - ...` section; leave all earlier entries untouched)
- Issue: `#6` (comment with the recommendation and ADR path; close only after owner approval)
- Validate: the new ADR, the new log section, `.github/workflows/sync.yml` (must be unchanged), `git diff --check`

**Step 1: Establish expected behaviour**

The finished ADR satisfies every acceptance criterion in issue #6:

- Each option (periodic activity/keepalive; external scheduler; private repo; official setting/API; hybrid watchdog; self-hosted runner) is documented with pros, cons, cost, security surface (token scopes, where stored), ToS risk, and maintenance.
- One recommendation is recorded with exact steps.
- Because the recommendation is token-based, least-privilege scopes, expiry/rotation, and storage location are explicit.
- No product code changes; a follow-up issue is named for any implementation.
- References include GitHub docs on disabling/enabling workflows, issue #4, `.github/workflows/sync.yml`, and the real monthly cadence.

Status handling: write the ADR with `Status: proposed` (owner decision pending). Do not flip to `accepted` until the owner approves the option (Step 6).

**Step 2: Add or update validation**

No unit test covers docs. Validate with read-only checks after writing:

- All six option headings/rows exist: `Select-String -Path docs/ai/decisions/ADR-0013-scheduled-workflow-deactivation.md -Pattern 'keepalive|External scheduler|Private repository|Official setting|watchdog|Self-hosted'` -> matches for all six.
- Required content exists: `Select-String -Path docs/ai/decisions/ADR-0013-scheduled-workflow-deactivation.md -Pattern '60 days|Actions: Read and write|rotation|cron-job.org|workflow_dispatch|Terms of Service'` -> matches.
- The workflow is untouched: `Select-String -Path .github/workflows/sync.yml -Pattern "cron"` -> still exactly the two existing lines (`'0 6 1 * *'`, `'0 6 2 * *'`) and `workflow_dispatch:` present.
- No secret material: `Select-String -Path docs/ai/decisions/ADR-0013-scheduled-workflow-deactivation.md,docs/ai/logs/2026-11.md -Pattern 'github_pat_|ghp_|BEGIN (RSA|PRIVATE)'` -> no matches.
- `git diff --check` -> clean; `git status --short` -> only the ADR and the log (plus this plan file if still untracked).

Owner: `agent`.

**Step 3: Write minimal implementation**

Create `docs/ai/decisions/ADR-0013-scheduled-workflow-deactivation.md` with this structure (keep it concise; ADRs here use `Status`, `Date`, `Context`, `Decision`, `Alternatives considered`, `Consequences`):

1. `# ADR-0013: Mitigating 60-day deactivation of the scheduled sync`
2. `- Status: proposed` / `- Date: 2026-11-20`
3. `## Context` - the public-repo rule; the real cadence (`0 6 1 * *`, `0 6 2 * *`, `workflow_dispatch`); correction of issue #6's "daily" premise; why monthly lengthens the blind window; the ~90-day provider retention that makes late detection destructive.
4. `## Decision` - Option B with the exact five-point shape above (PAT scope, cron-job.org request, schedule removal follow-up, rotation, verification). Explicitly state: the `schedule` block is removed in the follow-up; `workflow_dispatch`, `permissions: contents: read`, `concurrency`, job steps and secrets stay untouched.
5. `## Alternatives considered` - one subsection or table row per issue #6 option:
   - A. Periodic activity / keepalive commit or API re-enable: rejected; the canonical action was disabled by GitHub for a ToS violation (excessive usage / bypassing the 60-day policy); same mechanism if hand-rolled. Cost 0, security ~none, ToS risk high, maintenance high.
   - B. External scheduler dispatch (chosen): free, ToS-safe, no schedule to disable; adds a third-party dependency and a PAT to rotate; token stored only in cron-job.org; GitHub Actions minutes unchanged.
   - C. Private repo: the rule only covers public repos, so it would work, but it changes the MIT/open-source distribution, requires Pro for Pages from a private repo, and risks the production redirect URL `https://pkcpablo.github.io/bank2sheets/callback.html`; cost >= $4/month plus migration; security unchanged; ToS-safe.
   - D. Official setting/API to opt out: none exists; only `enable`/`disable` and `dispatches`; rejected.
   - E. Hybrid watchdog: auto-enable is the keepalive pattern again (ToS risk), and a disabled workflow cannot be dispatched, so enable-then-dispatch is required; record notify-only monitoring (alert, owner re-enables manually) as the conservative fallback if B is rejected.
   - F. Self-hosted runner: rejected; the laptop sleeps, plus runner security/maintenance.
   Include cost, security surface, ToS risk, and maintenance per option; keep unverified claims labelled as such (e.g. "GitHub sends a warning email in some cases" is not contractual).
6. `## Consequences` - no native schedule (the external job is the only trigger), third-party dependency, PAT expiry failure mode and notification, no change to sync semantics/idempotency, and the 2nd-run bank-access cost is unchanged.
7. `## References` - GitHub docs "Events that trigger workflows" (schedule note), "Disabling and enabling a workflow", REST "Enable a workflow" / "Create a workflow dispatch event"; the keepalive-workflow ToS evidence; issue #4; issue #6; `.github/workflows/sync.yml`; `plans/2026-11-14_125540-run-scheduled-sync-monthly.md`.
8. `## Follow-up` - name the implementation issue (created in Step 6 if B is accepted) and list its scope: remove `schedule`, keep `workflow_dispatch`, update `README.md` scheduled-sync text, `docs/ai/architecture.md`, and the log.

Append to `docs/ai/logs/2026-11.md`:

`## 2026-11-20 - Scheduled-sync deactivation decision` with: the real cadence correction, the evaluated options, the recommendation (B) and its token/rotation/storage essentials, the ADR path, and the validation results. Reference issue #6.

Do not edit `.github/workflows/sync.yml`, `README.md`, `architecture.md`, Java sources, tests, this plan's decisions, or earlier log entries.

**Step 4: Run test to verify pass**

Run the Step 2 checks plus:
- `.\scripts\mvn.ps1 test` only if anything outside `docs/ai` changed (expected: nothing outside docs, so this is optional; run it anyway if the commit includes anything else). Expected if run: `BUILD SUCCESS`, 0 failures/errors, JaCoCo 80% line gate met.
- `git diff --check` -> clean.
- `git status --short` -> only `docs/ai/decisions/ADR-0013-scheduled-workflow-deactivation.md` and `docs/ai/logs/2026-11.md` (and the untracked plan file).

Owner: `agent`.

**Step 5: Commit**

`git add docs/ai/decisions/ADR-0013-scheduled-workflow-deactivation.md docs/ai/logs/2026-11.md docs/ai/plans/2026-11-20_111611-scheduled-workflow-deactivation.md`
`git commit -m "docs: record scheduled-workflow deactivation decision (issue #6)"`

Do not stage `.env`, `bank2sheets-state.properties`, or any credentials.

Owner: `agent` (only when the user asks to commit; otherwise leave the changes uncommitted).

**Step 6: Owner decision gate, then comment/close and follow-up issue**

Owner reads the ADR and approves Option B or selects an alternative. Then:

- If B is approved: change `Status: proposed` to `Status: accepted` (small edit) and create the follow-up implementation issue titled `Replace scheduled sync trigger with external dispatcher` with body covering the `sync.yml` change, README/architecture updates, and the owner-only token/cron-job.org setup. Labels: `type:chore`, `priority:medium`.
- Close issue #6 with the recommendation summary and ADR path via the shared-task helper:
  `npx tsx .opencode/skills/shared-task/scripts/gh-issue.ts close 6 "Investigated the 60-day public-repo scheduled-workflow deactivation. Recommendation: external scheduler calling workflow_dispatch and remove the schedule trigger (ADR-0013). Follow-up issue: <url>."`
- If the owner rejects B: record the chosen alternative in the ADR (for example notify-only monitoring), set the status accordingly, and close #6 with that outcome; do not create the B follow-up issue.

Owner: `human` for the decision and token/cron-job.org setup; `agent` for the ADR status edit, issue creation, and close via the helper.

## Out of scope

- Editing `.github/workflows/sync.yml` (schedule removal belongs to the follow-up issue/plan).
- Creating PATs, cron-job.org accounts, or any external infrastructure.
- Changing `sync` behavior, ASPSP/Enable Banking clients, Sheets logic, dependencies, or tests.
- Reopening completed plans/log entries or rewriting historical "daily" wording (it records what was true then).
- Auto-enable/keepalive automation (rejected on ToS grounds).

## Validation ownership

| Validation | Owner | Notes |
| --- | --- | --- |
| ADR/log `Select-String` checks, `git diff --check`, secret scan | agent | Read-only, bounded |
| `.\scripts\mvn.ps1 test` | agent | Only if non-doc files changed (none expected) |
| Option approval, PAT creation, cron-job.org setup/rotation | human | External account, secrets |
| Architect review of the ADR (option completeness, ToS reasoning, ADR-0006/ADR-0005 conflicts) | human | Required gate |
| `gh-issue.ts close 6` and follow-up issue creation | agent | After owner approval; requires GitHub auth |

## Required gates

- `architect_review: true` - this ADR records an operational/reliability decision and must not conflict with ADR-0005 (provider/redirect) or ADR-0006 (open-source distribution); the architect should also check the ToS reasoning and the option completeness.
- `memory_update: true` - new `docs/ai/decisions/ADR-0013-*.md` plus a dated `docs/ai/logs/2026-11.md` entry.
- Test gate: not applicable to docs-only; run `.\scripts\mvn.ps1 test` if any non-doc file changes.
- Owner decision gate before `Status: accepted`, closing issue #6, or creating the follow-up issue.

## Blocking decisions

1. **Owner must approve the recommended option (B) or choose an alternative.** The ADR's `Decision`, `Consequences`, `Follow-up`, and the follow-up issue content depend on it. Drafting the matrix and recommendation (Task 1 Steps 1-5) is not blocked; finalization (Step 6) is.
2. **Token and scheduler are owner-only.** No PAT or cron-job.org account can be created by the agent; the ADR can document them, and the follow-up implementation requires the owner.
3. **Repository visibility must stay public for issue #6 to remain relevant.** If the owner plans to make the repo private, Option C changes the whole analysis; confirm before finalizing.

## Risks / notes

- Do not assert that GitHub's warning email is reliable; some users report not receiving it. The ADR should treat it as non-contractual.
- Keep the PAT scope minimal (`Actions: Read and write` only, one repository). A classic `repo`-scoped token would be over-privileged and must not be recommended.
- An external scheduler introduces a silent failure mode of its own (expired PAT, cron-job.org outage); the ADR must pair it with failure notifications and a rotation reminder, not present it as zero-maintenance.
- The 2nd-of-month dispatch still spends one bank access when the 1st already synced; that is existing, accepted behavior, not a new cost.

## Outcome (2026-11-20)

- Completed 1/1: `docs/ai/decisions/ADR-0013-scheduled-workflow-deactivation.md` created and set to `Status: accepted` after the owner approved Option B; `docs/ai/logs/2026-11.md` updated; issue #6 commented and closed; follow-up implementation issue #23 created.
- Architect review: first pass CHANGES REQUIRED (hedged activity claim, dispatch-on-disabled wording, redirect citation, consequences, follow-up scope); all corrections applied and the confirmation round returned PASS.
- Validation: docs-only; all six options present; required-content checks pass; `.github/workflows/sync.yml` untouched; secret scan 0 matches; `git diff --check` clean. `.\scripts\mvn.ps1 test` not run (nothing outside `docs/ai` changed).
- Nothing committed (not requested).
