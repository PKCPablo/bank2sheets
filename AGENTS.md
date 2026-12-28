# AGENTS.md

## Project overview

bank2sheets is a personal Java 25 CLI that fetches BBVA transactions through Open Banking (Enable Banking restricted production is the only provider per ADR-0005) and idempotently appends them to a per-month tab titled with the Spanish month name and year (e.g. `Enero 2026`, derived from each transaction's date, created on demand), with each month's new rows appended in ascending `Fecha` order — except positive credits matching the optional `BANK2SHEETS_PAYROLL_CONCEPT` substring (case- and accent-insensitive), which are routed to the next month's tab and inserted at row 2, and non-payroll transactions of any sign matching the optional `BANK2SHEETS_BALANCE_CONCEPT` substring, which are routed to the previous month's tab at the end of its data — and warning-protects month tabs once their month is over, in a Google Sheets spreadsheet. Each month tab has four columns `Fecha, Movimientos, Descripción, Categoría` (ADR-0014), and the project is single-bank-account: `BANK2SHEETS_ACCOUNTS` accepts exactly one `enablebanking:<uuid>[:label]` entry (a second fails fast); tracking another account means running one instance/fork per account. It runs on demand (`connect` / `fetch` / `sync` / `doctor`), keeps credentials out of the repository, and has no frontend or database. Start with `README.md` for usage and `docs/ai/README.md` for routed durable memory; most agent work touches `src/main/java/bank2sheets/` (provider clients, Sheets client, config, CLI wiring) and its mirrored tests.

## Project structure

- `src/main/java/bank2sheets/` — `Main` CLI plus `config/` (env config, runtime state), `http/` (HTTP seam + `Rs256Jwt`), `model/` (`Account`, `Transaction`), `openbanking/` (`TransactionSource`, `ProviderSources` factory, `enablebanking/EnableBankingClient`), `sheets/` (`GoogleSheetsClient`, `SheetRow`).
- `src/test/java/` — mirrors the main packages; fake HTTP backends plus unit and CLI tests.
- `scripts/` — `mvn.ps1` (resolves a JDK 25+, then delegates to the repo-root Maven Wrapper `mvnw.cmd`) and `run.ps1` (loads the repo-root `.env`, resolves a JDK 25+ like `mvn.ps1`, runs the fat JAR); both share `jdk.ps1` (JDK 25+ discovery).
- `docs/ai/` — routed AI memory: `README.md` router, `architecture.md`, `decisions/`, `plans/`, `backlog/`, `logs/`.
- `mvnw`, `mvnw.cmd`, `.mvn/wrapper/` — official Maven Wrapper (pinned Maven 3.9.16).
- `pom.xml`, `.editorconfig`, `.gitattributes` — build and editor conventions (`.gitattributes` normalizes text files to LF).

## Setup & build

- Prerequisites: Java 25 (JDK); Maven 3.9.9+ only for direct `mvn` (the repo Maven Wrapper pins Maven 3.9.16).
- `scripts/mvn.ps1` auto-detects a JDK 25+: it keeps an active JDK 25+ `JAVA_HOME` and otherwise selects a `jdk-25*` installation under `C:\Program Files\Java` (here Temurin 25.0.5.1 at `C:\Program Files\Java\jdk-25`), then delegates to the repo-root Maven Wrapper `mvnw.cmd`. Build with:

  ```powershell
  .\scripts\mvn.ps1 test
  .\scripts\mvn.ps1 package
  .\scripts\mvn.ps1 verify
  ```

  `verify` is the full deterministic quality gate: Maven Enforcer (Java `[25,)`, Maven `[3.9.9,)`, plus the `dependencyConvergence`, `banDuplicatePomDependencyVersions`, `requireUpperBoundDeps`, and `banDynamicVersions` dependency rules), the JUnit/JaCoCo suite (coverage gates: 80% lines, 80% branches, 90% methods), dependency analysis (`maven-dependency-plugin:3.11.0:analyze-only`, `failOnWarning=true`), Spotless, SpotBugs, and the fat JAR. The fat JAR is at `target\bank2sheets-0.1.0-SNAPSHOT.jar`.
- Run the built JAR via `.\scripts\run.ps1 help|connect|fetch|sync|doctor`; it loads `.env` from the repo root without printing values and resolves a JDK 25+ like `mvn.ps1`. Runtime config is env-only (see `README.md`).

## Testing

- Full suite: `.\scripts\mvn.ps1 test` — runs the JUnit 6 suite, writes the JaCoCo report at `target/site/jacoco/index.html`, and enforces coverage gates (80% lines, 80% branches, 90% methods) that fail the build below any of them.
- Full quality gate: `.\scripts\mvn.ps1 verify` — runs Maven Enforcer (version + dependency rules), the JUnit/JaCoCo suite, dependency analysis (`maven-dependency-plugin:analyze-only`), Spotless, SpotBugs, and packaging (fat JAR) in one deterministic build.
- Single test: `.\scripts\mvn.ps1 test '-Dtest=EnableBankingClientTest'` or `'-Dtest=EnableBankingClientTest#methodName'` (Maven Surefire).
- Formatting: `.\scripts\mvn.ps1 spotless:apply` applies the Palantir formatting locally; `spotless:check` runs as part of `verify`.

## Code style

- Follow `.editorconfig`: UTF-8, LF, final newline, no trailing whitespace; 4-space indent for Java/PowerShell, 2 for XML. `.gitattributes` normalizes text files to LF in git (`*.cmd`/`*.bat` keep CRLF).
- Java formatting is enforced by Spotless (Palantir Java Format); run `.\scripts\mvn.ps1 spotless:apply` before committing. Match neighboring code and keep Javadoc on non-obvious contracts.
- Runtime dependency: Gson 2.15.0 only; tests use JUnit 6. Prefer JDK stdlib HTTP/JWT helpers over new libraries.

## Git workflow

- Branch: `master`; remote `https://github.com/PKCPablo/bank2sheets.git`.
- Commit messages may use conventional prefixes (`feat:`, `fix:`, `docs:`, `chore:`, `build:`) or plain text; there is no required commit-message format.
- One-developer repository: commit directly to `master`; no PR, review, branch-protection, or merge-method convention is required; every push runs `.github/workflows/verify.yml` (`./mvnw -B -q verify`) in GitHub Actions with no secrets, and a separate CodeQL workflow (`.github/workflows/codeql.yml`) scans pushes to `master`. Dependabot (`.github/dependabot.yml`) opens weekly Maven/Actions update PRs. Human-only repo settings (enable once in GitHub Settings): Dependabot alerts and security updates, and secret scanning with push protection.
- Do not commit unless explicitly asked.

## Boundaries

- Never commit `.env`, credentials, service-account keys, or `bank2sheets-state.properties` (it holds the provider session id: `enablebanking.session_id`).
- Do not add runtime dependencies beyond Gson without asking; no frontend, database, or formal architecture layer.
- Scheduled sync runs via `.github/workflows/sync.yml`, which is `workflow_dispatch`-only: the external dispatcher (cron-job.org, owner PAT with `Actions: Read and write`) calls the dispatch endpoint on the 1st and the 2nd at 06:00 UTC; the 2nd is an automatic next-day retry after a bank allowance `429` and appends 0 rows (still spending one bank access) when the 1st already appended everything. It uses repository Actions secrets and never runs `connect` (ephemeral runner, session id from the `ENABLE_BANKING_SESSION_ID` secret). There is no `schedule` trigger, so GitHub's 60-day scheduled-workflow deactivation does not apply (ADR-0013). Dispatch verified 2026-12-02 (cron-job.org HTTP 200 with `workflow_run_id`, run #15 success; issue #23).
- Keep changes within the requested scope; record durable decisions in `docs/ai/` via the planner.

## Repository boundary

Stay inside the repository root (`git rev-parse --show-toplevel` when in a git repo, otherwise the working directory). Don't read or write outside it unless the user approves.

## Working with wayforge

This repository uses the wayforge workflow. Formalize and plan work with `/intent` then `/plan` (the `planner` agent). Track shared tasks with `/issue`. Implement approved plans with the `delivery` agent (`/load-plan`, `/implement-task`, `/review-task`). Load context progressively: start from this file and `README.md`, then route through `docs/ai/README.md` and load only what the task needs.
