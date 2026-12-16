---
status: completed
created: 2026-12-16
task: 2/2
required_gates:
  architect_review: false
  memory_update: true
---

# Fix ponytail audit rungs - implementation plan

**Goal:** Apply every actionable finding from the 2026-12-16 follow-up ponytail audit (L1, L2, L3) with no intended behavior change, keeping the 172-test baseline and the JaCoCo 80% line gate green.

**Architecture:** One behavior-neutral cleanup batch across `GoogleSheetsClient` (reuse the existing JSON-header helper; remove redundant `sheetCount` state) and `Main` (use the fetched list size instead of a manual counter), followed by a durable memory log entry. No boundary, contract, configuration, dependency, or output change.

**Tech Stack:** Java 25, Maven 3.9.16, Gson 2.15.0, JUnit 6.1.3, JaCoCo 0.8.16, Spotless 3.12.0 (Palantir), SpotBugs 4.10.5.0.

**Scope classification:** `multi-task`

**Task budget rationale:** Task 1 is the complete behavior-neutral code cleanup and reverts as one unit. Task 2 records the audit outcome in `docs/ai/logs/2026-12.md` so future audits do not reopen these items; splitting code from memory keeps the code commit reviewable and satisfies the `memory_update` gate.

## Discovery facts (verified 2026-12-16)

- Baseline: clean working tree at `eeb9af9`; the earlier 2026-12-16 audit fixes (`219b4da`) are already applied. Latest recorded validation in `docs/ai/logs/2026-12.md`: `.\scripts\mvn.ps1 verify` -> BUILD SUCCESS, 172 tests, 0 failures/errors/skips, JaCoCo 80% line gate met, Spotless clean, SpotBugs 0 high-priority findings.
- Actionable audit findings (no High or Medium findings):
  - **L1 (Low, rung 2):** `GoogleSheetsClient.java:786` builds `Map.of("Authorization", "Bearer " + token, "Content-Type", "application/json")` inline inside `appendValues`; `GoogleSheetsClient.java:161-163` already provides `jsonHeaders(token)` with exactly that map, used by every other JSON batch/update call.
  - **L2 (Low, rung 1/6):** `GoogleSheetsClient.java:146` tracks `static` sheet count in a mutable `private int sheetCount` field, assigned from the metadata load's local `count` (`:475`, equal to `sheetTitles.size()`), incremented after `sheetTitles.add(title)` (`:517`), and read only as `insertSheetIndex` (`:507`). `sheetTitles.size()` already holds the same value.
  - **L3 (Low, rung 6):** `Main.java:283` declares `int fetched = 0;` and increments it for every element of `accountTransactions` (`:287`); `accountTransactions.size()` is the same value used only in the summary print (`:320`).
- Intentionally out of scope (documented prior decisions and this audit's watch list):
  - The duplicated TSV comment/blank-line skip loop in `CategoryClassifier.fromLines` and `ConceptAliases.fromLines` (a generic parse helper would save ~8 lines but add a functional interface; revisit only if a third TSV catalog appears).
  - Test fixture/assertion duplication, `recordCreatedSheetId` create-reply parsing, flat `creditor_name`/`debtor_name` fallback, one-call helpers, and the single-provider seam (`RuntimeState`/`AppConfig`/`AccountConfig`/`ProviderSources`).
  - Previously justified items: `HttpExchange`/`TransactionSource`/`Rs256Jwt`, Gson-only dependency, JDK HTTP/loopback server, JaCoCo/Spotless/SpotBugs/Enforcer gates, shaded JAR, Spanish month list, template duplication, header guard, protection pass, payroll routing, description normalization, canonical hash-suffix ids, and redirect validation.
  - `.opencode/**` tooling and docs prose beyond the single log entry.

## Tasks

### Task 1: Apply the three behavior-neutral audit fixes

**Objective:** Reuse `jsonHeaders(token)` in `appendValues`, remove redundant `sheetCount` state in `GoogleSheetsClient`, and replace the manual `fetched` counter in `Main.sync` with the fetched list size.

**Files:**
- Modify: `src/main/java/bank2sheets/sheets/GoogleSheetsClient.java`
- Modify: `src/main/java/bank2sheets/Main.java`
- Validate: existing `GoogleSheetsClientTest`, `MainCommandsTest`, then full `verify`

**Step 1: Establish expected behaviour**

- `appendValues` still sends a POST to the append URL with `Authorization: Bearer <token>` and `Content-Type: application/json`; only the map construction changes.
- Tab creation is unchanged: the lazy metadata read still populates `sheetTitles`, `sheetIds`, `firstSheetId`, `firstSheetTitle`, and the first-sheet detection; a missing month tab still duplicates the first sheet at `insertSheetIndex` equal to the current sheet count (so it lands at the end and the template stays first), and `sheetTitles.add(title)` still prevents re-creation in the same run.
- `sync` still reports `fetched <n> transaction(s)`, `appended <n> new row(s)`, `skipped <n> duplicate(s)`, and `protected <n> closed month tab(s)` with the same values; `fetched` equals the provider list size including duplicates.
- No endpoint, payload, header, error message, or test expectation changes. The suite stays at 172 tests.

**Step 2: Add or update validation**

No new tests are needed: existing `GoogleSheetsClientTest` and `MainCommandsTest` pin header maps, sheet creation/insertion index, and sync summary/duplicate accounting. Run the focused tests first:

```powershell
.\scripts\mvn.ps1 test '-Dtest=GoogleSheetsClientTest,MainCommandsTest'
```

Then run the full deterministic gate:

```powershell
.\scripts\mvn.ps1 verify
```

Expected: 172 tests, 0 failures/errors/skips; JaCoCo line coverage gate met; Spotless clean; SpotBugs 0 high-priority findings; `BUILD SUCCESS`. If the test count differs, stop and reconcile before recording it.

**Step 3: Write minimal implementation**

In `GoogleSheetsClient`:

- In `appendValues`, replace the inline header map with the existing helper:

```java
    private void appendValues(String token, String range, String valueInputOption, String body) {
        Response response = http.exchange(
                "POST",
                appendUrl(range, valueInputOption),
                jsonHeaders(token),
                body);
        requireOk(response, "append");
    }
```

- Delete the `sheetCount` field and its Javadoc:

```java
    /** Current number of sheets; used as the explicit end-insertion index for new tabs. */
    private int sheetCount;
```

- In `ensureSheetTitles()`, delete the `sheetCount = count;` assignment. Keep the local `count` and `count++` because they still drive the first-sheet detection (`count == 0`).
- In `createSheet()`, replace `sheetCount` with `sheetTitles.size()` and delete `sheetCount++;`:

```java
            duplicateSheet.addProperty("insertSheetIndex", sheetTitles.size());
```

and leave:

```java
        sheetTitles.add(title);
```

`ensureSheet` and `ensureHelperSheet` both call `ensureSheetTitles()` before `createSheet`, so `sheetTitles` is non-null on the duplicate-sheet path.

In `Main.sync()`:

- Replace the manual counter with the fetched list size:

```java
            List<Transaction> accountTransactions = source.fetchTransactions(account.providerAccountId());
            int fetched = accountTransactions.size();
            // The provider lists newest first; reverse so same-date rows read chronologically.
            for (Transaction transaction : accountTransactions.reversed()) {
                if (!seen.add(transaction.id())) {
                    continue;
                }
```

- Delete `int fetched = 0;` and the `fetched++;` statement inside the loop. Keep the rest of `sync()` and the summary print unchanged.

Do not change tests, `categories.tsv`, `concepts.tsv`, docs, or any endpoint/payload contract.

**Step 4: Run test to verify pass**

Run the focused tests and full gate from Step 2, then:

```powershell
.\scripts\mvn.ps1 verify
git diff --check
git status --short
```

Expected: `BUILD SUCCESS`, 172 tests with 0 failures/errors/skips, JaCoCo 80% line gate met, Spotless clean, SpotBugs 0 high-priority findings, clean diff check, and only the intended source files changed (plus this plan file). If Spotless reports formatting, run `.\scripts\mvn.ps1 spotless:apply` and re-run `verify`.

**Step 5: Commit**

Do not commit unless the user explicitly asks. If asked:

```powershell
git add src/main/java/bank2sheets/sheets/GoogleSheetsClient.java `
        src/main/java/bank2sheets/Main.java
git commit -m "refactor: apply ponytail audit rungs"
```

### Task 2: Record the audit outcome in durable memory

**Objective:** Append one dated log entry that records the fixed audit findings, the validation evidence, and the intentionally kept items without rewriting historical logs or ADR bodies.

**Files:**
- Modify: `docs/ai/logs/2026-12.md`
- Validate: `docs/ai/logs/2026-12.md`, `git diff --check`

**Step 1: Establish expected content**

Append a new section at the end of `docs/ai/logs/2026-12.md`:

```markdown
## 2026-12-16 - Follow-up ponytail audit rungs applied

- Shipped (`plans/2026-12-16_224314-fix-ponytail-audit-rungs.md`): applied the three low-severity findings from the 2026-12-16 follow-up ponytail audit with no behavior change: `GoogleSheetsClient.appendValues` reuses `jsonHeaders(token)`; removed the redundant `sheetCount` field in favor of `sheetTitles.size()` for `insertSheetIndex`; `Main.sync` uses `accountTransactions.size()` instead of a manual `fetched` counter.
- Kept intentionally: the duplicated TSV comment/blank-line skip loop (revisit only if a third TSV catalog appears), test-fixture duplication, `recordCreatedSheetId` create-reply parsing, flat creditor/debtor fallback, one-call helpers, and the single-provider seam. No new `ponytail:` markers are needed for the fixed items.
- Validation: `.\scripts\mvn.ps1 verify` -> BUILD SUCCESS, 172 tests, 0 failures/errors/skips, JaCoCo 80% line gate met, Spotless clean, SpotBugs 0 high-priority findings; `git diff --check` clean.
- Commit: <hash or pending (delivery-owned)>.
```

**Step 2: Add or update validation**

Agent-owned checks:

```powershell
Select-String -Path docs\ai\logs\2026-12.md -Pattern 'Follow-up ponytail audit rungs applied|jsonHeaders|sheetTitles\.size|172 tests'
git diff --check
```

Expected: the new section is present exactly once, and the diff has no whitespace errors.

**Step 3: Write minimal implementation**

Append only the section above. Do not rewrite existing 2026-12 log entries and do not add an ADR: no durable architecture decision changes.

**Step 4: Run test to verify pass**

No code changed in this task. Re-run the Step 2 checks. If Task 1 did not already record a green full-gate run, run `.\scripts\mvn.ps1 verify` and record the actual result.

**Step 5: Commit**

Do not commit unless the user explicitly asks. If asked:

```powershell
git add docs/ai/logs/2026-12.md
git commit -m "docs: record ponytail audit rung fixes"
```

## Validation summary

After both tasks:

```powershell
.\scripts\mvn.ps1 verify
git diff --check
git status --short
```

Expected: 172 tests, 0 failures/errors/skips, JaCoCo line coverage gate met, Spotless clean, SpotBugs 0 high-priority findings, `BUILD SUCCESS`; clean diff check; only the intended source, log, and plan files changed.

## Validation ownership

| Validation | Owner | Command / procedure | Expected |
|---|---|---|---|
| Focused affected suites | agent | `.\scripts\mvn.ps1 test '-Dtest=GoogleSheetsClientTest,MainCommandsTest'` | green |
| Full quality gate | agent | `.\scripts\mvn.ps1 verify` | 172 tests, JaCoCo >= 80%, Spotless clean, SpotBugs 0 high-priority, `BUILD SUCCESS` |
| Whitespace / scope | agent | `git diff --check`, `git status --short` | clean; only intended files |
| Durable memory | agent | Task 2 `Select-String` checks | new log section present once |
| Real-spreadsheet sync | human | Not required | behavior-neutral; no sheet/provider contract change |

## Blocking gates and risks

- No blocking gate. This plan changes no sheet contract, provider contract, configuration semantics, dependency, or workflow behavior.
- Main risk is accidental behavior drift in header construction, sheet insertion index, or sync duplicate counts; existing `GoogleSheetsClientTest` and `MainCommandsTest` cover all affected paths, and a green `verify` run is the gate.
- Test count should remain 172. If it changes, stop and reconcile before recording the baseline; do not silently update the log.

## Deliberately out of scope

- The duplicated TSV skip loop in `CategoryClassifier`/`ConceptAliases` (watch item; a helper would add indirection for ~8 lines), test-fixture/assertion duplication, `recordCreatedSheetId` reply parsing, flat creditor/debtor fallback, one-call helpers, and the single-provider seam (`RuntimeState`/`AppConfig`/`AccountConfig`/`ProviderSources`).
- All previously justified architecture/tooling items: `HttpExchange`/`TransactionSource`/`Rs256Jwt`, Gson-only dependency, JDK HTTP/loopback server, JaCoCo/Spotless/SpotBugs/Enforcer gates, shaded JAR, Spanish month list, template duplication, header guard, protection pass, payroll routing, description normalization, canonical hash-suffix ids, redirect validation.
- `.opencode/**`, `pom.xml`, workflows, scripts, and docs prose beyond the one log entry.

## Required gates

- `architect_review: false` — no architecture boundary or contract change.
- `memory_update: true` — Task 2 appends the dated `docs/ai/logs/2026-12.md` entry.
