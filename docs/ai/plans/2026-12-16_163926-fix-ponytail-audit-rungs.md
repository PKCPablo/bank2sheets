---
status: completed
created: 2026-12-16
task: 2/2
required_gates:
  architect_review: false
  memory_update: true
---

# Fix ponytail audit rungs - implementation plan

**Goal:** Apply every actionable finding from the 2026-12-16 ponytail audit (M1, L1, L2, L3) with no intended behavior change, keeping the 172-test baseline and the JaCoCo 80% line gate green.

**Architecture:** One behavior-neutral code batch across `categorize`, `Main`, `GoogleSheetsClient`, and `AppConfig`, followed by a durable memory log entry. A package-private `KeywordRules` helper removes the duplicated TSV loading/keyword compilation/matching added by `ConceptAliases`; the other three fixes are small local simplifications. No boundary, contract, configuration, dependency, or output change.

**Tech Stack:** Java 25, Maven 3.9.16, Gson 2.15.0, JUnit 6.1.3, JaCoCo 0.8.16, Spotless 3.12.0 (Palantir), SpotBugs 4.10.5.0.

**Scope classification:** `multi-task`

**Task budget rationale:** Task 1 is the complete behavior-neutral code cleanup and reverts as one unit. Task 2 records the audit outcome in `docs/ai/logs/2026-12.md` so future audits do not re-open fixed or intentionally kept items; splitting code from memory keeps the change reviewable and satisfies the `memory_update` gate.

## Discovery facts (verified 2026-12-16)

- Baseline: clean working tree at `b62d07d` (`feat: add display concept aliases and NÓMINA payroll label`); latest recorded validation in `docs/ai/logs/2026-12.md` is 172 tests green with `.\scripts\mvn.ps1 verify`.
- Actionable audit findings (no High-severity findings):
  - **M1 (Medium, rung 2):** `CategoryClassifier.java:37-54, 88-123` and `ConceptAliases.java:37-54, 80-118` duplicate classpath TSV loading, blank/comment skipping, keyword splitting/normalization, bounded whole-word regex compilation, and first-match scanning. `TextNormalizer` is already shared.
  - **L1 (Low):** `Main.java:203-205, 278, 291-297, 330-334, 383-386` splits the payroll/display policy: `fetch` uses `displayDescription(transaction, payrollConcept)`, `sync` rebuilds `payroll ? PAYROLL_DESCRIPTION : concepts.clean(...)` inline, and both normalize `payrollConcept` separately.
  - **L2 (Low, rung 6):** `GoogleSheetsClient.java:269-275` calls `updateValues` with identical arguments in both branches of `firstDataRowIsEmpty`; the branch only decides whether to insert rows.
  - **L3 (Low, trivial):** `AppConfig.java:52` has a no-op compact constructor `public AppConfig {}`.
- Intentionally out of scope (documented prior decisions, 2026-12-03 log and plans):
  - `recordCreatedSheetId` create-reply caching, flat `creditor_name`/`debtor_name` fallback, one-call helpers in `GoogleSheetsClient`, test-fixture duplication between `MainCommandsTest` and `SheetsTestSupport`, and the single-provider seam (`RuntimeState`/`AppConfig`/`AccountConfig`/`ProviderSources`).
  - Previously justified seams and choices: `HttpExchange`/`TransactionSource`/`Rs256Jwt`, Gson-only dependency, JDK HTTP/loopback server, JaCoCo/Spotless/SpotBugs/Enforcer gates, shaded JAR, Spanish month list, template duplication, header guard, protection pass, payroll routing, description normalization, canonical hash-suffix ids, and redirect validation.
  - `.opencode/**` tooling and docs prose beyond the single log entry.

## Tasks

### Task 1: Apply the four behavior-neutral audit fixes

**Objective:** Extract the shared TSV keyword-rule helper, consolidate the payroll display policy, collapse the duplicate `updateValues` branch, and remove the no-op `AppConfig` constructor with no behavior change.

**Files:**
- Create: `src/main/java/bank2sheets/categorize/KeywordRules.java`
- Modify: `src/main/java/bank2sheets/categorize/CategoryClassifier.java`
- Modify: `src/main/java/bank2sheets/categorize/ConceptAliases.java`
- Modify: `src/main/java/bank2sheets/Main.java`
- Modify: `src/main/java/bank2sheets/sheets/GoogleSheetsClient.java`
- Modify: `src/main/java/bank2sheets/config/AppConfig.java`
- Validate: existing `CategoryClassifierTest`, `ConceptAliasesTest`, `MainCommandsTest`, `GoogleSheetsClientTest`, `AppConfigTest`, then full `verify`

**Step 1: Establish expected behaviour**

- `categories.tsv` and `concepts.tsv` still load from the classpath as UTF-8; blank paths, missing resources, and read failures fail fast with the same clear messages.
- Rule-line parsing is unchanged: blank lines and lines whose leading text starts with `#` are skipped; malformed lines still fail with the 1-based line number, including wrong field count, blank label/category, invalid/missing sign, and missing keywords.
- Keyword matching is unchanged: pipe-separated keywords are accent/case-normalized, blanks ignored, compiled with the same bounded pattern `(?<![a-z0-9])` + `Pattern.quote(keyword)` + `(?![a-z0-9])`, and scanned in file order with first match winning.
- `CategoryClassifier` keeps its `+`/`-`/`*` sign filter and `Puntual` fallback; `ConceptAliases` keeps its transfer-prefix stripping and fallback to the (possibly stripped) description.
- `fetch` and `sync` still display `NÓMINA` for payroll-matching positive credits and otherwise show `ConceptAliases.clean(description)`; both still normalize the configured payroll concept with `strip().toLowerCase(Locale.ROOT)`.
- `prependRows` still probes `A2:D2`: when empty it writes directly at `A2:D` with no `insertDimension` and no `sheetIdOf` lookup; when occupied it resolves the sheet id, inserts `sorted.size()` rows at index 1, then updates `A2:D`; ledger append still happens only after the visible write succeeds.
- `AppConfig` retains the same canonical record constructor and convenience constructor behavior.

**Step 2: Add or update validation**

No new tests are needed: the existing suite pins every affected path (`CategoryClassifierTest`, `ConceptAliasesTest`, `MainCommandsTest`, `GoogleSheetsClientTest`, `AppConfigTest`). Run focused tests first:

```powershell
.\scripts\mvn.ps1 test '-Dtest=CategoryClassifierTest,ConceptAliasesTest,MainCommandsTest,GoogleSheetsClientTest,AppConfigTest'
```

Then run the full deterministic gate:

```powershell
.\scripts\mvn.ps1 verify
```

Expected: 172 tests, 0 failures/errors/skips; JaCoCo line coverage gate met; Spotless clean; SpotBugs 0 high-priority findings; `BUILD SUCCESS`. If the test count differs, stop and reconcile before recording it.

**Step 3: Write minimal implementation**

Create `KeywordRules.java` in package `bank2sheets.categorize`:

```java
package bank2sheets.categorize;

import bank2sheets.Bank2SheetsException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Shared helpers for the TSV keyword catalogs ({@code categories.tsv} and
 * {@code concepts.tsv}): classpath loading, bounded whole-word regex
 * compilation, and normalized first-match scanning.
 */
final class KeywordRules {

    private KeywordRules() {}

    /**
     * Loads all lines of a UTF-8 classpath resource; a blank path, missing
     * resource, or read failure fails fast with a clear message.
     */
    static List<String> resourceLines(String path, String label) {
        if (path == null || path.isBlank()) {
            throw new Bank2SheetsException(label + " resource path is blank");
        }
        InputStream stream = KeywordRules.class.getResourceAsStream(path);
        if (stream == null) {
            throw new Bank2SheetsException(label + " resource not found: " + path);
        }
        try (stream) {
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8)
                    .lines()
                    .toList();
        } catch (IOException e) {
            throw new Bank2SheetsException(
                    "Cannot read " + label.toLowerCase(Locale.ROOT) + " resource: " + path, e);
        }
    }

    /**
     * Splits a pipe-separated keyword field, normalizes each non-blank keyword,
     * and compiles bounded whole-word patterns; blank keywords are ignored and
     * an empty result fails fast.
     */
    static List<Pattern> compileKeywords(String keywordsField, String ruleLabel, int lineNumber) {
        List<Pattern> patterns = new ArrayList<>();
        for (String keyword : keywordsField.split("\\|")) {
            String normalized = TextNormalizer.normalize(keyword);
            if (!normalized.isEmpty()) {
                patterns.add(Pattern.compile(
                        "(?<![a-z0-9])" + Pattern.quote(normalized) + "(?![a-z0-9])"));
            }
        }
        if (patterns.isEmpty()) {
            throw new Bank2SheetsException(
                    "Malformed " + ruleLabel + " at line " + lineNumber + ": missing keywords");
        }
        return patterns;
    }

    /** True when any compiled keyword matches the already-normalized text. */
    static boolean anyMatch(List<Pattern> patterns, String normalized) {
        for (Pattern pattern : patterns) {
            if (pattern.matcher(normalized).find()) {
                return true;
            }
        }
        return false;
    }
}
```

In `CategoryClassifier`:

- Remove now-unused imports (`IOException`, `InputStream`, `StandardCharsets`, `ArrayList`).
- Replace the body of `fromResource(String path)` with:

```java
        return fromLines(KeywordRules.resourceLines(path, "Category rules"));
```

- In `parseRule`, replace the keyword list/compile block and return with:

```java
        return new Rule(
                category,
                sign.charAt(0),
                KeywordRules.compileKeywords(keywordsField, "category rule", lineNumber));
```

- Delete the private `compile(List<String>)` method.
- In `categorize`, replace the sign + nested keyword loop with:

```java
        for (Rule rule : rules) {
            if (rule.matchesSign(amount) && KeywordRules.anyMatch(rule.keywords(), description)) {
                return rule.category();
            }
        }
```

- Keep `Rule.matchesSign`, parser diagnostics, and `FALLBACK_CATEGORY` unchanged.

In `ConceptAliases`:

- Remove now-unused imports (`IOException`, `InputStream`, `StandardCharsets`, `ArrayList`).
- Replace the body of `fromResource(String path)` with:

```java
        return fromLines(KeywordRules.resourceLines(path, "Concept aliases"));
```

- In `parseRule`, replace the keyword compilation block and return with:

```java
        return new Rule(label, KeywordRules.compileKeywords(keywordsField, "concept alias", lineNumber));
```

- In `clean`, replace the nested keyword loop with:

```java
        for (Rule rule : rules) {
            if (KeywordRules.anyMatch(rule.keywords(), normalized)) {
                return rule.label();
            }
        }
```

- Keep `TRANSFER_PREFIX`, candidate fallback, and `null` handling unchanged.

In `Main`:

- Add one helper for concept normalization:

```java
    private static String normalizedPayrollConcept(AppConfig config) {
        return config.payrollConcept().strip().toLowerCase(Locale.ROOT);
    }
```

- In `fetch`, replace `resolved.payrollConcept().strip().toLowerCase(Locale.ROOT)` with `normalizedPayrollConcept(resolved)` and use the boolean-display helper:

```java
                System.out.println(toJson(transaction, displayDescription(transaction, isPayroll(transaction, payrollConcept))));
```

- In `sync`, replace the same normalization expression with `normalizedPayrollConcept(resolved)` and build the row description through `displayDescription`:

```java
                boolean payroll = isPayroll(transaction, payrollConcept);
                SheetRow row = new SheetRow(
                        transaction.madeOn(),
                        transaction.amount(),
                        displayDescription(transaction, payroll),
                        transaction.id(),
                        categoria);
```

- Change `displayDescription` to take the already-computed payroll flag:

```java
    private String displayDescription(Transaction transaction, boolean payroll) {
        return payroll ? PAYROLL_DESCRIPTION : concepts.clean(transaction.description());
    }
```

- Keep `isPayroll` and all routing/payroll logic unchanged.

In `GoogleSheetsClient.prependRows`, replace the duplicated `updateValues` branches with:

```java
        if (!firstDataRowIsEmpty(token, sheet)) {
            insertRows(token, sheetIdOf(sheet), sorted.size());
        }
        updateValues(token, quoted(sheet) + UPDATE_RANGE_SUFFIX, USER_ENTERED, valuesJson);
```

Keep the surrounding sort, `prepareWrite`, and `appendLedger` order unchanged. In `AppConfig`, delete the no-op `public AppConfig {}` line.

Do not change `categories.tsv`, `concepts.tsv`, tests, docs, or any endpoint/payload contract.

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
git add src/main/java/bank2sheets/categorize/KeywordRules.java `
        src/main/java/bank2sheets/categorize/CategoryClassifier.java `
        src/main/java/bank2sheets/categorize/ConceptAliases.java `
        src/main/java/bank2sheets/Main.java `
        src/main/java/bank2sheets/sheets/GoogleSheetsClient.java `
        src/main/java/bank2sheets/config/AppConfig.java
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
## 2026-12-16 - Ponytail audit rungs applied

- Shipped (`plans/2026-12-16_163926-fix-ponytail-audit-rungs.md`): applied the 2026-12-16 ponytail audit findings with no behavior change: shared `KeywordRules` for TSV loading, bounded keyword regex compilation, and first-match scanning across `CategoryClassifier` and `ConceptAliases`; shared the `Main` payroll/display policy; collapsed the duplicate `updateValues` branch in `GoogleSheetsClient.prependRows`; removed the no-op `AppConfig` compact constructor.
- Kept intentionally: all previously documented watch/justified items (`recordCreatedSheetId` create-reply cache, flat creditor/debtor fallback, one-call helpers, test-fixture duplication, and the single-provider seam). No new `ponytail:` markers are needed for the fixed items.
- Validation: `.\scripts\mvn.ps1 verify` -> BUILD SUCCESS, 172 tests, 0 failures/errors/skips, JaCoCo 80% line gate met, Spotless clean, SpotBugs 0 high-priority findings; `git diff --check` clean.
- Commit: <hash or pending (delivery-owned)>.
```

**Step 2: Add or update validation**

Agent-owned checks:

```powershell
Select-String -Path docs\ai\logs\2026-12.md -Pattern 'Ponytail audit rungs applied|KeywordRules|172 tests'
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
| Focused affected suites | agent | `.\scripts\mvn.ps1 test '-Dtest=CategoryClassifierTest,ConceptAliasesTest,MainCommandsTest,GoogleSheetsClientTest,AppConfigTest'` | green |
| Full quality gate | agent | `.\scripts\mvn.ps1 verify` | 172 tests, JaCoCo >= 80%, Spotless clean, SpotBugs 0 high-priority, `BUILD SUCCESS` |
| Whitespace / scope | agent | `git diff --check`, `git status --short` | clean; only intended files |
| Durable memory | agent | Task 2 `Select-String` checks | new log section present once |
| Real-spreadsheet sync | human | Not required | behavior-neutral; no sheet/provider contract change |

## Blocking gates and risks

- No blocking gate. This plan changes no sheet contract, provider contract, configuration semantics, dependency, or workflow behavior.
- Main risk is accidental behavior drift in rule parsing/matching or payroll display; the existing `CategoryClassifierTest`, `ConceptAliasesTest`, `MainCommandsTest`, and `GoogleSheetsClientTest` cover all affected paths, and a green `verify` run is the gate.
- Test count should remain 172. If it changes, stop and reconcile before recording the baseline; do not silently update the log.

## Deliberately out of scope

- All audit items explicitly kept by the 2026-12-03 audit and previous justifications: `recordCreatedSheetId` reply parsing, flat creditor/debtor fallback, one-call request helpers, test-fixture duplication, and the single-provider seam.
- All previously justified architecture/tooling items: `HttpExchange`/`TransactionSource`/`Rs256Jwt`, Gson-only dependency, JDK HTTP/loopback server, JaCoCo/Spotless/SpotBugs/Enforcer gates, shaded JAR, Spanish month list, template duplication, header guard, protection pass, payroll routing, description normalization, canonical hash-suffix ids, redirect validation.
- `.opencode/**`, `pom.xml`, workflows, scripts, and docs prose beyond the one log entry.

## Required gates

- `architect_review: false` — no architecture boundary or contract change.
- `memory_update: true` — Task 2 appends the dated `docs/ai/logs/2026-12.md` entry.
