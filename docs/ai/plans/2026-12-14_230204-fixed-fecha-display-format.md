---
status: completed
created: 2026-12-14
task: 2/2
required_gates:
  architect_review: true
  memory_update: true
---

# Fixed `dd/mm/yyyy` display format for the Fecha column Implementation plan

**Goal:** Every data cell in the `Fecha` column of month tabs displays as `dd/mm/yyyy` (e.g. `24/12/2025`, `05/01/2026`) regardless of spreadsheet locale or template formatting, while remaining a date-typed cell.

**Architecture:** The write contract for `Fecha` is unchanged (`SheetRow.values()` still sends ISO `yyyy-MM-dd` with `USER_ENTERED`, sorted on the underlying `LocalDate`). `GoogleSheetsClient.prepareWrite` gains one extra Sheets `batchUpdate` step after the header guard: a single `repeatCell` request that sets `userEnteredFormat.numberFormat` to `{type: DATE, pattern: "dd/mm/yyyy"}` on column A from row 2 to the end of the sheet of the target month tab (sheet id resolved from metadata / creation reply). Because it runs before the visible append/prepend, a format failure aborts before any row value is written; header, other columns, `_sync`, ordering, dedupe, and payroll row-2 insertion are untouched. Existing month tabs are re-formatted the next time they receive a visible write; old literal-text `DD/MM/YYYY` rows are unaffected by a number format and are not migrated.

**Tech Stack:** Java 25, Gson 2.15.0, JUnit 6, Maven + JaCoCo (80% line gate), Google Sheets v4 REST (`spreadsheets.batchUpdate` / `repeatCell`).

**Scope classification:** `multi-task`

**Task budget rationale:** two reviewable deliverables: (1) the code + test slice that stays green on its own, and (2) the docs/ADR/memory slice plus the full validation gate and the human real-sheet check.

## Decisions locked (from intent clarification, 2026-12-14)

- **Cell type:** `Fecha` stays a date-typed cell; only its number-format display is fixed. No return to `DD/MM/YYYY` text / `RAW`.
- **Pattern:** `dd/mm/yyyy` with zero-padded day and month (e.g. `05/01/2026`). In the Google Sheets number-format pattern language the month token is lowercase `mm` (do **not** use Java `DateTimeFormatter`'s `dd/MM/yyyy`).
- **Scope of tabs:** both new and already-existing month tabs get the format on every visible write (normal `appendRows` and payroll `prependRows`) to that tab. Tabs that receive no write are untouched. No row value is rewritten.
- **Overrides template formatting:** for month tabs the code enforces the `Fecha` number format even if the first-sheet template (ADR-0010) carries a different column-A date format. Only `userEnteredFormat.numberFormat` is set (`fields` mask), so other template formatting is preserved.
- **No caching/dedupe of the format call:** one `repeatCell` per visible write keeps the code minimal and re-enforces the format even if the owner edits it between runs (a payroll tab that receives both prepend and append in one sync gets two idempotent calls).
- **Ordering vs. failure safety:** the format call runs in `prepareWrite` after `ensureHeader` (so a legacy-header rejection sends no formatting write) and before the visible append/prepend (so a format failure writes no row values and no ledger entry).

## Preconditions / working tree state

The working tree currently has unrelated uncommitted changes that must **not** be staged in this plan's commits:

- modified: `src/main/java/bank2sheets/categorize/CategoryClassifier.java`, `src/main/java/bank2sheets/openbanking/enablebanking/EnableBankingClient.java`, `docs/ai/logs/2026-12.md`
- untracked: `docs/ai/plans/2026-12-03_083924-ponytail-audit-rungs.md`

Stage only the files named per task; in Task 2, append to `docs/ai/logs/2026-12.md` without discarding or staging its pre-existing edits unless the owner says otherwise.

## Tasks

### Task 1: Apply the `dd/mm/yyyy` number format to the Fecha column on every visible write

**Objective:** Every month-tab write path (`appendRows` and `prependRows`) sets the `dd/mm/yyyy` date number format on the `Fecha` column data cells of the target tab before writing row values, and the unit + CLI tests cover the new request and its failure ordering.

**Files:**
- Modify: `src/main/java/bank2sheets/sheets/GoogleSheetsClient.java`
- Modify: `src/test/java/bank2sheets/http/FakeHttp.java`
- Modify: `src/test/java/bank2sheets/sheets/SheetsTestSupport.java`
- Modify: `src/test/java/bank2sheets/sheets/GoogleSheetsClientTest.java`
- Modify: `src/test/java/bank2sheets/MainCommandsTest.java`
- Validate: `src/test/java/bank2sheets/sheets/GoogleSheetsClientTest.java`, `src/test/java/bank2sheets/MainCommandsTest.java`

**Step 1: Establish expected behaviour**

- In `GoogleSheetsClient`:
  - Add a constant for the Sheets number-format pattern (`"dd/mm/yyyy"`) with a comment that this is the Sheets number-format syntax (`mm` = month), not a Java `DateTimeFormatter` pattern.
  - Add a private helper, e.g. `applyFechaFormat(String token, String sheet)`, that resolves `sheetIdOf(sheet)` and sends **one** `POST {API_BASE}/{spreadsheetId}:batchUpdate` whose body is a single `repeatCell` request:
    ```json
    {
      "requests": [{
        "repeatCell": {
          "range": {
            "sheetId": <sheetId>,
            "startRowIndex": 1,
            "startColumnIndex": 0,
            "endColumnIndex": 1
          },
          "cell": {
            "userEnteredFormat": {
              "numberFormat": { "type": "DATE", "pattern": "dd/mm/yyyy" }
            }
          },
          "fields": "userEnteredFormat.numberFormat"
        }
      }]
    }
    ```
    `startRowIndex: 1` skips the header row; omitting `endRowIndex` applies to all remaining rows of the tab (future rows included); `endColumnIndex: 1` restricts to column A. On non-2xx, `requireOk(response, "format fecha column")` throws `Bank2SheetsException` mentioning `format fecha column failed (HTTP <status>)`.
  - Call `applyFechaFormat(token, sheet)` from `prepareWrite` **after** `ensureHeader(token, sheet)` and before returning the token. `prepareWrite` is shared by `appendRows` and `prependRows`, so both paths get the format call before the visible write; `ensureSheet` already cached the sheet id (metadata or `duplicateSheet`/`addSheet` reply), so no extra metadata read is added. Empty row lists still return before `prepareWrite` (no HTTP calls).
  - Update the `GoogleSheetsClient`/`SheetRow` javadoc contracts that currently say display follows the spreadsheet locale / no number format is set in code.
- Tabs rejected by the header guard (legacy five-column `Cuenta` tabs, `Importe`-era tabs, six-column tabs) must still fail before any `repeatCell`, `insertDimension`, `PUT`, visible `:append`, or `_sync` append.
- When a tab is newly created, the `repeatCell` range uses the `sheetId` returned in the creation reply (`replies[0].duplicateSheet/addSheet.properties.sheetId`), matching the existing `sheetIdOf` contract.
- `FakeHttp` test infrastructure: response map is keyed by path+query only, so tests cannot stub a successful format call followed by a failing `insertDimension` on the same `/sheet-1:batchUpdate` path. Add a minimal additive sequenced-response capability to `FakeHttp`, e.g.:
  - `private final Map<String, Deque<Response>> sequences = new HashMap<>();`
  - `public void stubSequence(String pathAndQuery, Response... responses)` (or a small overload/helper) that queues responses for a key; `exchange` polls the queue first when non-empty and otherwise falls back to the existing `responses` map. Existing map behaviour and all other tests stay unchanged.

**Step 2: Add or update validation**

- `SheetsTestSupport`:
  - `stubExistingMonth` (`:94-101`) must also stub `/sheet-1:batchUpdate` with `{"spreadsheetId":"sheet-1"}` so existing-tab `appendRows` tests let the format call succeed.
  - Optionally add a small helper to assert/pull the `repeatCell` batchUpdate requests by body containing `"repeatCell"` and to build the creation reply carrying a `sheetId` for both `duplicateSheet` and `addSheet` (e.g. sheetId 42 for the month duplicate and a distinct id for `_sync`), because `FakeHttp` can only return one body per path.
- `GoogleSheetsClientTest`:
  - Update existing request-count/order assertions for the extra `repeatCell` batchUpdate inserted in `prepareWrite` (after the header read/header append, before the visible write/insert):
    - `appendRowsWritesHeaderThenDataWithAmountsAsNumbers` (`:202`): 7 -> 8 requests; header append stays index 4; format at 5; visible append moves 5 -> 6; ledger append 6 -> 7.
    - `appendRowsRecordsTransactionIdsInHiddenLedger` (`:258`): 6 -> 7 requests; visible append 4 -> 5; ledger append 5 -> 6.
    - `appendRowsSkipsHeaderWhenAlreadyPresent` (`:321`): 6 -> 7 requests; visible append `get(4)` -> `get(5)`; POST count 3 -> 4 (token + format + visible append + ledger append).
    - `nonSuccessAppendThrows` (`:457`): add the `/sheet-1:batchUpdate` success stub so the failure still comes from the visible append.
    - `prependRowsInsertsRowsAtRowTwoAndWritesValues` (`:627`): 7 -> 8 requests; format at 4; insert 4 -> 5; update 5 -> 6; ledger append 6 -> 7.
    - `prependRowsWritesHeaderWhenMissing` (`:670`): 8 -> 9 requests; header append stays 4; format 5; insert 5 -> 6 (or find by `insertDimension` body); update/ledger shift accordingly.
    - `prependRowsNonSuccessInsertThrowsBeforeVisibleWrite` (`:735`): use `FakeHttp.stubSequence("/sheet-1:batchUpdate", <200 success>, <500 boom>)` so the format call succeeds and the **insert** call fails with `insert rows failed`; keep the assertions that no `PUT` and no `_sync` append happened.
    - Check the other tests in the file for index/count assumptions shifted by the new call (e.g. `prependRowsUsesCreatedSheetIdFromBatchUpdateReply`, header-rejection tests) and update them.
  - New coverage:
    - `appendRowsFormatsFechaColumnAsDdMmYyyy`: on an existing tab (`stubExistingMonth`), assert exactly one `repeatCell` batchUpdate whose `requests` array has size 1 and whose `range` is `{sheetId: <metadata id of the tab>, startRowIndex: 1, startColumnIndex: 0, endColumnIndex: 1}` with no `endRowIndex`, `cell.userEnteredFormat.numberFormat` is `{type: "DATE", pattern: "dd/mm/yyyy"}`, `fields` is `"userEnteredFormat.numberFormat"`, and the format request precedes the visible append and the `_sync` append. Header row/range assertions and the ISO `Fecha` payload of the append remain unchanged.
    - `prependRowsFormatsFechaColumnAsDdMmYyyy`: same format assertion on the prepend path (existing tab and/or the created-tab test using the creation reply's sheetId 42), occurring before `insertDimension` and the `PUT` update.
    - `appendRowsFormatFailureThrowsBeforeVisibleWrite`: on an existing tab, stub `/sheet-1:batchUpdate` 500 (no sequence needed); assert `Bank2SheetsException` with `format fecha column failed` and that no visible `:append` and no `_sync` append were sent. Optionally assert the same for `prependRows` (no `insertDimension`, no `PUT`, no ledger append).
    - Legacy-header rejection tests (`appendRowsRejectsFiveColumnHeaderWithCuenta`, `prependRowsRejectsLegacyHeader`): additionally assert no `repeatCell` request was sent.
- `MainCommandsTest`:
  - Sync tests with created month tabs: `enableBankingSyncCreatesOneTabPerMonthAndRoutesRows` (`:250`) and any other test that creates a month tab and then writes (`enableBankingSyncInsertsPayrollIntoNewMonthTab` `:658` already returns sheetId 42 for `duplicateSheet`). For `:250`, replace the plain `{"spreadsheetId":"sheet-1"}` batchUpdate stub with a creation reply that carries `sheetId` properties for `duplicateSheet` (and optionally `addSheet` for `_sync`) so the new `repeatCell` can resolve the created sheet id. Update its creation-request assertions to filter batchUpdate bodies by action (`duplicateSheet`/`addSheet`) instead of assuming every batchUpdate body is a creation, and update the expected batchUpdate counts: first run 3 creation bodies + 2 `repeatCell` = 5; second (0 rows appended) remains 5 (no visible write -> no format call).
  - Add/adjust one CLI assertion (e.g. in `enableBankingSyncAppendsThenIsIdempotent` or `enableBankingSyncProtectsClosedMonthsAfterAppend`) that a sync writing to a month tab sends the `repeatCell` with `dd/mm/yyyy` before its visible append, and that a duplicate-only sync (0 appended) sends no `repeatCell`.
  - Existing tests that use `stubMonthSheet`/`stubLedger` already stub `/sheet-1:batchUpdate` and metadata sheetIds, so the format call succeeds without further changes; verify any test asserting batchUpdate bodies/counts still passes.

**Step 3: Write minimal implementation**

- `GoogleSheetsClient`: add the pattern constant, `applyFechaFormat`, call it in `prepareWrite` after `ensureHeader`, update class/method javadoc (`appendRows`, `prependRows`, top-level layout comment) to state the fixed `dd/mm/yyyy` display format, locale/template independence, and format-before-write ordering. Keep the append-only/payroll-prepend mechanics and all existing requests unchanged.
- `FakeHttp`: add the sequenced-response support described above (additive only).
- Test fixtures/assertions as described in Step 2. Do not change production `Main`, `SheetRow.values()`, ranges, header guard, dedupe, or protection code.

**Step 4: Run test to verify pass**

Run: `.\scripts\mvn.ps1 test '-Dtest=GoogleSheetsClientTest,MainCommandsTest'` (owner: agent)
Expected: `BUILD SUCCESS`; all targeted tests green, including the new format-shape/order/failure tests and unchanged idempotency (`appended 0 new row(s)` on repeat sync with no write calls).

**Step 5: Commit**

```powershell
git add src/main/java/bank2sheets/sheets/GoogleSheetsClient.java src/test/java/bank2sheets/http/FakeHttp.java src/test/java/bank2sheets/sheets/SheetsTestSupport.java src/test/java/bank2sheets/sheets/GoogleSheetsClientTest.java src/test/java/bank2sheets/MainCommandsTest.java
git commit -m "feat: format Fecha column as dd/mm/yyyy"
```

---

### Task 2: Record the decision in ADR/docs and run the full validation gate

**Objective:** The `dd/mm/yyyy` display contract is documented in user docs, architecture invariants, ADR-0008 and AI status/log memory, and the full suite plus coverage gate pass.

**Files:**
- Modify: `docs/ai/decisions/ADR-0008-four-column-layout-hidden-dedupe-ledger.md`
- Modify: `docs/ai/architecture.md`
- Modify: `docs/ai/README.md`
- Modify: `README.md`
- Modify: `docs/ai/logs/2026-12.md`
- Validate: `README.md`, `docs/ai/architecture.md`, `docs/ai/README.md`, `docs/ai/decisions/ADR-0008-four-column-layout-hidden-dedupe-ledger.md`, `docs/ai/logs/2026-12.md`

**Step 1: Establish expected behaviour**

- `ADR-0008` gains a dated amendment (2026-12-14) that supersedes only the locale-dependent display part of the 2026-11-18 amendment: `Fecha` remains a date-typed cell sent as ISO `yyyy-MM-dd` under `USER_ENTERED`, but the app now enforces the `dd/mm/yyyy` number format on column A data rows of every month tab it writes to (new and existing, via `repeatCell` before the visible write, `fields: userEnteredFormat.numberFormat`), overriding the spreadsheet locale and any template column-A format (ADR-0010 interplay). Keep original text as history. Note that existing literal-text `DD/MM/YYYY` rows are untouched and no row migration runs; note the new formatting `batchUpdate` does not rewrite row values.
- `docs/ai/architecture.md`: replace the "display per spreadsheet locale; no number format or locale set in code" wording in the sheet-layout invariants (`:56`, `:64`) with the fixed `dd/mm/yyyy` contract and the format-before-write ordering / failure-safety invariant; state the extra formatting write is not a row mutation and does not broaden `prependRows`' writer exception.
- `docs/ai/README.md`: update the status wording for `Fecha` (date-typed cell, app-enforced `dd/mm/yyyy` display) without rewriting unrelated history.
- `README.md` (`Google Sheets layout`, around `:256`): replace the "display follows the spreadsheet locale (e.g. `dd/mm/aaaa`); no number format or locale is set in code" sentence with: the app sets the `Fecha` column to `dd/mm/yyyy` (e.g. `24/12/2025`, `05/01/2026`) on every write to a month tab, including existing tabs, independent of spreadsheet locale/template; cells remain date-typed; old text-date rows are not migrated.
- `docs/ai/logs/2026-12.md`: append a short dated entry for the change and validation results (preserve any pre-existing uncommitted edits in that file; stage selectively only if the owner agrees, otherwise leave the file's unrelated changes unstaged).

**Step 2: Update validation by review**

- Review/sweep for stale claims with e.g.:
  `Select-String -Path README.md,AGENTS.md,docs\ai\architecture.md,docs\ai\README.md -Pattern 'follows the spreadsheet locale|no number format|display per sheet locale|display follows'`
  Expected: only historical ADR text (in `docs/ai/decisions/`) still mentions the old locale-dependent behaviour; current-state docs describe the fixed format.
- Confirm no current-state doc claims `Fecha` is written as text/`RAW`.

**Step 3: Run full validation**

- Run: `.\scripts\mvn.ps1 test` (owner: agent)
- Expected: `BUILD SUCCESS`, 0 failures/errors, JaCoCo line coverage gate ≥ 80%.
- Run: `git diff --check` (owner: agent)
- Expected: no whitespace errors.

**Step 4: Human validation (real spreadsheet, not run by the agent)**

1. Use a disposable spreadsheet (or the real one) with a template/locale whose column A date display is not `dd/mm/yyyy` if possible, plus at least one pre-existing month tab.
2. Run `.\scripts\run.ps1 sync` (with new rows for the tab; each sync spends one bank access, run at most twice).
   Expected: data cells in `Fecha` display `dd/mm/yyyy` (e.g. `24/12/2025`, `05/01/2026`), `=ISNUMBER` on a `Fecha` cell is TRUE, the pre-existing tab's row values are not rewritten, header/other columns/`_sync` unchanged; a second sync reports `appended 0 new row(s)` and sends no `repeatCell`/visible writes.

**Step 5: Commit**

```powershell
git add docs/ai/decisions/ADR-0008-four-column-layout-hidden-dedupe-ledger.md docs/ai/architecture.md docs/ai/README.md README.md
git commit -m "docs: record fixed dd/mm/yyyy Fecha display format"
```

If `docs/ai/logs/2026-12.md` has no unrelated changes at commit time, include it in the commit; otherwise commit only the log hunk/entry after owner confirmation.

## Validation summary

| Validation | Owner | Command / procedure | Expected |
| --- | --- | --- | --- |
| Targeted unit + CLI tests | agent | `.\scripts\mvn.ps1 test '-Dtest=GoogleSheetsClientTest,MainCommandsTest'` | BUILD SUCCESS, new format tests green |
| Full suite + JaCoCo gate | agent | `.\scripts\mvn.ps1 test` | BUILD SUCCESS, ≥ 80 % line coverage |
| Whitespace check | agent | `git diff --check` | clean |
| Real spreadsheet smoke | human | `.\scripts\run.ps1 sync` (≤ 2 runs) per Task 2 Step 4 | `Fecha` displays `dd/mm/yyyy`, date-typed, existing tab formatted on write, 0 rows on repeat |
