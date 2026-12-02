---
status: completed
created: 2026-12-02
task: 1/1
required_gates:
  architect_review: false
  memory_update: true
---

# Update sync workflow action majors implementation plan

**Goal:** Remove the Node.js 20 and `setup-java v4` deprecation annotations from the scheduled sync workflow by moving `actions/checkout` and `actions/setup-java` to their current Node 24-capable majors, without changing build, sync, trigger, permission, concurrency, Java, or secret behavior (GitHub issue #24).

**Architecture:** Two action-version edits in `.github/workflows/sync.yml`. The job still runs on `ubuntu-latest`, keeps Temurin Java 21 and the Maven cache, builds the fat JAR with `mvn -B -q package`, and runs the same `sync` command with the same secret env block. No Java, test, config, or docs-file code change; only a dated AI-memory log entry is added.

**Tech Stack:** GitHub Actions YAML, `actions/checkout@v7`, `actions/setup-java@v6`, Maven/JDK 21 wrapper. No dependency or application change.

**Scope classification:** `single-task`

## Discovery facts (verified 2026-12-02)

- `.github/workflows/sync.yml:19` is `actions/checkout@v4`; `.github/workflows/sync.yml:21` is `actions/setup-java@v4` (with `distribution: temurin`, `java-version: '21'`, `cache: maven` at lines 23-25). These are the only `@v4` action refs in the repository (grep across the repo).
- Latest stable releases queried via GitHub API: `actions/checkout` `v7.0.1` and `actions/setup-java` `v6.3.0`. Issue #24 targets the floating majors `@v7` and `@v6`.
- `.github/workflows/sync.yml` is the only workflow (`Get-ChildItem .github/workflows`). Its trigger is `workflow_dispatch` only; `permissions: contents: read`, `concurrency: group: scheduled-sync`, the four steps, and the eight secret env entries must stay unchanged.
- `README.md` and `docs/ai/architecture.md` do not pin action versions (only generic `actions/setup-java` mentions), so no user/architecture doc edit is required.
- Issue #25 (Java 25 / JUnit 6 upgrade) explicitly defers the `@v7`/`@v6` action bumps to #24 and only later changes `java-version` to `'25'`. #24 must keep `java-version: '21'`.

## Tasks

### Task 1: Bump sync workflow actions to Node 24-capable majors

**Objective:** Replace the two deprecated `@v4` action refs with `@v7` (checkout) and `@v6` (setup-java), verify the workflow contract is otherwise unchanged, and record the change in durable memory.

**Files:**
- Modify: `.github/workflows/sync.yml:19` and `.github/workflows/sync.yml:21`
- Create: `docs/ai/logs/2026-12.md` (dated log entry; append if it already exists)
- Validate: `.github/workflows/sync.yml`, `.\scripts\mvn.ps1 test`

**Step 1: Establish expected behaviour**

The workflow must use `actions/checkout@v7` and `actions/setup-java@v6`. Everything else stays byte-identical: `workflow_dispatch` trigger, `permissions: contents: read`, `concurrency: group: scheduled-sync / cancel-in-progress: false`, `runs-on: ubuntu-latest`, `timeout-minutes: 10`, `distribution: temurin`, `java-version: '21'`, `cache: maven`, the build step `mvn -B -q package`, the sync step (`java -jar target/bank2sheets-0.1.0-SNAPSHOT.jar sync`), and all eight secret env entries. No `@v4` action ref may remain.

**Step 2: Add or update validation**

Agent-owned static checks before and after the edit:

```powershell
Select-String -Path .github/workflows/sync.yml -Pattern 'actions/(checkout|setup-java)@v[0-9]+'
Select-String -Path .github/workflows/sync.yml -Pattern '@v4'
```

Expected after the edit: the first command shows `actions/checkout@v7` and `actions/setup-java@v6`; the second returns no matches. Also assert the preserved contract with:

```powershell
Select-String -Path .github/workflows/sync.yml -Pattern 'workflow_dispatch|java-version|temurin|cache: maven|mvn -B -q package|bank2sheets-0.1.0-SNAPSHOT.jar sync|permissions:|concurrency:'
```

Expected: each anchor is present. Run `git diff --check` to confirm no whitespace errors.

Agent-owned regression check: `.\scripts\mvn.ps1 test`.

**Step 3: Write minimal implementation**

Edit only the two action lines:

- Line 19: `- uses: actions/checkout@v4` -> `- uses: actions/checkout@v7`
- Line 21: `- uses: actions/setup-java@v4` -> `- uses: actions/setup-java@v6`

Do not change `java-version`, do not touch triggers/permissions/concurrency/steps/secrets, and do not add SHA pins, Dependabot, or any new file other than the dated log entry.

**Step 4: Run test to verify pass**

Run: `.\scripts\mvn.ps1 test`

Expected: full suite green, 0 failures/errors, JaCoCo >= 80% line gate met, `BUILD SUCCESS`. This does not exercise the workflow YAML but guards the build the job runs.

**Step 5: Commit**

```powershell
git add .github/workflows/sync.yml docs/ai/logs/2026-12.md
git commit -m "chore: update sync workflow action majors (issue #24)"
```

## Human validation gate (required before closing #24)

The only way to confirm the deprecation annotations are gone is a GitHub Actions run, and a `workflow_dispatch` run executes the real `sync` (spending one Enable Banking access). Choose one:

- Preferred: let the next external cron-job.org dispatch (1st or 2nd at 06:00 UTC) run, then open that run's **Annotations** section.
- Optional: trigger `workflow_dispatch` manually (`gh workflow run sync.yml` or the Actions UI), accepting one bank access.

Expected: the run completes successfully and the Annotations section shows no `Node.js 20 is deprecated` and no `setup-java v4 is deprecated` messages. If the run fails for bank/secret reasons, that is independent of this change; record it and re-check annotations on the next successful run.

## Out of scope / coordination

- Java version bump to 25, JUnit 6, Gson/Surefire/JaCoCo/shade upgrades, and `scripts/jdk.ps1` changes belong to issue #25. #24 keeps `java-version: '21'`; #25 will rebase that single line on top of these action majors.
- No change to the external dispatcher, triggers, permissions, concurrency, secrets, or sync semantics (#23 / ADR-0013).
- No SHA pinning, Dependabot/Renovate, or new build/test dependencies.

## Required gates

- `architect_review: false` - no architecture boundary, decision, or contract change.
- `memory_update: true` - add the dated `docs/ai/logs/2026-12.md` entry (workflow edit, validation evidence, commit hash, pending human run).
- Human gate: one Actions run to confirm zero deprecation annotations (see above).
