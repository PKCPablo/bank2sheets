---
status: completed
created: 2026-12-28
task: 3/3
required_gates:
  architect_review: false
  memory_update: true
---

# Quality gates expansion implementation plan

**Goal:** Apply the owner-approved low-cost quality/tooling recommendations: tighten local Maven gates (coverage branch/method, Enforcer dependency rules, dependency analysis, wrapper checksum) and add CI supply-chain/security automation (Dependabot + CodeQL), then document the decisions without changing product behavior.

**Architecture:** Two additive layers around the existing build. (1) `pom.xml` gains stricter JaCoCo limits, four Enforcer dependency rules, and `maven-dependency-plugin:analyze-only` bound to `verify`; `.mvn/wrapper/maven-wrapper.properties` gains `distributionSha256Sum`. (2) New `.github/dependabot.yml` and `.github/workflows/codeql.yml` add dependency-update and security-scanning automation without touching `verify.yml`/`sync.yml` (both already run `./mvnw -B -q verify`, so the stronger local gate applies automatically). No product source change, no new dependency, no new runtime surface.

**Tech Stack:** Java 25, Maven 3.9.16 (wrapper 3.3.4 only-script, checksum-capable), JUnit 6.1.3, JaCoCo 0.8.16, Maven Enforcer 3.7.0, maven-dependency-plugin 3.11.0, Spotless 3.12.0 (Palantir 2.103.0), SpotBugs 4.10.5.0, GitHub Actions, `github/codeql-action@v4`, Dependabot.

**Scope classification:** `multi-task`

## Discovery facts (verified 2026-12-28)

- Baseline working tree clean at `d79c490` (`docs: move deferred features triage to ADR-0016`), `master` ahead 3 of `origin/master`; last local `.\scripts\mvn.ps1 verify` -> exit 0, 192 tests, 0 failures/errors/skips, JaCoCo line gate met, Spotless clean, SpotBugs 0 high-priority findings.
- Current JaCoCo ratios from `target/site/jacoco/jacoco.csv` (sums over classes): **line 93.42%**, **branch 84.17%**, **method 95.05%**. The pom gates only `LINE >= 0.80` (`pom.xml:99-119`); branch and method are not gated.
- `pom.xml` already pins all plugins and has one runtime dependency (Gson 2.15.0) and `junit-jupiter` (test, version via `junit-bom:6.1.3`). `verify`-bound checks currently: JaCoCo (also at `test`), Spotless, SpotBugs; Enforcer runs at `validate` with only `requireJavaVersion [25,)` and `requireMavenVersion [3.9.9,)`.
- Enforcer 3.7.0 built-in rules include `dependencyConvergence`, `banDuplicatePomDependencyVersions`, `requireUpperBoundDeps`, and `banDynamicVersions` (verified in the Apache Maven Enforcer built-in rules documentation).
- `maven-dependency-plugin` latest release is **3.11.0** (Maven Central metadata, last updated 2026-05-28). Its `analyze-only` goal binds to `verify` by default, requires `test-compile` to have run, and supports `<failOnWarning>true</failOnWarning>`, `<ignoreNonCompile>true</ignoreNonCompile>`, and explicit ignored-dependency lists. Known analyzer nuance: tests only import `org.junit.jupiter.api.*` while the pom declares the `junit-jupiter` aggregator, so the analyzer can report the aggregator mapping as a false positive; it must not cause compile-scope warnings (Gson) to be ignored.
- GitHub repo is **public** (`PKCPablo/bank2sheets`, `isPrivate: false`), so code scanning/CodeQL is available for this repo without a GHAS purchase. Latest `github/codeql-action` release is **v4** (v4.39.7).
- Maven Wrapper is 3.3.4 `only-script`; both `mvnw` (`:111`, `:226`) and `mvnw.cmd` (`:138`, `:144`) already implement `distributionSha256Sum` validation. `.mvn/wrapper/maven-wrapper.properties` currently has only `wrapperVersion`, `distributionType`, `distributionUrl` (no checksum).
- Existing CI: `.github/workflows/verify.yml` runs `./mvnw -B -q verify` on push (no secrets); `.github/workflows/sync.yml` (`workflow_dispatch`-only) also runs `./mvnw -B -q verify` before sync. There is no Dependabot config and no CodeQL workflow yet.
- Durable memory: `docs/ai/decisions/ADR-0004-dev-ergonomics-jdk21-wrapper-editorconfig-jacoco-gate.md` is the existing record for dev ergonomics/quality gates and already carries dated implementation notes (2026-10-27, 2026-11-14, 2026-12-02, 2026-12-15 static analysis); the new tooling belongs there as a dated note (no new ADR). Current-state docs mention "80% line" / "verify" in `README.md` (Build, `:155-173`), `AGENTS.md` (Setup & build/Testing/workflow, `:27-35`, `:47`), `docs/ai/architecture.md` (Stack `:15-16`, invariants `:73-74`), and `docs/ai/README.md` (status latest-change line).
- Approved recommendation (2026-12-28 conversation): item 1 includes branch `0.80` and optionally method `0.90`; this plan includes both (`METHOD >= 0.90` passes with ~5 points of margin). PMD, Checkstyle, PIT, Error Prone/NullAway, SonarCloud, OWASP dependency-check, actionlint/Prettier, ArchUnit and raising SpotBugs threshold to Medium remain deliberately out of scope.

## Tasks

### Task 1: Strengthen the local Maven quality gate and wrapper checksum

**Objective:** Enforce branch/method coverage, dependency hygiene standards, and wrapper integrity in the existing local/CI `verify` gate.

**Files:**
- Modify: `pom.xml`
- Modify: `.mvn/wrapper/maven-wrapper.properties`
- Validate: `.\scripts\mvn.ps1 test`, `.\scripts\mvn.ps1 verify`

**Step 1: Establish expected behavior**

- `.\scripts\mvn.ps1 test` still runs the 192-test suite and now fails if any of these BUNDLE ratios is below its threshold: `LINE >= 0.80`, `BRANCH >= 0.80`, `METHOD >= 0.90` (current ratios 93.42 / 84.17 / 95.05 leave margin; no new tests are expected).
- Enforcer at `validate` keeps the Java/Maven version rules and additionally rejects duplicate pom dependency versions, dependency convergence conflicts, upper-bound violations, and dynamic versions (`RELEASE`/`LATEST`/ranges/SNAPSHOT dependency requests).
- `verify` runs `maven-dependency-plugin:3.11.0:analyze-only` after compilation with `failOnWarning=true` on compile-scope dependencies (Gson must remain declared and used); test-scope JUnit aggregator analysis must not produce failures or be hidden by ignoring compile-scope dependencies.
- `.mvn/wrapper/maven-wrapper.properties` carries `distributionSha256Sum=<lowercase sha256 of apache-maven-3.9.16-bin.zip from repo.maven.apache.org>`; a fresh wrapper download verifies the checksum.
- No product source, dependency version, plugin version (other than adding dependency plugin), workflow, or output changes.

**Step 2: Add or update validation**

No new unit tests: these are build/standards gates. Validation is the existing full gate plus the explicit coverage/report and checksum checks:

```powershell
.\scripts\mvn.ps1 test
.\scripts\mvn.ps1 verify
Select-String -Path target\site\jacoco\jacoco.csv -Pattern '^GROUP' | Out-Null
git diff --check
```

Expected: `test` and `verify` -> `BUILD SUCCESS`, 192 tests, 0 failures/errors/skips, JaCoCo line/branch/method checks met (all three limits listed in the check output/configuration; no `Rule violated` output), Enforcer rules pass, dependency analysis reports no failing warnings, Spotless clean, SpotBugs 0 high-priority findings.

**Step 3: Write minimal implementation**

1. In `pom.xml` JaCoCo `check` execution (inside the existing BUNDLE rule limits, next to `LINE`), add:

```xml
<limit>
  <counter>BRANCH</counter>
  <value>COVEREDRATIO</value>
  <minimum>0.80</minimum>
</limit>
<limit>
  <counter>METHOD</counter>
  <value>COVEREDRATIO</value>
  <minimum>0.90</minimum>
</limit>
```

2. In the `enforce-toolchain` execution rules, add alongside the two existing `require*` rules:

```xml
<dependencyConvergence/>
<banDuplicatePomDependencyVersions/>
<requireUpperBoundDeps/>
<banDynamicVersions/>
```

3. Add a `maven-dependency-plugin` build plugin entry (version `3.11.0`) with an execution `dependency-analyze` bound to `verify`, goal `analyze-only`, and configuration:

```xml
<failOnWarning>true</failOnWarning>
<ignoreNonCompile>true</ignoreNonCompile>
```

Run `.\scripts\mvn.ps1 verify`. If and only if `analyze-only` reports the known JUnit aggregator false positive (`org.junit.jupiter:junit-jupiter-api` used but undeclared / `org.junit.jupiter:junit-jupiter` declared but unused), add the narrow ignores in the same plugin configuration:

```xml
<ignoredUsedUndeclaredDependencies>
  <ignoredUsedUndeclaredDependency>org.junit.jupiter:junit-jupiter-api</ignoredUsedUndeclaredDependency>
</ignoredUsedUndeclaredDependencies>
<ignoredUnusedDeclaredDependencies>
  <ignoredUnusedDeclaredDependency>org.junit.jupiter:junit-jupiter</ignoredUnusedDeclaredDependency>
</ignoredUnusedDeclaredDependencies>
```

Do not ignore Gson or any other compile-scope dependency. If an Enforcer rule reports a pre-existing real issue, fix it in the pom (e.g. explicit versions) rather than removing the rule; if a rule cannot pass for an external reason, stop and report the evidence before weakening it.

4. Compute the official Maven 3.9.16 zip SHA-256 and add `distributionSha256Sum` to `.mvn/wrapper/maven-wrapper.properties` (keep LF and final newline):

```powershell
$url = 'https://repo.maven.apache.org/maven2/org/apache/maven/apache-maven/3.9.16/apache-maven-3.9.16-bin.zip'
$tmp = Join-Path $env:TEMP 'apache-maven-3.9.16-bin.zip'
Invoke-WebRequest -Uri $url -OutFile $tmp
(Get-FileHash -Algorithm SHA256 $tmp).Hash.ToLower()
```

Set `distributionSha256Sum=<that lowercase hex>` as a new line after `distributionUrl`. Do not change `wrapperVersion`, `distributionType`, or `distributionUrl`. Remove the temporary zip after use if desired (outside the repo).

**Step 4: Run test to verify pass**

```powershell
.\scripts\mvn.ps1 test
.\scripts\mvn.ps1 verify
git diff --check
git status --short
```

Expected: both builds green with 192 tests and all three coverage gates met; Enforcer passes with the four added rules; dependency analysis passes (with only the narrow JUnit ignores if needed); Spotless clean; SpotBugs 0 high-priority findings; `git diff --check` clean; only `pom.xml` and `.mvn/wrapper/maven-wrapper.properties` changed (plus the plan file). If Spotless or another format-sensitive step complains, run `.\scripts\mvn.ps1 spotless:apply` and re-run `verify`.

**Step 5: Commit**

Do not commit unless the user explicitly asks. If asked:

```powershell
git add pom.xml .mvn/wrapper/maven-wrapper.properties
git commit -m "build: expand quality gates and pin wrapper checksum"
```

### Task 2: Add Dependabot and CodeQL CI automation

**Objective:** Add automated dependency-update PRs and GitHub code scanning for the Java CLI without touching the existing verify/sync workflows.

**Files:**
- Create: `.github/dependabot.yml`
- Create: `.github/workflows/codeql.yml`
- Validate: `git diff --check`, YAML content anchors, human GitHub Actions/repo-settings checks

**Step 1: Establish expected behavior**

- Dependabot checks the `maven` ecosystem at `/` and the `github-actions` ecosystem at `/` weekly and can open PRs (no auto-merge configured; the repo remains one-developer push-to-master).
- CodeQL runs on pushes to `master` and on manual `workflow_dispatch` only (no `pull_request` trigger, no `schedule` trigger; one-developer repo and avoids scheduled-workflow deactivation). It builds the project with the repo wrapper on JDK 25 (`./mvnw -B -q -DskipTests test-compile`), analyzes `java-kotlin`, and uploads results to GitHub code scanning. It needs only `contents: read` and `security-events: write` permissions and must not require secrets.
- `verify.yml` and `sync.yml` stay byte-identical; CodeQL is a separate workflow; no new runtime dependency or build plugin.
- First CodeQL execution happens only after a push to GitHub (human validation); local build behavior is unchanged.

**Step 2: Add or update validation**

Agent-owned checks:

```powershell
git diff --check
Select-String -Path .github\dependabot.yml -Pattern 'version: 2','maven','github-actions','interval: weekly'
Select-String -Path .github\workflows\codeql.yml -Pattern 'branches: \[master\]','workflow_dispatch','security-events: write','languages: java-kotlin','build-mode: manual','github/codeql-action/init@v4','github/codeql-action/analyze@v4','./mvnw -B -q -DskipTests test-compile'
```

Expected: both files exist with LF endings and final newlines; all anchors match; no changes to the two existing workflows.

**Step 3: Write minimal implementation**

Create `.github/dependabot.yml`:

```yaml
version: 2
updates:
  - package-ecosystem: maven
    directory: /
    schedule:
      interval: weekly

  - package-ecosystem: github-actions
    directory: /
    schedule:
      interval: weekly
```

Create `.github/workflows/codeql.yml`:

```yaml
name: CodeQL

on:
  push:
    branches: [master]
  workflow_dispatch:

permissions:
  contents: read
  security-events: write

concurrency:
  group: codeql-${{ github.ref }}
  cancel-in-progress: true

jobs:
  analyze:
    runs-on: ubuntu-latest
    timeout-minutes: 20
    steps:
      - uses: actions/checkout@v7

      - uses: actions/setup-java@v6
        with:
          distribution: temurin
          java-version: '25'
          cache: maven

      - name: Initialize CodeQL
        uses: github/codeql-action/init@v4
        with:
          languages: java-kotlin
          build-mode: manual

      - name: Build for CodeQL
        run: ./mvnw -B -q -DskipTests test-compile

      - name: Analyze
        uses: github/codeql-action/analyze@v4
```

Do not edit `.github/workflows/verify.yml` or `.github/workflows/sync.yml`; do not add secrets, schedules, PR triggers, auto-merge, or additional ecosystems.

**Step 4: Run test to verify pass**

```powershell
git diff --check
git status --short
```

Expected: only the two new files (plus the plan file) are untracked/changed; whitespace check clean. Local Maven verify is unaffected (no pom/code changes in this task).

**Step 5: Commit**

Do not commit unless the user explicitly asks. If asked:

```powershell
git add .github/dependabot.yml .github/workflows/codeql.yml
git commit -m "ci: add dependabot and codeql"
```

### Task 3: Record quality-gate decisions in durable memory and docs

**Objective:** Document the expanded gates and CI automation accurately in user docs, agent instructions, the ADR record, and the monthly log, including human-only GitHub settings.

**Files:**
- Modify: `docs/ai/decisions/ADR-0004-dev-ergonomics-jdk21-wrapper-editorconfig-jacoco-gate.md`
- Modify: `README.md` (Build section)
- Modify: `AGENTS.md` (Setup & build, Testing, Git workflow/CI notes)
- Modify: `docs/ai/architecture.md` (Stack, quality-gate invariants)
- Modify: `docs/ai/README.md` (status latest change)
- Modify: `docs/ai/logs/2026-12.md` (append a new dated section)
- Validate: `Select-String` stale-claim sweep, `git diff --check`, final `.\scripts\mvn.ps1 verify`

**Step 1: Establish expected content**

- `ADR-0004` gets a new `## Implementation note (2026-12-28)` (leave existing notes/history untouched; no new ADR) recording: JaCoCo BUNDLE limits now `LINE >= 0.80`, `BRANCH >= 0.80`, `METHOD >= 0.90`; Enforcer gains `dependencyConvergence`, `banDuplicatePomDependencyVersions`, `requireUpperBoundDeps`, `banDynamicVersions`; `maven-dependency-plugin:3.11.0:analyze-only` bound to `verify` with `failOnWarning=true` and `ignoreNonCompile=true` (narrow JUnit aggregator ignores only if actually needed); wrapper `distributionSha256Sum` for Maven 3.9.16; Dependabot weekly `maven` + `github-actions`; CodeQL `@v4` workflow on push to `master` + `workflow_dispatch`, manual `test-compile` build on JDK 25; public repo so code scanning needs no GHAS; PMD/Checkstyle/PIT/etc. still deferred; reference `docs/ai/plans/2026-12-28_143928-quality-gates-expansion.md`.
- `README.md` Build section: coverage gates are now 80% lines, 80% branches, 90% methods (`mvn test`); `mvn verify` additionally runs dependency analysis and Enforcer dependency rules; push CI still runs `verify` and a separate CodeQL workflow scans pushes to `master`; Dependabot opens weekly Maven/Actions PRs; wrapper checksum pins Maven 3.9.16; mention human GitHub settings (Dependabot alerts/security updates, secret scanning + push protection).
- `AGENTS.md`: Setup & build/Testing bullets list the expanded `verify` contents (coverage gates, Enforcer rules, dependency analysis, Spotless, SpotBugs, fat JAR), CodeQL and Dependabot config files, and the human repo-setting prerequisites; keep commands unchanged and note `verify.yml`/`sync.yml` still use `./mvnw -B -q verify`.
- `docs/ai/architecture.md`: Stack bullets updated (JaCoCo limits, dependency plugin, Enforcer rules, wrapper checksum, Dependabot, CodeQL) and invariants `mvn test`/`mvn verify` lines updated to the new gates; keep historical/tool-chain facts consistent.
- `docs/ai/README.md`: latest-change status adds the quality gates expansion (and keeps the prior 2026-12-18/28 entries as "Earlier").
- `docs/ai/logs/2026-12.md`: append a `## 2026-12-28 - Quality gates expansion` entry recording shipped changes, validation evidence, commit hashes (or `pending (delivery-owned)`), and human validation pending (first push: CodeQL run green and code scanning visible; enable Dependabot alerts/security updates + secret scanning/push protection in repo settings; fresh wrapper download checksum validated by CI).

**Step 2: Add or update validation**

Agent-owned checks:

```powershell
Select-String -Path README.md,AGENTS.md,docs\ai\architecture.md,docs\ai\README.md,docs\ai\decisions\ADR-0004-dev-ergonomics-jdk21-wrapper-editorconfig-jacoco-gate.md -Pattern 'BRANCH >= 0.80|METHOD >= 0.90|branch.*80|method.*90|analyze-only|3\.11\.0|dependencyConvergence|banDynamicVersions|distributionSha256Sum|Dependabot|CodeQL'
Select-String -Path README.md,AGENTS.md,docs\ai\architecture.md -Pattern '80% line-coverage gate|80% line gate|enforces an 80% line' 
git diff --check
```

Expected: new claims present; stale "only 80% line" gate wording absent from current-state docs (historical log/ADR entries may keep old wording); diff check clean.

**Step 3: Write minimal implementation**

Append the ADR-0004 dated note and log section; update the current-state docs listed above. Do not rewrite historical log entries, prior ADR notes, or historical plan files. Do not create an ADR-0017; the quality-tooling decisions belong to ADR-0004. Keep README/AGENTS/architecture concise and match existing terminology.

**Step 4: Run test to verify pass**

```powershell
.\scripts\mvn.ps1 verify
Select-String -Path docs\ai\logs\2026-12.md -Pattern 'Quality gates expansion'
git diff --check
git status --short
```

Expected: `verify` -> `BUILD SUCCESS`, 192 tests, 0 failures/errors/skips, JaCoCo line/branch/method gates met, Spotless clean, SpotBugs 0 high-priority findings; new log section present once; only intended docs changed (plus the plan file).

**Step 5: Commit**

Do not commit unless the user explicitly asks. If asked:

```powershell
git add docs/ai/decisions/ADR-0004-dev-ergonomics-jdk21-wrapper-editorconfig-jacoco-gate.md README.md AGENTS.md docs/ai/architecture.md docs/ai/README.md docs/ai/logs/2026-12.md docs/ai/plans/2026-12-28_143928-quality-gates-expansion.md
git commit -m "docs: record quality gates expansion"
```

## Validation summary

After all tasks:

```powershell
.\scripts\mvn.ps1 verify
git diff --check
git status --short
```

Expected: `BUILD SUCCESS`, 192 tests, 0 failures/errors/skips, JaCoCo line/branch/method gates met, Enforcer + dependency analysis + Spotless + SpotBugs green, fat JAR built; clean diff check; only intended files changed (`pom.xml`, `.mvn/wrapper/maven-wrapper.properties`, `.github/dependabot.yml`, `.github/workflows/codeql.yml`, docs/memory, plan file).

## Validation ownership

| Validation | Owner | Command / procedure | Expected |
|---|---|---|---|
| Maven test + coverage gates | agent | `.\scripts\mvn.ps1 test` | green, 192 tests; LINE >= 80%, BRANCH >= 80%, METHOD >= 90% |
| Full local quality gate | agent | `.\scripts\mvn.ps1 verify` | `BUILD SUCCESS`; Enforcer rules, dependency analysis, Spotless, SpotBugs, fat JAR all green |
| Dependency analysis expectations | agent | `verify` output / `select-string` on plugin config | only narrow JUnit aggregator ignores if reported; Gson stays checked |
| Wrapper checksum calculation | agent | SHA-256 of official `apache-maven-3.9.16-bin.zip` vs `distributionSha256Sum` property | match (fresh-download verification via CI) |
| Whitespace / scope | agent | `git diff --check`, `git status --short` | clean; only intended files |
| Durable memory freshness | agent | `Select-String` entries in `ADR-0004`, `README.md`, `AGENTS.md`, `architecture.md`, `docs/ai/README.md`, `logs/2026-12.md` | new claims present, stale current-state wording gone |
| First CodeQL workflow run | human | push to GitHub, then check Actions run and Security > Code scanning alerts | CodeQL run green, alerts visible (or documented follow-up if JDK 25/CodeQL incompatibility appears) |
| Fresh wrapper checksum enforcement | human | first push CI `verify` run (fresh runner downloads wrapper) or delete local wrapper cache and run `.\scripts\mvn.ps1 -version` | wrapper download verifies checksum and Maven runs |
| GitHub repo settings | human | repo Settings: enable Dependabot alerts + security updates, secret scanning + push protection | settings enabled; Dependabot version PRs appear after config lands on `master` |

## Blocking gates and risks

- No blocking decision. Required gates: `architect_review: false` (tooling/CI/docs only; no architecture boundary or product contract change), `memory_update: true` (Task 3 updates ADR-0004 and the 2026-12 log).
- Assumption recorded from the approved recommendation: include `METHOD >= 0.90` alongside `BRANCH >= 0.80` (current 95.05% / 84.17%; drop METHOD only if the owner explicitly prefers branch-only).
- Enforcer rule risk: `requireUpperBoundDeps` / `dependencyConvergence` may surface a pre-existing dependency conflict; resolve it in `pom.xml` explicitly, do not silently remove the rule or downgrade pins.
- Dependency-analysis risk: JUnit aggregator/test-scope false positives; apply only the two documented narrow ignores if reported. Never ignore Gson or compile-scope dependencies.
- CodeQL/JDK 25 integration is the only unverified external step (public repo verified; action v4 current). If the first run fails due to CodeQL/JDK 25 or manual build mode, fix the CodeQL workflow only (e.g. `build-mode`/build command) without changing the project's Java 25 baseline; record the outcome in the log.
- Dependabot PRs are advisory and unmerged until the owner acts; no auto-merge, no new workflow permissions beyond Dependabot defaults (read/write repo contents/PRs managed by GitHub).
- Wrapper checksum is not exercised locally while the Maven distribution is cached; the first CI run on a fresh runner validates it (human-owned).

## Deliberately out of scope

- PMD, Checkstyle, PIT mutation testing, Error Prone/NullAway, SonarCloud, OWASP dependency-check, actionlint/Prettier/editorconfig-checker, ArchUnit, and raising SpotBugs `threshold` above `High`.
- Product code, tests, dependency versions (Gson/JUnit/plugins other than adding `maven-dependency-plugin`), workflows `verify.yml`/`sync.yml`, secrets, and runtime behavior.
- Branch protection/required checks, PR workflow conventions, auto-merge, and any new scheduled workflows.
- Reopening ADR-0016 discarded items or the ponytail audit kept items.
