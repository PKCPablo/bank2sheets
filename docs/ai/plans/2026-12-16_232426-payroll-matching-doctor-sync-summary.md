---
status: completed
created: 2026-12-16
task: 4/4
required_gates:
  architect_review: true
  memory_update: true
---

# Payroll matching, doctor preflight, and sync summary Implementation plan

**Goal:** Make payroll concept matching accent-insensitive, add a read-only `doctor` preflight command that validates local bank config and Google Sheets access without spending a bank access, and print appended-row counts by month and category after `sync`.

**Architecture:** Three independent slices on the existing CLI/client seams: `Main` reuses the shared `TextNormalizer` for payroll matching and formats a deterministic appended-row breakdown from the fresh rows returned by `appendNew`; a new `doctor` command validates Enable Banking config/signing locally and calls a new read-only `GoogleSheetsClient.verifyReadOnly()` that reuses the existing header guard and metadata/token calls without creating tabs or writing. No new runtime dependency, environment variable, database, provider behavior, or sheet write contract is added. The payroll semantics change is recorded as a dated ADR-0011 amendment; no new ADR is needed.

**Tech Stack:** Java 25, Maven 3.9.16, Gson 2.15.0, JUnit 6.1.3, JaCoCo 0.8.16, Spotless 3.12.0 (Palantir), SpotBugs 4.10.5.0.

**Scope classification:** `multi-task`

**Task budget rationale:** Three independently reviewable user-facing slices (payroll matching, `doctor` preflight, sync summary) plus one memory/closeout task to satisfy `memory_update: true`. Each product task has its own code, tests, and docs and can be reverted/validated alone.

## Discovery facts (verified 2026-12-16)

- Baseline: clean working tree at `18cde0f`; latest recorded validation in `docs/ai/logs/2026-12.md` is `.\scripts\mvn.ps1 verify` -> BUILD SUCCESS, 172 tests, 0 failures/errors/skips, JaCoCo 80% line gate met, Spotless clean, SpotBugs 0 high-priority findings.
- **Point 5 — payroll matching:** `Main.normalizedPayrollConcept` (`Main.java:388-390`) uses `strip().toLowerCase(Locale.ROOT)` and `Main.isPayroll` (`:330-334`) uses `description().toLowerCase(Locale.ROOT).contains(concept)`. Accents are not stripped, so config `NOMINA` does not match `NÓMINA` (nor vice versa). `TextNormalizer` (`categorize/TextNormalizer.java:7-20`) already implements NFD diacritic stripping + lowercase + trim for `CategoryClassifier`/`ConceptAliases` but is package-private.
- **Point 2 — doctor preflight:** `Main.dispatch` (`Main.java:129-150`) handles only `connect`/`fetch`/`sync`/`help`; `USAGE` is at `:44-63`; `requireFetchConfig` (`:230-243`) checks the single account and session-id presence (env or state file) without a bank call. `EnableBankingConfig` (`config/EnableBankingConfig.java:23-50`) validates app id/private key non-blank/redirect URL but does not decode the key; `EnableBankingClient.privateKeyPem` (`openbanking/enablebanking/EnableBankingClient.java:433-441`) base64-decodes it. `GoogleSheetsClient` has no read-only preflight method: `accessToken` (`sheets/GoogleSheetsClient.java:704-748`) validates the service account JSON and obtains a token; `ensureSheetTitles` (`:438-473`) reads metadata; `ensureHeader` (`:330-353`) validates the canonical header; `readFirstRow`/`readValues` (`:667-675`, `:772-776`) are private read helpers. `SheetsTestSupport` already stubs token/metadata/header paths and `FakeHttp` records every request.
- **Point 3 — sync summary:** `Main.sync` (`Main.java:270-327`) prints one summary line at `:319-321`; `appendNew` (`:336-363`) currently returns only the appended count. `SheetRow` exposes `()`, `()`, `()`, `()`, `categoria()`; `GoogleSheetsClient.tabTitle(YearMonth)` (`:799-803`) is private but deterministic. No extra bank or Sheets calls are needed for a breakdown because fresh rows are already in memory.
- **Docs to update:** `README.md` config row `:212`, payroll paragraph `:260`, summary paragraph `:272`, Run/Subcommands `:175-194`; `docs/ai/architecture.md` config/payroll invariants `:33`, `:59`, `:63` and command lists at `:5`, `:16`, `:42`; `docs/ai/decisions/ADR-0011-payroll-first-row-routing.md`; `AGENTS.md` command lists at `:5`, `:28`; `docs/ai/logs/2026-12.md` for the final closeout entry.
- **Baseline test count:** 172 tests before this plan; new tests will increase the count. Do not record a fixed count until the final `verify` run reports it.

## Decisions (resolved during planning)

- **Point 5 scope:** only payroll matching changes. Normalize both `BANK2SHEETS_PAYROLL_CONCEPT` and the provider description with the existing `TextNormalizer` (NFD strips diacritics, lowercases, trims); positive-credit-only, routing to `M+1` at row 2, `NÓMINA` display, classification, aliases, dedupe ids, and all HTTP calls stay unchanged. No new env var.
- **Point 2 scope:** `doctor` is strictly local/read-only preflight. It validates Enable Banking config + signing key locally, checks account/session presence, then validates Google service-account token exchange, spreadsheet metadata access, and existing month/template headers. It **never** calls Enable Banking (`/aspsps`, `/auth`, `/sessions`, `/accounts`, `/transactions`) and **never** creates tabs or writes values. Missing headers are accepted because `sync` would backfill them; present headers must match the four canonical cells or fail with the existing `unexpected header` message. No `--check-bank` flag in this plan; checking session activity would spend a bank access and is explicitly deferred.
- **Point 3 scope:** keep the existing summary line byte-for-byte. When `appended > 0`, print one additional deterministic line: `sync: appended by month: <Tab>: <n> row(s) (<Category> <count>, ...); ...` with months in ascending `YearMonth` order and categories alphabetically; combine payroll and normal rows that target the same month. Print nothing extra when `appended == 0`. No new API calls.
- **Out of scope:** point 1 `sync --dry-run` (would still spend a bank query), point 4 Sheets retries, point 6 automatic per-year spreadsheet routing, and the ponytail audit's intentionally kept watch items (duplicated TSV skip loop, test-fixture duplication, single-provider seam).
- **Gate decision:** `architect_review: true` because `doctor` adds a new CLI surface and read-only Sheets verification method; `memory_update: true` because Task 4 records the outcome in the monthly log. No blocking decisions remain.

## Tasks

### Task 1: Make payroll concept matching accent-insensitive

**Objective:** `BANK2SHEETS_PAYROLL_CONCEPT` matches positive credits case- and accent-insensitively using the shared `TextNormalizer`, with routing, display, dedupe, and classification unchanged.

**Files:**
- Modify: `src/main/java/bank2sheets/categorize/TextNormalizer.java`
- Modify: `src/main/java/bank2sheets/Main.java`
- Modify: `src/test/java/bank2sheets/MainCommandsTest.java`
- Modify: `README.md`
- Modify: `docs/ai/architecture.md`
- Modify: `docs/ai/decisions/ADR-0011-payroll-first-row-routing.md`
- Modify: `AGENTS.md`
- Validate: `MainCommandsTest`, `CategoryClassifierTest`, `ConceptAliasesTest`, full `verify`

**Step 1: Establish expected behaviour**

- `TextNormalizer.normalize` keeps its current behavior (NFD diacritic strip, `Locale.ROOT` lowercase, trim) and becomes public for `Main`.
- `Main.normalizedPayrollConcept` returns `TextNormalizer.normalize(config.payrollConcept())`; `Main.isPayroll` returns true only when the normalized concept is non-blank, the amount is positive, and `TextNormalizer.normalize(transaction.description()).contains(concept)`.
- Example: config `NÓMINA` matches `ACME S.L. Nomina`; config `NOMINA` matches `ACME S.L. NÓMINA`; a matching credit still displays `NÓMINA`, routes to `M+1`, and is classified/aliased/deduped exactly as before; a debit or blank concept still does not match.
- Existing tests that use `ACME S.L.` or unaccented concepts continue to pass unchanged.

**Step 2: Add or update validation**

- Add `enableBankingFetchMatchesPayrollConceptIgnoringAccents` in `MainCommandsTest`: stub session/details and a positive `CRDT` transaction whose remittance description is `ACME S.L. Nomina` (with `enableBankingConfig("", "NÓMINA")`), run `fetch`, and assert exit 0 plus stdout contains `"description":"NÓMINA"` (the configured concept and provider description differ only by accents/case).
- Existing `CategoryClassifierTest` and `ConceptAliasesTest` already exercise `TextNormalizer` with accents; no changes to those tests are needed.
- Run focused tests first:

```powershell
.\scripts\mvn.ps1 test '-Dtest=MainCommandsTest,CategoryClassifierTest,ConceptAliasesTest'
```

Then run the full gate:

```powershell
.\scripts\mvn.ps1 verify
```

Expected: all tests green (new count above 172), JaCoCo 80% line gate met, Spotless clean, SpotBugs 0 high-priority findings, `BUILD SUCCESS`.

**Step 3: Write minimal implementation**

In `TextNormalizer`:

- Change the declaration to `public final class TextNormalizer` and `normalize` to `public static String normalize(String text)`.
- Update the class Javadoc to mention rule and payroll matching; keep `DIACRITICS` and the normalization body unchanged.

In `Main`:

- Add `import bank2sheets.categorize.TextNormalizer;` and remove the now-unused `java.util.Locale` import if nothing else uses it.
- Replace `isPayroll` with:

```java
    /** Payroll match: configured concept, positive amount, and normalized description containing it (case/accent-insensitive). */
    private static boolean isPayroll(Transaction transaction, String concept) {
        return !concept.isBlank()
                && transaction.amount().signum() > 0
                && TextNormalizer.normalize(transaction.description()).contains(concept);
    }
```

- Replace `normalizedPayrollConcept` with:

```java
    private static String normalizedPayrollConcept(AppConfig config) {
        return TextNormalizer.normalize(config.payrollConcept());
    }
```

- Update the `sync()` Javadoc phrase `(case-insensitive)` to `(case- and accent-insensitive)`. Do not change display, routing, grouping, classification, or dedupe logic.

In docs:

- `README.md`: in the configuration table and payroll-routing paragraph, say the concept is a case- and accent-insensitive substring of the normalized description; keep the rest of the payroll rules unchanged.
- `docs/ai/architecture.md`: update the config bullet and payroll invariant to state case- and accent-insensitive matching via `TextNormalizer`, with all other payload/display/dedupe wording unchanged.
- `docs/ai/decisions/ADR-0011-payroll-first-row-routing.md`: append an amendment dated 2026-12-16 stating that payroll matching now normalizes both the configured concept and the provider description (NFD diacritics stripped, lowercased, trimmed) so accent differences do not prevent matching; routing to `M+1`, row-2 placement, the `NÓMINA` display, `_sync` ids, and the header guard are unchanged; the original text stays as history.
- `AGENTS.md`: mention case- and accent-insensitive matching in the project overview's payroll phrase.

**Step 4: Run test to verify pass**

Run the focused and full commands from Step 2, then:

```powershell
git diff --check
git status --short
```

Expected: `BUILD SUCCESS`, all tests green, JaCoCo gate met, clean diff check, and only the intended Task 1 files changed.

**Step 5: Commit**

Do not commit unless the user explicitly asks. If asked:

```powershell
git add src/main/java/bank2sheets/categorize/TextNormalizer.java `
        src/main/java/bank2sheets/Main.java `
        src/test/java/bank2sheets/MainCommandsTest.java `
        README.md docs/ai/architecture.md `
        docs/ai/decisions/ADR-0011-payroll-first-row-routing.md AGENTS.md
git commit -m "feat: match payroll concept ignoring accents"
```

### Task 2: Add read-only `doctor` preflight command

**Objective:** A new `doctor` command validates local Enable Banking configuration/signing key, configured account/session presence, Google service-account auth, spreadsheet metadata access, and existing month/template headers without calling Enable Banking or writing to Sheets.

**Files:**
- Modify: `src/main/java/bank2sheets/config/EnableBankingConfig.java`
- Modify: `src/main/java/bank2sheets/openbanking/enablebanking/EnableBankingClient.java`
- Modify: `src/main/java/bank2sheets/sheets/GoogleSheetsClient.java`
- Modify: `src/main/java/bank2sheets/Main.java`
- Modify: `src/test/java/bank2sheets/config/EnableBankingConfigTest.java`
- Modify: `src/test/java/bank2sheets/sheets/GoogleSheetsClientTest.java`
- Modify: `src/test/java/bank2sheets/MainCommandsTest.java`
- Modify: `README.md`
- Modify: `docs/ai/architecture.md`
- Modify: `AGENTS.md`
- Validate: `EnableBankingConfigTest`, `GoogleSheetsClientTest`, `MainCommandsTest`, full `verify`

**Step 1: Establish expected behaviour**

- `EnableBankingConfig.privateKeyPem()` decodes `privateKeyB64` to the PKCS#8 PEM text; invalid base64 throws the existing `ENABLE_BANKING_PRIVATE_KEY_B64 is not valid base64 (expected base64 PKCS#8 PEM)` error. `EnableBankingClient` uses this method instead of its private copy.
- `Main doctor`:
  1. Uses `requireFetchConfig("doctor")` to require `BANK2SHEETS_ACCOUNTS` and a non-blank session id from env or `bank2sheets-state.properties`; prints the existing `doctor: ...` errors and exits 1 when missing.
  2. Calls `resolved.enableBankingConfig()` (validates app id, key presence, redirect URL, ASPSP defaults) and `Rs256Jwt.encode("{}", "{}", cfg.privateKeyPem())` locally to prove the PKCS#8 key signs; this makes **no network call**.
  3. Calls `sheets.get()` and then `GoogleSheetsClient.verifyReadOnly()`:
     - obtains a Google OAuth token via `accessToken()` (validates base64/JSON service account, `client_email`/`private_key`, and token endpoint);
     - loads spreadsheet metadata via `ensureSheetTitles()` (GET only);
     - checks `A1:D1` for the first sheet when it is a dedicated template (`isTemplateSheet()`) and for every tab whose title parses as a month tab, in deterministic sorted title order; missing headers (`{}` / no values) are allowed because `sync` writes them; present headers must match the four canonical cells or throw the existing `unexpectedHeader` error;
     - never calls `ensureSheet`, `createSheet`, `ledger`, `appendValues`, `updateValues`, or any write/batchUpdate request. No `_sync` tab is created or required.
  4. Prints these exact success lines and exits 0:

```text
doctor: OK Enable Banking configuration and signing key
doctor: OK Google Sheets access and headers
doctor: all checks passed
```

  Any `Bank2SheetsException | IllegalStateException` prints `doctor: <message>` to stderr and exits 1. The command never calls `sources.apply(...)` or any Enable Banking endpoint, so it spends no bank access.
- `Dispatch`/`USAGE` expose `doctor` alongside `connect`/`fetch`/`sync`/`help`; README and architecture/AGENTS command lists include it.

**Step 2: Add or update validation**

- `EnableBankingConfigTest`: add `privateKeyPemRejectsInvalidBase64` asserting `Bank2SheetsException` and the `ENABLE_BANKING_PRIVATE_KEY_B64` message for a non-base64 value. Existing valid-key behavior is covered via `EnableBankingClientTest`/`Rs256JwtTest`.
- `GoogleSheetsClientTest`:
  - `verifyReadOnlyAcceptsTemplateAndMonthHeadersWithoutWrites`: stub token + metadata `("Plantilla", "Agosto 2026", "_sync")` + template `!A1:D1` and month `!A1:D1` with `HEADER_JSON`; call `verifyReadOnly()`; assert metadata/header GETs occurred and no `:batchUpdate`, no `:append`, and no `PUT` request occurred.
  - `verifyReadOnlyRejectsLegacyMonthHeaderWithoutWrites`: stub a month tab `!A1:D1` with a wrong four-cell header (e.g. `Fecha, Descripción, Importe, Moneda`); assert `Bank2SheetsException` contains `unexpected header` and no writes occurred.
  - `verifyReadOnlyRejectsMismatchedTemplateHeader`: stub first-sheet template with a wrong header; assert `unexpected header` and no writes occurred.
  - `verifyReadOnlyAllowsMissingHeader`: stub a month tab `!A1:D1` with `{}`; assert no exception and no write/append/batchUpdate request.
- `MainCommandsTest`:
  - `doctorReportsOkWithoutBankCalls`: set up a normal Enable Banking config + session state, a Google Sheets fake with token/metadata `("Hoja 1", "Agosto 2026")` and valid template/month headers; run `doctor`; assert exit 0, all three success lines, `http.requests.isEmpty()` (no Enable Banking request), and no Sheets write requests (`:batchUpdate`, `:append`, `PUT`). It is fine to stub only what doctor reads; do not use a helper that hides writes.
  - `doctorFailsOnUnexpectedHeaderWithoutBankCalls`: stub a month tab with a legacy four-cell header; assert exit 1, stderr contains `doctor:` and `unexpected header`, no bank requests, and no Sheets writes.
- Tests must not call any real bank/Google endpoint; `FakeHttp` is the only backend.
- Run focused tests:

```powershell
.\scripts\mvn.ps1 test '-Dtest=EnableBankingConfigTest,GoogleSheetsClientTest,MainCommandsTest'
```

Then run:

```powershell
.\scripts\mvn.ps1 verify
```

Expected: all tests green (new total above 172), JaCoCo 80% line gate met, Spotless clean, SpotBugs 0 high-priority findings, `BUILD SUCCESS`.

**Step 3: Write minimal implementation**

In `EnableBankingConfig`:

- Add imports `java.nio.charset.StandardCharsets` and `java.util.Base64`.
- Add:

```java
    /** Decodes the base64 env value into the PKCS#8 PEM text. */
    public String privateKeyPem() {
        try {
            return new String(Base64.getDecoder().decode(privateKeyB64), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            throw new Bank2SheetsException(
                    "ENABLE_BANKING_PRIVATE_KEY_B64 is not valid base64 (expected base64 PKCS#8 PEM)", e);
        }
    }
```

In `EnableBankingClient`:

- In `bearerToken()`, call `config.privateKeyPem()` instead of the private helper.
- Delete the private `privateKeyPem()` method and remove the now-unused `java.util.Base64` import if nothing else uses it.

In `GoogleSheetsClient`:

- Import `java.util.ArrayList` if needed.
- Extract the canonical-header check from `ensureHeader` into a private static helper used by both `ensureHeader` and `verifyReadOnly`:

```java
    /** Validates a present four-cell header against the canonical columns; throws the reset error on mismatch. */
    private static void requireCanonicalHeader(String sheet, JsonArray headerRow) {
        if (headerRow.size() != HEADER_VALUES.size()) {
            throw unexpectedHeader(sheet);
        }
        for (int i = 0; i < HEADER_VALUES.size(); i++) {
            if (!HEADER_VALUES.get(i).equals(stringAt(headerRow, i))) {
                throw unexpectedHeader(sheet);
            }
        }
    }
```

- Keep `ensureHeader` behavior identical: if `readFirstRow` returns null, append the canonical header with `RAW`; otherwise call `requireCanonicalHeader(sheet, headerRow)`.
- Add the public read-only method:

```java
    /**
     * Read-only preflight for {@code doctor}: obtains an access token, reads
     * spreadsheet metadata, and validates the canonical header of existing
     * month tabs and of the first-sheet template when present. Never creates
     * tabs or writes; missing headers are allowed because sync would write them.
     */
    public void verifyReadOnly() {
        String token = accessToken();
        ensureSheetTitles();
        List<String> toCheck = new ArrayList<>();
        if (isTemplateSheet()) {
            toCheck.add(firstSheetTitle);
        }
        sheetTitles.stream()
                .filter(title -> parseTabTitle(title) != null)
                .sorted()
                .forEach(toCheck::add);
        for (String sheet : toCheck) {
            JsonArray headerRow = readFirstRow(token, quoted(sheet) + HEADER_RANGE_SUFFIX);
            if (headerRow != null) {
                requireCanonicalHeader(sheet, headerRow);
            }
        }
    }
```

  Update the class Javadoc/summary to mention the read-only preflight and that `verifyReadOnly` uses only token/metadata/header GETs.

In `Main`:

- Add imports `bank2sheets.config.EnableBankingConfig` and `bank2sheets.http.Rs256Jwt`.
- Add `case "doctor" -> { return doctor(); }` to `dispatch`; add a `doctor` line to `USAGE` (e.g. `doctor    Validate configuration and Google Sheets access without calling the bank`) and mention it in the class Javadoc command list.
- Add:

```java
    /**
     * Read-only preflight: validates local Enable Banking config/signing key,
     * account/session presence, and Google Sheets auth/metadata/headers without
     * calling Enable Banking or writing to Sheets.
     */
    private int doctor() {
        AppConfig resolved = requireFetchConfig("doctor");
        if (resolved == null) {
            return 1;
        }
        try {
            EnableBankingConfig cfg = resolved.enableBankingConfig();
            Rs256Jwt.encode("{}", "{}", cfg.privateKeyPem());
            System.out.println("doctor: OK Enable Banking configuration and signing key");
            sheets.get().verifyReadOnly();
            System.out.println("doctor: OK Google Sheets access and headers");
            System.out.println("doctor: all checks passed");
            return 0;
        } catch (Bank2SheetsException | IllegalStateException e) {
            System.err.println("doctor: " + e.getMessage());
            return 1;
        }
    }
```

  Do not call `sources.apply(...)` or any Enable Banking endpoint in `doctor`.

In docs:

- `README.md`: add `doctor` to the Run/Subcommands list and a brief note in the setup/first-sync section that `doctor` validates local config and Google Sheets read access without spending a bank access; keep existing sync/troubleshooting behavior unchanged.
- `AGENTS.md`: include `doctor` in the on-demand command list and `run.ps1` usage.
- `docs/ai/architecture.md`: include `doctor` in the CLI/execution command lists and add an invariant bullet: `doctor` is a read-only preflight (local Enable Banking config/signing key + account/session presence + Google token/metadata/month+template headers); it never calls Enable Banking and never creates/writes Sheets tabs; missing headers are allowed, mismatched present headers fail with the existing reset error; no `--check-bank` flag in this version.

**Step 4: Run test to verify pass**

Run the focused and full commands from Step 2, then:

```powershell
git diff --check
git status --short
```

Expected: `BUILD SUCCESS`, all tests green, JaCoCo gate met, Spotless clean, SpotBugs 0 findings, clean diff check, and only the intended Task 2 files changed.

**Step 5: Commit**

Do not commit unless the user explicitly asks. If asked:

```powershell
git add src/main/java/bank2sheets/config/EnableBankingConfig.java `
        src/main/java/bank2sheets/openbanking/enablebanking/EnableBankingClient.java `
        src/main/java/bank2sheets/sheets/GoogleSheetsClient.java `
        src/main/java/bank2sheets/Main.java `
        src/test/java/bank2sheets/config/EnableBankingConfigTest.java `
        src/test/java/bank2sheets/sheets/GoogleSheetsClientTest.java `
        src/test/java/bank2sheets/MainCommandsTest.java `
        README.md AGENTS.md docs/ai/architecture.md
git commit -m "feat: add read-only doctor preflight command"
```

### Task 3: Print appended-row breakdown after sync summary

**Objective:** `sync` keeps its existing summary line and, when fresh rows are appended, prints a deterministic second line with row counts and category counts grouped by target month tab in ascending month order.

**Files:**
- Modify: `src/main/java/bank2sheets/sheets/GoogleSheetsClient.java`
- Modify: `src/main/java/bank2sheets/Main.java`
- Modify: `src/test/java/bank2sheets/MainCommandsTest.java`
- Modify: `README.md`
- Modify: `docs/ai/architecture.md`
- Validate: `MainCommandsTest`, full `verify`

**Step 1: Establish expected behaviour**

- The existing summary line remains unchanged:
  `sync: fetched <n> transaction(s), appended <n> new row(s), skipped <n> duplicate(s), protected <n> closed month tab(s)`
- When `appended > 0`, a second line is printed:
  `sync: appended by month: <Tab>: <n> row(s) (<Category> <count>, ...); <Tab2>: ...`
  - `<Tab>` uses `GoogleSheetsClient.tabTitle(YearMonth)` (Spanish month + year, e.g. `Septiembre 2026`).
  - Months are ascending by `YearMonth`; categories within a month are alphabetical; counts are over fresh rows actually appended only (not duplicates).
  - Payroll and normal rows that target the same month tab are combined into one month entry.
  - Example for the existing payroll-routing fixture: `sync: appended by month: Septiembre 2026: 2 row(s) (Puntual 1, Trabajo 1)`.
  - Example for the two-month fixture: `sync: appended by month: Julio 2026: 1 row(s) (Trabajo 1); Agosto 2026: 1 row(s) (Puntual 1)`.
- When `appended == 0`, no `appended by month` line is printed. No new bank/Sheets calls are made; write order and all data contracts are unchanged.

**Step 2: Add or update validation**

- In `MainCommandsTest`:
  - Extend `enableBankingSyncCreatesOneTabPerMonthAndRoutesRows` (two months, normal rows) to assert stdout contains `sync: appended by month: Julio 2026: 1 row(s) (Trabajo 1); Agosto 2026: 1 row(s) (Puntual 1)`.
  - Extend `enableBankingSyncRoutesPayrollToNextMonthAtRowTwo` (payroll + normal both into Septiembre) to assert stdout contains `sync: appended by month: Septiembre 2026: 2 row(s) (Puntual 1, Trabajo 1)`.
  - In `enableBankingSyncAppendsThenIsIdempotent`, assert the second run stdout does **not** contain `appended by month` (add `assertFalse` import if needed).
  - Keep all existing summary/request assertions unchanged.
- Run focused tests:

```powershell
.\scripts\mvn.ps1 test '-Dtest=MainCommandsTest'
```

Then run:

```powershell
.\scripts\mvn.ps1 verify
```

Expected: all tests green (test count may stay the same because these are added assertions; no new test methods required), JaCoCo 80% line gate met, Spotless clean, SpotBugs 0 findings, `BUILD SUCCESS`.

**Step 3: Write minimal implementation**

In `GoogleSheetsClient`:

- Make `tabTitle(YearMonth)` public static so `Main` can format tab titles; keep the existing implementation and Javadoc (add that it is used for summaries too).

In `Main`:

- Add a private record near the helpers:

```java
    private record MonthAppend(YearMonth month, List<SheetRow> rows) {}
```

- Change `appendNew` to return `List<MonthAppend>` and collect fresh rows:

```java
    private static List<MonthAppend> appendNew(
            GoogleSheetsClient sheetsClient, Map<YearMonth, List<SheetRow>> byMonth, boolean prepend) {
        List<MonthAppend> appended = new ArrayList<>();
        for (Map.Entry<YearMonth, List<SheetRow>> entry : byMonth.entrySet()) {
            YearMonth month = entry.getKey();
            Set<String> existing = sheetsClient.existingTransactionIds(month);
            List<SheetRow> fresh = new ArrayList<>();
            for (SheetRow row : entry.getValue()) {
                if (existing.add(row.transactionId())) {
                    fresh.add(row);
                }
            }
            if (!fresh.isEmpty()) {
                if (prepend) {
                    sheetsClient.prependRows(month, fresh);
                } else {
                    sheetsClient.appendRows(month, fresh);
                }
                appended.add(new MonthAppend(month, fresh));
            }
        }
        return appended;
    }
```

- In `sync()`, replace the single `int appended = appendNew(...) + appendNew(...)` with aggregation and print the breakdown after the existing summary line:

```java
            Map<YearMonth, List<SheetRow>> appendedByMonth = new TreeMap<>();
            for (MonthAppend append : appendNew(sheetsClient, payrollByMonth, true)) {
                appendedByMonth.computeIfAbsent(append.month(), m -> new ArrayList<>()).addAll(append.rows());
            }
            for (MonthAppend append : appendNew(sheetsClient, byMonth, false)) {
                appendedByMonth.computeIfAbsent(append.month(), m -> new ArrayList<>()).addAll(append.rows());
            }
            int appended = appendedByMonth.values().stream().mapToInt(List::size).sum();
            int protectedMonths = sheetsClient.protectCompletedMonths(currentMonth.get());
            System.out.println("sync: fetched " + fetched + " transaction(s), appended " + appended
                    + " new row(s), skipped " + (fetched - appended) + " duplicate(s), protected "
                    + protectedMonths + " closed month tab(s)");
            if (!appendedByMonth.isEmpty()) {
                System.out.println(appendedBreakdown(appendedByMonth));
            }
```

- Add the deterministic formatter:

```java
    /** Builds the per-month/category breakdown line for freshly appended rows. */
    private static String appendedBreakdown(Map<YearMonth, List<SheetRow>> appendedByMonth) {
        List<String> months = new ArrayList<>();
        for (Map.Entry<YearMonth, List<SheetRow>> entry : appendedByMonth.entrySet()) {
            Map<String, Integer> categories = new TreeMap<>();
            for (SheetRow row : entry.getValue()) {
                categories.merge(row.categoria(), 1, Integer::sum);
            }
            List<String> categoryParts = new ArrayList<>();
            for (Map.Entry<String, Integer> category : categories.entrySet()) {
                categoryParts.add(category.getKey() + " " + category.getValue());
            }
            months.add(GoogleSheetsClient.tabTitle(entry.getKey()) + ": " + entry.getValue().size()
                    + " row(s) (" + String.join(", ", categoryParts) + ")");
        }
        return "sync: appended by month: " + String.join("; ", months);
    }
```

- Keep `protectCompletedMonths` call order, the summary line wording, classification, grouping, and all writes unchanged.

In docs:

- `README.md` summary paragraph (~:272): mention the existing summary line plus the optional `sync: appended by month: ...` line with per-month/category counts, printed only when new rows are appended.
- `docs/ai/architecture.md`: add a short sync-reporting invariant near the sync/idempotency bullets noting the unchanged summary line and the optional per-month/category breakdown computed from fresh rows only, with no extra API calls.

**Step 4: Run test to verify pass**

Run the focused and full commands from Step 2, then:

```powershell
git diff --check
git status --short
```

Expected: `BUILD SUCCESS`, all tests green, JaCoCo gate met, Spotless clean, SpotBugs 0 findings, clean diff check, and only the intended Task 3 files changed.

**Step 5: Commit**

Do not commit unless the user explicitly asks. If asked:

```powershell
git add src/main/java/bank2sheets/sheets/GoogleSheetsClient.java `
        src/main/java/bank2sheets/Main.java `
        src/test/java/bank2sheets/MainCommandsTest.java `
        README.md docs/ai/architecture.md
git commit -m "feat: report appended rows by month and category"
```

### Task 4: Record the plan outcome in durable memory

**Objective:** Append one dated log section to `docs/ai/logs/2026-12.md` recording the three shipped slices, validation evidence, and intentionally deferred items without rewriting historical logs or ADR bodies.

**Files:**
- Modify: `docs/ai/logs/2026-12.md`
- Validate: `docs/ai/logs/2026-12.md`, `git diff --check`

**Step 1: Establish expected content**

Append a new section at the end of `docs/ai/logs/2026-12.md` with the actual final validation result from Task 3 (replace `<N>` with the real test count reported by `verify`):

```markdown
## 2026-12-16 - Payroll matching, doctor preflight, and sync summary

- Shipped (`plans/2026-12-16_232426-payroll-matching-doctor-sync-summary.md`): payroll concept matching is now case- and accent-insensitive via `TextNormalizer`; `doctor` validates local Enable Banking config/signing key, account/session presence, and Google service-account token/metadata/month+template headers without calling Enable Banking or writing Sheets; `sync` prints an additional `sync: appended by month: ...` breakdown (target month tab ascending, category counts alphabetical) when fresh rows are appended.
- Deferred intentionally: `sync --dry-run` (would still spend a bank access), Google Sheets retries, automatic per-year spreadsheet routing, and the audit's kept watch items. No new ADR was added; `ADR-0011` carries the dated payroll-matching amendment.
- Validation: `.\scripts\mvn.ps1 verify` -> BUILD SUCCESS, <N> tests, 0 failures/errors/skips, JaCoCo 80% line gate met, Spotless clean, SpotBugs 0 high-priority findings; `git diff --check` clean.
- Human validation pending: optional local `.\scripts\run.ps1 doctor` with the owner's real `.env` (after `.\scripts\mvn.ps1 package`) should print the three `doctor: OK`/`all checks passed` lines and spend no bank access.
- Commit: <hash or pending (delivery-owned)>.
```

**Step 2: Add or update validation**

Agent-owned checks:

```powershell
Select-String -Path docs\ai\logs\2026-12.md -Pattern 'Payroll matching, doctor preflight, and sync summary|appended by month|doctor: OK|<N> tests'
git diff --check
```

Expected: the new section appears exactly once and the diff has no whitespace errors; `<N>` is the actual `verify` test count (not the stale 172 baseline).

**Step 3: Write minimal implementation**

Append only the section above. Do not rewrite existing 2026-12 log entries and do not add an ADR (Task 1 already amended ADR-0011). Do not modify unrelated docs.

**Step 4: Run test to verify pass**

No code changed in this task. Re-run the Step 2 checks. If Task 3 did not already record a green full-gate run, run `.\scripts\mvn.ps1 verify` and record the actual result.

**Step 5: Commit**

Do not commit unless the user explicitly asks. If asked:

```powershell
git add docs/ai/logs/2026-12.md
git commit -m "docs: record payroll/doctor/sync plan outcome"
```

## Validation summary

After all tasks:

```powershell
.\scripts\mvn.ps1 verify
git diff --check
git status --short
```

Expected: all tests green (actual count > baseline 172), JaCoCo line coverage gate met, Spotless clean, SpotBugs 0 high-priority findings, `BUILD SUCCESS`; clean diff check; only the intended source, test, doc, and plan files changed.

## Validation ownership

| Validation | Owner | Command / procedure | Expected |
|---|---|---|---|
| Task 1 payroll matching tests | agent | `.\scripts\mvn.ps1 test '-Dtest=MainCommandsTest,CategoryClassifierTest,ConceptAliasesTest'` | green, new accent test passes |
| Task 2 doctor tests | agent | `.\scripts\mvn.ps1 test '-Dtest=EnableBankingConfigTest,GoogleSheetsClientTest,MainCommandsTest'` | green, read-only/no-write assertions pass |
| Task 3 sync breakdown tests | agent | `.\scripts\mvn.ps1 test '-Dtest=MainCommandsTest'` | green, breakdown lines exact; no extra line on 0 append |
| Full deterministic gate | agent | `.\scripts\mvn.ps1 verify` | all tests green, JaCoCo >= 80%, Spotless clean, SpotBugs 0 high-priority, `BUILD SUCCESS` |
| Whitespace / scope | agent | `git diff --check`, `git status --short` | clean; only intended files |
| Durable memory | agent | Task 4 `Select-String` checks | new log section present once, actual test count recorded |
| Real `doctor` smoke | human | After building: `.\scripts\run.ps1 doctor` with owner's `.env` | exit 0, three success lines, no bank allowance spent; optional |

## Blocking gates and risks

- `architect_review: true` — new CLI command and read-only Sheets verification surface plus payroll matching semantics; review before finalizing implementation to confirm no ADR/architecture conflict.
- No blocking functional decisions. Main risk is accidental behavior change in `GoogleSheetsClient.ensureHeader` when extracting `requireCanonicalHeader`; existing header tests plus the new `verifyReadOnly` tests pin both the existing write path and the read-only path.
- `doctor` must remain strictly read-only and must not call `sources.apply` or any Enable Banking endpoint; tests assert `http.requests.isEmpty()` and no Sheets write requests.
- Payroll accent matching changes only `isPayroll`/concept normalization; existing routing/display/dedupe/classification tests must stay green.
- Do not record a fixed test count until the final `verify` run reports it; the baseline is 172 tests before this plan.

## Deliberately out of scope

- `sync --dry-run` / preview (would still spend a bank access).
- Google Sheets retry/backoff logic for transient failures.
- Automatic per-year spreadsheet routing.
- Ponytail-audit intentionally kept items: duplicated TSV skip loop, test-fixture duplication, `recordCreatedSheetId` reply parsing, flat creditor/debtor fallback, one-call helpers, and the single-provider seam.
- Provider/Sheets write contract changes, new dependencies, new environment variables, or a new ADR (only the dated ADR-0011 amendment).

## Required gates

- `architect_review: true` — new `doctor` CLI/read-only Sheets preflight and payroll matching semantics.
- `memory_update: true` — Task 4 appends the dated `docs/ai/logs/2026-12.md` entry.
