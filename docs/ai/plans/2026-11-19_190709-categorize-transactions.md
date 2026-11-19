---
status: completed
created: 2026-11-19
task: 3/3
required_gates:
  architect_review: true
  memory_update: true
---

# Transaction categorization Implementation plan

**Goal:** Give every newly synced transaction a deterministic, non-empty `Categoría` written to the month tab, using a versioned rule catalog and no personal data in the repository.

**Architecture:** A pure `CategoryClassifier` loads a tracked TSV catalog (`src/main/resources/categories.tsv`) once per run and maps a `Transaction` to a category by first-match keyword rules on the normalized `Descripción` plus the amount sign. `Main.sync` classifies each transaction and hands the category to `SheetRow`; `GoogleSheetsClient` writes a five-column layout `Fecha, Movimientos, Descripción, Categoría, Cuenta`. The owner chose a one-time full reset of month tabs and `_sync`, so the header guard stays strict for the new five-cell header and no backfill migration is written. Idempotency (`_sync` ledger on `TransactionId`), ascending `Fecha` order, and payroll routing are unchanged.

**Tech Stack:** Java 21, Gson 2.11.0, JUnit 5, Maven + JaCoCo (80% line gate), Google Sheets v4 REST.

**Scope classification:** `multi-task`

**Task budget rationale:** three independently reviewable deliverables — the pure classifier (new package + resource + unit tests), the sheet-contract change plus sync wiring (source + the two large test suites), and the durable memory/ADR gate. Folding the classifier into the layout task would mix a pure domain rule engine with a breaking sheet-layout change and make review harder.

## Decisions locked (from intent clarification, 2026-11-19)

- **Classification source:** deterministic keyword rules over the normalized `Descripción` plus amount sign. Enable Banking does expose `merchant_category_code` / `bank_transaction_code` per its API reference, but `EnableBankingClient` discards them and BBVA population is unverified — MCC is explicitly out of scope.
- **Catalog:** closed list defined by the versioned rules file; no free-text categories.
- **Unmatched:** `Otros` (constant fallback, never empty).
- **Configuration:** one tracked resource file, no new environment variable, no per-account rules (global).
- **Historical rows:** the owner chose **full reset and re-sync**, not backfill. Delete/archive every month tab and `_sync` (or use a fresh spreadsheet) before the first sync of this version. **Destructive:** the provider returns only ~90 days, so older history is lost permanently (ADR-0011 observed window).
- **Column position:** `Categoría` in column D, `Cuenta` moves to column E: `Fecha, Movimientos, Descripción, Categoría, Cuenta`.
- **Header compatibility:** strict five-cell guard; old four-column tabs fail fast with the reset instruction (existing behaviour, updated message). No tolerant/legacy alias.

## Tasks

### Task 1: Add the deterministic category classifier and rule catalog

**Objective:** Introduce a pure, unit-tested classifier that maps a `Transaction` to a catalog category or `Otros`.

**Files:**
- Create: `src/main/resources/categories.tsv`
- Create: `src/main/java/bank2sheets/categorize/CategoryClassifier.java`
- Create: `src/test/java/bank2sheets/categorize/CategoryClassifierTest.java`

**Step 1: Define the rules file format and default catalog**

One rule per line, UTF-8, literal tab separators, `#` comments and blank lines ignored:

```text
# categoría<TAB>signo<TAB>palabras clave separadas por |
# signo: + solo créditos, - solo débitos, * cualquiera
Nómina	+	nomina|nominas|salario|payroll
Impuestos	-	aeat|hacienda|tribut|seguridad social|tgss
Suministros	-	iberdrola|endesa|naturgy|movistar|vodafone|orange|jazztel|yoigo|aguas
Suscripciones	-	netflix|spotify|prime video|disney|hbo|youtube premium|icloud|google one|adobe|openai|chatgpt
Supermercado	-	mercadona|carrefour|lidl|aldi|eroski|alcampo|consum|hipercor
Restaurantes	-	restaurante|restaurantes|cafeteria|mcdonald|burger|pizzeria|glovo|just eat|uber eats
Transporte	-	gasolina|repsol|cepsa|renfe|metro|cabify|taxi|parking|peaje|autopista
Salud	-	farmacia|sanitas|adeslas|dental|clinica
Seguros	-	seguro|mapfre|mutua|linea directa|axa|allianz
Compras	-	amazon|aliexpress|el corte ingles|decathlon|zara|primark|ikea|leroy merlin
Educación	-	colegio|universidad|academia|curso
Ingresos	+	abono|devolucion|reembolso|intereses
Transferencias	*	transferencia|transferencias|bizum
```

Rules are matched in file order (first match wins), so specific categories precede the generic `Transferencias` rule. The file is public and versioned; never add an employer name or other personal concept (the payroll concept stays in `BANK2SHEETS_PAYROLL_CONCEPT`).

**Step 2: Add failing unit tests for the classifier contract**

In `CategoryClassifierTest`, cover:
- case- and accent-insensitive match (`"NOMINA"` / `"Nómina ACME"` → `Nómina`).
- sign guard: a negative `"NOMINA"` does not match the `+` rule and falls through.
- first-match order: a description matching two rules returns the earlier one.
- word-boundary safety: `"ZARAGOZA"` does not match the `zara` keyword; `"COMPRA ZARA"` does.
- unmatched description → `Otros`.
- malformed line (unknown sign, blank category, missing keyword) throws `Bank2SheetsException` with the line number.
- missing/blank resource path throws `Bank2SheetsException`.
- the default resource loads and `categorize` on a known sample returns a non-empty category.

Use `new Transaction(id, description, amount, "EUR", LocalDate)`. Use `CategoryClassifier.fromLines(List<String>)` (package-private or public for tests) so tests do not depend on the shipped catalog except for the one load test.

**Step 3: Implement `CategoryClassifier` minimally**

Public surface:

```java
public final class CategoryClassifier {
    public static final String FALLBACK_CATEGORY = "Otros";
    public static CategoryClassifier fromResource(String path); // classpath, UTF-8, fails fast
    public String categorize(Transaction transaction);
    static CategoryClassifier fromLines(List<String> lines); // tests + fromResource
}
```

Implementation notes:
- Normalize with `Normalizer.normalize(text, Form.NFD)`, strip `\p{M}+`, lowercase `Locale.ROOT`, trim.
- Match each keyword as a whole word with a precompiled `Pattern`: `(?<![a-z0-9])` + `Pattern.quote(keyword)` + `(?![a-z0-9])`. Whole-word matching prevents `zara` matching `ZARAGOZA` and `dia` matching `DIARIO`.
- Sign: `+` requires `amount.signum() > 0`, `-` requires `< 0`, `*` ignores the sign.
- Preserve file order; return the first matching category; otherwise `FALLBACK_CATEGORY`.
- Reject unknown sign values, blank categories, and empty keyword lists with `Bank2SheetsException` including the 1-based line number.
- Read the resource with `CategoryClassifier.class.getResourceAsStream(path)` and `StandardCharsets.UTF_8`; a missing resource is a fail-fast configuration error.

**Step 4: Run the classifier tests**

Run: `.\scripts\mvn.ps1 test '-Dtest=CategoryClassifierTest'`
Expected: `BUILD SUCCESS`, all new tests green.

**Step 5: Commit**

```powershell
git add src/main/java/bank2sheets/categorize src/main/resources/categories.tsv src/test/java/bank2sheets/categorize
git commit -m "feat: add deterministic category classifier"
```

---

### Task 2: Write Categoría as column D and wire classification into sync

**Objective:** Ship the visible outcome — every new row carries a category, in the five-column layout, without changing dedupe or payroll routing.

**Files:**
- Modify: `src/main/java/bank2sheets/sheets/SheetRow.java`
- Modify: `src/main/java/bank2sheets/sheets/GoogleSheetsClient.java`
- Modify: `src/main/java/bank2sheets/Main.java`
- Modify: `src/test/java/bank2sheets/sheets/SheetsTestSupport.java`
- Modify: `src/test/java/bank2sheets/sheets/GoogleSheetsClientTest.java`
- Modify: `src/test/java/bank2sheets/MainCommandsTest.java`
- Modify: `README.md` (`Google Sheets layout` + reset guidance)

**Step 1: Establish the expected row and header contract**

New visible layout, columns A..E:

| A | B | C | D | E |
|---|---|---|---|---|
| Fecha | Movimientos | Descripción | Categoría | Cuenta |

- `Categoría` is always non-empty (classifier fallback `Otros`).
- `Categoría` and `Cuenta` are apostrophe-escaped literal text, like `Descripción`.
- Ranges become `!A1:E`, `!A1:E1`, and `!A2:E` (prepend).
- Empty input still performs no HTTP calls; append ordering still sorts on `LocalDate` ascending.

**Step 2: Update the sheet tests first**

- `SheetsTestSupport.HEADER_JSON` → `{"values":[["Fecha","Movimientos","Descripción","Categoría","Cuenta"]]}`.
- Replace every `!A1:D`, `!A1:D1`, and `!A2:D` stub/assertion with `!A1:E`, `!A1:E1`, `!A2:E` in `SheetsTestSupport`, `GoogleSheetsClientTest`, and `MainCommandsTest` (including the prepend helpers).
- Add/adjust assertions: visible append has 5 cells; index 3 is the category, index 4 is the account label; the prepend update writes `A2:E`.
- Add a case proving a legacy four-column header is rejected with the reset instruction before any write.
- In `MainCommandsTest`, assert the `NOMINA` payload row gets a category cell (expected `'Nómina` from the default catalog) at index 3 and `'Cuenta ...` at index 4; keep the second-sync `appended 0 new row(s)` idempotency assertion.

Run: `.\scripts\mvn.ps1 test '-Dtest=GoogleSheetsClientTest'`
Expected: failures that name the old four-column assumptions (this is the red phase).

**Step 3: Extend `SheetRow`**

Add a `categoria` component (appended after `transactionId` to keep the diff localized) and order cells as A..E in `values()`:

```java
public record SheetRow(
        LocalDate fecha,
        BigDecimal importe,
        String descripcion,
        String cuenta,
        String transactionId,
        String categoria) {

    List<Object> values() {
        return List.of(fecha.format(FECHA_FORMAT), importe,
                literal(descripcion), literal(categoria), literal(cuenta));
    }
}
```

Update the Javadoc: five columns, category is the classifier's output or `Otros`, `Cuenta` is now column E, `TransactionId` stays out of the visible row.

**Step 4: Extend `GoogleSheetsClient`**

- `RANGE_SUFFIX = "!A1:E"`, `UPDATE_RANGE_SUFFIX = "!A2:E"`, `HEADER_RANGE_SUFFIX = "!A1:E1"`.
- `HEADER_VALUES = List.of("Fecha", "Movimientos", "Descripción", "Categoría", "Cuenta")`.
- Header-guard message: say the five-column layout and keep the delete/archive reset instruction; no legacy alias, no migration.
- Update the class Javadoc's layout/ranges references (`A..D` → `A..E`), including the `prependRows` paragraph.

**Step 5: Wire the classifier in `Main`**

- Add a `CategoryClassifier` field; keep the existing constructors working by delegating to `CategoryClassifier.fromResource("/categories.tsv")`.
- In `sync()`, after `isPayroll`, compute `String categoria = classifier.categorize(transaction);` and build the row as `new SheetRow(madeOn, amount, description, label, transaction.id(), categoria)`.
- Do not touch payroll grouping: a payroll row is still classified like any other row (it will usually be `Nómina` when the concept contains `nomina`; the owner's employer name is not required for categorization).
- Do not change dedupe, the `_sync` ledger, protection, or `fetch` output.

**Step 6: Update user documentation**

In `README.md` `Google Sheets layout`:
- Change the column list to the five new columns and explain `Categoría` (deterministic rule match, `Otros` fallback, rules file path).
- Replace the four-column reset guidance with the five-column version: delete/archive every month tab **and** `_sync` (or use a fresh spreadsheet) before the first sync; if the first sheet is a template, update its header to five columns or delete it.
- State the destructive trade-off explicitly: the provider returns only ~90 days, so a full reset can drop older history permanently. Do not present this as a routine migration.
- Keep the payroll and one-spreadsheet-per-year sections unchanged except for any `A2:D` wording.

**Step 7: Run the affected suites, then the full suite**

```powershell
.\scripts\mvn.ps1 test '-Dtest=GoogleSheetsClientTest'
.\scripts\mvn.ps1 test '-Dtest=MainCommandsTest'
.\scripts\mvn.ps1 test
```

Expected: all green; JaCoCo line coverage ≥ 80%; no request stub still expects `A1:D` / `A2:D`.

**Step 8: Commit**

```powershell
git add src/main/java/bank2sheets/Main.java src/main/java/bank2sheets/sheets src/test/java/bank2sheets/sheets src/test/java/bank2sheets/MainCommandsTest.java README.md
git commit -m "feat: write Categoría in column D and classify synced rows"
```

---

### Task 3: Record the durable decision and refresh routed memory

**Objective:** Make the layout and classification contract discoverable so future work does not re-litigate the reset, column order, or rule format.

**Files:**
- Create: `docs/ai/decisions/ADR-0012-deterministic-keyword-categorization.md`
- Modify: `docs/ai/decisions/ADR-0008-four-column-layout-hidden-dedupe-ledger.md` (dated amendment)
- Modify: `docs/ai/architecture.md` (layout/config/invariants)
- Modify: `docs/ai/README.md` (repository status line)
- Modify: `docs/ai/logs/2026-11.md` (short entry)

**Step 1: Write ADR-0012**

Capture:
- Context: issue #15; the issue's six-column/`Moneda`/visible-`TransactionId` text is stale (repo is four columns + `_sync`).
- Decision: tracked `categories.tsv`; `categoría<TAB>signo<TAB>keyword|keyword`; whole-word, case- and accent-insensitive matching; file order first-match; `Otros` fallback; global rules; `Categoría` in column D before `Cuenta` in column E.
- Alternatives rejected: MCC/bank codes (unverified for BBVA; would couple the sheet layout to provider metadata), per-account rules (YAGNI), free-text categories (non-deterministic analytics), env-only rules (not versioned, not reviewable).
- Consequences: one-time destructive reset (provider window ~90 days); old history is not backfilled; header guard now expects five cells; no new environment variable; `_sync` and payroll routing untouched.
- Validation: full suite + JaCoCo gate (agent); real-spreadsheet reset and double sync (human).

**Step 2: Amend ADR-0008**

Append a dated amendment (2026-11-19) stating that the visible layout is now five columns `Fecha, Movimientos, Descripción, Categoría, Cuenta` with category in D and account in E; the ranges are `A1:E` / `A1:E1` / `A2:E`; the strict header guard now expects five cells; the reset guidance applies to five-column tabs. Keep the original text as history and explicitly note that this supersedes the four-column bullets and the reset instructions.

**Step 3: Update architecture memory**

In `docs/ai/architecture.md`:
- Change the layout invariant to five columns and the `A1:E` ranges.
- Add a categorization invariant: deterministic tracked rules, first match, `Otros` fallback, global (not per account), no backfill.
- Update the append/prepend range references and the header-guard description.
- Note that the rules resource ships inside the fat JAR, so the scheduled workflow needs no new secret.

**Step 4: Refresh the router status and monthly log**

- `docs/ai/README.md`: replace the "four columns" phrase in the status paragraph with the five-column layout and mention deterministic categorization.
- `docs/ai/logs/2026-11.md`: one short entry (date, issue #15, what changed, reset requirement, validation status).

**Step 5: Validate docs consistency**

Run:
```powershell
Select-String -Path README.md, AGENTS.md, docs/ai/*.md, docs/ai/**/*.md -Pattern "four columns|cuatro columnas|A1:D|A2:D|!A1:D"
```

Expected: no stale four-column/`A1:D`/`A2:D` claims remain **except** inside historical ADR text explicitly marked as superseded. Also verify no trailing whitespace (`.editorconfig`) and that `BANK2SHEETS_PAYROLL_CONCEPT` docs are unchanged apart from range wording.

**Step 6: Commit**

```powershell
git add docs/ai
git commit -m "docs: record deterministic categorization and five-column layout"
```

## Validation ownership

| Validation | Owner | Command / procedure | Expected |
|---|---|---|---|
| Classifier unit tests | agent | `.\scripts\mvn.ps1 test '-Dtest=CategoryClassifierTest'` | green |
| Sheets client + main command tests | agent | `.\scripts\mvn.ps1 test '-Dtest=GoogleSheetsClientTest'`, `'-Dtest=MainCommandsTest'` | green |
| Full suite + coverage gate | agent | `.\scripts\mvn.ps1 test` | `BUILD SUCCESS`, JaCoCo ≥ 80% |
| Docs consistency | agent | `Select-String` check in Task 3 Step 5 | no stale four-column ranges |
| Real-spreadsheet reset + double sync | human | Delete/archive every month tab and `_sync` (or use a fresh spreadsheet); fix/delete a four-column template first sheet; run `.\scripts\run.ps1 sync` twice | rows show `Fecha, Movimientos, Descripción, Categoría, Cuenta`; categories non-empty; second run `appended 0 new row(s)`; **older-than-provider-window history is lost** |
| Scheduled workflow | human | `workflow_dispatch` after merge (optional; no new secret) | sync succeeds with categorized rows |

## Blocking gates and risks

- **Destructive reset:** the owner explicitly chose reset over backfill. Confirm a disposable or backed-up spreadsheet before running the human gate; the ~90-day provider window means older rows cannot be restored.
- **Architect review required:** the change alters the visible sheet contract and the header guard, and adds a new pipeline stage. Review ADR-0012 and the ADR-0008 amendment before implementation handoff.
- **Template first sheet:** if the first sheet is a dedicated template with a four-column header, `duplicateSheet` copies it and the five-cell guard rejects every new tab. The reset procedure must update or delete that template.
- **Keyword precision:** whole-word matching avoids `zara`/`ZARAGOZA` and `dia`/`DIARIO` false positives, but the owner may still need to tune the catalog; malformed catalog lines fail `sync` fast by design.
- **Coverage:** the new package and branches (sign match, fallback, malformed line) must be covered to keep the JaCoCo 80% gate green.
