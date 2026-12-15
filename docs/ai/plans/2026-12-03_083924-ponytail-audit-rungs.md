---
status: completed
created: 2026-12-03
task: 2/2
required_gates:
  architect_review: false
  memory_update: true
---

# Fix all ponytail audit rungs - implementation plan

**Goal:** Apply every actionable finding from the 2026-12-03 whole-repository ponytail audit with no intended behavior change, keeping the 150-test baseline and the JaCoCo 80% line gate green.

**Architecture:** Four behavior-neutral micro-refactors in production (`GoogleSheetsClient`, `SheetRow`, `CategoryClassifier`, `EnableBankingClient`) plus one dead-code cleanup in `MainCommandsTest`. No boundary, contract, configuration, dependency, or output change. The intentionally deferred "watch" items and all previously justified items remain untouched.

**Tech Stack:** Java 25, Maven 3.9.16, Gson 2.15.0, JUnit 6.1.3, JaCoCo 0.8.16.

**Scope classification:** `multi-task`

**Task budget rationale:** Task 1 is the complete behavior-neutral code batch and reverts as one unit. Task 2 records the durable audit outcome in `docs/ai/logs/2026-12.md` so future work does not re-open the same findings. Splitting code from memory keeps the code commit reviewable and satisfies the `memory_update` gate.

## Discovery facts (verified 2026-12-03)

- Baseline: clean working tree at `c04b4fe`; `.\scripts\mvn.ps1 test` -> 150 tests, 0 failures/errors/skips, JaCoCo line coverage 92.36%, `BUILD SUCCESS`.
- Only six actionable findings remain (all low risk, behavior-neutral):
  - `GoogleSheetsClient.java:173-188` (`appendRows`) and `:209-226` (`prependRows`) duplicate the ensure-sheet / ledger / token / header / sort sequence.
  - `GoogleSheetsClient.java:429-437` (`singleRequest`) and `:476-480` (`protectCompletedMonths`) duplicate the `{"<name>":<payload>}` request-wrapper construction.
  - `SheetRow.java:35-40` uses `DateTimeFormatter.ISO_LOCAL_DATE` + `fecha.format(...)`; `LocalDate.toString()` already emits the same ISO `yyyy-MM-dd` text.
  - `CategoryClassifier.java:31,65` uses `Pattern.compile("\\s*(#.*)?")` + `.matches()` for a blank/comment check that the stdlib expresses directly.
  - `EnableBankingClient.java:194-201` has two identical reference-id branches (`entry_reference`, then `transaction_id`).
  - `MainCommandsTest.java:25,596-599` has an unused `java.util.function.Supplier` import and an unused `appendBody` local.
- Intentionally out of scope: `recordCreatedSheetId` reply parsing, the undocumented flat `creditor_name`/`debtor_name` fallback, one-call helpers, test-fixture duplication, and the single-provider seam (`RuntimeState`/`AppConfig`/`AccountConfig`). These were classified as watch or justified in the audit; none is a rung violation that should be changed without a concrete pain point.

## Tasks

### Task 1: Apply the six actionable audit fixes

**Objective:** Remove the duplicated write orchestration and request-wrapper construction, use stdlib equivalents for the date and comment checks, collapse the two reference-id branches, and delete the dead test import/local with no behavior change.

**Files:**
- Modify: `src/main/java/bank2sheets/sheets/GoogleSheetsClient.java`
- Modify: `src/main/java/bank2sheets/sheets/SheetRow.java`
- Modify: `src/main/java/bank2sheets/categorize/CategoryClassifier.java`
- Modify: `src/main/java/bank2sheets/openbanking/enablebanking/EnableBankingClient.java`
- Modify: `src/test/java/bank2sheets/MainCommandsTest.java`
- Validate: focused tests plus the full suite

**Step 1: Establish expected behaviour**

- `appendRows` and `prependRows` still: ensure the month tab, load the ledger, acquire one cached token, validate/backfill the header, sort only the incoming rows by `Fecha` ascending (stable), write the visible rows first, and append the `_sync` pairs only after the visible write succeeds.
- `protectCompletedMonths` still sends the same `addProtectedRange` batch body and returns the number of protections added.
- `SheetRow.values()` still writes `Fecha` as ISO `yyyy-MM-dd`; `USER_ENTERED` still parses it into a date cell.
- Category rules still skip blank lines, full-line `#` comments, and lines with leading whitespace before `#`; malformed rules still fail with the same 1-based line number.
- Transaction ids are unchanged: `entry_reference` wins, then `transaction_id`, each with the 16-hex canonical suffix; no reference falls back to `eb:sha256:<full hash>`.
- No test assertion, request stub, or expected value changes; the suite stays at 150 tests.

**Step 2: Add or update validation**

No new tests: the existing suite pins every affected path (`GoogleSheetsClientTest`, `MainCommandsTest`, `EnableBankingClientTest`, `CategoryClassifierTest`). Run the focused tests first:

```powershell
.\scripts\mvn.ps1 test '-Dtest=GoogleSheetsClientTest,MainCommandsTest,EnableBankingClientTest,CategoryClassifierTest'
```

Then the full suite:

```powershell
.\scripts\mvn.ps1 test
```

Expected: 150 tests, 0 failures/errors/skips, JaCoCo line coverage >= 80%, `BUILD SUCCESS`.

**Step 3: Write minimal implementation**

In `SheetRow`:

- Remove the `java.time.format.DateTimeFormatter` import and the `FECHA_FORMAT` constant.
- In `values()`, replace `fecha.format(FECHA_FORMAT)` with `fecha.toString()`; keep the Javadoc statement that the cell is ISO `yyyy-MM-dd`.

In `CategoryClassifier`:

- Remove the `COMMENT_OR_BLANK` constant.
- In `fromLines`, replace:

```java
if (COMMENT_OR_BLANK.matcher(line).matches()) {
```

with:

```java
if (line.isBlank() || line.stripLeading().startsWith("#")) {
```

- Keep `DIACRITICS` and its `Pattern` import.

In `EnableBankingClient.transactionId`:

- Replace the two duplicate branches with one reference choice:

```java
    private static String transactionId(JsonObject t) {
        String canonical = canonicalFields(t);
        String reference = JsonSupport.stringOrEmpty(t, "entry_reference");
        if (reference.isBlank()) {
            reference = JsonSupport.stringOrEmpty(t, "transaction_id");
        }
        return reference.isBlank()
                ? "eb:sha256:" + sha256Hex(canonical)
                : "eb:" + reference + ":" + shortHash(canonical);
    }
```

- Leave the existing Javadoc intact; it already documents the entry-reference -> transaction-id -> hash order.

In `GoogleSheetsClient`:

- Add one prepare helper and one sort helper:

```java
    /**
     * Ensures the month tab, the hidden ledger, and the canonical header exist,
     * and returns the access token for the visible write. Shared by
     * {@link #appendRows} and {@link #prependRows} so the header guard and the
     * ledger-after-visible-write order cannot drift.
     */
    private String prepareWrite(String sheet) {
        ensureSheet(sheet);
        ledger();
        String token = accessToken();
        ensureHeader(token, sheet);
        return token;
    }

    /** Rows sorted by {@code Fecha} ascending (stable; same-date rows keep input order). */
    private static List<SheetRow> sortedByFecha(List<SheetRow> rows) {
        return rows.stream().sorted(Comparator.comparing(SheetRow::fecha)).toList();
    }
```

- In `appendRows`, replace the five setup lines and the sort with:

```java
        String sheet = tabTitle(month);
        String token = prepareWrite(sheet);
        List<SheetRow> sorted = sortedByFecha(rows);
```

- In `prependRows`, do the same and keep `int sheetId = sheetIdOf(sheet);` after `prepareWrite` (the current order is header guard then id lookup; keep it):

```java
        String sheet = tabTitle(month);
        String token = prepareWrite(sheet);
        int sheetId = sheetIdOf(sheet);
        List<SheetRow> sorted = sortedByFecha(rows);
```

- Add the shared request-wrapper helper and use it in `singleRequest`:

```java
    /** Wraps one batchUpdate request payload: {@code {"<name>":<payload>}}. */
    private static JsonObject request(String name, JsonObject payload) {
        JsonObject wrapper = new JsonObject();
        wrapper.add(name, payload);
        return wrapper;
    }

    /** Builds a one-request batchUpdate body from {@link #request}. */
    private static JsonObject singleRequest(String name, JsonObject payload) {
        JsonArray requests = new JsonArray();
        requests.add(request(name, payload));
        JsonObject body = new JsonObject();
        body.add("requests", requests);
        return body;
    }
```

- In `protectCompletedMonths`, replace the manual wrapper block with:

```java
                requests.add(request("addProtectedRange", addProtectedRange));
```

- Do not change endpoint URLs, ranges, header values, ledger ordering, error messages, or the protection payload.

In `MainCommandsTest`:

- Delete `import java.util.function.Supplier;`.
- In `enableBankingSyncSkipsAppendForAllDuplicateMonth`, delete the unused `String appendBody = ...` statement; keep the `ledgerBody` / `transactionId` capture and all assertions.

**Step 4: Run test to verify pass**

Run the focused and full commands from Step 2, then:

```powershell
git diff --check
```

Expected: full suite green at 150 tests, JaCoCo gate met, no whitespace errors, only the five intended files changed.

**Step 5: Commit**

Do not commit unless the user explicitly asks. If asked:

```powershell
git add src/main/java/bank2sheets/sheets/GoogleSheetsClient.java `
        src/main/java/bank2sheets/sheets/SheetRow.java `
        src/main/java/bank2sheets/categorize/CategoryClassifier.java `
        src/main/java/bank2sheets/openbanking/enablebanking/EnableBankingClient.java `
        src/test/java/bank2sheets/MainCommandsTest.java
git commit -m "refactor: apply ponytail audit rungs"
```

### Task 2: Record the audit outcome in durable memory

**Objective:** Append one dated log entry that lists the applied fixes, the intentionally deferred watch items, and the validation evidence, without rewriting historical logs or ADR bodies.

**Files:**
- Modify: `docs/ai/logs/2026-12.md`
- Validate: `docs/ai/logs/2026-12.md`, `git diff --check`

**Step 1: Establish expected content**

Append a new section at the end of `docs/ai/logs/2026-12.md`:

```markdown
## 2026-12-03 - Ponytail audit rungs applied

- Shipped (`plans/2026-12-03_083924-ponytail-audit-rungs.md`): applied the six actionable findings from the 2026-12-03 whole-repository audit with no behavior change: shared `GoogleSheetsClient` write preparation and batch-request wrapper, `SheetRow` ISO date via `LocalDate.toString()`, `CategoryClassifier` blank/comment check via stdlib, collapsed `EnableBankingClient.transactionId` reference branches, and removed the dead test import/local.
- Kept intentionally: the `recordCreatedSheetId` create-reply cache, the undocumented flat creditor/debtor fallback, one-call helpers, test-fixture duplication, and the single-provider seam (`RuntimeState`/`AppConfig`/`AccountConfig`); all previously justified items remain untouched.
- Validation: `.\scripts\mvn.ps1 test` -> 150 tests, 0 failures/errors/skips, JaCoCo line coverage 92.36%, gate met, `BUILD SUCCESS`; `git diff --check` clean.
- Commit: pending (delivery-owned).
```

**Step 2: Add or update validation**

Agent-owned checks:

```powershell
Select-String -Path docs\ai\logs\2026-12.md -Pattern 'Ponytail audit rungs applied|recordCreatedSheetId|150 tests'
git diff --check
```

Expected: the new section is present exactly once and the diff has no whitespace errors.

**Step 3: Write minimal implementation**

Append only the section above. Do not rewrite the existing 2026-12-02 entries and do not add a new ADR: no durable architecture decision changes.

**Step 4: Run test to verify pass**

No code changed in this task. Re-run the checks above. If Task 1 has not already recorded a green full-suite run, run `.\scripts\mvn.ps1 test` and record the result.

**Step 5: Commit**

Do not commit unless the user explicitly asks. If asked:

```powershell
git add docs/ai/logs/2026-12.md
git commit -m "docs: record ponytail audit rung fixes"
```

## Validation summary

After both tasks:

```powershell
.\scripts\mvn.ps1 test
git diff --check
git status --short
```

Expected: 150 tests, 0 failures/errors/skips, JaCoCo line coverage >= 80%, `BUILD SUCCESS`; clean diff check; only the intended source/test/log files changed.

## Validation ownership

| Validation | Owner | Command / procedure | Expected |
|---|---|---|---|
| Focused affected suites | agent | `.\scripts\mvn.ps1 test '-Dtest=GoogleSheetsClientTest,MainCommandsTest,EnableBankingClientTest,CategoryClassifierTest'` | green |
| Full suite + coverage gate | agent | `.\scripts\mvn.ps1 test` | 150 tests, JaCoCo >= 80%, `BUILD SUCCESS` |
| Whitespace / scope | agent | `git diff --check`, `git status --short` | clean; only intended files |
| Durable memory | agent | Task 2 checks | new log section present, no historical rewrite |
| Real-spreadsheet sync | human | Not required for this plan | behavior-neutral; no contract change |

## Blocking gates and risks

- No blocking gate. This plan changes no sheet contract, provider contract, configuration, dependency, or workflow behavior.
- The only realistic risk is an accidental behavior change in the two Google Sheets writer paths; the focused tests pin header backfill, ledger-after-visible-write, ordering, insert/update payloads, and protection batching, so a green run is the gate.
- Test count should remain 150. If it changes, stop and reconcile before recording the baseline; do not silently update the log.

## Deliberately out of scope

- All audit "watch" items: `recordCreatedSheetId` reply parsing, flat creditor/debtor fallback, one-call wrappers, test fixture duplication, and the single-provider seam.
- All audit "justified" items: `HttpExchange`/`TransactionSource`/`Rs256Jwt` seams, Gson-only, JDK HTTP/loopback server, JaCoCo gate, shade fat JAR, Spanish month list, template duplication, header guard, protection, payroll routing, description normalization, canonical id hash suffix, and redirect validation.
- `.opencode` agent tooling and `docs/` prose beyond the one log entry.
- No new `ponytail:` markers are needed for the fixed items; the watch items remain documented in this plan and the 2026-12 log.

## Required gates

- `architect_review: false` — no architecture boundary or contract change.
- `memory_update: true` — Task 2 appends the dated `docs/ai/logs/2026-12.md` entry.
