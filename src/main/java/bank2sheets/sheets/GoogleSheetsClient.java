package bank2sheets.sheets;

import bank2sheets.Bank2SheetsException;
import bank2sheets.config.SheetsConfig;
import bank2sheets.http.HttpExchange;
import bank2sheets.http.HttpExchange.Response;
import bank2sheets.http.JsonSupport;
import bank2sheets.http.RealHttpExchange;
import bank2sheets.http.Rs256Jwt;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonSyntaxException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Google Sheets client backed by a service account (JWT bearer grant). No Google
 * client library: the JDK's {@link java.net.http.HttpClient}/{@link Signature} plus the already
 * installed Gson cover HTTP, RS256 JWT signing, and JSON (ponytail: stdlib rung 3
 * and installed-dependency rung 5; a Google API client would pull a large
 * dependency tree for two endpoints). Tests drive the {@link HttpExchange} seam
 * with an in-memory fake, so no real Google API call happens outside manual owner
 * validation.
 *
 * <p>{@link #verifyReadOnly()} is the read-only preflight used by the
 * {@code doctor} command: it performs only token, metadata, and header GETs and
 * never creates tabs or writes values.
 *
 * <p>Target layout: one tab per month titled with the Spanish month name and
 * year (e.g. {@code Noviembre 2026}), columns A..D:
 * {@code Fecha, Movimientos, Descripción, Categoría}. A missing month tab is
 * created as a full duplicate of the spreadsheet's first sheet (values,
 * formulas, formats, widths, frozen rows, validations) when that first sheet is
 * a dedicated template — any tab that is neither a month tab nor the
 * {@code _sync} ledger — inserted at the end of the spreadsheet so the template
 * stays first; when the first sheet is itself a month tab or {@code _sync}, the
 * tab falls back to a bare {@code addSheet} creation and the canonical header
 * is written when missing. The visible row write uses
 * {@code valueInputOption=USER_ENTERED}: {@code Fecha} is sent as ISO
 * {@code yyyy-MM-dd} and parsed into a date-typed cell whose display is pinned
 * to {@code dd/mm/yyyy} by a {@code repeatCell} number-format write before
 * every visible write (locale- and template-independent), while
 * {@code Descripción}/{@code Categoría} are
 * apostrophe-escaped by {@link SheetRow} so formula-like or number/date-like
 * text stays literal; amounts sent as JSON numbers become numeric cells (non-string
 * JSON values are not parsed even under {@code USER_ENTERED}). Each visible
 * batch is sorted by {@code Fecha} ascending (stable, so same-date rows keep
 * the caller's input order — the caller supplies reverse provider order). The header row is written once per tab when missing, with
 * {@code valueInputOption=RAW}; a tab whose existing header does not match the
 * four expected cells (e.g. a legacy {@code Importe}-era header) fails
 * fast with a reset instruction instead of being migrated. The header guard
 * probes only {@code A1:D1}: owner-managed columns beyond D (E and later) are
 * ignored and never read or written. Normal visible rows do not use
 * {@code values.append}: because a template-duplicated tab carries blank
 * {@code A:D} rows with formulas in {@code E+}, an append would land after the
 * template block; instead {@link #appendRows} reads {@code A2:D} to locate the
 * first free {@code A:D} row and writes there with {@code values.update}, so
 * template formulas/formatting in {@code E+} stay untouched and no populated
 * row is ever rewritten. Existing rows
 * written by older versions as {@code DD/MM/YYYY} text stay text: the
 * existing-row reads are the {@code A1:D1} header check and the {@code A2:D}
 * free-row scan, so a matching
 * four-column header with older text-date rows is accepted and no row
 * migration runs. Dedupe uses a
 * hidden {@code _sync} helper tab
 * ({@code Tab | TransactionId}): ids are read once per client instance and a
 * transaction id is recorded there only after its visible row was appended
 * successfully, so a failed ledger append may duplicate rows on a later run but
 * never loses them. Completed month tabs are warning-protected on demand
 * ({@link #protectCompletedMonths}); current and future tabs are left editable.
 *
 * <p>{@link #prependRows} is the payroll row-2 write path: it inserts new rows
 * at row 2 (shifting existing rows down) instead of writing into the first
 * free {@code A:D} row, for payroll rows that must sit above the month's
 * existing rows. It reuses the same header guard and the same
 * ledger-after-visible-write order as {@link #appendRows}.
 * </p>
 */
public final class GoogleSheetsClient {

    private static final String API_BASE = "https://sheets.googleapis.com/v4/spreadsheets";
    private static final String TOKEN_URI = "https://oauth2.googleapis.com/token";
    private static final String SCOPE = "https://www.googleapis.com/auth/spreadsheets";
    private static final String RANGE_SUFFIX = "!A1:D";
    /** Update range for {@link #prependRows}: the written rows start at row 2. */
    private static final String UPDATE_RANGE_SUFFIX = "!A2:D";

    /**
     * Read range for {@link #nextDataRow}: the data area below the header, used
     * to locate the first free {@code A:D} row (template rows with formulas in
     * {@code E+} show up as blank {@code A:D} cells here).
     */
    private static final String DATA_READ_RANGE_SUFFIX = "!A2:D";

    /** Probe range for {@link #prependRows}: the first data row, to decide insert vs direct write. */
    private static final String ROW2_RANGE_SUFFIX = "!A2:D2";

    private static final String HEADER_RANGE_SUFFIX = "!A1:D1";
    private static final String RAW = "RAW";
    /** Visible rows: USER_ENTERED parses the ISO Fecha into a date cell; escaped text stays literal. */
    private static final String USER_ENTERED = "USER_ENTERED";
    /**
     * Sheets number-format pattern for the {@code Fecha} column. This is the
     * Sheets number-format syntax (lowercase {@code mm} = month), not a Java
     * {@link java.time.format.DateTimeFormatter} pattern.
     */
    private static final String FECHA_PATTERN = "dd/mm/yyyy";
    /** Hidden helper tab that records appended transaction ids for dedupe. */
    private static final String HELPER_TITLE = "_sync";
    /** Header row of the helper tab; data starts at row 2. */
    private static final List<Object> HELPER_HEADER = List.<Object>of("Tab", "TransactionId");

    private static final String HELPER_READ_RANGE_SUFFIX = "!A:B";
    private static final String HELPER_APPEND_RANGE_SUFFIX = "!A2:B";
    /** Header row; order must match {@link SheetRow#values()} (columns A..D). */
    private static final List<Object> HEADER_VALUES =
            List.<Object>of("Fecha", "Movimientos", "Descripción", "Categoría");

    private static final Gson GSON = new Gson();
    /** Fields expression for the protection pass: sheet ids, titles, and existing protected ranges. */
    private static final String PROTECTION_FIELDS = "?fields=sheets(properties(sheetId,title),protectedRanges)";
    /** Fields expression for the lazy metadata read: first sheet id/title plus all tab titles. */
    private static final String SHEET_METADATA_FIELDS = "?fields=sheets.properties(sheetId,title)";
    /** Description set on every warning-only protection added to a completed month tab. */
    private static final String PROTECTION_DESCRIPTION = "Mes cerrado: aviso antes de editar";
    /** Spanish month names for tab titles; index 0 = January. Locale-independent by design. */
    private static final List<String> SPANISH_MONTHS = List.of(
            "Enero",
            "Febrero",
            "Marzo",
            "Abril",
            "Mayo",
            "Junio",
            "Julio",
            "Agosto",
            "Septiembre",
            "Octubre",
            "Noviembre",
            "Diciembre");

    private final SheetsConfig config;
    private final HttpExchange http;
    private String accessToken;
    /** Titles of the spreadsheet tabs; null until the first metadata read. */
    private Set<String> sheetTitles;
    /** Sheet ids by tab title; populated from the metadata read and create replies. */
    private final Map<String, Integer> sheetIds = new HashMap<>();
    /** Sheet id of the first sheet (the template candidate); -1 until the first metadata read. */
    private int firstSheetId = -1;
    /** Title of the first sheet; null until the first metadata read. */
    private String firstSheetTitle;
    /** Appended transaction ids per tab title; null until the first ledger read. */
    private Map<String, Set<String>> ledger;

    public GoogleSheetsClient(SheetsConfig config, HttpExchange http) {
        this.config = config;
        this.http = http;
    }

    /** Base URL of the spreadsheet's API endpoints. */
    private String spreadsheetUrl() {
        return API_BASE + "/" + config.spreadsheetId();
    }

    /** Standard JSON request headers: bearer auth plus JSON content type. */
    private static Map<String, String> jsonHeaders(String token) {
        return Map.of("Authorization", "Bearer " + token, "Content-Type", "application/json");
    }

    /** Authorization-only request headers for GET/metadata calls. */
    private static Map<String, String> authHeaders(String token) {
        return Map.of("Authorization", "Bearer " + token);
    }

    /** Builds a client backed by the shared {@link RealHttpExchange}; fails fast when env config is missing. */
    public static GoogleSheetsClient create(SheetsConfig config) {
        if (config.serviceAccountB64().isBlank()) {
            throw new Bank2SheetsException("GOOGLE_SERVICE_ACCOUNT_B64 must be set (base64 service account JSON)");
        }
        if (config.spreadsheetId().isBlank()) {
            throw new Bank2SheetsException("GOOGLE_SPREADSHEET_ID must be set (target spreadsheet id)");
        }
        return new GoogleSheetsClient(config, new RealHttpExchange());
    }

    /**
     * Ensures the month tab for {@code month} exists (creating it at the end of
     * the spreadsheet when missing), without touching existing tab order.
     * Callers that need several tabs created in chronological order should call
     * this for each month in ascending {@code YearMonth} order before any write.
     */
    public void ensureMonthTab(YearMonth month) {
        ensureSheet(tabTitle(month));
    }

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

    /**
     * Returns the transaction ids already recorded for the month tab in the
     * hidden {@code _sync} ledger, as a mutable copy the caller can extend
     * with in-run ids.
     */
    public Set<String> existingTransactionIds(YearMonth month) {
        String sheet = tabTitle(month);
        ensureSheet(sheet);
        return new HashSet<>(ledger().getOrDefault(sheet, Set.of()));
    }

    /**
     * Writes the given rows into the month tab's first free {@code A:D} rows in
     * one batch, sorted by {@code Fecha} ascending (stable sort: same-date rows
     * keep input order; the caller's list is not mutated). The first free row
     * is located by reading {@code A2:D} and taking the row after the last row
     * with any non-empty cell (row 2 when the tab has no data yet; the row
     * after the payroll row when one sits at row 2), so template-duplicated
     * tabs fill their blank {@code A:D} template rows instead of appending
     * after the template block. The visible rows are written with
     * {@code values.update} and {@code valueInputOption=USER_ENTERED}:
     * {@code Fecha} is sent as ISO {@code yyyy-MM-dd} and parsed into a
     * date-typed cell whose display is pinned to {@code dd/mm/yyyy} by a
     * {@code repeatCell} number-format write before the write (locale- and
     * template-independent), while {@code Descripción}/{@code Categoría} are
     * apostrophe-escaped by {@link SheetRow} so formula-like or number/date-like
     * text stays literal. Only columns {@code A:D} are read and written:
     * template formulas/formatting in {@code E+} stay untouched and populated
     * rows are never rewritten. When the tab has no header yet, the header row
     * is written first with {@code valueInputOption=RAW} so a fresh tab gets
     * the expected columns. A tab whose existing header does not match the four
     * expected cells (e.g. a legacy {@code Importe}-era header) fails fast with
     * a reset instruction; nothing is written to it. Existing rows written by
     * older versions as {@code DD/MM/YYYY} text stay text: the existing-row
     * reads are the {@code A1:D1} header check and the {@code A2:D} free-row
     * scan, so a matching four-column header with older text-date rows is
     * accepted and no row migration runs. Empty input does nothing (no HTTP
     * calls). After the visible write succeeds, one
     * {@code [Tab, TransactionId]} pair per row is appended to the hidden
     * {@code _sync} ledger (also {@code RAW}) and only then added to the
     * in-memory cache; a failed ledger append throws before the cache is
     * updated.
     */
    public void appendRows(YearMonth month, List<SheetRow> rows) {
        if (rows.isEmpty()) {
            return;
        }
        String sheet = tabTitle(month);
        String token = prepareWrite(sheet);
        List<SheetRow> sorted = sortedByFecha(rows);
        int startRow = nextDataRow(token, sheet);
        String range = quoted(sheet) + "!A" + startRow + ":D" + (startRow + sorted.size() - 1);
        updateValues(
                token,
                range,
                USER_ENTERED,
                toValuesJson(sorted.stream().map(SheetRow::values).toList()));
        appendLedger(token, sheet, sorted);
    }

    /**
     * Writes the given payroll rows at row 2 of the month tab, sorted by
     * {@code Fecha} ascending (stable sort: same-date rows keep input order;
     * the caller's list is not mutated). This is the payroll row-2 write path,
     * for payroll rows that must sit above the month's
     * existing rows. Before writing, the tab's first data row ({@code A2:D2})
     * is read: when it is missing or entirely blank, the rows are written
     * directly at {@code A2:D} with {@code values.update} (no
     * {@code insertDimension}, preserving template formatting/formulas in that
     * row); when row 2 already has data, one {@code insertDimension}
     * batchUpdate inserts {@code rows.size()} rows at index 1 (with
     * {@code inheritFromBefore=false}, so the inserted rows stay blank until
     * the update) and existing rows shift down. The header guard and the
     * ledger-after-visible-write order match {@link #appendRows}: the header
     * row is written first with {@code valueInputOption=RAW} when missing, a
     * legacy header fails fast before any insert or update, the {@code Fecha}
     * column is formatted as {@code dd/mm/yyyy} before the write, and the
     * {@code [Tab, TransactionId]} pairs are appended to the hidden
     * {@code _sync} ledger (also {@code RAW}) only after the visible update
     * succeeds, then added to the in-memory cache. If the insert succeeds but
     * the update fails, the inserted rows stay blank and no ledger entry is
     * recorded (the run exits 1); a retry inserts another row, so the owner
     * may need to remove the blank row. Empty input does nothing (no HTTP
     * calls).
     */
    public void prependRows(YearMonth month, List<SheetRow> rows) {
        if (rows.isEmpty()) {
            return;
        }
        String sheet = tabTitle(month);
        String token = prepareWrite(sheet);
        List<SheetRow> sorted = sortedByFecha(rows);
        String valuesJson = toValuesJson(sorted.stream().map(SheetRow::values).toList());
        if (!firstDataRowIsEmpty(token, sheet)) {
            insertRows(token, sheetIdOf(sheet), sorted.size());
        }
        updateValues(token, quoted(sheet) + UPDATE_RANGE_SUFFIX, USER_ENTERED, valuesJson);
        appendLedger(token, sheet, sorted);
    }

    /**
     * Ensures the month tab, the hidden ledger, and the canonical header exist,
     * pins the {@code Fecha} column number format, and returns the access token
     * for the visible write. Shared by {@link #appendRows} and
     * {@link #prependRows} so the header guard, the format-before-write order,
     * and the ledger-after-visible-write order cannot drift.
     */
    private String prepareWrite(String sheet) {
        ensureSheet(sheet);
        ledger();
        String token = accessToken();
        ensureHeader(token, sheet);
        applyFechaFormat(token, sheet);
        return token;
    }

    /**
     * Pins the {@code Fecha} column (column A, below the header row) of the
     * month tab to the {@link #FECHA_PATTERN} date format with one
     * {@code repeatCell} batchUpdate. Runs after the header guard and before
     * every visible write, so a legacy-header rejection sends no format write
     * and a format failure writes no row values. Only
     * {@code userEnteredFormat.numberFormat} is set (fields mask), so other
     * template formatting is preserved; the call is re-enforced on every
     * visible write (no caching) so owner edits are corrected on the next run.
     */
    private void applyFechaFormat(String token, String sheet) {
        JsonObject range = new JsonObject();
        range.addProperty("sheetId", sheetIdOf(sheet));
        range.addProperty("startRowIndex", 1);
        range.addProperty("startColumnIndex", 0);
        range.addProperty("endColumnIndex", 1);
        JsonObject numberFormat = new JsonObject();
        numberFormat.addProperty("type", "DATE");
        numberFormat.addProperty("pattern", FECHA_PATTERN);
        JsonObject userEnteredFormat = new JsonObject();
        userEnteredFormat.add("numberFormat", numberFormat);
        JsonObject cell = new JsonObject();
        cell.add("userEnteredFormat", userEnteredFormat);
        JsonObject repeatCell = new JsonObject();
        repeatCell.add("range", range);
        repeatCell.add("cell", cell);
        repeatCell.addProperty("fields", "userEnteredFormat.numberFormat");
        Response response = http.exchange(
                "POST",
                spreadsheetUrl() + ":batchUpdate",
                jsonHeaders(token),
                singleRequest("repeatCell", repeatCell).toString());
        requireOk(response, "format fecha column");
    }

    /** Rows sorted by {@code Fecha} ascending (stable; same-date rows keep input order). */
    private static List<SheetRow> sortedByFecha(List<SheetRow> rows) {
        return rows.stream().sorted(Comparator.comparing(SheetRow::fecha)).toList();
    }

    /**
     * Reads the tab's {@code A1:D1} header row (exactly the four written
     * columns; owner-managed columns beyond D are ignored and left untouched):
     * writes the canonical header with {@code valueInputOption=RAW} when
     * missing, or validates the four expected cells and fails fast with a reset
     * instruction on a mismatch (e.g. a legacy {@code Importe}-era header)
     * before anything is written to the tab.
     */
    private void ensureHeader(String token, String sheet) {
        String sheetPrefix = quoted(sheet);
        JsonArray headerRow = readFirstRow(token, sheetPrefix + HEADER_RANGE_SUFFIX);
        if (headerRow == null) {
            appendValues(token, sheetPrefix + RANGE_SUFFIX, RAW, toValuesJson(List.of(HEADER_VALUES)));
        } else {
            requireCanonicalHeader(sheet, headerRow);
        }
    }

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

    /** Fail-fast error for a tab whose header does not match the four expected cells. */
    private static Bank2SheetsException unexpectedHeader(String sheet) {
        return new Bank2SheetsException("Tab '" + sheet + "' has an unexpected header; this version "
                + "writes the four-column layout " + HEADER_VALUES + ". Delete or archive that tab "
                + "and the '_sync' tab (or use a fresh spreadsheet), then run sync again.");
    }

    /**
     * Appends one {@code [Tab, TransactionId]} pair per row to the hidden
     * {@code _sync} ledger ({@code RAW}) and only then adds the ids to the
     * in-memory cache; a failed ledger append throws before the cache is
     * updated.
     */
    private void appendLedger(String token, String sheet, List<SheetRow> sorted) {
        appendValues(
                token,
                quoted(HELPER_TITLE) + HELPER_APPEND_RANGE_SUFFIX,
                RAW,
                toValuesJson(sorted.stream()
                        .map(row -> List.<Object>of(sheet, row.transactionId()))
                        .toList()));
        ledger.computeIfAbsent(sheet, key -> new HashSet<>())
                .addAll(sorted.stream().map(SheetRow::transactionId).toList());
    }

    /**
     * Inserts {@code count} blank rows starting at row 2 of the sheet
     * ({@code startIndex=1}), shifting existing rows down;
     * {@code inheritFromBefore=false} keeps the inserted rows blank instead of
     * copying the row above.
     */
    private void insertRows(String token, int sheetId, int count) {
        JsonObject range = new JsonObject();
        range.addProperty("sheetId", sheetId);
        range.addProperty("dimension", "ROWS");
        range.addProperty("startIndex", 1);
        range.addProperty("endIndex", 1 + count);
        JsonObject insertDimension = new JsonObject();
        insertDimension.add("range", range);
        insertDimension.addProperty("inheritFromBefore", false);
        Response response = http.exchange(
                "POST",
                spreadsheetUrl() + ":batchUpdate",
                jsonHeaders(token),
                singleRequest("insertDimension", insertDimension).toString());
        requireOk(response, "insert rows");
    }

    /** Writes values into an A1 range with the given {@code valueInputOption}. */
    private void updateValues(String token, String range, String valueInputOption, String body) {
        Response response = http.exchange(
                "PUT", valuesUrl(range) + "?valueInputOption=" + valueInputOption, jsonHeaders(token), body);
        requireOk(response, "update values");
    }

    /**
     * Returns the tab's sheet id, from the metadata read or the create reply;
     * throws a clear error before any insert when the id cannot be resolved.
     */
    private int sheetIdOf(String title) {
        ensureSheetTitles();
        Integer sheetId = sheetIds.get(title);
        if (sheetId == null) {
            throw new Bank2SheetsException(
                    "Google Sheets tab '" + title + "' has no sheet id in the metadata/create reply");
        }
        return sheetId;
    }

    /**
     * Ensures a tab titled {@code title} exists: on first use, loads the
     * spreadsheet's tab metadata once ({@code ?fields=sheets.properties(sheetId,title)});
     * on a miss, creates the tab — a full duplicate of the first sheet when that
     * sheet is a dedicated template, otherwise a bare {@code addSheet} tab — and
     * caches it for the rest of the run.
     */
    private void ensureSheet(String title) {
        ensureSheetTitles();
        if (!sheetTitles.contains(title)) {
            createSheet(title, false);
        }
    }

    /** Loads the spreadsheet's tab metadata (ids, titles, count) once per client instance. */
    private void ensureSheetTitles() {
        if (sheetTitles != null) {
            return;
        }
        Response response =
                http.exchange("GET", spreadsheetUrl() + SHEET_METADATA_FIELDS, authHeaders(accessToken()), null);
        requireOk(response, "metadata");
        JsonObject spreadsheet = JsonSupport.parseObject(response.body());
        Set<String> loaded = new HashSet<>();
        int count = 0;
        if (spreadsheet.has("sheets")) {
            for (JsonElement sheet : spreadsheet.getAsJsonArray("sheets")) {
                JsonObject properties = sheet.getAsJsonObject().getAsJsonObject("properties");
                if (properties == null || !properties.has("title")) {
                    continue;
                }
                String title = properties.get("title").getAsString();
                if (count == 0) {
                    firstSheetTitle = title;
                    firstSheetId = properties.has("sheetId")
                            ? properties.get("sheetId").getAsInt()
                            : -1;
                }
                if (properties.has("sheetId")) {
                    sheetIds.put(title, properties.get("sheetId").getAsInt());
                }
                loaded.add(title);
                count++;
            }
        }
        sheetTitles = loaded;
    }

    /** Whether the first sheet is a dedicated template: not a month tab and not the {@code _sync} ledger. */
    private boolean isTemplateSheet() {
        return firstSheetId >= 0 && parseTabTitle(firstSheetTitle) == null && !HELPER_TITLE.equals(firstSheetTitle);
    }

    /**
     * Creates a tab: a bare {@code addSheet} batchUpdate ({@code hidden} adds
     * {@code "hidden": true}) for the {@code _sync} ledger and whenever the
     * first sheet is not a dedicated template; otherwise one
     * {@code duplicateSheet} batchUpdate that copies the first sheet (values,
     * formulas, formats, widths, frozen rows, validations) into the new tab,
     * inserted at the end of the spreadsheet so the template stays first.
     */
    private void createSheet(String title, boolean hidden) {
        JsonObject body;
        String action;
        if (hidden || !isTemplateSheet()) {
            JsonObject properties = new JsonObject();
            properties.addProperty("title", title);
            if (hidden) {
                properties.addProperty("hidden", true);
            }
            JsonObject addSheet = new JsonObject();
            addSheet.add("properties", properties);
            body = singleRequest("addSheet", addSheet);
            action = "add sheet";
        } else {
            JsonObject duplicateSheet = new JsonObject();
            duplicateSheet.addProperty("sourceSheetId", firstSheetId);
            duplicateSheet.addProperty("insertSheetIndex", sheetTitles.size());
            duplicateSheet.addProperty("newSheetName", title);
            body = singleRequest("duplicateSheet", duplicateSheet);
            action = "duplicate sheet";
        }
        Response response =
                http.exchange("POST", spreadsheetUrl() + ":batchUpdate", jsonHeaders(accessToken()), body.toString());
        requireOk(response, action);
        recordCreatedSheetId(title, action, response.body());
        sheetTitles.add(title);
    }

    /**
     * Records the new tab's sheet id from the batchUpdate reply
     * ({@code replies[0].addSheet/duplicateSheet.properties.sheetId}) so
     * {@link #sheetIdOf} can resolve it without a second metadata read; left
     * absent when the reply lacks it.
     */
    private void recordCreatedSheetId(String title, String action, String body) {
        if (body == null || body.isBlank()) {
            return;
        }
        JsonObject spreadsheet = JsonSupport.parseObject(body);
        if (!spreadsheet.has("replies") || spreadsheet.getAsJsonArray("replies").isEmpty()) {
            return;
        }
        JsonObject reply = spreadsheet.getAsJsonArray("replies").get(0).getAsJsonObject();
        String requestKey = "add sheet".equals(action) ? "addSheet" : "duplicateSheet";
        if (!reply.has(requestKey)) {
            return;
        }
        JsonObject created = reply.getAsJsonObject(requestKey);
        JsonObject properties = created.has("properties") ? created.getAsJsonObject("properties") : null;
        if (properties != null && properties.has("sheetId")) {
            sheetIds.put(title, properties.get("sheetId").getAsInt());
        }
    }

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

    /**
     * Adds warning-only whole-sheet protection to every completed month tab
     * (title parses as a Spanish month + year strictly before {@code currentMonth})
     * that has no protection yet; current and future month tabs are left
     * editable. Returns the number of protections added in this call; a tab
     * with any existing {@code protectedRanges} entry is skipped, so repeated
     * calls never duplicate a protection.
     */
    public int protectCompletedMonths(YearMonth currentMonth) {
        String token = accessToken();
        Response response = http.exchange("GET", spreadsheetUrl() + PROTECTION_FIELDS, authHeaders(token), null);
        requireOk(response, "metadata");
        JsonObject spreadsheet = JsonSupport.parseObject(response.body());
        JsonArray requests = new JsonArray();
        if (spreadsheet.has("sheets")) {
            for (JsonElement sheet : spreadsheet.getAsJsonArray("sheets")) {
                JsonObject properties = sheet.getAsJsonObject().getAsJsonObject("properties");
                if (properties == null) {
                    continue;
                }
                int sheetId = properties.get("sheetId").getAsInt();
                YearMonth month = parseTabTitle(JsonSupport.stringOrEmpty(properties, "title"));
                if (month == null || !month.isBefore(currentMonth)) {
                    continue;
                }
                JsonArray protectedRanges = sheet.getAsJsonObject().getAsJsonArray("protectedRanges");
                if (protectedRanges != null && !protectedRanges.isEmpty()) {
                    continue;
                }
                JsonObject range = new JsonObject();
                range.addProperty("sheetId", sheetId);
                JsonObject protectedRange = new JsonObject();
                protectedRange.addProperty("description", PROTECTION_DESCRIPTION);
                protectedRange.addProperty("warningOnly", true);
                protectedRange.add("range", range);
                JsonObject addProtectedRange = new JsonObject();
                addProtectedRange.add("protectedRange", protectedRange);
                requests.add(request("addProtectedRange", addProtectedRange));
            }
        }
        if (requests.isEmpty()) {
            return 0;
        }
        JsonObject body = new JsonObject();
        body.add("requests", requests);
        Response update = http.exchange("POST", spreadsheetUrl() + ":batchUpdate", jsonHeaders(token), body.toString());
        requireOk(update, "protect month");
        return requests.size();
    }

    /**
     * Parses a tab title as {@code <Spanish month> <four-digit year>}; returns
     * {@code null} for anything else (non-month tabs, malformed titles).
     */
    private static YearMonth parseTabTitle(String title) {
        int space = title.lastIndexOf(' ');
        if (space <= 0 || space == title.length() - 1) {
            return null;
        }
        String year = title.substring(space + 1);
        if (year.length() != 4 || !year.chars().allMatch(Character::isDigit)) {
            return null;
        }
        int monthIndex = SPANISH_MONTHS.indexOf(title.substring(0, space));
        if (monthIndex < 0) {
            return null;
        }
        return YearMonth.of(Integer.parseInt(year), monthIndex + 1);
    }

    /** Ensures the hidden {@code _sync} ledger tab exists, writing its header row when created. */
    private void ensureHelperSheet() {
        ensureSheetTitles();
        if (!sheetTitles.contains(HELPER_TITLE)) {
            createSheet(HELPER_TITLE, true);
            appendValues(accessToken(), quoted(HELPER_TITLE) + "!A1:B", RAW, toValuesJson(List.of(HELPER_HEADER)));
        }
    }

    /**
     * Loads the ledger ({@code tab title -> ids}) from one read of
     * {@code '_sync'!A:B}; blank rows and the {@code Tab} header row are skipped.
     */
    private Map<String, Set<String>> ledger() {
        if (ledger == null) {
            ensureHelperSheet();
            Map<String, Set<String>> loaded = new HashMap<>();
            JsonObject result = readValues(quoted(HELPER_TITLE) + HELPER_READ_RANGE_SUFFIX, accessToken());
            JsonArray values = result.has("values") ? result.getAsJsonArray("values") : new JsonArray();
            for (JsonElement row : values) {
                JsonArray cells = row.getAsJsonArray();
                String tab = stringAt(cells, 0);
                String id = stringAt(cells, 1);
                if (tab.isBlank() || id.isBlank() || HELPER_HEADER.get(0).equals(tab)) {
                    continue;
                }
                loaded.computeIfAbsent(tab, key -> new HashSet<>()).add(id);
            }
            ledger = loaded;
        }
        return ledger;
    }

    /** Serializes rows to the append body: {@code {"values": [[...]]}} with amounts as JSON numbers. */
    private static String toValuesJson(List<List<Object>> rows) {
        return GSON.toJson(Map.of("values", rows));
    }

    /** First row of the tab's header range, or {@code null} when the tab is empty. */
    private JsonArray readFirstRow(String token, String range) {
        JsonObject result = readValues(range, token);
        if (!result.has("values")) {
            return null;
        }
        JsonArray values = result.getAsJsonArray("values");
        return values.isEmpty() ? null : values.get(0).getAsJsonArray();
    }

    /** Cell text at {@code index}, or "" when the cell is missing or JSON null. */
    private static String stringAt(JsonArray row, int index) {
        if (index >= row.size() || row.get(index).isJsonNull()) {
            return "";
        }
        return row.get(index).getAsString();
    }

    /** True when the tab's first data row (A2:D2) is missing or all its cells are blank. */
    private boolean firstDataRowIsEmpty(String token, String sheet) {
        JsonArray row = readFirstRow(token, quoted(sheet) + ROW2_RANGE_SUFFIX);
        if (row == null) {
            return true;
        }
        return !rowHasData(row);
    }

    /**
     * Returns the first free {@code A:D} data row of the tab: one read of
     * {@code A2:D} (the area below the header), then the row after the last row
     * with any non-empty cell in {@code A:D}. Row 2 when the tab has no data
     * yet; the row after the payroll row when one sits at row 2. Entirely blank
     * rows (template rows whose {@code A:D} cells are empty while {@code E+}
     * holds formulas) count as no data, so normal rows fill them instead of
     * landing after the template block; populated rows are never rewritten.
     */
    private int nextDataRow(String token, String sheet) {
        JsonObject result = readValues(quoted(sheet) + DATA_READ_RANGE_SUFFIX, token);
        if (!result.has("values")) {
            return 2;
        }
        JsonArray values = result.getAsJsonArray("values");
        int lastRow = 1; // row 1 = header
        for (int i = 0; i < values.size(); i++) {
            if (rowHasData(values.get(i).getAsJsonArray())) {
                lastRow = i + 2; // values[0] is row 2
            }
        }
        return lastRow + 1;
    }

    /** True when any cell of the row is present and non-blank (missing cells and JSON null are empty). */
    private static boolean rowHasData(JsonArray row) {
        for (int i = 0; i < row.size(); i++) {
            if (!stringAt(row, i).isEmpty()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Obtains an OAuth access token via the service account JWT bearer grant
     * (RFC 7523) and caches it for the process lifetime; a token lasts ~1h and a
     * single sync run finishes in seconds.
     */
    private String accessToken() {
        if (accessToken != null) {
            return accessToken;
        }
        JsonObject serviceAccount = parseServiceAccount();
        String email = JsonSupport.stringOrEmpty(serviceAccount, "client_email");
        String privateKey = JsonSupport.stringOrEmpty(serviceAccount, "private_key");
        if (email.isBlank() || privateKey.isBlank()) {
            throw new Bank2SheetsException(
                    "GOOGLE_SERVICE_ACCOUNT_B64 is not a service account JSON " + "(missing client_email/private_key)");
        }
        String tokenUri = JsonSupport.stringOrEmpty(serviceAccount, "token_uri");
        if (tokenUri.isBlank()) {
            tokenUri = TOKEN_URI;
        }

        JsonObject header = new JsonObject();
        header.addProperty("alg", "RS256");
        header.addProperty("typ", "JWT");
        long now = Instant.now().getEpochSecond();
        JsonObject claims = new JsonObject();
        claims.addProperty("iss", email);
        claims.addProperty("scope", SCOPE);
        claims.addProperty("aud", tokenUri);
        claims.addProperty("iat", now);
        claims.addProperty("exp", now + 3600);
        String assertion = Rs256Jwt.encode(header.toString(), claims.toString(), privateKey);

        String form = "grant_type="
                + URLEncoder.encode("urn:ietf:params:oauth:grant-type:jwt-bearer", StandardCharsets.UTF_8)
                + "&assertion=" + URLEncoder.encode(assertion, StandardCharsets.UTF_8);
        Response response =
                http.exchange("POST", tokenUri, Map.of("Content-Type", "application/x-www-form-urlencoded"), form);
        if (!response.ok()) {
            throw new Bank2SheetsException(
                    "Google token request failed (HTTP " + response.status() + "): " + response.body());
        }
        JsonObject result = JsonSupport.parseObject(response.body());
        String token = JsonSupport.stringOrEmpty(result, "access_token");
        if (token.isBlank()) {
            throw new Bank2SheetsException("Google token request returned no access_token: " + response.body());
        }
        accessToken = token;
        return accessToken;
    }

    private JsonObject parseServiceAccount() {
        String json;
        try {
            json = new String(Base64.getDecoder().decode(config.serviceAccountB64()), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            throw new Bank2SheetsException("GOOGLE_SERVICE_ACCOUNT_B64 is not valid base64", e);
        }
        try {
            return JsonSupport.parseObject(json);
        } catch (IllegalStateException | JsonSyntaxException e) {
            throw new Bank2SheetsException("GOOGLE_SERVICE_ACCOUNT_B64 is not a service account JSON object", e);
        }
    }

    /** Throws a descriptive {@link Bank2SheetsException} when a Sheets API call did not return 2xx. */
    private static void requireOk(Response response, String action) {
        if (!response.ok()) {
            throw new Bank2SheetsException(
                    "Google Sheets " + action + " failed (HTTP " + response.status() + "): " + response.body());
        }
    }

    private JsonObject readValues(String range, String token) {
        Response response = http.exchange("GET", valuesUrl(range), authHeaders(token), null);
        requireOk(response, "read");
        return JsonSupport.parseObject(response.body());
    }

    private void appendValues(String token, String range, String valueInputOption, String body) {
        Response response = http.exchange("POST", appendUrl(range, valueInputOption), jsonHeaders(token), body);
        requireOk(response, "append");
    }

    private String valuesUrl(String range) {
        // The range is pre-encoded by quoted(): spaces become %20 while the
        // apostrophe, ! and : stay literal (legal URI path characters). Do not use
        // URLEncoder: it would turn the range colon into %3A and spaces into +.
        return spreadsheetUrl() + "/values/" + range;
    }

    private String appendUrl(String range, String valueInputOption) {
        return valuesUrl(range) + ":append?valueInputOption=" + valueInputOption;
    }

    /** Quotes a tab title for use in an A1 range: {@code 'Agosto%202026'!A1:D}. */
    private static String quoted(String sheet) {
        return "'" + sheet.replace(" ", "%20") + "'";
    }

    /**
     * Tab title for a month: Spanish month name, space, four-digit year (e.g. {@code Agosto 2026}).
     * Also used by the {@code sync} summary to name month tabs in the appended-rows breakdown.
     */
    public static String tabTitle(YearMonth month) {
        return SPANISH_MONTHS.get(month.getMonthValue() - 1) + " " + month.getYear();
    }
}
