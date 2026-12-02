---
status: completed
created: 2026-11-23
task: 3/3
required_gates:
  architect_review: false
  memory_update: true
---

# Replace scheduled sync trigger with external dispatcher - Implementation plan

**Goal:** Make `workflow_dispatch` the only trigger of `.github/workflows/sync.yml` (dispatched by the owner's external cron-job.org jobs on the 1st and 2nd at 06:00 UTC), so GitHub's 60-day public-repo inactivity rule has nothing to disable, and refresh every current-state doc plus durable memory to match (ADR-0013, issue #23).

**Architecture:** One workflow-YAML deletion plus documentation and memory. No Java, tests, config, secrets, or job steps change. The external scheduler calls the documented GitHub REST dispatch endpoint with a least-privilege fine-grained PAT (`Actions: Read and write`, this repository only) stored only in the job header. `sync` stays idempotent, so the 2nd-of-month dispatch still appends 0 rows when the 1st already synced but still spends one bank access.

**Tech Stack:** GitHub Actions YAML (`workflow_dispatch`), GitHub REST "Create a workflow dispatch event", cron-job.org (external scheduler), Markdown docs, shared-task helper (`gh-issue.ts`). No Maven/Java change.

**Scope classification:** `multi-task`

**Task budget rationale:** three separately reviewable deliverables with different owners/risks: (1) the trigger removal, which is blocked on a human verification gate and touches executable configuration; (2) the user-facing doc refresh, a large but purely textual change; (3) the durable memory record plus shared-task close-out. Folding docs into the trigger task would hide a sizable editorial diff behind a one-line YAML change, and folding memory into docs would mix history-writing with current-state prose.

## Established facts (verified 2026-11-23)

Use these; do not re-derive them.

- **Current trigger block** `.github/workflows/sync.yml:3-12` is `schedule:` with `- cron: '0 6 1 * *'`, `- cron: '0 6 2 * *'` (plus its 5-line rationale comment) and `workflow_dispatch:`. Lines `14-19` are `permissions: contents: read` + `concurrency: group: scheduled-sync, cancel-in-progress: false`; lines `21-49` are the job (checkout, Temurin 21, `mvn -B -q package`, `java -jar ... sync`, eight secret env entries). Workflow `name: Scheduled sync` (line 1).
- **Nothing else references the workflow:** no file under `src/` or `scripts/` mentions `sync.yml`, `workflow`, or `schedule` (verified by recursive search). No Java/test change is needed and the 80% JaCoCo gate is unaffected.
- **Decision is already durable:** `docs/ai/decisions/ADR-0013-scheduled-workflow-deactivation.md` is `Status: accepted` (owner approved Option B 2026-11-20; `docs/ai/logs/2026-11.md:260`). Its Follow-up (`:69-75`) already scopes this work, including the ordering rule.
- **GitHub API fact (2026 docs):** `POST /repos/{owner}/{repo}/actions/workflows/{workflow_id}/dispatches` returns **204 No Content** by default. Send `return_run_details: true` in the body (with header `X-GitHub-Api-Version: 2026-03-10`) to get **HTTP 200** with `workflow_run_id`, `run_url`, `html_url`; body still requires `ref` (branch or tag). `workflow_id` may be the file name `sync.yml`. The URL therefore is `https://api.github.com/repos/PKCPablo/bank2sheets/actions/workflows/sync.yml/dispatches` with `ref: master` and `return_run_details: true`.
- **Dispatch acceptance is not run success:** the external job only sees the 200 response; a run that starts and then fails (bank `429`, expired session, missing secret) is visible only in the Actions tab / GitHub failure notifications to the PAT owner (ADR-0013 Consequences).
- **Stale current-state docs** (all still describe native cron / fork schedule behavior):
  - `README.md:135` (step 9: "enable Actions/workflows ... GitHub disables scheduled workflows in new forks ... monthly crons (`0 6 1 * *` ... `0 6 2 * *`) ... GitHub disables schedules after 60 days").
  - `README.md:152` troubleshooting `429` row ("the scheduled workflow retries automatically on the 2nd").
  - `README.md:153` troubleshooting "Scheduled workflow does not run" row (issue #23 did not list it; still stale).
  - `README.md:233` scheduled-sync section (monthly crons, "manual dispatch is also available", fork schedule rationale).
  - `README.md:252` the 60-day caveat to rewrite/remove (its "a manual `workflow_dispatch` run or any repo activity re-enables the schedule" is inaccurate and becomes moot).
  - `README.md:264` ("with the monthly cron, before the February 1 run"; not listed in issue #23 but factually stale).
  - `README.md:272` ("its own scheduled workflow and secrets").
  - `AGENTS.md:51` scheduled-sync bullet.
  - `docs/ai/architecture.md:5`, `:15`, `:34` (the `429` recovery sentence "the scheduled workflow retries automatically on the 2nd"), and `:41`.
  - `docs/ai/README.md:9` status sentence ("monthly GitHub Actions sync is verified") needs a one-clause accuracy update.
- **Historical text must stay untouched:** earlier `docs/ai/plans/**`, earlier `docs/ai/logs/2026-11.md` sections, and ADR-0007/0008/0009/0011/0013 bodies keep their old cron wording; only append a dated implementation note to ADR-0013 (precedent: dated amendments in other ADRs).
- **Owner prerequisite is not yet proven in-repo:** no artifact can confirm cron-job.org jobs exist. The ordering rule from issue #23/ADR-0013 is therefore a hard gate before Task 1.

## Blocking decisions / required gates

1. **Gate G1 (human, before Task 1):** the owner must (a) create the fine-grained PAT (`Only select repositories` -> `PKCPablo/bank2sheets`; `Actions: Read and write`; no other permissions; **no expiration** per the owner decision on 2026-12-02), (b) create/verify the cron-job.org jobs for the 1st and 2nd at **06:00 UTC** posting the dispatch request above with body `{"ref":"master","return_run_details":true}`, header `X-GitHub-Api-Version: 2026-03-10`, failure notifications on, MFA enabled on the cron-job.org account, token only as `Authorization: Bearer <PAT>`, and (c) run one "Test run" that returns HTTP 200 with a `workflow_run_id`/`run_url` (204 without `return_run_details`) and confirm the corresponding Actions run completes. Record the date and the run URL/id as evidence. **Do not start Task 1 without this evidence** — removing `schedule:` without a working external trigger silently stops the sync.
   - **Owner decision (2026-12-02): non-expiring PAT.** Accepted residual risk: the token is scoped to Actions on this one repository, so a leak cannot read repository secrets/code or reach the bank/Google APIs directly; the worst case is unwanted dispatches (bank-access spend), cancelled/deleted runs, or a disabled workflow. Mitigations: exact scope, MFA on cron-job.org, failure notifications on, manual revocation if a leak is suspected. This supersedes the "short expiry" recommendation in ADR-0013; record a dated note there in Task 3.
2. **Transitional cost acceptance:** if the cron jobs go live before Task 1 lands, both the 1st cron and the external job fire on the 1st; `concurrency` queues rather than cancels, so expect one extra bank access. This is accepted in ADR-0013; no code change.
3. **Owner approval to close issue #23** (Task 3, Step 4) after Tasks 1-2 validate.
4. **Assumptions (not blocking; flag if the owner disagrees):** keep workflow `name: Scheduled sync` (no rename; the API path uses the file name, not the display name); document two cron-job.org jobs (1st + 2nd) rather than one job with retry; document `ref: master`.

## Gate G1 evidence (dispatch)

- **2026-12-02 19:27:31 GMT:** cron-job.org "Test run" returned **HTTP 200** with `workflow_run_id` `46952082493` (`run_url` `https://api.github.com/repos/PKCPablo/bank2sheets/actions/runs/46952082493`). GitHub run **#15** (event `workflow_dispatch`, branch `master`, actor `PKCPablo`) completed **success** at 19:28:26 GMT; workflow state `active`.
- **Owner confirmed 2026-12-02:** both cron-job.org jobs exist (day 1 and day 2); the PAT exposed in the setup screenshot was revoked and both jobs use a new non-exposed PAT with the `Bearer ` prefix; both jobs use timezone **UTC**; failure/recovery notifications are ON. Gate G1 is satisfied. Note the Test run proves dispatch acceptance; the cron schedule/notification setup is owner-attested, not testable from the repo.

## Tasks

### Task 1: Remove the `schedule:` trigger from the sync workflow

**Objective:** After Gate G1 is satisfied, delete the `schedule:` block so `workflow_dispatch` is the only trigger, leaving permissions, concurrency, job steps, and secrets byte-identical.

**Files:**
- Modify: `.github/workflows/sync.yml:3-12`
- Validate: `.github/workflows/sync.yml`, `git diff -- .github/workflows/sync.yml`, `git diff --check`

**Step 1: Establish expected behaviour**

After the change, `on:` contains exactly `workflow_dispatch:` (no `schedule:`, no `cron:`). With no `schedule` trigger, the public-repo 60-day `disabled_inactivity` rule has nothing to disable; the workflow is triggered only by the external dispatch (or a manual `gh workflow run`/UI run). Everything else is unchanged: `name: Scheduled sync`, `permissions: contents: read`, `concurrency: group: scheduled-sync` with `cancel-in-progress: false`, `runs-on: ubuntu-latest`, `timeout-minutes: 10`, the four steps, the eight secret env entries, and the `java -jar target/bank2sheets-0.1.0-SNAPSHOT.jar sync` invocation. Delete the now-pointless 5-line rationale comment (`:5-11`) together with the crons, because it explains a trigger that no longer exists.

Gate check: the owner has reported Gate G1 evidence (HTTP 200 + a completed dispatch run). If not, stop and report the plan as blocked.

**Step 2: Add or update validation**

No unit test covers workflow YAML. Use read-only checks after editing (owner: `agent`):

- `Select-String -Path .github/workflows/sync.yml -Pattern 'cron|schedule'` -> **no matches**.
- `Select-String -Path .github/workflows/sync.yml -Pattern 'workflow_dispatch:','permissions:','contents: read','group: scheduled-sync','cancel-in-progress: false','timeout-minutes: 10','ENABLE_BANKING_SESSION_ID','BANK2SHEETS_PAYROLL_CONCEPT'` -> one match each.
- `git diff -- .github/workflows/sync.yml` -> only deletions of the `schedule:` block and its comment; zero added job/permission/secret lines.

Owner: `agent`.

**Step 3: Write minimal implementation**

Replace the trigger block with:

```yaml
on:
  workflow_dispatch:
```

Nothing else in the file changes. Do not rename the workflow, do not add inputs, do not touch `permissions`, `concurrency`, steps, or secrets.

Owner: `agent`.

**Step 4: Run test to verify pass**

Run the Step 2 checks plus `git diff --check` (clean) and `git status --short` (only `.github/workflows/sync.yml`). Expected: no `cron`/`schedule` matches; all anchors present; diff is deletions only; no whitespace errors. Do **not** run `.\scripts\mvn.ps1 test` — no Java changed (run it only if an unexpected non-doc file is touched).

Owner: `agent`.

**Step 5: Commit**

`git add .github/workflows/sync.yml`
`git commit -m "chore: remove scheduled trigger from sync workflow (issue #23)"`

Only if the user asks to commit; never stage `.env`, `bank2sheets-state.properties`, or credentials.

Owner: `agent` (commit on explicit request).

### Task 2: Refresh the current-state docs for the external dispatch trigger

**Objective:** Rewrite every live doc statement that claims a native GitHub cron, fork schedule enablement, or 60-day schedule deactivation, so users see `workflow_dispatch`-only plus the owner-supplied external dispatcher and its failure modes.

**Files:**
- Modify: `README.md:135`, `:152`, `:153`, `:231-233`, `:252`, `:264`, `:272`
- Modify: `AGENTS.md:51`
- Modify: `docs/ai/architecture.md:5`, `:15`, `:34`, `:41`
- Validate: `README.md`, `AGENTS.md`, `docs/ai/architecture.md`, `git diff --check`

**Step 1: Establish expected behaviour**

After the change, a reader who greps the live docs finds no claim that GitHub runs this workflow on a cron, that forks must re-enable a schedule, or that the 60-day rule can disable it. They do find: the workflow is `workflow_dispatch`-only; automatic sync requires an external dispatcher (cron-job.org) that the owner configures with a least-privilege PAT; the 1st/2nd-at-06:00-UTC cadence and the `429` next-day retry semantics are preserved by that dispatcher; dispatch acceptance is not run success; an expired PAT returns 401 and stops the sync silently (failure notifications + rotation reminder are the safety net); the GitHub 60-day rule no longer applies because there is no `schedule` trigger (ADR-0013). Historical plans/logs are untouched.

**Step 2: Add or update validation**

Read-only checks (owner: `agent`):

- `Select-String -Path README.md,AGENTS.md,docs/ai/architecture.md -Pattern "0 6 1 \* \*|0 6 2 \* \*|monthly cron|monthly crons|GitHub disables scheduled workflows|re-enables the schedule"` -> **no matches**. If a match remains, decide whether it is historical (allowed only in `docs/ai/plans|logs|decisions`) or live prose (must change).
- `Select-String -Path README.md,AGENTS.md,docs/ai/architecture.md -Pattern 'workflow_dispatch','cron-job.org','Actions: Read and write','ADR-0013'` -> each phrase present at least once in README and architecture/AGENTS as appropriate.
- `Select-String -Path README.md -Pattern '401'` -> present in the PAT-expiry caveat.
- `git diff --check` -> clean.

Owner: `agent`.

**Step 3: Write minimal implementation**

Required content per location (keep edits tight; preserve surrounding prose and table formatting):

1. **`README.md:135` (step 9):** automatic monthly sync now needs (i) Actions enabled in the repo/fork, (ii) the required secrets, and (iii) an external dispatch job the owner supplies: fine-grained PAT limited to the target repository with `Actions: Read and write` and no expiration (owner decision 2026-12-02; protect with MFA on cron-job.org and revoke manually if leaked), plus cron-job.org jobs for the 1st and 2nd at 06:00 UTC calling `POST https://api.github.com/repos/<owner>/<repo>/actions/workflows/sync.yml/dispatches` with `Accept: application/vnd.github+json`, `Authorization: Bearer <PAT>`, `Content-Type: application/json`, `X-GitHub-Api-Version: 2026-03-10`, body `{"ref":"master","return_run_details":true}` and failure notifications. Keep: run `workflow_dispatch` once against a disposable sheet first; sessions expire (~180 days). Replace the fork "GitHub disables scheduled workflows" rationale with "enable Actions/workflows in the fork" and the fork-owner requirement to replicate the PAT + external job. Drop the `0 6 1 * *` / `0 6 2 * *` / "60 days" claims.
2. **`README.md:152`:** change "the scheduled workflow retries automatically on the 2nd" to state that the external dispatcher's 2nd-of-month job retries automatically (same `429` semantics).
3. **`README.md:153`:** expand "Scheduled workflow does not run" to: enable Actions/workflows in the fork, add the required secrets, then check the external job's execution history / failure notifications and whether the PAT was revoked or invalidated (401).
4. **`README.md:231-233` (section paragraph):** state that `.github/workflows/sync.yml` has only `workflow_dispatch`; the owner's cron-job.org jobs dispatch it on the 1st and 2nd at 06:00 UTC (the 2nd is the automatic next-day `429` retry; a redundant 2nd run reports `appended 0 new row(s)` but still spends one bank access); a manual dispatch is also possible; dispatch acceptance (HTTP 200 with `workflow_run_id` when `return_run_details` is requested; 204 otherwise) is not run success, so check the Actions tab / GitHub failure notifications; the runner stays ephemeral and never runs `connect`; forks must replicate the external setup with their own PAT scoped to their repo.
5. **`README.md:252` (caveat):** delete the 60-day/re-enable claim and replace with: there is no `schedule` trigger, so GitHub's 60-day inactivity deactivation cannot apply (ADR-0013); the external job is the only automatic trigger, so its failure (revoked/invalid PAT -> HTTP 401, cron-job.org outage) stops sync silently; keep failure notifications on, protect the non-expiring PAT like a password (MFA on cron-job.org), and revoke/replace it manually if compromised.
6. **`README.md:264`:** "with the monthly external dispatch, before the February 1 dispatch".
7. **`README.md:272`:** "its own external trigger, PAT, and secrets" (keep the one-instance/fork-per-account point and the no-mapping statement).
8. **`AGENTS.md:51`:** rewrite the bullet: `.github/workflows/sync.yml` is `workflow_dispatch`-only; the external dispatcher (cron-job.org, owner PAT with `Actions: Read and write`) calls it on the 1st and 2nd at 06:00 UTC; the 2nd is the next-day `429` retry and appends 0 rows but still spends one bank access; repository Actions secrets unchanged; never runs `connect` (ephemeral runner, `ENABLE_BANKING_SESSION_ID`); no `schedule`, so the 60-day rule does not apply (ADR-0013); reference issue #23 and the 2026-11-23 verification evidence if available.
9. **`docs/ai/architecture.md`:** at `:5` and `:15`, replace the cron trigger description with `workflow_dispatch`-only dispatched externally on the 1st/2nd at 06:00 UTC (ADR-0013); at `:34`, change the `429` recovery parenthetical to "the externally scheduled 2nd-of-month dispatch retries automatically"; at `:41`, state scheduled headless sync runs via the `workflow_dispatch`-only workflow, dispatched by the external job. Keep the Actions-secrets phrase at `:40` and add that the dispatcher PAT lives only in the external job header, never in the repo.

Do not touch historical files or restate ADR-0013 in full; PR/issue references are enough where the README already uses them.

Owner: `agent`.

**Step 4: Run test to verify pass**

Run Step 2 checks plus a manual read of the edited README section to confirm the setup steps are executable without the issue text. Expected: zero stale-pattern matches in live docs; required phrases present; diff clean. No `mvn` run (docs only).

Owner: `agent`.

**Step 5: Commit**

`git add README.md AGENTS.md docs/ai/architecture.md`
`git commit -m "docs: describe external dispatch trigger for scheduled sync (issue #23)"`

Owner: `agent` (commit on explicit request).

### Task 3: Record the change in durable memory and close issue #23

**Objective:** Append the dated log entry and ADR implementation note, refresh the memory index status clause, mark this plan completed, and close issue #23 with the evidence summary.

**Files:**
- Modify: `docs/ai/logs/2026-11.md` (append a new `## 2026-11-23 - External dispatch trigger` section; leave all earlier sections untouched)
- Modify: `docs/ai/decisions/ADR-0013-scheduled-workflow-deactivation.md` (append a short `## Implementation (2026-11-23)` note after Follow-up, including the 2026-12-02 non-expiring-PAT decision that supersedes its "short expiry" recommendation)
- Modify: `docs/ai/README.md:9` (one-clause status accuracy update)
- Modify: `docs/ai/plans/2026-11-23_105141-external-scheduled-dispatch-trigger.md` (`status: completed`, `task: 3/3`, short Outcome section)
- Issue: `#23` (comment + close via shared-task helper)
- Validate: the log section, ADR note, plan frontmatter, secret scan, `git diff --check`

**Step 1: Establish expected behaviour**

Memory answers, without loading the transcript: what changed (no `schedule`; `workflow_dispatch` only), why (ADR-0013 / 60-day rule), who owns the external trigger (owner PAT + cron-job.org, 1st/2nd 06:00 UTC), what was verified and when (Gate G1 evidence: HTTP 200 + run URL/id, dates), and what the new failure modes are (revoked/invalid PAT 401, cron-job.org outage, dispatch acceptance != run success). It also records the owner's 2026-12-02 decision to use a non-expiring PAT (scope-limited to Actions on this repo) instead of the ADR's suggested short expiry. Issue #23 is closed with a completion summary and all status labels dropped.

**Step 2: Add or update validation**

Owner: `agent`:

- `Select-String -Path docs/ai/logs/2026-11.md -Pattern '^## 2026-11-23 - External dispatch trigger'` -> one match.
- `Select-String -Path docs/ai/decisions/ADR-0013-scheduled-workflow-deactivation.md -Pattern 'Implementation \(2026-11-23\)'` -> one match.
- `Select-String -Path docs/ai/plans/2026-11-23_105141-external-scheduled-dispatch-trigger.md -Pattern 'status: completed','task: 3/3'` -> one match each.
- Secret scan: `Select-String -Path docs/ai/logs/2026-11.md,docs/ai/decisions/ADR-0013-scheduled-workflow-deactivation.md,docs/ai/README.md -Pattern 'github_pat_|ghp_|BEGIN (RSA|PRIVATE)'` -> no matches (record the PAT only as `<PAT>`/`Bearer <PAT>`).
- `git diff --check` -> clean.
- `npx tsx .opencode/skills/shared-task/scripts/gh-issue.ts show 23` after closing -> `State: closed`, no `status:` label.

Owner: `agent`; closing requires the user's explicit go-ahead.

**Step 3: Write minimal implementation**

1. Append to `docs/ai/logs/2026-11.md` a `## 2026-11-23 - External dispatch trigger` section: issue #23 / plan path; `schedule:` removed from `.github/workflows/sync.yml` leaving `workflow_dispatch` only; permissions/concurrency/steps/secrets unchanged; Gate G1 evidence (PAT scope, no expiration per owner decision 2026-12-02, cron-job.org jobs, HTTP 200 + run URL/id, date); docs updated (README lines/sections, AGENTS.md, architecture.md, this log); semantics unchanged (idempotent 2nd run appends 0 rows, still one bank access); new failure modes (revoked/invalid PAT 401, scheduler outage, acceptance != success) and the manual-revocation note; validation results.
2. Append to ADR-0013 after `## Follow-up`:

   `## Implementation (2026-11-23)` — short note: `schedule:` removed, `workflow_dispatch` only, external dispatcher live with evidence, no change to sync semantics; link issue #23 and the plan path. Add a dated sentence recording the owner's 2026-12-02 decision to use a non-expiring PAT (Actions-only, single repo) superseding the earlier "short expiry" recommendation, with the residual-risk rationale. Do not rewrite the ADR's historical Decision/Alternatives/Consequences bodies.

3. `docs/ai/README.md:9`: replace the standalone claim "monthly GitHub Actions sync is verified" with "monthly sync is verified via the external `workflow_dispatch` trigger (no `schedule`; ADR-0013)" — a clause, not a new paragraph. Do not rewrite the rest of the long status sentence.
4. Update this plan's frontmatter to `status: completed`, `task: 3/3`, and add a short `## Outcome` with commit hashes, validation results, and any pending human validation.
5. Close the issue after Tasks 1-2 validate and the user approves:
   `npx tsx .opencode/skills/shared-task/scripts/gh-issue.ts close 23 "Removed the schedule trigger from .github/workflows/sync.yml (workflow_dispatch only). External cron-job.org dispatch verified on <date> (HTTP 200, run <url>); README/AGENTS/architecture and AI memory updated. ADR-0013 implemented."`
   Use the real verification date/run URL from Gate G1; do not invent evidence.

Owner: `agent` (issue close only with explicit user intent).

**Step 4: Run test to verify pass**

Run the Step 2 checks. Expected: all pass, secret scan empty, `git diff --check` clean, issue closed with no status label. No `mvn` run (docs only).

Owner: `agent`.

**Step 5: Commit**

`git add docs/ai/logs/2026-11.md docs/ai/decisions/ADR-0013-scheduled-workflow-deactivation.md docs/ai/README.md docs/ai/plans/2026-11-23_105141-external-scheduled-dispatch-trigger.md`
`git commit -m "docs: record external dispatch trigger change (issue #23)"`

Owner: `agent` (commit on explicit request).

## Out of scope

- Creating the PAT, cron-job.org account/jobs, or any external infrastructure (owner-only).
- Renaming the workflow, adding `workflow_dispatch` inputs, changing permissions, concurrency, job steps, timeouts, the Java code, config, or the secret names.
- Adding an in-repo scheduler, keepalive automation, watchdog workflow, or a fallback GitHub schedule (rejected in ADR-0013).
- Rewriting historical plans/logs/ADR bodies that describe the old cron (history stays as written).
- Changing `sync` semantics, idempotency, sheets behavior, or tests.
- Pushing, opening a PR, or closing the issue without explicit user intent.

## Validation ownership

| Validation | Owner | Notes |
| --- | --- | --- |
| Gate G1: PAT + cron-job.org jobs configured; "Test run" HTTP 200 with `return_run_details:true`; Actions run completes | human | External account + secrets; record date and run URL/id |
| `sync.yml` grep checks, diff review, `git diff --check` | agent | Read-only, bounded |
| README/AGENTS/architecture stale-pattern and required-phrase checks | agent | Read-only, bounded |
| Log/ADR/plan memory checks + secret scan | agent | Read-only, bounded |
| `.\scripts\mvn.ps1 test` | agent (only if non-doc files changed unexpectedly) | No Java change planned; full suite = JaCoCo 80% gate |
| Optional post-merge `gh workflow view sync.yml` (no `schedule`) | human | After the commit is pushed; read-only GitHub call |
| `gh-issue.ts close 23` | agent | After Tasks 1-2 validate and the user approves |

## Required gates

- `architect_review: false` — no new architectural decision; ADR-0013 is already accepted and reviewed. The change makes the codebase match that decision.
- `memory_update: true` — dated log entry, ADR-0013 implementation note, memory-index status clause, completed plan.
- Test gate: not applicable (YAML/docs only); run `.\scripts\mvn.ps1 test` only if an unexpected non-doc file changes.
- Gate G1 ordering: do not remove `schedule:` before a verified external dispatch exists.
- Owner approval before closing issue #23.

## Risks / notes

- **Silent-stop risk is the whole point:** if the external job is misconfigured or the PAT is revoked/invalid, nothing runs and nothing in GitHub complains. The README must make failure notifications and manual revocation explicit; because the owner chose a non-expiring PAT, there is no scheduled rotation signal, so the cron-job.org failure email (401) is the safety net. The 2nd-of-month job must actually exist to preserve the `429` retry.
- **Two approvals, not one:** a successful dispatch only proves the API accepted the event; verify the Actions run itself completes (session/secret/`429` failures surface there).
- **Transitional double run:** if cron jobs go live first, the 1st fires twice; `concurrency` queues, costing one extra bank access. Accepted; do not "fix" it by adding cancellation.
- **Forks:** the upstream PAT cannot be used by forks (secrets are repo-scoped and the PAT is repo-scoped). Fork docs must say each fork owner replicates the trigger with their own PAT and their own endpoint URL.
- **Keep the 60-day rule out of the docs as an active concern:** after this change it is historical context only (ADR-0013).

## Outcome

- Gate G1 satisfied (2026-12-02): cron-job.org "Test run" HTTP 200, `workflow_run_id` `46952082493`, GitHub run #15 (`workflow_dispatch`, `master`) completed success at 19:28:26 GMT; workflow state `active`. Owner decision 2026-12-02: non-expiring PAT (Actions-only, single repo), superseding the ADR's short-expiry recommendation.
- Task 1: `schedule:` removed from `.github/workflows/sync.yml` (`workflow_dispatch` only); Task 2: `README.md`, `AGENTS.md`, `docs/ai/architecture.md` refreshed; Task 3: log entry, ADR-0013 implementation note, memory-index status clause, issue #23 closed.
- Validation: sync.yml greps clean (no `cron:`/`schedule:` trigger keys remain — the unchanged workflow name and concurrency group still contain the word — anchors present); stale-pattern grep over live docs clean; `401` present in README; log/ADR/plan greps pass; secret scan 0 matches; `git diff --check` clean. No `mvn` run (docs/YAML only).
- Commits: `e2d2b4c` (workflow), `8ebea5d` (docs), `f5de56d` (memory/plan); pushed to `origin/master`.
- Pending human validation: the next real 1st-of-month dispatch and the 2nd-of-month retry job. Known gap: no `docs/ai/logs/2026-12.md` exists yet; the verification evidence is dated 2026-12-02 but recorded in the 2026-11 log per plan scope.
