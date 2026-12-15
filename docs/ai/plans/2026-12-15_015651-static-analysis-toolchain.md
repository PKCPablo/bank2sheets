---
status: completed
created: 2026-12-15
task: 3/3
required_gates:
  architect_review: false
  memory_update: true
---

# Static analysis toolchain implementation plan

**Goal:** Add deterministic build-time quality checks for the Java 25 toolchain — Maven Enforcer, Spotless formatting, and SpotBugs — and document `mvn verify` as the canonical quality gate, keeping the existing tests and JaCoCo gate green.

**Architecture:** Three additive build-time gates in `pom.xml`: Enforcer validates JDK/Maven versions, Spotless checks Palantir Java formatting, and SpotBugs checks high-priority bytecode findings. All checks are bound to `verify`; the existing scheduled-sync workflow is updated from `package` to `verify` so the checks run before the fat JAR is used. No runtime dependencies, application behavior, or architecture boundaries change.

**Tech Stack:** Java 25, Maven 3.9.x, Gson 2.15.0, JUnit 6.1.3, JaCoCo 0.8.16, maven-enforcer-plugin 3.7.0, spotless-maven-plugin 3.12.0, palantir-java-format 2.103.0, spotbugs-maven-plugin 4.10.5.0 (SpotBugs 4.10.5).

**Scope classification:** `multi-task`

**Task budget rationale:** Task 1 adds the toolchain/formatting gate and its mechanical formatting baseline; Task 2 adds SpotBugs and integrates the `verify` gate into the workflow; Task 3 records the toolchain in user/agent docs and durable memory. Splitting the formatting baseline from SpotBugs keeps any formatting churn reviewable and makes any static-analysis finding easy to isolate.

## Discovery facts (verified 2026-12-15)

- Baseline: clean working tree at `cf625b6`; `.\scripts\mvn.ps1 test` → 154 tests, 0 failures/errors/skips, JaCoCo line coverage 92.35%, gate met, `BUILD SUCCESS`.
- `pom.xml` currently pins Surefire 3.6.1, JaCoCo 0.8.16, and shade 3.6.2; it has no Enforcer, Spotless, SpotBugs, Checkstyle, or PMD plugin.
- `.github/workflows/sync.yml` builds with `mvn -B -q package` and then runs the fat JAR. Checks bound to `verify` do not run under `package`.
- `AGENTS.md` currently says there is no lint/typecheck command and no formatter/linter plugin; `README.md` documents only `test` and `package`.
- Latest Maven Central releases checked on 2026-12-15:
  - `maven-enforcer-plugin` 3.7.0; requires Maven 3.6.3+ and JDK 8+ to run.
  - `spotless-maven-plugin` 3.12.0; default Palantir Java Format is 2.103.0.
  - `palantir-java-format` 2.103.0; supports JDK 25, 4-space indentation and 120-column lines.
  - `spotbugs-maven-plugin` 4.10.5.0 (SpotBugs 4.10.5); SpotBugs supports Java 25 bytecode since 4.9.7.
- The decision from the conversation is the minimal stack: **Enforcer + Spotless + SpotBugs**, keeping JaCoCo as-is. PMD and Checkstyle are deliberately deferred.
- Spotless will reformat existing Java files with Palantir Java Format; this is a mechanical baseline and is expected to touch many Java files. `formatJavadoc` is set to `false` to avoid reflowing existing comment authoring.
- No secrets, runtime configuration, or product behavior change is involved.

## Tasks

### Task 1: Add Maven Enforcer and Spotless, then apply the formatting baseline

**Objective:** Make JDK/Maven requirements and Java formatting deterministic, and make the existing Java tree pass the new Spotless check.

**Files:**
- Modify: `pom.xml`
- Modify: Java files under `src/main/java/**/*.java` and `src/test/java/**/*.java` (Spotless formatting only)
- Validate: `pom.xml`, formatted Java tree

**Step 1: Establish expected behaviour**

- `.\scripts\mvn.ps1 test` still runs the same 154 tests with the JaCoCo 80% line gate met.
- `.\scripts\mvn.ps1 spotless:check` passes after the baseline is formatted.
- Maven Enforcer runs during `validate`, requiring Java `[25,)` and Maven `[3.9.9,)` (the documented prerequisite).
- No Java test assertion, request payload, sheet contract, or runtime behavior changes; only formatting changes outside `pom.xml`.

**Step 2: Add or update validation**

No new unit tests: this is build tooling plus a mechanical format. The validation path is the new Maven goals:

```powershell
.\scripts\mvn.ps1 spotless:apply
.\scripts\mvn.ps1 spotless:check
.\scripts\mvn.ps1 test
```

Expected: Spotless check passes; tests remain 154 tests, 0 failures/errors/skips; JaCoCo gate met; `BUILD SUCCESS`.

**Step 3: Write minimal implementation**

In `pom.xml`, add the following two plugins to `<build><plugins>` (after the existing plugins; keep all existing plugins and versions unchanged):

```xml
<plugin>
  <groupId>org.apache.maven.plugins</groupId>
  <artifactId>maven-enforcer-plugin</artifactId>
  <version>3.7.0</version>
  <executions>
    <execution>
      <id>enforce-toolchain</id>
      <phase>validate</phase>
      <goals>
        <goal>enforce</goal>
      </goals>
      <configuration>
        <rules>
          <requireJavaVersion>
            <version>[25,)</version>
          </requireJavaVersion>
          <requireMavenVersion>
            <version>[3.9.9,)</version>
          </requireMavenVersion>
        </rules>
      </configuration>
    </execution>
  </executions>
</plugin>
<plugin>
  <groupId>com.diffplug.spotless</groupId>
  <artifactId>spotless-maven-plugin</artifactId>
  <version>3.12.0</version>
  <configuration>
    <java>
      <includes>
        <include>src/main/java/**/*.java</include>
        <include>src/test/java/**/*.java</include>
      </includes>
      <palantirJavaFormat>
        <version>2.103.0</version>
        <style>PALANTIR</style>
        <formatJavadoc>false</formatJavadoc>
      </palantirJavaFormat>
    </java>
  </configuration>
  <executions>
    <execution>
      <id>spotless-check</id>
      <phase>verify</phase>
      <goals>
        <goal>check</goal>
      </goals>
    </execution>
  </executions>
</plugin>
```

Then run `.\scripts\mvn.ps1 spotless:apply` to establish the formatting baseline across the Java tree. Do not hand-edit files for formatting; let Spotless apply the change. Do not change `.editorconfig` or any Java behavior in this task.

**Step 4: Run test to verify pass**

Run:

```powershell
.\scripts\mvn.ps1 spotless:check
.\scripts\mvn.ps1 test
git diff --check
```

Expected: `spotless:check` succeeds; 154 tests, 0 failures/errors/skips; JaCoCo 80% line gate met; `BUILD SUCCESS`; only `pom.xml` and Java formatting changes in the diff.

**Step 5: Commit**

Do not commit unless the user explicitly asks. If asked:

```powershell
git add pom.xml src/main/java src/test/java
git commit -m "build: add toolchain and Spotless formatting gate"
```

### Task 2: Add SpotBugs and run static checks in the workflow verify gate

**Objective:** Add a deterministic high-priority SpotBugs check bound to `verify`, fix any real high-priority findings, and make the scheduled workflow run `verify` instead of `package`.

**Files:**
- Modify: `pom.xml`
- Modify: `.github/workflows/sync.yml`
- Modify (only if a high-priority finding requires a source fix): `src/main/java/**/*.java` or `src/test/java/**/*.java`
- Create (only if a confirmed false positive requires suppression): `config/spotbugs-exclude.xml`
- Validate: `pom.xml`, workflow YAML, `mvn verify`

**Step 1: Establish expected behaviour**

- `.\scripts\mvn.ps1 verify` runs, in order: Enforcer (`validate`), tests + JaCoCo (`test`), packaging (`package`), Spotless check (`verify`), and SpotBugs check (`verify`), ending in `BUILD SUCCESS`.
- SpotBugs starts at `effort=Max`, `threshold=High`, with errors failing the build; no detector category is disabled globally.
- The workflow build step runs `mvn -B -q verify`, then the existing `sync` step runs the same fat JAR. No workflow secret, trigger, concurrency, permissions, or sync command changes.
- If SpotBugs finds a high-priority issue, fix the production issue minimally; add or update a test only if behavior changes. Only create an exclusion for a demonstrated false positive, using a narrow `BugInstance`/`Class` match rather than disabling a detector.

**Step 2: Add or update validation**

The Maven verify gate is the validation:

```powershell
.\scripts\mvn.ps1 verify
```

Expected: `BUILD SUCCESS`, 154 tests (or the adjusted count only if a behavior fix genuinely adds/removes tests), JaCoCo 80% gate met, `spotless:check` passes, `spotbugs:check` reports no high-priority findings.

If a new source change is made, run the focused affected tests before `verify`, then `git diff --check`.

**Step 3: Write minimal implementation**

In `pom.xml`, add the SpotBugs plugin to `<build><plugins>`:

```xml
<plugin>
  <groupId>com.github.spotbugs</groupId>
  <artifactId>spotbugs-maven-plugin</artifactId>
  <version>4.10.5.0</version>
  <configuration>
    <effort>Max</effort>
    <threshold>High</threshold>
    <failOnError>true</failOnError>
  </configuration>
  <executions>
    <execution>
      <id>spotbugs-check</id>
      <phase>verify</phase>
      <goals>
        <goal>check</goal>
      </goals>
    </execution>
  </executions>
</plugin>
```

Do not add an exclude-filter configuration unless a confirmed false positive requires `config/spotbugs-exclude.xml`; if created, keep it narrow, add a short comment explaining each exclusion, and record it in the Task 3 memory log.

In `.github/workflows/sync.yml`, change the build step command only:

```yaml
- name: Build fat JAR (tests + JaCoCo + static analysis)
  run: mvn -B -q verify
```

Keep every other workflow line, including all secret mappings and the `java -jar target/bank2sheets-0.1.0-SNAPSHOT.jar sync` step, unchanged.

**Step 4: Run test to verify pass**

Run:

```powershell
.\scripts\mvn.ps1 verify
git diff --check
```

Expected: `BUILD SUCCESS`; tests and coverage gate pass; Spotless and SpotBugs pass; workflow still has `workflow_dispatch`, the same secrets, and the same sync command.

**Step 5: Commit**

Do not commit unless the user explicitly asks. If asked:

```powershell
git add pom.xml .github/workflows/sync.yml
# Include any source/test fix or config/spotbugs-exclude.xml only if created.
git commit -m "build: add SpotBugs to verify gate"
```

### Task 3: Document the static analysis toolchain and update durable memory

**Objective:** Make the deterministic quality gate discoverable to agents and users, and record the toolchain decision in `docs/ai` without rewriting historical entries.

**Files:**
- Modify: `AGENTS.md` (Setup/build, Testing, Code style)
- Modify: `README.md` (Build section)
- Modify: `docs/ai/architecture.md` (stack and quality-gate invariants)
- Modify: `docs/ai/decisions/ADR-0004-dev-ergonomics-jdk21-wrapper-editorconfig-jacoco-gate.md` (append a dated implementation note; do not rewrite prior notes)
- Modify: `docs/ai/logs/2026-12.md` (append a dated section; do not rewrite historical entries)
- Validate: documentation stale-claim checks and `git diff --check`

**Step 1: Establish expected behaviour**

- `AGENTS.md` no longer claims there is no formatter/linter or lint command.
- Agents and users know `.\scripts\mvn.ps1 verify` is the full deterministic gate (Enforcer, tests/JaCoCo, Spotless, SpotBugs, fat JAR), and `.\scripts\mvn.ps1 spotless:apply` is the local formatting command.
- `README.md` documents `verify` alongside `test` and `package`, plus the direct-Maven fallback with `JAVA_HOME`.
- `docs/ai/architecture.md` records the pinned tool versions and quality-gate invariant.
- `ADR-0004` has a `2026-12-15` implementation note covering Enforcer 3.7.0, Spotless 3.12.0 + Palantir 2.103.0 (`formatJavadoc=false`), SpotBugs 4.10.5.0 (`effort=Max`, `threshold=High`), the `verify` binding, the workflow change, and the formatting baseline.
- `docs/ai/logs/2026-12.md` has a new final section with the plan path, shipped tools/versions, validation results, any SpotBugs exclusion/source fix, and commit status. Do not add a new ADR.

**Step 2: Add or update validation**

Agent-owned checks:

```powershell
Select-String -Path AGENTS.md,README.md,docs\ai\architecture.md,docs\ai\decisions\ADR-0004-dev-ergonomics-jdk21-wrapper-editorconfig-jacoco-gate.md,docs\ai\logs\2026-12.md -Pattern 'Enforcer|Spotless|SpotBugs|verify|3\.7\.0|3\.12\.0|4\.10\.5\.0'
Select-String -Path AGENTS.md -Pattern 'No lint or typecheck|No formatter or linter'
git diff --check
```

Expected: all new tool names/versions are present where documented; the two stale AGENTS claims have no matches; no whitespace errors.

**Step 3: Write minimal implementation**

- In `AGENTS.md`:
  - Add `.\scripts\mvn.ps1 verify` to the build commands and describe it as the full quality gate.
  - Update Testing to state `verify` runs Enforcer, JUnit/JaCoCo, Spotless, SpotBugs, and packaging; keep the single-test command.
  - Update Code style to say Java formatting is enforced by Spotless/Palantir; keep `.editorconfig` conventions and the Gson-only/runtime-dependency rule.
- In `README.md`, add `.\scripts\mvn.ps1 verify` to the Build commands, document `spotless:apply`, and explain that `verify` runs static checks and tests before producing the fat JAR. Keep `test` and `package` documented as narrower commands (noting that they do not run `verify`-bound checks).
- In `docs/ai/architecture.md`, add the three build-time plugins/versions to the Stack/Build section and add a quality-gate invariant for `mvn verify` (Enforcer + tests/JaCoCo + Spotless + SpotBugs). Do not change functional invariants.
- In `ADR-0004`, append only a new `## Implementation note (2026-12-15)` heading and bullets; preserve all existing notes.
- In `docs/ai/logs/2026-12.md`, append a `## 2026-12-15 - Static analysis toolchain` section with concise shipped/validation/commit details.
- Do not touch `docs/ai/plans/*`, historical logs, or unrelated docs.

**Step 4: Run test to verify pass**

Run the Step 2 checks and, since no code changed, optionally re-run:

```powershell
.\scripts\mvn.ps1 verify
```

Expected: doc checks pass; `git diff --check` clean; verify remains green.

**Step 5: Commit**

Do not commit unless the user explicitly asks. If asked:

```powershell
git add AGENTS.md README.md docs/ai/architecture.md `
        docs/ai/decisions/ADR-0004-dev-ergonomics-jdk21-wrapper-editorconfig-jacoco-gate.md `
        docs/ai/logs/2026-12.md
git commit -m "docs: document static analysis toolchain"
```

## Validation summary

After all three tasks:

```powershell
.\scripts\mvn.ps1 verify
git diff --check
git status --short
```

Expected: `BUILD SUCCESS`; 154 tests (unless a genuine SpotBugs fix changes them), 0 failures/errors/skips; JaCoCo line coverage >= 80%; Spotless check passes; SpotBugs check passes; only intended build/config/docs/formatting files changed; no secrets or state files staged.

## Validation ownership

| Validation | Owner | Command / procedure | Expected |
|---|---|---|---|
| Spotless baseline | agent | `.\scripts\mvn.ps1 spotless:check` | pass |
| Full tests + coverage | agent | `.\scripts\mvn.ps1 test` | 154 tests, JaCoCo >= 80%, `BUILD SUCCESS` |
| Full verify gate | agent | `.\scripts\mvn.ps1 verify` | Enforcer + tests + JaCoCo + Spotless + SpotBugs + package pass |
| Whitespace / scope | agent | `git diff --check`, `git status --short` | clean; only intended files |
| Docs stale-claim check | agent | Task 3 `Select-String` checks | new names/versions present; stale claims absent |
| SpotBugs exclusion review | human | Human reviews any `config/spotbugs-exclude.xml` entry before accepting it | narrow, justified false-positive exclusion only |
| Provider/Sheets runtime behavior | human | Not required for this plan (build-tooling only) | unchanged |

## Blocking gates and risks

- No blocking gate. `architect_review: false` — no product architecture boundary or runtime contract changes. `memory_update: true` — Task 3 updates ADR/architecture/log.
- Spotless will create a mechanical formatting diff across existing Java files. This is intentional and isolated in Task 1; do not mix behavior edits into that task.
- `mvn test` and `mvn package` do not run `verify`-bound checks; docs must make `mvn verify` the canonical full gate. The sync workflow is changed to `verify` so scheduled runs enforce the new gates.
- SpotBugs may surface high-priority findings. Fix real findings minimally; only add a narrow exclusion for a confirmed false positive, with human review. Do not lower the threshold or disable detector categories.
- JDK 25 compatibility is verified for the pinned versions above. If any plugin fails on the local JDK 25 / Maven 3.9.16 environment, stop and adjust the version with evidence rather than skipping the check.
- No new runtime dependencies; all tools are Maven build plugins. PMD, Checkstyle, and any Sonar/Qodana integration are deliberately out of scope.

## Deliberately out of scope

- PMD complexity/duplication rules and Checkstyle rules; revisit only if a concrete quality-reference need appears.
- A new push/PR CI workflow, branch protection, or external quality service.
- Changes to application behavior, sheet layout, provider clients, categories, or game/CLI outputs.
- Reformatting non-Java files or rewriting historical `docs/ai` content.
