---
status: completed
created: 2026-12-14
task: 2/2
required_gates:
  architect_review: false
  memory_update: true
---

# Replace category catalog with owner budget buckets Implementation plan

**Goal:** Newly synced transactions are classified into the owner's 13 closed categories — `Trabajo`, `Alquiler`, `Suministros`, `Internet`, `Comida`, `ComFuera`, `Actividades`, `Gym`, `Transporte`, `Peluquero`, `Seguro`, `Puntual`, `Ahorro` — with `Otros` kept only as the non-empty fallback, while existing spreadsheet rows and all classifier mechanics stay unchanged.

**Architecture:** No production Java changes. `CategoryClassifier` keeps its deterministic first-match, sign-aware, whole-word/accent-insensitive matching and `Otros` fallback; only the tracked resource `src/main/resources/categories.tsv` changes its rule set and label vocabulary. `Main.sync` already classifies every row through this catalog once loaded, so the four-column layout, `_sync` dedupe, payroll routing, header guard, and spreadsheet reset contract are untouched. Tests that assert old labels or the old default catalog are updated, and the decision is recorded as a dated amendment to ADR-0012 plus current-state docs.

**Tech Stack:** Java 25, JUnit 6, Maven + JaCoCo (80% line gate), UTF-8 tab-separated classpath resource.

**Scope classification:** `multi-task`

**Task budget rationale:** two reviewable deliverables: (1) the catalog + test slice that stays green on its own, and (2) the ADR/docs/memory slice plus the full validation gate and human next-sync check.

## Decisions locked (from intent clarification, 2026-12-14)

- **Closed label set:** exactly 13 labels from the owner's image (`Trabajo`, `Alquiler`, `Suministros`, `Internet`, `Comida`, `ComFuera`, `Actividades`, `Gym`, `Transporte`, `Peluquero`, `Seguro`, `Puntual`, `Ahorro`) plus `Otros` as the fallback for unmatched rows. No retired label may be emitted for new rows.
- **Category meanings:** `Trabajo` = work income (positive), `Alquiler` = rent paid, `Suministros` = utilities (electricity/gas/water), `Internet` = phone/fiber bills, `Comida` = groceries, `ComFuera` = restaurants/takeaway, `Actividades` = leisure/subscriptions/hobbies, `Gym` = gym, `Transporte` = transport, `Peluquero` = hairdresser/barber, `Seguro` = insurance, `Puntual` = sporadic one-off expenses, `Ahorro` = savings/investment movements (any sign).
- **Old-rule remap:** best-fit remap, drop the rest. `Suministros` is split into utilities (`Suministros`) vs telecom (`Internet`); `Supermercado` → `Comida`; `Restaurantes` → `ComFuera`; `Suscripciones` → `Actividades`; `Seguros` → `Seguro`; `Nómina` and old `Ingresos` credits → `Trabajo`. `Impuestos`, `Salud`, `Compras`, `Educación`, `Transferencias` keywords are dropped (their descriptions fall to `Otros` for later refinement); no free-text or per-account rules. `Puntual` and `Ahorro` get keyword rules for explicit matching; new keywords can be added later by editing the TSV.
- **No backfill:** existing rows keep their old categories; only rows synced after this change use the new labels. No spreadsheet reset, header-guard change, or row migration.
- **Mechanics unchanged:** no new env var, no MCC/bank codes, no new dependency, no `CategoryClassifier` behavior change, no layout/dedupe/payroll change.

## Preconditions / working tree state

The working tree currently has unrelated uncommitted changes that must **not** be staged in this plan's commits:

- modified: `src/main/java/bank2sheets/categorize/CategoryClassifier.java`, `src/main/java/bank2sheets/openbanking/enablebanking/EnableBankingClient.java`, `docs/ai/logs/2026-12.md`
- untracked: `docs/ai/plans/2026-12-03_083924-ponytail-audit-rungs.md`

Stage only the files named per task; in Task 2, append to `docs/ai/logs/2026-12.md` without discarding or staging its pre-existing edits unless the owner says otherwise. Do not modify or revert `CategoryClassifier.java`.

## Tasks

### Task 1: Replace `categories.tsv` with the 13 budget buckets and update label assertions

**Objective:** The bundled catalog contains only the 13 approved labels (+ implicit `Otros` fallback) with remapped keywords, and classifier/CLI tests prove the closed set, representative mappings, and precedence.

**Files:**
- Modify: `src/main/resources/categories.tsv`
- Modify: `src/test/java/bank2sheets/categorize/CategoryClassifierTest.java`
- Modify: `src/test/java/bank2sheets/MainCommandsTest.java`
- Validate: `src/test/java/bank2sheets/categorize/CategoryClassifierTest.java`, `src/test/java/bank2sheets/MainCommandsTest.java`

**Step 1: Establish expected behaviour**

- The catalog is the closed list below (tabs between fields; UTF-8; `#` comment lines allowed). Rules match in file order, first match wins; `ComFuera` must precede `Transporte` so `UBER EATS` is `ComFuera` while plain `UBER` is `Transporte`.
- Proposed `src/main/resources/categories.tsv` content:

```tsv
# categoría<TAB>signo<TAB>palabras clave separadas por |
# signo: + solo créditos, - solo débitos, * cualquiera
# Catálogo cerrado: Trabajo, Alquiler, Suministros, Internet, Comida, ComFuera,
# Actividades, Gym, Transporte, Peluquero, Seguro, Puntual, Ahorro (Otros = fallback)
Trabajo	+	nomina|nominas|salario|payroll|abono|devolucion|reembolso|intereses
Alquiler	-	alquiler|arrendamiento|inmobiliaria
Gym	-	gym|gimnasio|fitness|crossfit|basic fit|anytime fitness
Peluquero	-	peluquero|peluqueria|barber|barberia
Seguro	-	seguro|seguros|mapfre|mutua|linea directa|axa|allianz
Internet	-	movistar|vodafone|orange|jazztel|yoigo|digi|lowi|pepephone|masmovil|fibra|internet
Suministros	-	iberdrola|endesa|naturgy|holaluz|aguas|aqualia|gas natural
Comida	-	mercadona|carrefour|lidl|aldi|eroski|alcampo|consum|hipercor|supermercado|spar
ComFuera	-	restaurante|restaurantes|cafeteria|mcdonald|burger|pizzeria|glovo|just eat|uber eats|deliveroo|cafe
Actividades	-	netflix|spotify|prime video|disney|hbo|youtube premium|icloud|google one|adobe|openai|chatgpt|cine|teatro|museo|concierto|entradas|steam|playstation|xbox|nintendo
Transporte	-	gasolina|repsol|cepsa|renfe|metro|cabify|taxi|parking|peaje|autopista|uber|bus|ave
Ahorro	*	ahorro|ahorros|inversion|inversiones|fondo|fondos|deposito|traspaso
Puntual	-	puntual|imprevisto|extraordinario
```

- Keep the TSV free of personal data/employer names; `BANK2SHEETS_PAYROLL_CONCEPT` remains the only personal payroll matcher.
- No Java production code change is required; `CategoryClassifier.fromResource("/categories.tsv")` loads the new file as-is. Classifier error handling and `FALLBACK_CATEGORY = "Otros"` stay unchanged.

**Step 2: Add or update validation**

- `CategoryClassifierTest`:
  - Update the synthetic `RULES` fixture and assertions that currently use retired labels (`Nómina`, `Impuestos`, `Compras`, `Transferencias`) so the file contains no stale category labels, e.g.:
    ```java
    "Trabajo\t+\tnomina|nominas|salario|payroll",
    "Seguro\t-\tseguro",
    "Comida\t-\tmercadona",
    "Ahorro\t*\ttraspaso"
    ```
    Update `matchesCaseAndAccentInsensitively` (`Trabajo` for `NOMINA`/`Nómina`), `signGuardRejectsNegativeCreditRule` (`Otros` for negative credit), `firstMatchWinsInFileOrder` (use two new-label rules with overlapping first/second keyword), `wholeWordMatchingAvoidsSubstrings` (e.g. `MERCADONAZA` → `Otros`, `COMPRA MERCADONA` → `Comida`), and keep `unmatchedDescriptionFallsBackToOtros` plus the malformed-rule/resource tests (update their arbitrary category names to new labels such as `Comida`).
  - Replace/extend `defaultResourceLoadsAndCategorizes` with a test against the real `/categories.tsv` that:
    - asserts a representative transaction for each of the 13 categories returns the expected label: `Nomina ACME`/`+1500` → `Trabajo`; `ALQUILER PISO`/`-900` → `Alquiler`; `IBERDROLA`/`-80` → `Suministros`; `VODAFONE`/`-35` → `Internet`; `COMPRA MERCADONA`/`-42.10` → `Comida`; `RESTAURANTE EL SOL`/`-25` → `ComFuera`; `UBER EATS`/`-18` → `ComFuera`; `NETFLIX`/`-12` → `Actividades`; `GYM`/`-20` → `Gym`; `RENFE`/`-30` and `UBER`/`-9` → `Transporte`; `PELUQUERIA PEPE`/`-15` → `Peluquero`; `SEGURO MAPFRE`/`-45` → `Seguro`; `GASTO EXTRAORDINARIO`/`-50` → `Puntual`; `TRASPASO AHORRO`/`-100` → `Ahorro`; and `PAGO HACIENDA`/`-100`, `COMPRA AMAZON`/`-20`, `ALGO DESCONOCIDO`/`-10` → `Otros`.
    - asserts every returned category is in the allowed set `{Trabajo, Alquiler, Suministros, Internet, Comida, ComFuera, Actividades, Gym, Transporte, Peluquero, Seguro, Puntual, Ahorro, Otros}` and the representative cases cover all 14 values (13 labels + `Otros`).
- `MainCommandsTest` (existing end-to-end assertions on the default catalog):
  - `enableBankingSyncAppendsThenIsIdempotent` (~`:193`): raw description `TRANSFERENCIAS // TRANSFERENCIA REALIZADA // GYM` is displayed/classified as `GYM`; change expected category `'Otros` → `'Gym` (description assertion `'GYM` stays).
  - `enableBankingSyncMakesNoAccountNameCallsRegardlessOfLabel` (~`:243`): `Nomina` credit category `'Nómina` → `'Trabajo`.
  - `enableBankingSyncReversesSameDayProviderOrder` (~`:415-418`): row order remains date/chronological; update the `Nómina` row category to `'Trabajo`, add/assert the `GYM` row category `'Gym`, and assert the `Café` row category `'ComFuera`.
  - Sweep the file for any other assertions on retired category literals before finishing; keep all other sheet/layout/dedupe/payroll assertions unchanged.

**Step 3: Write minimal implementation**

- Replace the rule lines in `src/main/resources/categories.tsv` with the catalog above; keep the header comment format and LF/UTF-8 conventions. Do not edit `CategoryClassifier.java`, `Main.java`, `GoogleSheetsClient.java`, or tests outside the listed files unless the sweep finds another stale category assertion (report it if so).
- Update tests as described. Do not add new dependencies or test utilities.

**Step 4: Run test to verify pass**

Run: `.\scripts\mvn.ps1 test '-Dtest=CategoryClassifierTest,MainCommandsTest'` (owner: agent)
Expected: `BUILD SUCCESS`; all targeted tests green, including representative mapping for all 13 labels + `Otros`, `UBER EATS` precedence over `UBER`, and existing sync/idempotency/payroll tests with updated `'Trabajo`/`'Gym`/`'ComFuera` assertions.

**Step 5: Commit**

```powershell
git add src/main/resources/categories.tsv src/test/java/bank2sheets/categorize/CategoryClassifierTest.java src/test/java/bank2sheets/MainCommandsTest.java
git commit -m "feat: replace category catalog with budget buckets"
```

---

### Task 2: Record the label-set change in ADR/docs and run the full validation gate

**Objective:** The closed label set and no-backfill decision are documented as an ADR-0012 amendment and current-state docs/memory, and the full suite plus coverage gate pass.

**Files:**
- Modify: `docs/ai/decisions/ADR-0012-deterministic-keyword-categorization.md`
- Modify: `docs/ai/architecture.md`
- Modify: `docs/ai/README.md`
- Modify: `README.md`
- Modify: `docs/ai/logs/2026-12.md`
- Validate: `README.md`, `docs/ai/architecture.md`, `docs/ai/README.md`, `docs/ai/decisions/ADR-0012-deterministic-keyword-categorization.md`, `docs/ai/logs/2026-12.md`

**Step 1: Establish expected behaviour**

- `ADR-0012` gains a dated amendment (2026-12-14) preserving the original text as history and superseding only the category vocabulary/rule examples: the tracked `categories.tsv` now uses the closed 13-label set (`Trabajo`, `Alquiler`, `Suministros`, `Internet`, `Comida`, `ComFuera`, `Actividades`, `Gym`, `Transporte`, `Peluquero`, `Seguro`, `Puntual`, `Ahorro`) plus the `Otros` fallback; old rules were best-fit remapped or dropped (`Suministros` split utilities/Internet, `Supermercado`→`Comida`, `Restaurantes`→`ComFuera`, `Suscripciones`→`Actividades`, `Seguros`→`Seguro`, `Nómina`/old `Ingresos` credits→`Trabajo`; `Impuestos`/`Salud`/`Compras`/`Educación`/`Transferencias` dropped to `Otros`); deterministic first-match/sign/whole-word matching, no env var, no MCC, and `Otros` fallback are unchanged; existing rows keep old labels (no backfill, no reset, header guard unchanged).
- `docs/ai/architecture.md` (categorization invariant, around `:63`): update the invariant to name the closed 13-label set + `Otros` fallback and state retired labels are no longer emitted for new rows; keep the classifier mechanics, tracked catalog, no-backfill, and unchanged `fetch`/dedupe wording.
- `docs/ai/README.md`: update the status summary's categorization wording from the old generic catalog to the 13 owner budget buckets + `Otros` fallback (new rows only; existing rows keep old labels); do not rewrite unrelated history.
- `README.md` (`Google Sheets layout`, around `:256`): update the sentence describing `Categoría` rules to state the closed category list (`Trabajo`, `Alquiler`, `Suministros`, `Internet`, `Comida`, `ComFuera`, `Actividades`, `Gym`, `Transporte`, `Peluquero`, `Seguro`, `Puntual`, `Ahorro`, fallback `Otros`) and that existing rows are not re-categorized / no reset is needed for this change. Do not touch the account-label example `Cuenta Nóminas` or legacy-reset guidance (unrelated).
- `docs/ai/logs/2026-12.md`: append a short dated entry for this change and validation results, preserving pre-existing uncommitted edits; stage only the new entry if unrelated changes remain (ask the owner otherwise).

**Step 2: Update validation by review**

- Sweep current-state docs and the catalog for stale retired-category claims, e.g.:
  `Select-String -Path README.md,AGENTS.md,docs\ai\architecture.md,docs\ai\README.md,src\main\resources\categories.tsv -Pattern 'Nómina|Nomina|Impuestos|Suscripciones|Supermercado|Restaurantes|Salud|Compras|Educación|Ingresos|Transferencias'`
  Expected: only legitimate non-category hits (e.g. README's `Cuenta Nóminas` account-label example) and historical ADR text; current-state docs and `categories.tsv` describe the new labels only.
- Confirm `CategoryClassifier.java` production behavior, `Main.java` wiring, column ranges/header guard, and env-var docs are unchanged by this plan's commits.

**Step 3: Run full validation**

- Run: `.\scripts\mvn.ps1 test` (owner: agent)
- Expected: `BUILD SUCCESS`, 0 failures/errors, JaCoCo 80% line coverage gate met.
- Run: `git diff --check` (owner: agent)
- Expected: no whitespace errors.

**Step 4: Human validation (real spreadsheet, not run specially by the agent)**

- On the next normal sync that appends at least one new row (do not trigger an extra sync just for validation; each bank access spends allowance), inspect the `Categoría` column of the newly appended rows: every value must be one of the 13 labels or `Otros`, expected examples classify sensibly (e.g. gym → `Gym`, payroll → `Trabajo`), existing rows keep their previous labels, and a repeat sync appends 0 rows with no layout/header errors.

**Step 5: Commit**

```powershell
git add docs/ai/decisions/ADR-0012-deterministic-keyword-categorization.md docs/ai/architecture.md docs/ai/README.md README.md
git commit -m "docs: record budget-bucket category catalog"
```

If `docs/ai/logs/2026-12.md` has no unrelated changes at commit time, include it in the commit; otherwise commit only the new log entry after owner confirmation.

## Validation summary

| Validation | Owner | Command / procedure | Expected |
| --- | --- | --- | --- |
| Targeted classifier + CLI tests | agent | `.\scripts\mvn.ps1 test '-Dtest=CategoryClassifierTest,MainCommandsTest'` | BUILD SUCCESS, all 13 labels + `Otros`, precedence and CLI assertions green |
| Full suite + JaCoCo gate | agent | `.\scripts\mvn.ps1 test` | BUILD SUCCESS, >= 80 % line coverage |
| Whitespace check | agent | `git diff --check` | clean |
| Stale-label docs sweep | agent | `Select-String` command in Task 2 Step 2 | only legitimate account-label/historical hits |
| Next-sync spreadsheet inspection | human | Inspect new rows after the next normal `sync` with new transactions | new rows only use the 13 labels/`Otros`, existing rows unchanged, repeat sync appends 0 rows |
