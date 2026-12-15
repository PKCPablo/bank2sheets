---
status: completed
created: 2026-12-15
task: 2/2
required_gates:
  architect_review: false
  memory_update: true
---

# Rename category fallback `Otros` to `Puntual` Implementation plan

**Goal:** Every newly synced transaction that matches no rule in `categories.tsv` is classified as `Puntual` (the single catch-all / *cajón desastre*); `Otros` is no longer emitted, while existing spreadsheet rows and all classifier mechanics stay unchanged.

**Architecture:** No structural change. `CategoryClassifier` keeps its deterministic first-match, sign-aware, whole-word/accent-insensitive matching over the tracked `src/main/resources/categories.tsv`; only the fallback constant (`FALLBACK_CATEGORY`) and the catalog comment/rule change. `Puntual` already exists as a catalog label, so it becomes the fallback instead of a separate explicit rule; `Main.sync`, the four-column layout, `_sync` dedupe, payroll routing, and the header guard are untouched. Tests asserting the old fallback label are updated, and the decision is recorded as a dated ADR-0012 amendment plus current-state docs/memory.

**Tech Stack:** Java 25, JUnit 6, Maven + JaCoCo (80% line gate), UTF-8 tab-separated classpath resource.

**Scope classification:** `multi-task`

**Task budget rationale:** two reviewable deliverables: (1) the classifier + catalog + test slice that stays green on its own, and (2) the ADR/docs/memory slice plus the full validation gate and human next-sync check.

## Decisions locked (from intent, 2026-12-15)

- **Fallback label:** `CategoryClassifier.FALLBACK_CATEGORY` is `Puntual`; unmatched transactions get `Puntual`. `Otros` is no longer emitted for new rows.
- **Single catch-all label:** `Puntual` already exists in the closed catalog (13 labels total). The explicit `Puntual - puntual|imprevisto|extraordinario` rule is removed from `categories.tsv` because the fallback now yields the same label for every input; its keywords still resolve to `Puntual` via the fallback. The closed emitted set is the 13 labels `Trabajo, Alquiler, Suministros, Internet, Comida, ComFuera, Actividades, Gym, Transporte, Peluquero, Seguro, Puntual, Ahorro` (12 dedicated rules + `Puntual` as fallback).
- **No backfill:** existing rows keep their old labels (including historical `Otros`); no spreadsheet reset, header-guard change, or row migration.
- **Mechanics unchanged:** no new env var, no new dependency, no MCC/bank codes, no per-account rules, no layout/dedupe/payroll change.

## Preconditions / working tree state

Working tree is clean at planning time (`git status --short` empty; `HEAD` = `b629f05`). Stage only the files named per task.

## Tasks

### Task 1: Make `Puntual` the classifier fallback and align the catalog and classifier tests

**Objective:** Unmatched transactions classify as `Puntual`, the bundled catalog documents `Puntual` as the fallback with no redundant rule, and the classifier/CLI tests assert the closed 13-label set with no `Otros`.

**Files:**
- Modify: `src/main/java/bank2sheets/categorize/CategoryClassifier.java:28`
- Modify: `src/main/java/bank2sheets/sheets/SheetRow.java:22` (Javadoc only)
- Modify: `src/main/resources/categories.tsv`
- Modify: `src/test/java/bank2sheets/categorize/CategoryClassifierTest.java`
- Validate: `src/test/java/bank2sheets/categorize/CategoryClassifierTest.java`, `src/test/java/bank2sheets/MainCommandsTest.java`

**Step 1: Establish expected behaviour**

- `FALLBACK_CATEGORY` is `"Puntual"`; a transaction matching no rule returns `Puntual` (including the wrong-sign case `NOMINA` with `-1500`, which matches no credit-only rule).
- `GASTO EXTRAORDINARIO / -50` still yields `Puntual` (now via the fallback after removing the explicit rule).
- The closed emitted set is exactly `Trabajo, Alquiler, Suministros, Internet, Comida, ComFuera, Actividades, Gym, Transporte, Peluquero, Seguro, Puntual, Ahorro`; `Otros` is gone from `categories.tsv` and from the allowed set.
- `GoogleSheetsClientTest` uses `"Otros"` only as an arbitrary literal cell fixture for apostrophe escaping (it does not depend on the classifier); leave it untouched to keep the diff minimal.
- `MainCommandsTest` has no `Otros` assertions (`Gym`, `Trabajo`, `ComFuera` only); it must stay green unchanged.

**Step 2: Add or update validation**

Update `CategoryClassifierTest`:
- `signGuardRejectsNegativeCreditRule`: expected `"Otros"` → `"Puntual"`.
- `wholeWordMatchingAvoidsSubstrings`: `MERCADONAZA` expected `"Otros"` → `"Puntual"`.
- Rename `unmatchedDescriptionFallsBackToOtros` → `unmatchedDescriptionFallsBackToPuntual`; expected `"Puntual"`.
- `defaultResourceLoadsAndCategorizes`:
  - `allowed` list: drop `"Otros"` (keep the 13 labels including `Puntual`).
  - `expected`: the last three cases (`PAGO HACIENDA`, `COMPRA AMAZON`, `ALGO DESCONOCIDO`) become `"Puntual"`; `GASTO EXTRAORDINARIO` stays `"Puntual"`.
  - Comment: representative cases cover all 13 values (the closed label set with `Puntual` as fallback).

Run the targeted tests first and confirm the expected failures on the old constant:
`.\scripts\mvn.ps1 test '-Dtest=CategoryClassifierTest'`
Expected: failures only on the updated `Otros` → `Puntual` assertions.

**Step 3: Write minimal implementation**

- `CategoryClassifier.java`: change `public static final String FALLBACK_CATEGORY = "Otros";` to `"Puntual"`. No other logic changes.
- `SheetRow.java`: update the Javadoc mention `{@code Otros} fallback` → `{@code Puntual} fallback`.
- `src/main/resources/categories.tsv`:
  - Header comment becomes e.g. `# Actividades, Gym, Transporte, Peluquero, Seguro, Ahorro (Puntual = fallback)` and lists the 12 non-fallback labels (`Trabajo, Alquiler, Suministros, Internet, Comida, ComFuera, Actividades, Gym, Transporte, Peluquero, Seguro, Ahorro`).
  - Delete the now-redundant line `Puntual	-	puntual|imprevisto|extraordinario`. Keep all other rules and their order unchanged.

**Step 4: Run test to verify pass**

Run: `.\scripts\mvn.ps1 test '-Dtest=CategoryClassifierTest,MainCommandsTest,GoogleSheetsClientTest'`
Expected: `BUILD SUCCESS`; all classifier cases green with `Puntual` fallback, `GASTO EXTRAORDINARIO` → `Puntual`, `PAGO HACIENDA` / `COMPRA AMAZON` / `ALGO DESCONOCIDO` → `Puntual`, CLI and Sheets tests unchanged and green.

**Step 5: Commit**

`git add src/main/java/bank2sheets/categorize/CategoryClassifier.java src/main/java/bank2sheets/sheets/SheetRow.java src/main/resources/categories.tsv src/test/java/bank2sheets/categorize/CategoryClassifierTest.java`
`git commit -m "feat: make Puntual the category fallback instead of Otros"`

---

### Task 2: Record the fallback decision in ADR-0012 and current-state docs, and run the full gate

**Objective:** Current-state documentation, the ADR, the plan record, and the monthly log describe `Puntual` as the single catch-all category, and the full suite with the JaCoCo 80% gate is green.

**Files:**
- Modify: `docs/ai/decisions/ADR-0012-deterministic-keyword-categorization.md` (append dated amendment)
- Modify: `README.md:256`
- Modify: `docs/ai/architecture.md:56,63`
- Modify: `docs/ai/README.md:9`
- Modify: `docs/ai/logs/2026-12.md` (append shipped entry)
- Validate: full test suite + stale-claim sweep

**Step 1: Establish expected behaviour**

- Current-state docs (`README.md`, `docs/ai/architecture.md`, `docs/ai/README.md`, `categories.tsv`) state that unmatched new rows get `Puntual` and that `Puntual` is the catch-all; no current-state doc claims `Otros` is the fallback.
- Historical ADRs, plans, and logs describing `Otros` stay unchanged as history; the ADR-0012 amendment is appended at the end with a 2026-12-15 date.
- No backfill: existing rows (including historical `Otros`) keep their labels; no reset needed.

**Step 2: Add or update validation**

- Append to `docs/ai/logs/2026-12.md` under a new `## 2026-12-15 - ...` section: what shipped, docs touched, validation result, and human next-sync validation pending.
- Stale-claim sweep over current-state surfaces:
  `Select-String -Path README.md,AGENTS.md,docs/ai/README.md,docs/ai/architecture.md,src/main/resources/categories.tsv,src/main/java/**/*.java -Pattern 'Otros'`
  Expected: no hits in current-state docs, catalog, or main Java code (only historical ADR/plan/log text and `GoogleSheetsClientTest` literal fixtures).

**Step 3: Write minimal documentation changes**

- `ADR-0012`: append `## Amendment (2026-12-15) — fallback renamed from Otros to Puntual`. Content: `FALLBACK_CATEGORY` is now `Puntual`; `Puntual` is the single catch-all (*cajón desastre*) label; the explicit `Puntual` keyword rule is removed as redundant; the closed emitted set is the 13 labels (12 dedicated + `Puntual` fallback); classifier mechanics, no-backfill, no-reset, column layout, and `fetch`/dedupe are unchanged. Do not rewrite earlier text or older amendments.
- `README.md` (`Google Sheets layout`, line 256): replace the `Otros` fallback wording with `Puntual`: "a transaction that matches nothing gets the fallback category `Puntual`" and "the category list is closed: ..., `Ahorro`, with `Puntual` as the fallback"; keep the no-re-categorization sentence (existing rows keep old labels, including `Otros`, no reset).
- `docs/ai/architecture.md`:
  - Line 56 sheet-layout bullet: `or the Otros fallback` → `or the Puntual fallback`.
  - Line 63 categorization invariant: describe the closed 13-label set with `Puntual` as the fallback (explicit rules + fallback), unmatched transactions get `Puntual`; keep no-backfill/no-reset wording.
- `docs/ai/README.md`: update the status summary's categorization wording from "13 owner budget buckets ... plus the `Otros` fallback" to the 13-label set with `Puntual` as the fallback, and add the latest change note referencing this plan.
- Add a short `Documentation`/`Validation`/`Human validation pending` bullet set to the log entry.

**Step 4: Run test to verify pass**

Run: `.\scripts\mvn.ps1 test`
Expected: `BUILD SUCCESS`, 0 failures/errors, JaCoCo 80% line gate met.
Run: `git diff --check`
Expected: clean (only autocrlf warnings if any).

**Step 5: Commit**

`git add docs/ai/decisions/ADR-0012-deterministic-keyword-categorization.md README.md docs/ai/architecture.md docs/ai/README.md docs/ai/logs/2026-12.md docs/ai/plans/2026-12-15_011317-rename-fallback-otros-to-puntual.md`
`git commit -m "docs: record Puntual as the category fallback"`

## Validation ownership

| Validation | Owner | Command / procedure | Expected |
| --- | --- | --- | --- |
| Targeted classifier + CLI + Sheets tests (Task 1) | agent | `.\scripts\mvn.ps1 test '-Dtest=CategoryClassifierTest,MainCommandsTest,GoogleSheetsClientTest'` | `BUILD SUCCESS`; fallback `Puntual`, no `Otros` expectations |
| Full suite + JaCoCo gate (Task 2) | agent | `.\scripts\mvn.ps1 test` | `BUILD SUCCESS`, 0 failures/errors, 80% line gate met |
| Stale-claim sweep | agent | `Select-String` over current-state docs, catalog, main Java for `Otros` | Only historical ADR/plan/log text and `GoogleSheetsClientTest` fixtures |
| Next normal sync new-row inspection | human | Do not trigger an extra sync; on the next normal `sync` that appends ≥1 new row (each bank access spends allowance), inspect the `Categoría` column | Unmatched new rows show `Puntual`, no new `Otros` rows, existing `Otros` history unchanged, repeat sync appends 0 rows with no layout/header errors |
