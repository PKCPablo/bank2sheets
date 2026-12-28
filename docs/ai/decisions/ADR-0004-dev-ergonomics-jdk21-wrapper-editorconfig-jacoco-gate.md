# ADR-0004: Dev ergonomics — JDK21 Maven wrapper, `.env` runner, `.editorconfig`, JaCoCo 80% line-coverage gate

- Status: accepted
- Date: 2026-08-05

## Context

The default `JAVA_HOME` on the development machine points to JDK 8, so every Maven command required a per-command `JAVA_HOME` override (`$env:JAVA_HOME='C:\Program Files\Java\jdk-21.0.6'; mvn test`). Running the fat JAR required a separate `java -jar` invocation and manually exporting environment variables from the local `.env` file. The repository also lacked editor-convention configuration and had no automated coverage signal in the dev loop.

## Decision

Adopt `scripts/mvn.ps1` and `scripts/run.ps1` as the canonical development entrypoints, add a root `.editorconfig`, and enforce a coverage gate:

- `scripts/mvn.ps1`: switches to `C:\Program Files\Java\jdk-21.0.6` when the active `JAVA_HOME` is not JDK 21+ (clear error if the path is missing), then delegates to the real `mvn` with the same arguments.
- `scripts/run.ps1`: loads the repo-root `.env` (KEY=VALUE, `-split '=',2` to tolerate base64 padding, blanks/comments ignored, values never printed) and runs `java -jar` against the fat JAR (default `target\bank2sheets-0.1.0-SNAPSHOT.jar`, overridable via `-JarPath`); if the JAR is missing it prints the build instruction and exits non-zero.
- `.editorconfig` (repo root): `charset=utf-8`, `end_of_line=lf`, `insert_final_newline=true`, `trim_trailing_whitespace=true`; indent 4 for `*.java`/`*.ps1`, indent 2 for `*.xml`.
- JaCoCo (`org.jacoco:jacoco-maven-plugin:0.8.15`, build-time only, never in the fat JAR): `prepare-agent` at `initialize`, `report` at `test` (writes `target/site/jacoco/index.html`), and `check` at `test` with a BUNDLE rule `LINE/COVEREDRATIO ≥ 0.80`. The gate runs on the dev loop (`mvn test`); no branch/package thresholds.

## Consequences

- All Maven commands can now be run as `.\scripts\mvn.ps1 test|package` without JDK juggling; the fat JAR runs as `.\scripts\run.ps1 <command>` with `.env` loaded automatically.
- `mvn test` now fails the build if line coverage drops below 80%. Baseline at adoption: 86.0% LINE COVEREDRATIO (332/386 lines), so there is ~6% headroom before new code threatens the gate.
- `.editorconfig` establishes LF as the repo convention going forward (some existing files such as `AGENTS.md` are still committed CRLF; normalizing them is a separate, explicit change).
- Future coverage regressions surface in the dev loop rather than CI.

## Implementation note (2026-10-27) - superseded by the 2026-11-14 note

- `scripts/mvn.ps1` now keeps an active JDK 21+ `JAVA_HOME` and otherwise discovers the highest `jdk-21*` installation under `C:\Program Files\Java`, failing with a clear actionable message when none exists. The previous hardcoded JDK path was removed, and an empty or unset `JAVA_HOME` is handled without path errors.

## Implementation note (2026-11-14)

- JDK discovery no longer sorts `jdk-21*` directories by version. `scripts/jdk.ps1` returns the first working JDK 21+ candidate (active JDK 21+ `JAVA_HOME`, then any `jdk-21*` under `C:\Program Files\Java`, then a JDK 21+ `java` on `PATH`). `Get-JdkNameVersion` and the descending `Sort-Object` were removed; current docs say "a `jdk-21*` installation" instead of "the highest".

## Implementation note (2026-12-02)

- JDK discovery raised to **JDK 25+**: `scripts/jdk.ps1` resolves an active JDK 25+ `JAVA_HOME`, then a `jdk-25*` installation under `C:\Program Files\Java`, then a JDK 25+ `java` on `PATH`; `mvn.ps1` and `run.ps1` delegate to it. Local prerequisite installed 2026-12-02: Temurin 25.0.5.1 at `C:\Program Files\Java\jdk-25` (junction to `Eclipse Adoptium\jdk-25.0.5.10002-hotspot`); the machine's active `JAVA_HOME` (JDK 8) is correctly rejected.
- Plugin versions at this baseline: Surefire 3.6.1, JaCoCo 0.8.16 (BUNDLE LINE ≥ 0.80 gate unchanged), shade 3.6.2. Validation: `mvn.ps1 -version` → Java 25.0.5.1; `mvn test` green (150 tests, JaCoCo line coverage 92.36%); `mvn package` + `run.ps1 help` OK.

## Implementation note (2026-12-15)

- Static analysis toolchain added to the build (`plans/2026-12-15_015651-static-analysis-toolchain.md`): Maven Enforcer 3.7.0 (requires Java `[25,)` and Maven `[3.9.9,)`, bound at `validate`), Spotless 3.12.0 with Palantir Java Format 2.103.0 (`formatJavadoc=false`; `spotless:apply` is the local formatting command, `spotless:check` bound to `verify`), and SpotBugs 4.10.5.0 (SpotBugs 4.10.5, `effort=Max`, `threshold=High`, `failOnError=true`; bound to `verify`). JaCoCo 0.8.16 unchanged; PMD and Checkstyle deliberately deferred.
- `mvn verify` is now the full deterministic quality gate: Enforcer + JUnit/JaCoCo suite + Spotless + SpotBugs + the fat JAR in one build. The scheduled workflow's build step changed from `mvn -B -q package` to `mvn -B -q verify` (step name `Build fat JAR (tests + JaCoCo + static analysis)`), so the gate also runs on the scheduled sync.
- Formatting baseline: the mechanical Palantir reformat was applied across the Java tree (38 files) via `spotless:apply`; no behavior change. SpotBugs reported zero high-priority findings, so no source fixes and no `config/spotbugs-exclude.xml` were needed.

## Implementation note (2026-12-28)

- Quality gates expanded (`plans/2026-12-28_143928-quality-gates-expansion.md`): the JaCoCo `check` BUNDLE rule now enforces `LINE >= 0.80`, `BRANCH >= 0.80`, and `METHOD >= 0.90` (previously line-only), still on the dev loop (`mvn test`).
- Maven Enforcer 3.7.0 gains four dependency rules alongside the existing Java/Maven version checks: `dependencyConvergence`, `banDuplicatePomDependencyVersions`, `requireUpperBoundDeps`, and `banDynamicVersions`.
- `maven-dependency-plugin:3.11.0:analyze-only` is bound to `verify` with `failOnWarning=true` and `ignoreNonCompile=true`, failing the build on used-undeclared/unused-declared compile-scope dependencies. The only ignore needed is the narrow used-undeclared `org.junit.jupiter:junit-jupiter-api` (tests use its types directly while the pom declares the BOM-managed `junit-jupiter` aggregator); `analyze-only` reported no unused-declared warning, so no `ignoredUnusedDeclaredDependencies` entry exists. Gson stays checked.
- The Maven Wrapper distribution is checksum-pinned: `.mvn/wrapper/maven-wrapper.properties` adds `distributionSha256Sum=5af3b743dd8b876b5c45da33b676251e5f1687712644abb4ee519ca56e1d89ce` for Maven 3.9.16, so a fresh wrapper download is verified against the official `apache-maven-3.9.16-bin.zip` SHA-256.
- CI automation (`.github/`): Dependabot (`.github/dependabot.yml`) opens weekly update PRs for the `maven` and `github-actions` ecosystems; a CodeQL workflow (`.github/workflows/codeql.yml`, `github/codeql-action@v4`) scans every push to `master` (plus `workflow_dispatch`) with a manual `test-compile` build (`./mvnw -B -q -DskipTests test-compile`) on JDK 25. The repository is public, so code scanning needs no GitHub Advanced Security.
- Human-only GitHub settings (not automatable from the repo): Dependabot alerts and security updates, and secret scanning with push protection, must be enabled once in the repository Settings.
- Still deferred: PMD, Checkstyle, PIT (mutation testing), and other heavier quality tools.
- Validation: `.\scripts\mvn.ps1 verify` -> BUILD SUCCESS, 192 tests, 0 failures/errors/skips, JaCoCo LINE 93.42% / BRANCH 84.17% / METHOD 95.05%, Enforcer + dependency analysis green, Spotless clean, SpotBugs 0 high-priority findings, fat JAR built.

## Implementation note (2026-12-28) - Dependabot bumps

- Merged Dependabot PRs: Surefire 3.6.1 -> 3.7.0 (#26, `5839b23`), Enforcer 3.7.0 -> 3.8.0 (#27, `c85a1c5`; the four dependency rules from the note above still pass), and Maven Wrapper 3.3.4 -> 3.4.0 (#28, `4fca71b`; `wrapperVersion=3.4.0`). `Verify` (`52314597766`) and `CodeQL` (`52314597682`) are green on the merged `master`.
- The #28 merge stored `mvnw.cmd` with CRLF in the git blob (the repo stores LF in the index and checks out CRLF via `.gitattributes`), making it show as modified right after `git pull`; the blob was renormalized to LF in a line-endings-only commit. `mvnw` stays LF.
- Merged #29 (Maven 3.9.16 -> 3.10.3, `fe2c99f`): `.mvn/wrapper/maven-wrapper.properties` now uses `distributionUrl=.../apache-maven-3.10.3/apache-maven-3.10.3-bin.zip` and `distributionSha256Sum=2de8fb0ea3128cf57d070602a2aa05821647943e1e09bd36f29eb1f7b2bd935d` (verified against the official zip; `wrapperVersion=3.4.0` preserved; supersedes the 3.9.16 checksum pin in the note above). `Verify` (`52315586910`) is green on `master`; current-state docs now reference Maven 3.10.3.
