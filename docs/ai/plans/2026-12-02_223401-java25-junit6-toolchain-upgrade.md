---
status: completed
created: 2026-12-02
task: 4/4
required_gates:
  architect_review: false
  memory_update: true
---

# Java 25 / JUnit 6 toolchain upgrade implementation plan

**Goal:** Move the build, test, runtime and CI chain to Java 25 LTS and the current stable dependency/plugin versions, keeping the suite green, the JaCoCo 80% line gate met, the fat JAR runnable, and the sync workflow working without Node 20 / `setup-java v4` deprecation annotations (GitHub issue #25).

**Architecture:** No application or pipeline change. Four independent layers are updated in order: PowerShell JDK discovery (25+), Maven build metadata (release + dependency/plugin versions), the GitHub Actions workflow (`java-version: '25'`), and durable memory (dated ADR amendments + log). Historical ADR/plan/log bodies are not rewritten; current-state docs (`README.md`, `AGENTS.md`, `docs/ai/architecture.md`) are updated in place.

**Tech Stack:** Java 25 LTS (Temurin), Maven 3.9.16, Gson 2.15.0, JUnit Jupiter 6.1.3 via `junit-bom`, maven-surefire-plugin 3.6.1, JaCoCo 0.8.16, maven-shade-plugin 3.6.2, GitHub Actions (`actions/checkout@v7`, `actions/setup-java@v6`).

**Scope classification:** `multi-task`

**Task budget rationale:** four reviewable deliverables with distinct validation gates and reversibility units — PowerShell discovery, Maven build, CI workflow, and memory. Each touches a separate file set and can be committed independently; keeping them separate avoids a single unreviewable "upgrade everything" commit.

## Discovery facts (verified 2026-12-02)

- `pom.xml` currently has `maven.compiler.release=21`, Gson `2.11.0`, JUnit Jupiter `5.10.2`, Surefire `3.2.5`, JaCoCo `0.8.15`, shade `3.5.2`.
- `.github/workflows/sync.yml` already uses `actions/checkout@v7` and `actions/setup-java@v6` (GitHub issue #24 landed in commit `ba2b4e7`); only `java-version: '21'` remains for this issue.
- `scripts/jdk.ps1` resolves JDK 21+ (`Find-Jdk21Home`/`Find-Java21Exe`, `-ge 21`, `-Filter 'jdk-21*'`); `scripts/mvn.ps1` and `scripts/run.ps1` call those functions and print 21+ messages.
- Local machine: `C:\Program Files\Java` has only `jdk-1.8`, `jdk-11`, `jdk-21`; `JAVA_HOME` points at JDK 8 and `java` is not on `PATH`. Maven is 3.9.16. **No JDK 25 is installed locally** (blocking prerequisite for local build validation).
- Test sources import only `org.junit.jupiter.api.Test`, `org.junit.jupiter.api.io.TempDir`, and standard `Assertions` methods; JUnit 6 keeps these APIs. JUnit 6 requires Java 17+ and Surefire >= 3.0.0; Surefire 3.6.x runs all tests through the unified JUnit Platform provider.
- Maven Central metadata checked (2026-12-02): Gson `2.15.0`, `junit-bom` `6.1.3` (latest stable; `6.2.0-M1` is a milestone and out of scope), Surefire `3.6.1`, JaCoCo `0.8.16`, shade `3.6.2` are the latest stable releases. JaCoCo `0.8.16` officially supports Java 27 class files, so Java 25 is covered.
- The issue text says "38 tests"; the repository currently has 151 `@Test` annotations. The plan validates "full suite green", not a fixed count, and treats the issue count as stale.

## Tasks

### Task 1: Resolve JDK 25+ in the PowerShell wrappers and update local build/run docs

**Objective:** `scripts/jdk.ps1` discovers a JDK 25+ (active `JAVA_HOME`, then `jdk-25*`, then `java` on `PATH`), and `mvn.ps1`/`run.ps1` plus the README/AGENTS build-and-run sections say Java 25.

**Files:**
- Modify: `scripts/jdk.ps1`, `scripts/mvn.ps1`, `scripts/run.ps1`
- Modify: `README.md` (line 3 intro, Requirements, Set up step 1 line 28, Troubleshooting row 141, Build lines 155-171, Run line 175)
- Modify: `AGENTS.md` (Java/JDK lines in Project overview, Project structure, Setup & build, Run)
- Validate: `scripts/*.ps1`, `README.md`, `AGENTS.md`

**Step 1: Establish expected behaviour**

Given an active `JAVA_HOME` reporting Java 25+, use it; otherwise use the first `jdk-25*` directory under `C:\Program Files\Java` whose `bin\java.exe` reports >= 25; otherwise use a `java` on `PATH` reporting >= 25; otherwise fail with an actionable "No JDK 25+ found" message. A JDK 21 `JAVA_HOME` must no longer satisfy the wrappers. Do not change `.env` loading, `-JarPath`, or argument forwarding.

**Step 2: Add or update validation**

Agent-owned static checks:

```powershell
Select-String -Path scripts\*.ps1 -Pattern '21'      # expected: no matches
Select-String -Path scripts\*.ps1 -Pattern '25'      # expected: present in jdk.ps1/mvn.ps1/run.ps1
Select-String -Path README.md,AGENTS.md -Pattern 'JDK 21|Java 21|jdk-21'   # expected: no current-state matches
```

Agent-owned runtime check after the JDK 25 prerequisite is installed:

```powershell
.\scripts\mvn.ps1 -version
```

Expected: `Java version: 25...` with the wrapper, without manually setting `JAVA_HOME`.

Human-owned prerequisite (see Blocking decisions): install Temurin 25 under `C:\Program Files\Java\jdk-25` (or set `JAVA_HOME` to it) before the runtime check.

**Step 3: Write minimal implementation**

- `scripts/jdk.ps1`: rename `Find-Jdk21Home` -> `Find-Jdk25Home` and `Find-Java21Exe` -> `Find-Java25Exe`; change both `-ge 21` checks to `-ge 25`; change `-Filter 'jdk-21*'` to `-Filter 'jdk-25*'`; update the header comment to "JDK 25+".
- `scripts/mvn.ps1` / `scripts/run.ps1`: call the renamed functions and change every "JDK 21+" message to "JDK 25+".
- `README.md`: change the intro to "Java 25", Requirements to "Java 25 (JDK) and Maven 3.9.9", the step-1 confirmation to "(JDK 25 + Maven)", the troubleshooting row to "No JDK 25+ found ...", the Build section to `maven.compiler.release=25` and a `jdk-25*`/`jdk-25` example, and the Run section to JDK 25.
- `AGENTS.md`: update the Project overview "Java 21" -> "Java 25", the `scripts/` line to "JDK 25 Maven wrapper" / "JDK 25+ discovery", and the Setup & build prerequisite/discovery/run lines to JDK 25. Do not change the JUnit/Gson version lines here (Task 2 owns them).

**Step 4: Run test to verify pass**

Run: `.\scripts\mvn.ps1 -version` (after JDK 25 install)

Expected: Java 25 reported, exit 0. If JDK 25 is still absent, the wrapper must exit 1 with the "No JDK 25+ found" message (this also validates the failure path).

**Step 5: Commit**

```powershell
git add scripts/jdk.ps1 scripts/mvn.ps1 scripts/run.ps1 README.md AGENTS.md
git commit -m "build: require JDK 25+ in the PowerShell wrappers (issue #25)"
```

### Task 2: Upgrade Maven build metadata, Gson, JUnit platform, and build plugins

**Objective:** `pom.xml` targets Java 25 and the current stable dependency/plugin versions, and the full suite plus fat JAR build run green on JDK 25.

**Files:**
- Modify: `pom.xml` (description line 13, properties line 38, dependencies lines 45-56, plugin versions lines 65/71/114)
- Modify: `AGENTS.md` (Testing "JUnit 5 suite" -> "JUnit 6 suite"; Runtime dependency "Gson 2.11.0 ... JUnit 5" -> "Gson 2.15.0 ... JUnit 6")
- Modify: `docs/ai/architecture.md` (line 14 "Testing: JUnit 5 (minimum)" -> JUnit 6; leave the Java 25 stack line to Task 1's doc pass only if not already updated)
- Validate: `pom.xml`, `.\scripts\mvn.ps1 test`, `.\scripts\mvn.ps1 package`, `.\scripts\run.ps1 help`

**Step 1: Establish expected behaviour**

The build declares `maven.compiler.release=25`, Gson `2.15.0`, a `junit-bom` 6.1.3 import with `junit-jupiter` (no explicit version), Surefire `3.6.1`, JaCoCo `0.8.16`, and shade `3.6.2`. The existing tests pass unchanged, the JaCoCo BUNDLE LINE >= 0.80 gate passes, `package` produces `target\bank2sheets-0.1.0-SNAPSHOT.jar`, and the JAR still answers `help`. No test source change is expected.

**Step 2: Add or update validation**

Agent-owned static check:

```powershell
Select-String -Path pom.xml -Pattern '2\.11\.0|5\.10\.2|3\.2\.5|0\.8\.15|3\.5\.2|release>21|Personal Java 21'
```

Expected: no matches after the edit.

Agent-owned build checks (after the JDK 25 prerequisite from Task 1):

```powershell
.\scripts\mvn.ps1 test
.\scripts\mvn.ps1 package
.\scripts\run.ps1 help
```

Expected: full suite green with 0 failures/errors, JaCoCo >= 80% line gate met, `BUILD SUCCESS`, the fat JAR exists, and `help` prints usage and exits 0.

**Step 3: Write minimal implementation**

- `pom.xml`: set `maven.compiler.release` to `25`; update the description to "Java 25"; bump Gson to `2.15.0`.
- Add a `<dependencyManagement>` section importing `org.junit:junit-bom:6.1.3` with `<type>pom</type>` and `<scope>import</scope>`, and remove the `<version>` from the `org.junit.jupiter:junit-jupiter` test dependency (keep `<scope>test</scope>`).
- Bump `maven-surefire-plugin` to `3.6.1`, `jacoco-maven-plugin` to `0.8.16`, and `maven-shade-plugin` to `3.6.2`.
- Update the nearby comments: "JUnit 5 suite" -> "JUnit 6 suite"; "JUnit 5 requires surefire 2.22+" -> "JUnit 6 requires surefire 3.0+".
- `AGENTS.md` Testing/Runtime dependency lines and `docs/ai/architecture.md` Testing line: say JUnit 6 and Gson 2.15.0.
- Do not add dependencies, change the JaCoCo rule, or touch the shade main class.

**Step 4: Run test to verify pass**

Run: `.\scripts\mvn.ps1 test` then `.\scripts\mvn.ps1 package` then `.\scripts\run.ps1 help`

Expected: all three succeed; no unresolved JUnit artifact errors; JaCoCo report written; fat JAR runnable.

**Step 5: Commit**

```powershell
git add pom.xml AGENTS.md docs/ai/architecture.md
git commit -m "build: upgrade to Java 25 and JUnit 6 (issue #25)"
```

### Task 3: Move the sync workflow to Java 25

**Objective:** `.github/workflows/sync.yml` builds and runs the fat JAR on Temurin 25, with every other workflow contract element unchanged.

**Files:**
- Modify: `.github/workflows/sync.yml` (line 24 `java-version: '21'` -> `'25'`)
- Validate: `.github/workflows/sync.yml`; human workflow run

**Step 1: Establish expected behaviour**

The workflow keeps `workflow_dispatch` as the only trigger, `permissions: contents: read`, concurrency group `scheduled-sync` (`cancel-in-progress: false`), `runs-on: ubuntu-latest`, `timeout-minutes: 10`, `actions/checkout@v7`, `actions/setup-java@v6`, `distribution: temurin`, `cache: maven`, both steps, and all eight secret env entries. Only `java-version` changes to `'25'`.

**Step 2: Add or update validation**

Agent-owned static checks:

```powershell
Select-String -Path .github/workflows/sync.yml -Pattern "java-version"
Select-String -Path .github/workflows/sync.yml -Pattern 'workflow_dispatch|permissions:|concurrency:|checkout@v7|setup-java@v6|temurin|cache: maven|mvn -B -q package|bank2sheets-0.1.0-SNAPSHOT.jar sync'
```

Expected: `java-version: '25'`; all contract anchors present; no `@v4` and no `'21'`.

Human-owned gate: one `workflow_dispatch` run (or the next external cron-job.org dispatch) completes successfully and shows no Node.js 20 / `setup-java v4` annotations. This spends one Enable Banking bank access, so the agent must not trigger it.

**Step 3: Write minimal implementation**

Change only `java-version: '21'` to `java-version: '25'`. Do not touch the action majors (already done in #24), triggers, permissions, concurrency, build step, sync step, or secrets.

**Step 4: Run test to verify pass**

Run the static checks above; then the human dispatch gate.

Expected: workflow file matches the contract; the dispatched run is green and the fat JAR was built on Temurin 25.

**Step 5: Commit**

```powershell
git add .github/workflows/sync.yml
git commit -m "ci: build sync workflow on Java 25 (issue #25)"
```

### Task 4: Record the Java 25 / JUnit 6 baseline in durable memory

**Objective:** Dated ADR amendments and a dated log entry record the new baseline and the validation evidence, without rewriting historical ADR bodies.

**Files:**
- Modify: `docs/ai/decisions/ADR-0002-implementation-stack-and-open-banking-providers.md` (append a dated amendment)
- Modify: `docs/ai/decisions/ADR-0004-dev-ergonomics-jdk21-wrapper-editorconfig-jacoco-gate.md` (append a dated amendment)
- Modify: `docs/ai/logs/2026-12.md` (append an entry)
- Optional: `docs/ai/README.md` status line (one clause noting the toolchain baseline)
- Validate: `docs/ai/**` consistency

**Step 1: Establish expected behaviour**

ADR-0002 gets a "Implementation note (2026-12-02, Java 25 / JUnit 6 baseline)" recording Java 25 LTS, JUnit 6.1.3 via `junit-bom`, Gson 2.15.0, and the stable plugin versions, explicitly leaving the historical body intact. ADR-0004 gets an "Implementation note (2026-12-02)" recording JDK 25+ discovery in `scripts/jdk.ps1`, Surefire 3.6.1, JaCoCo 0.8.16, and shade 3.6.2. `docs/ai/logs/2026-12.md` gets a `## 2026-12-02 - Java 25 / JUnit 6 toolchain upgrade` entry with commit hashes and validation evidence.

**Step 2: Add or update validation**

Agent-owned checks:

```powershell
Select-String -Path scripts\*.ps1,pom.xml,README.md,AGENTS.md,docs\ai\architecture.md -Pattern 'JDK 21|Java 21|jdk-21|JUnit 5|2\.11\.0|0\.8\.15|3\.2\.5|3\.5\.2|release>21'
git diff --check
```

Expected: no matches in the current-state files (historical plans/logs/ADR bodies are excluded from this check); no whitespace errors.

**Step 3: Write minimal implementation**

Append (do not rewrite) the dated ADR notes and log entry. Include: target versions, the fact that #24 owns the action majors, the local JDK 25 prerequisite, and the pending human CI dispatch evidence. If `docs/ai/README.md` is touched, add only a short toolchain clause.

**Step 4: Run test to verify pass**

Re-run the grep and `git diff --check` above. Optionally re-run `.\scripts\mvn.ps1 test` if Task 2 has not already recorded a green run.

Expected: clean grep, clean diff check, memory entry present.

**Step 5: Commit**

```powershell
git add docs/ai/decisions/ADR-0002-implementation-stack-and-open-banking-providers.md docs/ai/decisions/ADR-0004-dev-ergonomics-jdk21-wrapper-editorconfig-jacoco-gate.md docs/ai/logs/2026-12.md docs/ai/README.md
git commit -m "docs: record Java 25 and JUnit 6 baseline (issue #25)"
```

## Blocking decisions and gates

- **Human prerequisite (blocking Tasks 1-2 local validation):** no JDK 25 is installed locally (`C:\Program Files\Java` has only `jdk-1.8`, `jdk-11`, `jdk-21`). The owner must install Temurin 25 (e.g. `C:\Program Files\Java\jdk-25`) or point `JAVA_HOME` at a JDK 25 before `.\scripts\mvn.ps1 test`/`package` can pass. Without it, the agent can write the changes but cannot honestly claim the local build gate.
- **Human gate (Task 3):** GitHub Actions `workflow_dispatch` (or the next cron-job.org dispatch) is required to prove the Java 25 CI build. It runs the real `sync` and spends one Enable Banking bank access, so it must be run by the owner, not the agent.
- **Resolved during discovery:** issue #24 already landed (`actions/checkout@v7`, `actions/setup-java@v6`), so this plan changes only `java-version` in the workflow and does not duplicate #24.
- **Resolved during discovery:** the issue's "38 tests" figure is stale; the plan validates the full suite rather than a fixed count.
- **Version choice confirmed:** `junit-bom` `6.2.0-M1` is a milestone and out of scope; `6.1.3` is the latest stable. JaCoCo `0.8.16` officially supports Java 27 class files, so Java 25 is covered.

## Out of scope / coordination

- Maven 4 (still RC); milestone/RC dependency versions; new runtime or test dependencies.
- Any functional behavior change to sync, Sheets, providers, or the CLI.
- Dependabot/Renovate automation and the external-dispatch trigger change (#23 / ADR-0013).

## Required gates

- `architect_review: false` — no architecture boundary or contract change; ADR-0002 already lists Java 25 as an acceptable future upgrade.
- `memory_update: true` — Task 4 appends the dated ADR-0002/ADR-0004 amendments and the `docs/ai/logs/2026-12.md` entry.
