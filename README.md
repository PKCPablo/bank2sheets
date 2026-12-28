# bank2sheets

bank2sheets is a personal Java 25 command-line job that uses Open Banking to fetch transactions from a bank account (BBVA Spain by default, via Enable Banking) and syncs them idempotently to a Google Sheets spreadsheet. It runs on demand, never stores bank credentials, and stays minimal: no frontend, no database.

## Requirements

- Java 25 (JDK); Maven 3.9.9+ only if invoking `mvn` directly (the repo Maven Wrapper pins 3.9.16)
- A Google account (for the Cloud project and spreadsheet)
- Online banking access for the ASPSP you link (BBVA Spain by default; you will complete an SCA authorization in the browser)
- Optional: OpenSSL, only if your Enable Banking key is PKCS#1 (`-----BEGIN RSA PRIVATE KEY-----`) instead of PKCS#8

Windows PowerShell is the documented path; all commands below are PowerShell. For a guided, ordered walkthrough from fork to first sync, see [Set up from scratch](#set-up-from-scratch).

## Set up from scratch

Follow these steps in order. Each step links to the reference section with the full details.

### 1. Fork and clone

Fork `PKCPablo/bank2sheets` on GitHub, then:

```powershell
git clone https://github.com/<your-user>/bank2sheets.git
cd bank2sheets
.\scripts\mvn.ps1 test
```

The test run confirms your toolchain (JDK 25 + Maven) and ends with `BUILD SUCCESS`. See [Build](#build) for details.

### 2. Create the Enable Banking application

1. Sign in at `enablebanking.com/sign-in` (email magic link).
2. Control Panel → API applications → Add a new application.
3. Choose environment **Production**. This project uses the free restricted-production mode: personal, non-commercial use only, and only the accounts you link are reachable.
4. For the key, choose "Generate in the browser and export private key".
5. Fill in an application name and the allowed redirect URL (step 3 below). Production also asks for a description, a data-protection email, a privacy URL, and a terms URL.
6. Register. This downloads `<app-id>.pem` (your private key) and shows the application id you will put in `ENABLE_BANKING_APP_ID`.

> **Sandbox instead?** Enable Banking's sandbox environment uses fake bank data (not real transactions) and accepts the loopback redirect `http://127.0.0.1:8765/bank2sheets/callback`. The rest of this walkthrough is identical.

> **Using another bank?** This walkthrough uses BBVA Spain, the default ASPSP. To use a different bank, link that account in the Enable Banking control panel and set `ENABLE_BANKING_ASPSP_NAME`, `ENABLE_BANKING_ASPSP_COUNTRY`, and `ENABLE_BANKING_PSU_TYPE` (see [Configuration](#configuration)); the name must match the ASPSP name shown in Enable Banking.

### 3. Register a redirect URL the CLI accepts

For a production app, register **an HTTPS URL you control** — any page on a domain you own works. The zero-cost option is GitHub Pages on your fork: Settings → Pages → Deploy from a branch → `master` / `/docs`. Your fork's `docs/callback.html` is then served at `https://<your-user>.github.io/bank2sheets/callback.html`; register that URL.

The page only helps you copy the URL: after the bank redirects you there, it displays the full callback URL, which you paste back into the CLI. The CLI does not call the page.

For sandbox, register `http://127.0.0.1:8765/bank2sheets/callback` (the CLI only accepts `http` for `127.0.0.1`/`localhost` with an explicit port and a non-empty path; `https` works for any host with a non-empty path).

Whatever you register must match `ENABLE_BANKING_REDIRECT_URL` character for character.

### 4. Base64-encode the private key

Open the downloaded `<app-id>.pem` and check the first line:

- `-----BEGIN PRIVATE KEY-----` — already PKCS#8, use it as is.
- `-----BEGIN RSA PRIVATE KEY-----` — convert with OpenSSL:

```powershell
openssl pkcs8 -topk8 -nocrypt -in eb.pem -out eb-pkcs8.pem
```

Then base64-encode the whole PEM file (the CLI strips the header/footer and whitespace itself):

```powershell
[Convert]::ToBase64String([IO.File]::ReadAllBytes('C:\path\to\eb-pkcs8.pem'))
```

Paste the single-line result into `ENABLE_BANKING_PRIVATE_KEY_B64` in the next step.

### 5. Create `.env` in the repository root

Create a file named `.env` in the repository root with these three lines (values single-line and unquoted; base64 `=` padding is fine):

```text
ENABLE_BANKING_APP_ID=<your application id>
ENABLE_BANKING_PRIVATE_KEY_B64=<base64 PKCS#8 PEM from step 4>
ENABLE_BANKING_REDIRECT_URL=<the redirect URL you registered in step 3>
```

Or copy the tracked `.env.example` to `.env` and fill in the values.

`.env` is gitignored and `run.ps1` loads it without printing values. See [Configuration](#configuration) for the full variable table.

### 6. Run `connect` and capture the account id

```powershell
.\scripts\run.ps1 connect
```

Open the printed authorization URL in a browser and complete your bank's SCA authorization. With a loopback redirect the callback is captured automatically (the listener is bound before the URL is printed; 5-minute timeout). With an `https` redirect the CLI prints a paste prompt: copy the full callback URL from your callback page (e.g. `docs/callback.html` served from your Pages site) and paste it.

Expected output ends with something like:

```text
Connected. Connection id ... saved to bank2sheets-state.properties
Available accounts:
<account-id> (<account name>)
Set BANK2SHEETS_ACCOUNTS=enablebanking:<accountId> for `fetch`/`sync`.
```

Set one account id into `.env` as `BANK2SHEETS_ACCOUNTS=enablebanking:<uuid>` — exactly one entry; a second entry fails fast — optionally with a label: `BANK2SHEETS_ACCOUNTS=enablebanking:<uuid>:<label>` (e.g. `...:Cuenta Nóminas`). The label is only a display/hint value: it is never written to the sheet, and when present it lets `fetch` skip the per-account `/sessions`/`/details` accesses. `connect` works with `BANK2SHEETS_ACCOUNTS` unset, and the session id is persisted locally in `bank2sheets-state.properties` for later `fetch`/`sync` runs.

### 7. Create the Google Sheets side

1. Create a Google Cloud project and enable the Google Sheets API.
2. Create a service account and create/download a JSON key for it.
3. Copy the `client_email` from the JSON.
4. Create or choose a spreadsheet and share it with that `client_email` as **Editor**.
5. Copy the spreadsheet id from its URL (`https://docs.google.com/spreadsheets/d/<spreadsheet-id>/...`).

Then base64-encode the JSON key and add both values to `.env`:

```powershell
[Convert]::ToBase64String([IO.File]::ReadAllBytes('C:\path\to\key.json'))
```

```text
GOOGLE_SERVICE_ACCOUNT_B64=<base64 service-account JSON>
GOOGLE_SPREADSHEET_ID=<spreadsheet id>
```

### 8. First sync

```powershell
.\scripts\run.ps1 fetch   # optional: see the transactions as JSON lines
.\scripts\run.ps1 sync
```

The `sync` appends the new rows into one tab per month, titled with the Spanish month name and year from each transaction's date (e.g. `Enero 2026`, `Febrero 2026`; the tab and its header row are created on demand), except configured payroll, which opens the next month's tab at row 2. It prints a summary line (`sync: fetched N transaction(s), appended M new row(s), skipped K duplicate(s), protected P closed month tab(s)`), and when at least one row is appended it also prints a deterministic breakdown line `sync: appended by month: <Tab>: <n> row(s) (<Category> <count>, ...); ...` with months in ascending order and categories alphabetically, counted over the fresh rows only. It is idempotent: a second run reports `appended 0 new row(s)` (no breakdown line) and skips the duplicates — but it still spends one of the bank's background accesses, so there is no need to run it twice in a row. Before the first sync you can run `.\scripts\run.ps1 doctor` to validate the local configuration and Google Sheets read access (token, metadata, and existing headers) without spending a bank access. See [Google Sheets layout](#google-sheets-layout).

### 9. Scheduled sync (optional)

To sync automatically every month via GitHub Actions, see [Scheduled sync (GitHub Actions)](#scheduled-sync-github-actions). Fork-specific facts: enable Actions/workflows in your fork first, add the eight Actions secrets, and copy `enablebanking.session_id` from `bank2sheets-state.properties` into the `ENABLE_BANKING_SESSION_ID` secret. The workflow is `workflow_dispatch`-only, so automatic sync also needs the external cron-job.org dispatcher described in that section. Run `workflow_dispatch` once against a disposable sheet first. Note that sessions expire (commonly up to ~180 days).

### 10. Troubleshooting

| Message | Fix |
| --- | --- |
| `No JDK 25+ found ...` | Install JDK 25+ or set `JAVA_HOME` to a JDK 25+ installation. |
| `JAR not found at ...` | Run `.\scripts\mvn.ps1 package` first. |
| `ENABLE_BANKING_PRIVATE_KEY_B64 is not valid base64` | Re-encode the PEM file (step 4); the value must be a single line. |
| `Cannot sign RS256 JWT (invalid PKCS#8 private key?)` | The key is not PKCS#8; convert it with `openssl pkcs8 -topk8 -nocrypt` (step 4). |
| `connect: connection ... is not active yet` | The bank has not activated the consent yet; wait a moment and run `connect` again. |
| `Timed out after 300 s waiting for the authorization callback` | Complete the SCA within 5 minutes, or run `connect` again. |
| `ENABLE_BANKING_REDIRECT_URL must point at 127.0.0.1 or localhost` | `http` redirects are only allowed for loopback; use an `https` URL for production (step 3). |
| `Authorization state mismatch` | The pasted callback URL belongs to a different `connect` run; run `connect` again and paste the fresh URL. |
| `no account configured; set BANK2SHEETS_ACCOUNTS ...` | Add `BANK2SHEETS_ACCOUNTS=enablebanking:<uuid>` to `.env` (step 6). |
| `no connection; run \`connect\` once or set ENABLE_BANKING_SESSION_ID` | Run `connect` first, or set `ENABLE_BANKING_SESSION_ID`. |
| Google `read/append failed (HTTP 403)` | Share the spreadsheet with the service account `client_email` as Editor (step 7). |
| `Enable Banking request failed (HTTP 429)` / `ASPSP_RATE_LIMIT_EXCEEDED` / `[HUB046]` | The bank's background-fetch allowance is spent (~4 accesses per 24 h). Wait ~6 hours or until the next day and run `sync` again (the external dispatcher's 2nd-of-month job retries automatically with the same `429` semantics); or re-run `connect` to re-consent. Do not loop retries — each attempt spends the allowance. Tip: configure a label (`enablebanking:<uuid>:<label>`) so `fetch` skips the per-account `/sessions`/`/details` accesses and spends less of the allowance (`sync` never resolves an account name). Note: with a labelled config the expired-session error surfaces at the first `/accounts/{id}/transactions` call instead of an earlier session check. |
| Scheduled workflow does not run | Enable Actions/workflows in the fork and add the eight secrets (step 9); then check the external dispatcher job's execution history / failure notifications and whether the PAT was revoked or invalidated (an expired PAT returns HTTP 401 and the sync stops silently). |

## Build

Use `.\scripts\mvn.ps1`, which auto-detects a JDK 25+ (it keeps an active JDK 25+ `JAVA_HOME` and otherwise selects a `jdk-25*` installation under `C:\Program Files\Java`) and then delegates to the repo-root official Maven Wrapper (`mvnw.cmd`, pinned Maven 3.9.16 with a SHA-256 `distributionSha256Sum` checksum that verifies every fresh wrapper download):

```powershell
.\scripts\mvn.ps1 test
.\scripts\mvn.ps1 package
.\scripts\mvn.ps1 verify
```

If you prefer to run Maven directly, set the JDK 25 home per command as a fallback (this does not change your global environment):

```powershell
$env:JAVA_HOME='C:\Program Files\Java\jdk-25'; mvn test
$env:JAVA_HOME='C:\Program Files\Java\jdk-25'; mvn package
$env:JAVA_HOME='C:\Program Files\Java\jdk-25'; mvn verify
```

`mvn package` produces a runnable fat JAR at `target\bank2sheets-0.1.0-SNAPSHOT.jar`. `mvn test` also generates the JaCoCo coverage report at `target/site/jacoco/index.html` and fails if coverage drops below 80% lines, 80% branches, or 90% methods. `mvn verify` is the full deterministic quality gate: it runs Maven Enforcer (including the `dependencyConvergence`, `banDuplicatePomDependencyVersions`, `requireUpperBoundDeps`, and `banDynamicVersions` dependency rules), the JUnit/JaCoCo suite, dependency analysis (`maven-dependency-plugin:analyze-only`, failing on undeclared/unused compile-scope dependencies), Spotless (formatting check), and SpotBugs (static analysis) before producing the fat JAR — `test` and `package` are narrower commands that do not run the `verify`-bound static checks. To reformat the Java sources locally, run `.\scripts\mvn.ps1 spotless:apply` (Palantir Java Format). Every push runs `verify` in GitHub Actions (`.github/workflows/verify.yml`) with no secrets, and a separate CodeQL workflow (`.github/workflows/codeql.yml`) scans every push to `master`. Dependabot (`.github/dependabot.yml`) opens weekly pull requests for Maven and GitHub Actions dependency updates — enable Dependabot alerts and security updates in the repository Settings to get the full benefit. Secret scanning with push protection is also recommended in the repository Settings (public repos get it for free). `.gitattributes` normalizes text files to LF in git.

## Run

Run from the repository root so the runtime state file lands next to `.gitignore`. Use the local runner, which loads `.env` (KEY=VALUE, never printed) when present, resolves a JDK 25+ (it keeps an active JDK 25+ `JAVA_HOME`, otherwise selects a `jdk-25*` installation under `C:\Program Files\Java`), and runs the fat JAR with it. For the full ordered setup, see [Set up from scratch](#set-up-from-scratch).

```powershell
.\scripts\run.ps1 help
.\scripts\run.ps1 connect
.\scripts\run.ps1 fetch
.\scripts\run.ps1 sync
.\scripts\run.ps1 doctor
```

If the JAR is missing, the runner prints the build instruction (`.\scripts\mvn.ps1 package`) and exits non-zero.

Subcommands:

- `connect` — one-time AIS-only consent. Prints the provider authorization URL; after you complete the configured bank's authorization (SCA) in the browser and press Enter, it stores the session id in `bank2sheets-state.properties` (gitignored). An `http` loopback redirect is captured automatically (the listener is bound before the URL is printed); an `https` redirect (production Pages page) prints a paste prompt after you press Enter. It then prints the available accounts (id + name); copy an id into `BANK2SHEETS_ACCOUNTS` for `fetch`/`sync`. With no `BANK2SHEETS_ACCOUNTS`, `connect` infers the provider from credentials.
- `fetch` — lists the configured account and prints its transactions as one JSON object per line.
- `sync` — fetch transactions and append the new ones to Google Sheets; idempotent, so a second run appends nothing
- `doctor` — read-only preflight: validates the local Enable Banking configuration and signing key, the configured account/session presence, and Google Sheets access (service-account token, spreadsheet metadata, and existing month/template headers) without calling the bank or writing to the sheet, so it spends no bank access
- `help` — show usage
- no command — prints usage and exits 0; an unknown command prints usage to stderr and exits non-zero

## Configuration

Real credentials are provided at runtime via environment variables and are never committed to this repository. Development uses empty config and test doubles.

| Variable | Purpose |
| --- | --- |
| `ENABLE_BANKING_APP_ID` | Enable Banking application id (JWT `kid`) |
| `ENABLE_BANKING_PRIVATE_KEY_B64` | Base64-encoded PKCS#8 PEM private key for the Enable Banking application (secret) |
| `ENABLE_BANKING_REDIRECT_URL` | Registered redirect URL: `http` loopback for sandbox (`http://127.0.0.1:8765/bank2sheets/callback`, explicit port/path) or `https` for production (e.g. `https://pkcpablo.github.io/bank2sheets/callback.html`; the CLI then prompts you to paste the callback URL) |
| `ENABLE_BANKING_SESSION_ID` | Optional; `connect` persists it to `bank2sheets-state.properties` as `enablebanking.session_id` |
| `ENABLE_BANKING_ASPSP_NAME` | Optional ASPSP selection; default `BBVA`. Must match the ASPSP name shown in Enable Banking (trimmed) |
| `ENABLE_BANKING_ASPSP_COUNTRY` | Optional ASPSP country; default `ES` (ISO 3166 alpha-2, uppercased) |
| `ENABLE_BANKING_PSU_TYPE` | Optional PSU type; default `personal` (lowercased) |
| `BANK2SHEETS_ACCOUNTS` | Exactly one `provider:accountId[:label]` entry: `enablebanking:<uuid>` with an optional trimmed label (may contain spaces or colons, not commas); more than one entry fails fast. The label is never written to the sheet; when present it lets `fetch` skip the `/sessions`/`/details` accesses (`sync` never resolves an account name). Leave empty for `connect` |
| `GOOGLE_SERVICE_ACCOUNT_B64` | Base64-encoded Google service account JSON (`client_email` + `private_key`) with edit access to the target spreadsheet; required for `sync` |
| `GOOGLE_SPREADSHEET_ID` | Id of the target spreadsheet (shared with the service account email); required for `sync` |
| `BANK2SHEETS_PAYROLL_CONCEPT` | Optional payroll routing: case- and accent-insensitive substring of the normalized transaction `Descripción` (e.g. `ACME S.L.`); only positive credits matching it are routed to the next month's tab and inserted at row 2. Empty/absent = feature off |
| `BANK2SHEETS_BALANCE_CONCEPT` | Optional balance routing: case- and accent-insensitive substring of the normalized transaction `Descripción` (e.g. `EQUILIBRIO DE CUENTAS`); transactions of any sign matching it are routed to the previous month's tab, at the end of its data. Empty/absent = feature off |

Enable Banking uses the Open Banking Gateway API (`https://api.enablebanking.com`) with an RS256 JWT built from `ENABLE_BANKING_APP_ID` and the private key. It runs in the free restricted-production mode: personal, non-commercial use only, and only the accounts you link in the Enable Banking control panel are accessible. ASPSP selection is configurable via the three optional `ENABLE_BANKING_ASPSP_*`/`ENABLE_BANKING_PSU_TYPE` variables (defaults: BBVA / ES / personal); BBVA Spain remains the validated target, and other ASPSPs are configurable but not owner-validated. ASPSP rate limits apply: the bank allows roughly 4 background accesses per 24 h, and once the allowance is spent `sync`/`fetch` fail with `HTTP 429` / `ASPSP_RATE_LIMIT_EXCEEDED` / `[HUB046]` — wait ~6 hours or until the next day and retry (do not loop retries; each attempt spends the allowance), or re-run `connect` to re-consent. Sessions expire after an ASPSP-dependent validity period (commonly up to ~180 days); when that happens, run `connect` again to re-authorise with a fresh SCA. During `connect`, an `http://127.0.0.1` redirect uses a local loopback listener (bound before the URL is printed, 5-minute timeout). An `https://` redirect (production) uses the static callback page in `docs/callback.html`, served at `https://pkcpablo.github.io/bank2sheets/callback.html`; the CLI prompts you to paste the full callback URL from the browser.

Example (PowerShell):

```powershell
$env:ENABLE_BANKING_APP_ID='...'
$env:ENABLE_BANKING_PRIVATE_KEY_B64='...'   # base64 PKCS#8 PEM
$env:ENABLE_BANKING_REDIRECT_URL='http://127.0.0.1:8765/bank2sheets/callback'   # sandbox; use the HTTPS Pages URL for production
$env:BANK2SHEETS_ACCOUNTS='enablebanking:ACCOUNT_UUID'
$env:GOOGLE_SERVICE_ACCOUNT_B64='...'
$env:GOOGLE_SPREADSHEET_ID='...'
$env:BANK2SHEETS_PAYROLL_CONCEPT=''   # optional; set to the payroll concept substring to enable next-month routing
$env:BANK2SHEETS_BALANCE_CONCEPT=''   # optional; set to the balance concept substring to enable previous-month routing
.\scripts\run.ps1 connect
.\scripts\run.ps1 fetch
.\scripts\run.ps1 sync
```

The runtime state file `bank2sheets-state.properties` holds only the provider id (`enablebanking.session_id`; no credentials, no bank tokens) and is listed in `.gitignore`. For a step-by-step setup using a `.env` file instead of `$env:` variables, see [Set up from scratch](#set-up-from-scratch).

## Scheduled sync (GitHub Actions)

`.github/workflows/sync.yml` has only a `workflow_dispatch` trigger; it builds the fat JAR and runs `sync`. The owner's cron-job.org jobs dispatch it on the 1st and the 2nd at 06:00 UTC — the 2nd is the automatic next-day retry: if the 1st run hit the bank's allowance (`HTTP 429` / `ASPSP_RATE_LIMIT_EXCEEDED`), the 2nd run succeeds once the allowance resets; when the 1st already appended everything, the 2nd appends 0 rows (`appended 0 new row(s)`) but still spends one bank access. To set up the automatic dispatch, supply a fine-grained PAT limited to the target repository with `Actions: Read and write` and no expiration (protect it with MFA on cron-job.org and revoke it manually if leaked), and create cron-job.org jobs for the 1st and the 2nd at 06:00 UTC that call `POST https://api.github.com/repos/<owner>/<repo>/actions/workflows/sync.yml/dispatches` with `Accept: application/vnd.github+json`, `Authorization: Bearer <PAT>`, `Content-Type: application/json`, `X-GitHub-Api-Version: 2026-03-10`, body `{"ref":"master","return_run_details":true}`, and failure notifications on. Manual dispatch (`workflow_dispatch`) is also available. Dispatch acceptance (HTTP 200 with a `workflow_run_id` when `return_run_details` is requested; 204 otherwise) is not run success — check the Actions tab / GitHub failure notifications for the actual outcome. The runner is ephemeral, so the workflow never runs `connect`; it uses the session id from the `ENABLE_BANKING_SESSION_ID` secret. The workflow runs in any repository that enables Actions and configures the secrets below — including forks, but a fork must enable Actions/workflows first and replicate the external dispatcher setup with its own PAT scoped to its repo.

Required repository secrets (Settings → Secrets and variables → Actions → New repository secret):

| Secret | Value |
| --- | --- |
| `ENABLE_BANKING_APP_ID` | Enable Banking application id |
| `ENABLE_BANKING_PRIVATE_KEY_B64` | Base64-encoded PKCS#8 PEM private key |
| `ENABLE_BANKING_REDIRECT_URL` | Registered redirect URL (production HTTPS Pages URL) |
| `ENABLE_BANKING_SESSION_ID` | Session id from local `bank2sheets-state.properties` (`enablebanking.session_id`) |
| `BANK2SHEETS_ACCOUNTS` | e.g. `enablebanking:<uuid>:Cuenta Nóminas` — exactly one entry (a second fails fast); the label is optional and never written to the sheet, but lets `fetch` skip the per-account `/sessions`/`/details` accesses |
| `GOOGLE_SERVICE_ACCOUNT_B64` | Base64-encoded Google service account JSON |
| `GOOGLE_SPREADSHEET_ID` | Target spreadsheet id |
| `BANK2SHEETS_PAYROLL_CONCEPT` | Optional payroll concept substring; unset/empty leaves payroll routing off |
| `BANK2SHEETS_BALANCE_CONCEPT` | Optional balance concept substring; unset/empty leaves balance routing off |

Caveats:

- The session id expires after an ASPSP-dependent validity period (commonly up to ~180 days) or when you re-run `connect` locally; when that happens, copy the fresh `enablebanking.session_id` from `bank2sheets-state.properties` into the `ENABLE_BANKING_SESSION_ID` secret.
- For the first manual run, point `GOOGLE_SPREADSHEET_ID` at the disposable test sheet; switch the secret to the real spreadsheet after verifying the appended rows.
- There is no `schedule` trigger, so GitHub's 60-day inactivity deactivation of scheduled workflows cannot apply (ADR-0013). The external cron-job.org job is the only automatic trigger, so its failure stops the sync silently: a revoked or invalidated PAT returns HTTP 401 and a cron-job.org outage simply skips the dispatch. Keep failure notifications on, protect the non-expiring PAT like a password (MFA on cron-job.org), and revoke/replace it manually if compromised.

## Google Sheets layout

`sync` writes one tab per month, titled with the Spanish month name and year from each transaction's date (e.g. `Enero 2026`, `Febrero 2026`), and creates the tab and its header row on demand. New month tabs are created in ascending chronological order (by month/year), regardless of payroll routing; existing tabs keep their position (the first-sheet template is never moved). A missing month tab is created as a full copy of the spreadsheet's first sheet when that first sheet is a dedicated template (any tab that is neither a month tab nor the hidden `_sync` ledger): values, formulas, formats, column widths, frozen rows, and validations are duplicated, and the new tab is inserted at the end so the template stays first; the canonical header is not re-appended because the copied four-column header already matches. When the first sheet is itself a month tab or the `_sync` ledger, the tab falls back to a bare tab and the canonical header row is written on demand. Every tab has the same four columns: `Fecha`, `Movimientos`, `Descripción`, `Categoría`. `Fecha` is written as a date-typed cell: the ISO date (`yyyy-MM-dd`) is sent with `valueInputOption=USER_ENTERED`, and the app sets the `Fecha` column's number format to `dd/mm/yyyy` (e.g. `24/12/2025`, `05/01/2026`) on every write to a month tab — including already-existing tabs — so the display is independent of the spreadsheet locale and of any column-A format inherited from the template; the cells remain real dates, and rows written by older versions as `dd/mm/yyyy` text are not migrated. `Descripción` shows the transaction concept: when the provider text contains `//` segments (e.g. `TRANSFERENCIAS // TRANSFERENCIA REALIZADA // GYM`), only the last non-blank trimmed segment is written (`GYM`); text without `//` is otherwise unchanged; an all-blank split falls back to the full text; runs of internal whitespace between non-whitespace characters in the displayed description are collapsed to a single space (leading/trailing whitespace preserved), while dedupe ids still hash the raw provider description. Display aliases live in the tracked `src/main/resources/concepts.tsv` (shipped in the fat JAR): first whole-word case/accent-insensitive match wins, the prefixes `SOLICITUD RECIBIDA: Gasto `, `ENVIADO: ` and `RECIBIDO: ` are stripped before alias matching/fallback, and unmatched descriptions stay as normalized; positive credits matching `BANK2SHEETS_PAYROLL_CONCEPT` display `NÓMINA` (the real employer name is never committed to the repository; classification still runs on the provider-normalized description before aliases). The `fetch` JSON and the sheet use the same display value, and dedupe ids are unaffected (they hash the raw provider description); existing rows are not rewritten. `Descripción` and `Categoría` are sent with a leading apostrophe (the literal-text marker, not displayed), so formula-like or number-like strings stay literal text. `Categoría` is always non-empty: `sync` classifies every transaction with deterministic first-match rules bundled in the JAR (`src/main/resources/categories.tsv`): each rule pairs a category, a sign filter (`+` credits only, `-` debits only, `*` any) and whole-word keywords matched case- and accent-insensitively against the `Descripción`; the first matching rule wins, and a transaction that matches nothing gets the fallback category `Puntual`. The category list is closed: `Trabajo`, `Alquiler`, `Suministros`, `Internet`, `Comida`, `ComFuera`, `Actividades`, `Gym`, `Transporte`, `Peluquero`, `Seguro`, `Ahorro`, with `Puntual` as the fallback. There is no environment variable and no per-account configuration for the rules. Existing rows are not re-categorized: rows synced before this catalog change keep their old labels (including historical `Otros`), and no reset is needed for this change. The header row and the hidden `_sync` ledger are still appended with `valueInputOption=RAW`. Rows within each append are written in ascending date order, and rows that share the same date read chronologically (oldest movement first) — `sync` reverses the provider's newest-first list before grouping, so same-date rows are written oldest→newest; the `fetch` command keeps printing the raw provider order. Existing rows are never rewritten, so a late-arriving **non-payroll** transaction with an older date lands after the last populated `A:D` row — at the end of the tab's data (configured payroll is the exception: it is inserted at row 2 of the next month's tab; see **Payroll routing (optional)** below). Amounts (e.g. `1200.50`) stay numeric cells. Rows written by older versions keep their `DD/MM/YYYY` text dates; no row migration runs, and the only existing-row reads are the `A1:D1` header probe (validates the four canonical headers), the payroll `A2:D2` first-data-row probe (chooses a direct row-2 write when it is empty, or a row insert when it is occupied), and the `appendRows` `A2:D` free-row probe (locates the first free `A:D` row; blank/empty rows with `E+` formulas count as no data). The app reads and writes only columns `A:D`; owner-managed extra columns in E or later (e.g. a `Saldo / Movimiento` column) are never read or written and are left untouched. Tabs whose `A1:D` headers do not match — e.g. the pre-rename `Importe` header or the older flat six-column tab — are rejected by the header guard and require the reset described below; a legacy five-column tab whose `A1:D` headers match is accepted and its `Cuenta` column is left untouched (historical rows keep it, new rows leave it blank). Normal rows do not append after the template block: `appendRows` reads `A2:D` to locate the first free `A:D` row (row 2 when there is no payroll; row 3 after a payroll row at row 2) and writes there, preserving any template formulas/formatting in `E+`. Dedupe is exact on the provider `TransactionId`, recorded in a hidden `_sync` helper tab (columns `Tab`, `TransactionId`) rather than in the visible rows: running `sync` twice appends no duplicates.

**Payroll routing (optional):** when `BANK2SHEETS_PAYROLL_CONCEPT` is set, a transaction whose normalized `Descripción` contains that substring (case- and accent-insensitive) and whose amount is positive is treated as payroll and routed to the **next month's** tab: payroll dated in month M opens the `M+1` tab (e.g. a 27/08 credit goes to `Septiembre 2026`) and is written as its **first data row (row 2)**: when `A2:D2` is empty it is written directly into row 2 with no row insertion (preserving template formatting/formulas in that row); when row 2 already has data a row is inserted at index 1, shifting the existing rows down — existing rows are shifted, never rewritten, and the tab stays ascending by `Fecha` because the payroll date precedes every movement of the target month. Every other transaction keeps the normal date-month routing and fills the first free `A:D` row after existing data (see the layout paragraph above), and `fetch` shows the same display descriptions as the sheet. A payroll match displays `NÓMINA` in the `Descripción` column/fetch JSON (routing matching still uses `BANK2SHEETS_PAYROLL_CONCEPT` against the provider description). Leave the variable empty (the default) to disable the feature entirely.

**Enabling payroll routing on an existing sheet:** the feature does not migrate history. If earlier syncs already wrote payroll rows into their date-month tabs, delete those rows manually from the previous-month tabs (leave their `_sync` ledger entries in place) and then run `sync` — the rows are re-inserted at row 2 of the correct next-month tabs. Do **not** do a full tab/`_sync` reset instead: the provider returns only a limited history window (~90 days in the owner's fetch), so a reset could drop older transactions permanently.

**Balance routing (optional):** when `BANK2SHEETS_BALANCE_CONCEPT` is set, a transaction whose normalized `Descripción` contains that substring (case- and accent-insensitive) is treated as a balance movement and routed to the **previous month's** tab: a matching transaction dated in month M is grouped for the `M-1` tab (e.g. a 05/10 movement goes to `Septiembre 2026`) and keeps its **real `Fecha`** (the next-month date is not rewritten). Matching applies to **any sign** (debit or credit). Payroll matching is evaluated first: a transaction matching both configured concepts stays payroll (next month, row 2, `NÓMINA`). Balance rows are written **after the normal rows** of the same sync, at the end of the target month's data (the first free `A:D` row after existing and same-run normal rows; template `E+` formulas are untouched and populated rows are never rewritten). A balance match keeps the normal description/alias display, the deterministic `Categoría`, and the raw-description dedupe id — no special label — and `fetch` is unchanged. Leave the variable empty (the default) to disable the feature entirely. Enabling it later does not migrate history: the first sync after enabling re-appends any matching transaction still inside the provider window to the previous month's tab (dedupe is per tab), so delete the old date-month copy manually and keep its `_sync` ledger entry; do **not** do a full tab/`_sync` reset instead — the provider returns only a limited history window (~90 days in the owner's fetch), so a reset could drop older transactions permanently.

**One-time reset before the first sync of this version:** existing month tabs from older versions keep their legacy headers and are not migrated. Delete or archive every existing Spanish month tab **and** any `_sync` tab (or point `GOOGLE_SPREADSHEET_ID` at a fresh spreadsheet) before the first `sync`. If a legacy tab is left in place, `sync` fails fast with an error telling you to do this reset — no rows are appended to it. Note that a first sheet with a non-canonical header (e.g. the older flat six-column tab or a pre-rename `Importe` header) becomes the template that new month tabs are copied from, and its copies are rejected by the header guard — so delete/archive it or make its `A1:D` headers match the four columns `Fecha | Movimientos | Descripción | Categoría`. A legacy five-column `Fecha | Movimientos | Descripción | Categoría | Cuenta` tab or template whose `A1:D` headers match is **not** rejected: the app leaves its `Cuenta` column untouched (historical rows keep it, new rows leave it blank), so no reset is needed for it. **This reset is destructive:** the provider returns only a limited history window (~90 days in the owner's fetch), so a full reset can drop older history permanently — there is no migration or backfill. Do not use a full reset to migrate payroll rows (see **Enabling payroll routing on an existing sheet** below). Do not delete only the month tabs while keeping `_sync` — the ledger would then silently skip every row as an already-recorded duplicate.

One spreadsheet per year is a manual switch, not a configuration option: before the first sync that returns new-year transactions (with the monthly external dispatch, before the February 1 dispatch; with payroll routing enabled, before the January 1 run), update `GOOGLE_SPREADSHEET_ID` in `.env` and in the Actions secret. If you switch late, the new-year tabs are created in the old spreadsheet. With payroll routing enabled, the switch must happen before the January 1 sync because a December payroll routes to the next year's `Enero <next year>` tab; the first sync against the new spreadsheet can also recreate prior-month tabs there while the provider still returns them (~90-day window). With balance routing enabled there is no equivalent early-switch requirement: a January balance transaction targets the previous December, which is written into the **current** spreadsheet (the single configured `GOOGLE_SPREADSHEET_ID`); there is no automatic cross-spreadsheet routing, so plan the year switch accordingly. Month tabs include the year in their title (e.g. `Enero 2027`), so a single spreadsheet can hold multiple years indefinitely: if you do not need a separate spreadsheet per year, simply never change `GOOGLE_SPREADSHEET_ID` and there is no switch to plan. The per-year spreadsheet is an optional manual archival choice; automatic per-year spreadsheet routing is deliberately not implemented (ADR-0016).

`BANK2SHEETS_ACCOUNTS` holds exactly one `enablebanking:<uuid>[:label]` entry (a second entry fails fast); all rows go to the same spreadsheet, into the month tab derived from each transaction's date (configured payroll goes to the next month's tab, ADR-0011; configured balance movements go to the previous month's tab, ADR-0015), and dedupe stays exact on `TransactionId` via the hidden `_sync` ledger. The optional label is never written to the sheet: it only lets `fetch` skip the per-account `/sessions`/`/details` accesses when resolving the display name it prints.

A spreadsheet that still has the legacy flat first tab (the pre-month-tabs sheet) is left untouched: it is not renamed, migrated, or deleted. Its rows are not dedupe keys for the month tabs, so the first upgraded `sync` may re-append whatever history the provider still returns into the month tabs. If you do not want that, delete or archive the legacy tab manually before the first upgraded `sync`.

On each `sync`, after appending rows, every month tab whose month is over (tab title parses to a Spanish month + year strictly before the run month) is protected as a whole sheet with the warning-only mode — the equivalent of the Google Sheets "Permisos de edición de intervalos" dialog with "Mostrar una advertencia al editar este intervalo". The current month is never protected, and warning-only protection does not block the service account from appending late transactions to a closed month either. Warning-only protection does not block any editor's writes: to edit a closed month, confirm the warning in the UI (or remove the protection in the Sheets UI). It also does not block the payroll write: a late payroll dated in a completed month is still written at row 2 of its next-month tab (direct write when row 2 is empty, row insert when occupied). A tab that already has any protection is skipped, so repeated syncs never add duplicate protections and owner-managed protections are respected. Each successful run reports the result in its summary line: `... skipped K duplicate(s), protected P closed month tab(s)`.

bank2sheets is a single-bank-account project: `BANK2SHEETS_ACCOUNTS` accepts exactly one `enablebanking:<uuid>[:label]` entry, and all rows go to the one spreadsheet configured via `GOOGLE_SPREADSHEET_ID`. To track a second bank account, run a second instance (or fork) with its own `BANK2SHEETS_ACCOUNTS`, `GOOGLE_SPREADSHEET_ID`, and its own external trigger, PAT, and secrets — there is no account-to-spreadsheet mapping variable.

## License

Released under the [MIT License](LICENSE).

Copyright (c) 2026 PKCPablo.
