# ADR-0002: Implementation stack and Open Banking provider strategy

- Status: accepted
- Date: 2026-08-04

## Context

`bank2sheets` is a personal Open Banking → Google Sheets transaction sync application, scheduled headless via GitHub Actions, with no frontend, no database, and credentials never stored. The owner's primary language is Java and the repository is expected to stay small — at most syncing several bank accounts, currently one (BBVA), with Trade Republic as a possible future addition.

Key research facts (2026-08-04):

- Google Sheets API v4 has official client libraries for Java.
- GoCardless/Nordigen — previously the obvious free aggregator — stopped onboarding new customers in 2025; its open banking API is now enterprise-only. Rejected.
- BBVA (Spain) is supported by ~18 API aggregators. Salt Edge offers a documented free production tier (100 live connections) with self-service signup and an official Java SDK.
- Trade Republic is reachable through exactly one verified aggregator: Powens (formerly Budget Insight). Direct PSD2 access to Trade Republic requires a registered TPP license (eIDAS QWAC, costly) and is infeasible for personal use.
- No single free aggregator covers both BBVA and Trade Republic.

## Decision

- Language: **Java 21 LTS (Temurin)**. Java 25 LTS (longer support runway) and Python/Node.js (less boilerplate) were considered; Java wins because the owner's familiarity minimizes the dominant maintenance cost of a small personal project.
- Build: **Maven**, single module, `maven-shade-plugin` → executable fat JAR (`java -jar bank2sheets.jar`).
- No application framework (no Spring Boot). Plain Java.
- HTTP: JDK `java.net.http.HttpClient`; JSON: **Jackson** (`jackson-databind`).
- Google Sheets: official `google-api-services-sheets` v4 + `google-api-client`; auth via **Google service account** (`google-auth-library-oauth2-http`) — headless-friendly, the spreadsheet is shared with the service account email. No interactive OAuth.
- Testing: **JUnit 5** (minimum).
- Execution: GitHub Actions (`ubuntu-latest`, `actions/setup-java` Temurin 21, cron). All sensitive values live in Actions secrets (provider credentials, service account JSON as base64, spreadsheet id).
- Open Banking provider v1: **Salt Edge** for BBVA (free production tier, 100 live connections — ample for personal use).
- Future provider for Trade Republic: **Powens (formerly Budget Insight)** — the only aggregator with a verified Trade Republic connection. Deferred until needed; re-check coverage before implementing.
- Design consequence: the pipeline exposes a `TransactionSource` interface; the provider is selected per account via configuration. v1 implements only Salt Edge. This is the minimum abstraction required by the stated BBVA-now / Trade Republic-later path, not speculative.

## Consequences

- `docs/ai/architecture.md` updated with the concrete stack.
- Provider isolation keeps the pipeline stable when adding Powens (or another aggregator) later.
- During implementation the owner must create a Google service account, enable the Sheets API, and share the target spreadsheet with the service account email.
- Salt Edge free tier limit: 100 live connections; exceeding it requires the Growth plan (~$500/month) — monitor, unlikely for personal use.
- GoCardless/Nordigen is documented as not viable for new users, superseding any earlier recommendation.
- Security boundary (confirmed with owner): consent is AIS-only (read-only: account details, balances, transactions). PIS / transfers are never requested.

## Implementation note (2026-08-04, MVP pipeline delivered)

- JSON library refined from Jackson to **Gson 2.11.0** (smallest stable lib, zero transitive deps) — implementation choice, ponytail: avoid dependency weight for a two-API personal app.
- Google Sheets access refined: no official `google-api-services-sheets` / `google-api-client` dependency — stdlib `HttpClient` + stdlib RS256 service-account JWT (RFC 7523) + Gson. Same auth model (service account shared with the spreadsheet), far smaller dependency tree.
- Env var name: `GOOGLE_SERVICE_ACCOUNT_B64` (base64 service-account JSON) — supersedes the earlier `GOOGLE_SERVICE_ACCOUNT_JSON_BASE64` draft.
- Execution in v1 is on-demand locally; GitHub Actions cron stays deferred (backlog).

## Implementation note (2026-08-05, Salt Edge V6 migration)

- Salt Edge API migrated from the obsolete V5 to **V6** (`https://www.saltedge.com/api/v6`). Connect uses `POST /connections/connect` (V5's `/connect_sessions/create` no longer exists); the request/response shape is unchanged (`data.customer_id` + `data.consent.scopes` + `data.attempt.return_to` → `data.connect_url`), so the `TransactionSource` contract is untouched.
- Credentials are **Service API keys** (dashboard API Keys page, type Service); App API keys don't work in V6. The `App-id`/`Secret` headers and env var names are unchanged — only the key type/values change.
- Consent scopes are the V6 values `accounts` (covers accounts + balance) and `transactions`; AIS-only read consent is unchanged (PIS never requested).

## Implementation note (2026-11-13, BBVA provider superseded)

- ADR-0005 supersedes this ADR's BBVA-provider decision: Salt Edge is dropped for BBVA because Live requires a paid written Service Provision Agreement with a legal entity and Test is time-boxed to 90 days; Enable Banking restricted production (free, personal use, own linked accounts) is the chosen provider.
- The earlier "Salt Edge free production tier (100 live connections)" statement refers to the 90-day Test status, not free production.
- The Powens (ex Budget Insight) note for Trade Republic survives unchanged.
- The `TransactionSource` seam and per-account provider selection still stand; the provider-selection factory keyed by `BANK2SHEETS_ACCOUNTS` is still pending in the follow-up plan.

## Implementation note (2026-12-02, Java 25 / JUnit 6 baseline)

- Toolchain baseline upgraded from Java 21 / JUnit 5 to **Java 25 LTS (Temurin 25.0.5.1)** with **JUnit Jupiter 6.1.3** imported via `org.junit:junit-bom:6.1.3`; **Gson 2.15.0** remains the only runtime dependency. Historical body above (Java 21, JUnit 5, Gson 2.11.0) is kept as-is.
- Stable plugin versions: maven-surefire-plugin 3.6.1, JaCoCo 0.8.16 (BUNDLE LINE ≥ 0.80 gate unchanged), maven-shade-plugin 3.6.2; Maven 3.9.16.
- GitHub Actions `sync.yml` bumped only `java-version: '21'` → `'25'`; `actions/checkout@v7` / `actions/setup-java@v6` majors are owned by issue #24, not this change.
- Validation: `mvn test` green (150 tests, 0 failures, JaCoCo line coverage 92.36%), `mvn package` + `run.ps1 help` OK; human CI dispatch evidence still pending (one green `workflow_dispatch` run with no Node.js 20 / `setup-java v4` annotations).
