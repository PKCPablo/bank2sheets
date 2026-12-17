package bank2sheets.sheets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import bank2sheets.Bank2SheetsException;
import bank2sheets.config.SheetsConfig;
import bank2sheets.http.FakeHttp;
import bank2sheets.http.HttpExchange.Response;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * GoogleSheetsClient tests against the shared in-memory fake HTTP backend; no
 * real credentials or Google API calls are involved. The service account JSON is
 * a throwaway test key (see {@link SheetsTestSupport}) used only to exercise JWT
 * signing against the fake token endpoint.
 */
class GoogleSheetsClientTest {

    /** Fake backend with the token endpoint stubbed and a client built on it. */
    private static GoogleSheetsClient client(FakeHttp http) {
        SheetsTestSupport.stubToken(http);
        return new GoogleSheetsClient(SheetsTestSupport.config(), http);
    }

    @Test
    void existingTransactionIdsForExistingMonthReadsQuotedRange() {
        FakeHttp http = SheetsTestSupport.fakeHttp();
        SheetsTestSupport.stubSheetTitles(http, "Agosto 2026", "_sync");
        SheetsTestSupport.stubLedgerRead(http, """
                {"values":[["Tab","TransactionId"],["Agosto 2026","t1"],["Julio 2026","t9"],["Agosto 2026","t2"]]}
                """);
        GoogleSheetsClient client = client(http);

        assertEquals(Set.of("t1", "t2"), client.existingTransactionIds(YearMonth.of(2026, 8)));

        assertEquals(
                1,
                http.requests.stream()
                        .filter(r -> r.url().endsWith(SheetsTestSupport.SHEET_METADATA_PATH))
                        .count());
        assertTrue(http.requests.stream().noneMatch(r -> r.url().contains(":batchUpdate")));
    }

    @Test
    void existingTransactionIdsForMissingMonthCreatesSheetThenReads() {
        FakeHttp http = SheetsTestSupport.fakeHttp();
        SheetsTestSupport.stubSheetTitles(http, "Hoja 1");
        http.stub("/sheet-1:batchUpdate", "{\"spreadsheetId\":\"sheet-1\"}");
        http.stub("/sheet-1/values/'_sync'!A1:B:append?valueInputOption=RAW", "{\"spreadsheetId\":\"sheet-1\"}");
        http.stub("/sheet-1/values/'_sync'!A:B", "{}");
        GoogleSheetsClient client = client(http);

        assertTrue(client.existingTransactionIds(YearMonth.of(2026, 11)).isEmpty());

        // requests: 0=token, 1=metadata, 2=month duplicateSheet, 3=_sync addSheet, 4=_sync header append, 5=ledger read
        assertEquals(6, http.requests.size());
        FakeHttp.Request duplicate = http.requests.get(2);
        assertEquals("POST", duplicate.method());
        assertEquals("https://sheets.googleapis.com/v4/spreadsheets/sheet-1:batchUpdate", duplicate.url());
        JsonObject body = JsonParser.parseString(duplicate.body()).getAsJsonObject();
        JsonObject duplicateRequest =
                body.getAsJsonArray("requests").get(0).getAsJsonObject().getAsJsonObject("duplicateSheet");
        assertEquals(0, duplicateRequest.get("sourceSheetId").getAsInt());
        assertEquals("Noviembre 2026", duplicateRequest.get("newSheetName").getAsString());
        assertEquals(1, duplicateRequest.get("insertSheetIndex").getAsInt());
        assertEquals(1, body.getAsJsonArray("requests").size());
        FakeHttp.Request helperAddSheet = http.requests.get(3);
        JsonObject helperBody = JsonParser.parseString(helperAddSheet.body()).getAsJsonObject();
        JsonObject helperProperties = helperBody
                .getAsJsonArray("requests")
                .get(0)
                .getAsJsonObject()
                .getAsJsonObject("addSheet")
                .getAsJsonObject("properties");
        assertEquals("_sync", helperProperties.get("title").getAsString());
        assertEquals(true, helperProperties.get("hidden").getAsBoolean());
        FakeHttp.Request headerAppend = http.requests.get(4);
        assertEquals(
                "https://sheets.googleapis.com/v4/spreadsheets/sheet-1/values/'_sync'!A1:B:append?valueInputOption=RAW",
                headerAppend.url());
        assertEquals("{\"values\":[[\"Tab\",\"TransactionId\"]]}", headerAppend.body());
        FakeHttp.Request read = http.requests.get(5);
        assertEquals("https://sheets.googleapis.com/v4/spreadsheets/sheet-1/values/'_sync'!A:B", read.url());

        // Second month: metadata stays at one read, _sync is not re-created, only the month tab is.
        assertTrue(client.existingTransactionIds(YearMonth.of(2026, 12)).isEmpty());
        assertEquals(
                1,
                http.requests.stream()
                        .filter(r -> r.url().endsWith(SheetsTestSupport.SHEET_METADATA_PATH))
                        .count());
        FakeHttp.Request secondDuplicate = http.requests.get(6);
        assertEquals("POST", secondDuplicate.method());
        JsonObject secondBody = JsonParser.parseString(secondDuplicate.body()).getAsJsonObject();
        JsonObject secondRequest =
                secondBody.getAsJsonArray("requests").get(0).getAsJsonObject().getAsJsonObject("duplicateSheet");
        assertEquals(0, secondRequest.get("sourceSheetId").getAsInt());
        assertEquals("Diciembre 2026", secondRequest.get("newSheetName").getAsString());
        assertEquals(3, secondRequest.get("insertSheetIndex").getAsInt());
        assertEquals(
                3,
                http.requests.stream()
                        .filter(r -> r.url().contains(":batchUpdate"))
                        .count());
    }

    @Test
    void createsMonthTabByDuplicatingFirstSheet() {
        FakeHttp http = SheetsTestSupport.fakeHttp();
        SheetsTestSupport.stubSheetTitles(http, "Plantilla", "_sync");
        http.stub("/sheet-1:batchUpdate", "{\"spreadsheetId\":\"sheet-1\"}");
        http.stub("/sheet-1/values/'_sync'!A:B", "{}");
        GoogleSheetsClient client = client(http);

        assertTrue(client.existingTransactionIds(YearMonth.of(2026, 11)).isEmpty());

        FakeHttp.Request duplicate = http.requests.stream()
                .filter(r -> r.url().contains(":batchUpdate"))
                .findFirst()
                .orElseThrow();
        JsonObject duplicateRequest = JsonParser.parseString(duplicate.body())
                .getAsJsonObject()
                .getAsJsonArray("requests")
                .get(0)
                .getAsJsonObject()
                .getAsJsonObject("duplicateSheet");
        assertEquals(0, duplicateRequest.get("sourceSheetId").getAsInt());
        assertEquals("Noviembre 2026", duplicateRequest.get("newSheetName").getAsString());
        assertEquals(2, duplicateRequest.get("insertSheetIndex").getAsInt());
        // No addSheet body carries the month title.
        assertTrue(http.requests.stream()
                .filter(r -> r.url().contains(":batchUpdate"))
                .noneMatch(r -> r.body().contains("addSheet") && r.body().contains("Noviembre 2026")));
    }

    @Test
    void fallsBackToBareTabWhenFirstSheetIsAMonthTab() {
        FakeHttp http = SheetsTestSupport.fakeHttp();
        SheetsTestSupport.stubSheetTitles(http, "Octubre 2026");
        http.stub("/sheet-1:batchUpdate", "{\"spreadsheetId\":\"sheet-1\"}");
        http.stub("/sheet-1/values/'_sync'!A1:B:append?valueInputOption=RAW", "{\"spreadsheetId\":\"sheet-1\"}");
        http.stub("/sheet-1/values/'_sync'!A:B", "{}");
        GoogleSheetsClient client = client(http);

        assertTrue(client.existingTransactionIds(YearMonth.of(2026, 11)).isEmpty());

        FakeHttp.Request addSheet = http.requests.stream()
                .filter(r -> r.url().contains(":batchUpdate"))
                .findFirst()
                .orElseThrow();
        JsonObject properties = JsonParser.parseString(addSheet.body())
                .getAsJsonObject()
                .getAsJsonArray("requests")
                .get(0)
                .getAsJsonObject()
                .getAsJsonObject("addSheet")
                .getAsJsonObject("properties");
        assertEquals("Noviembre 2026", properties.get("title").getAsString());
        assertFalse(properties.has("hidden"));
    }

    @Test
    void fallsBackToBareTabWhenFirstSheetIsTheSyncLedger() {
        FakeHttp http = SheetsTestSupport.fakeHttp();
        SheetsTestSupport.stubSheetTitles(http, "_sync");
        http.stub("/sheet-1:batchUpdate", "{\"spreadsheetId\":\"sheet-1\"}");
        http.stub("/sheet-1/values/'_sync'!A:B", "{}");
        GoogleSheetsClient client = client(http);

        assertTrue(client.existingTransactionIds(YearMonth.of(2026, 11)).isEmpty());

        FakeHttp.Request addSheet = http.requests.stream()
                .filter(r -> r.url().contains(":batchUpdate"))
                .findFirst()
                .orElseThrow();
        JsonObject properties = JsonParser.parseString(addSheet.body())
                .getAsJsonObject()
                .getAsJsonArray("requests")
                .get(0)
                .getAsJsonObject()
                .getAsJsonObject("addSheet")
                .getAsJsonObject("properties");
        assertEquals("Noviembre 2026", properties.get("title").getAsString());
        assertFalse(properties.has("hidden"));
    }

    @Test
    void existingTransactionIdsIsEmptyWhenSheetHasNoData() {
        FakeHttp http = SheetsTestSupport.fakeHttp();
        SheetsTestSupport.stubSheetTitles(http, "Agosto 2026", "_sync");
        SheetsTestSupport.stubLedgerRead(http, "{}");
        GoogleSheetsClient client = client(http);

        assertTrue(client.existingTransactionIds(YearMonth.of(2026, 8)).isEmpty());
    }

    @Test
    void tokenRequestUsesJwtBearerGrantAndCachesToken() {
        FakeHttp http = SheetsTestSupport.fakeHttp();
        SheetsTestSupport.stubSheetTitles(http, "Agosto 2026", "_sync");
        SheetsTestSupport.stubLedgerRead(http, "{}");
        GoogleSheetsClient client = client(http);

        client.existingTransactionIds(YearMonth.of(2026, 8));
        client.existingTransactionIds(YearMonth.of(2026, 8));

        long tokenRequests = http.requests.stream()
                .filter(r -> r.url().equals("https://oauth2.googleapis.com/token"))
                .count();
        assertEquals(1, tokenRequests);
        FakeHttp.Request token = http.requests.get(0);
        assertEquals("POST", token.method());
        assertTrue(
                token.body().startsWith("grant_type=urn%3Aietf%3Aparams%3Aoauth%3Agrant-type%3Ajwt-bearer&assertion="));
        String assertion = token.body().substring(token.body().indexOf("assertion=") + "assertion=".length());
        assertEquals(3, assertion.split("\\.").length);
        FakeHttp.Request firstApiCall = http.requests.get(1);
        assertEquals("Bearer tok-123", firstApiCall.headers().get("Authorization"));
    }

    @Test
    void appendRowsWritesHeaderThenDataWithAmountsAsNumbers() {
        FakeHttp http = SheetsTestSupport.fakeHttp();
        SheetsTestSupport.stubExistingMonth(http, "Agosto 2026", "{}");
        http.stub(
                "/sheet-1/values/'Agosto%202026'!A1:D:append?valueInputOption=RAW", "{\"spreadsheetId\":\"sheet-1\"}");
        http.stub("/sheet-1/values/'_sync'!A2:B:append?valueInputOption=RAW", "{\"spreadsheetId\":\"sheet-1\"}");
        GoogleSheetsClient client = client(http);

        client.appendRows(
                YearMonth.of(2026, 8),
                List.of(
                        new SheetRow(LocalDate.of(2026, 8, 1), new BigDecimal("1200.50"), "Nomina", "t1", "Nómina"),
                        new SheetRow(LocalDate.of(2026, 8, 2), new BigDecimal("-3.20"), "Cafe", "t2", "Otros")));

        // requests: 0=token, 1=metadata, 2=ledger read, 3=header read, 4=header append,
        // 5=fecha format, 6=A2:D read, 7=data PUT, 8=ledger append
        assertEquals(9, http.requests.size());
        FakeHttp.Request headerAppend = http.requests.get(4);
        assertEquals("POST", headerAppend.method());
        assertTrue(headerAppend.url().endsWith(":append?valueInputOption=RAW"));
        assertEquals(SheetsTestSupport.HEADER_JSON, headerAppend.body());

        FakeHttp.Request dataUpdate = http.requests.get(7);
        assertEquals("PUT", dataUpdate.method());
        assertTrue(dataUpdate.url().endsWith("'Agosto%202026'!A2:D3?valueInputOption=USER_ENTERED"));
        String body = dataUpdate.body();
        assertFalse(body.contains("\"1200.50\""));
        JsonArray values = JsonParser.parseString(body).getAsJsonObject().getAsJsonArray("values");
        assertEquals(2, values.size());
        JsonArray first = values.get(0).getAsJsonArray();
        assertEquals("2026-08-01", first.get(0).getAsString());
        assertEquals(new BigDecimal("1200.50"), first.get(1).getAsBigDecimal());
        assertEquals("'Nomina", first.get(2).getAsString());
        assertEquals("'Nómina", first.get(3).getAsString());
        assertEquals(
                new BigDecimal("-3.20"), values.get(1).getAsJsonArray().get(1).getAsBigDecimal());
    }

    @Test
    void appendRowsEscapesTextColumnsAsLiteralText() {
        FakeHttp http = SheetsTestSupport.fakeHttp();
        SheetsTestSupport.stubExistingMonth(http, "Agosto 2026", SheetsTestSupport.HEADER_JSON);
        http.stub("/sheet-1/values/'_sync'!A2:B:append?valueInputOption=RAW", "{\"spreadsheetId\":\"sheet-1\"}");
        GoogleSheetsClient client = client(http);

        client.appendRows(
                YearMonth.of(2026, 8),
                List.of(new SheetRow(LocalDate.of(2026, 8, 1), new BigDecimal("100"), "=SUM(A1:A2)", "t1", "Otros")));

        FakeHttp.Request dataUpdate = http.requests.stream()
                .filter(r -> "PUT".equals(r.method()) && r.url().contains("'Agosto%202026'!A"))
                .findFirst()
                .orElseThrow();
        JsonArray first = JsonParser.parseString(dataUpdate.body())
                .getAsJsonObject()
                .getAsJsonArray("values")
                .get(0)
                .getAsJsonArray();
        assertEquals("2026-08-01", first.get(0).getAsString());
        assertEquals(new BigDecimal("100"), first.get(1).getAsBigDecimal());
        assertEquals("'=SUM(A1:A2)", first.get(2).getAsString());
        assertEquals("'Otros", first.get(3).getAsString());
    }

    @Test
    void appendRowsRecordsTransactionIdsInHiddenLedger() {
        FakeHttp http = SheetsTestSupport.fakeHttp();
        SheetsTestSupport.stubExistingMonth(http, "Agosto 2026", SheetsTestSupport.HEADER_JSON);
        http.stub("/sheet-1/values/'_sync'!A2:B:append?valueInputOption=RAW", "{\"spreadsheetId\":\"sheet-1\"}");
        GoogleSheetsClient client = client(http);

        client.appendRows(
                YearMonth.of(2026, 8),
                List.of(
                        new SheetRow(LocalDate.of(2026, 8, 1), new BigDecimal("100"), "Nomina", "t1", "Nómina"),
                        new SheetRow(LocalDate.of(2026, 8, 2), new BigDecimal("-3.20"), "Cafe", "t2", "Otros")));

        // requests: 0=token, 1=metadata, 2=ledger read, 3=header read, 4=fecha format,
        // 5=A2:D read, 6=visible PUT, 7=ledger append
        assertEquals(8, http.requests.size());
        FakeHttp.Request visibleUpdate = http.requests.get(6);
        assertEquals("PUT", visibleUpdate.method());
        assertTrue(visibleUpdate.url().endsWith("/values/'Agosto%202026'!A2:D3?valueInputOption=USER_ENTERED"));
        FakeHttp.Request ledgerAppend = http.requests.get(7);
        assertEquals(
                "https://sheets.googleapis.com/v4/spreadsheets/sheet-1/values/'_sync'!A2:B:append?valueInputOption=RAW",
                ledgerAppend.url());
        assertEquals("{\"values\":[[\"Agosto 2026\",\"t1\"],[\"Agosto 2026\",\"t2\"]]}", ledgerAppend.body());
    }

    @Test
    void ledgerAppendFailureThrowsAfterVisibleAppend() {
        FakeHttp http = SheetsTestSupport.fakeHttp();
        SheetsTestSupport.stubExistingMonth(http, "Agosto 2026", SheetsTestSupport.HEADER_JSON);
        http.stub(
                "/sheet-1/values/'_sync'!A2:B:append?valueInputOption=RAW", 500, "{\"error\":{\"message\":\"boom\"}}");
        GoogleSheetsClient client = client(http);

        Bank2SheetsException error = assertThrows(
                Bank2SheetsException.class,
                () -> client.appendRows(
                        YearMonth.of(2026, 8),
                        List.of(new SheetRow(
                                LocalDate.of(2026, 8, 1), new BigDecimal("100"), "Nomina", "t1", "Otros"))));
        assertTrue(error.getMessage().contains("append failed"));
        assertTrue(error.getMessage().contains("500"));
        // The visible row was written before the ledger append failed.
        assertTrue(http.requests.stream()
                .anyMatch(r -> "PUT".equals(r.method()) && r.url().contains("/values/'Agosto%202026'!A")));
    }

    @Test
    void appendRowsSortsRowsByDateAscending() {
        FakeHttp http = SheetsTestSupport.fakeHttp();
        SheetsTestSupport.stubExistingMonth(http, "Agosto 2026", SheetsTestSupport.HEADER_JSON);
        http.stub("/sheet-1/values/'_sync'!A2:B:append?valueInputOption=RAW", "{\"spreadsheetId\":\"sheet-1\"}");
        GoogleSheetsClient client = client(http);

        client.appendRows(
                YearMonth.of(2026, 8),
                List.of(
                        new SheetRow(LocalDate.of(2026, 8, 15), new BigDecimal("10"), "Tarde", "t-late", "Otros"),
                        new SheetRow(LocalDate.of(2026, 8, 2), new BigDecimal("20"), "Temprano", "t-early", "Otros"),
                        new SheetRow(LocalDate.of(2026, 8, 15), new BigDecimal("30"), "Tarde-2", "t-late-2", "Otros")));

        FakeHttp.Request dataUpdate = http.requests.stream()
                .filter(r -> "PUT".equals(r.method()) && r.url().contains("'Agosto%202026'!A"))
                .findFirst()
                .orElseThrow();
        JsonArray values =
                JsonParser.parseString(dataUpdate.body()).getAsJsonObject().getAsJsonArray("values");
        assertEquals("2026-08-02", values.get(0).getAsJsonArray().get(0).getAsString());
        assertEquals("2026-08-15", values.get(1).getAsJsonArray().get(0).getAsString());
        assertEquals("2026-08-15", values.get(2).getAsJsonArray().get(0).getAsString());
        // Stable sort: same-date rows keep their input order.
        assertEquals("'Tarde", values.get(1).getAsJsonArray().get(2).getAsString());
        assertEquals("'Tarde-2", values.get(2).getAsJsonArray().get(2).getAsString());
    }

    @Test
    void appendRowsSkipsHeaderWhenAlreadyPresent() {
        FakeHttp http = SheetsTestSupport.fakeHttp();
        SheetsTestSupport.stubExistingMonth(http, "Agosto 2026", SheetsTestSupport.HEADER_JSON);
        http.stub("/sheet-1/values/'_sync'!A2:B:append?valueInputOption=RAW", "{\"spreadsheetId\":\"sheet-1\"}");
        GoogleSheetsClient client = client(http);

        client.appendRows(
                YearMonth.of(2026, 8),
                List.of(new SheetRow(LocalDate.of(2026, 8, 1), new BigDecimal("100"), "Nomina", "t1", "Nómina")));

        // token + metadata + ledger read + header read + fecha format + A2:D read
        // + data PUT + ledger append (no header append)
        assertEquals(8, http.requests.size());
        // token, fecha format batchUpdate, ledger append (the visible write is a PUT)
        assertEquals(
                3, http.requests.stream().filter(r -> "POST".equals(r.method())).count());
        FakeHttp.Request dataUpdate = http.requests.get(6);
        assertEquals("PUT", dataUpdate.method());
        assertTrue(dataUpdate.url().endsWith("'Agosto%202026'!A2:D2?valueInputOption=USER_ENTERED"));
    }

    @Test
    void appendRowsFormatsFechaColumnAsDdMmYyyy() {
        FakeHttp http = SheetsTestSupport.fakeHttp();
        SheetsTestSupport.stubExistingMonth(http, "Agosto 2026", SheetsTestSupport.HEADER_JSON);
        http.stub("/sheet-1/values/'_sync'!A2:B:append?valueInputOption=RAW", "{\"spreadsheetId\":\"sheet-1\"}");
        GoogleSheetsClient client = client(http);

        client.appendRows(
                YearMonth.of(2026, 8),
                List.of(new SheetRow(LocalDate.of(2026, 8, 1), new BigDecimal("100"), "Nomina", "t1", "Nómina")));

        // Exactly one repeatCell batchUpdate, shaped for column A below the header.
        List<FakeHttp.Request> formatRequests = http.requests.stream()
                .filter(r -> r.body() != null && r.body().contains("repeatCell"))
                .toList();
        assertEquals(1, formatRequests.size());
        assertFechaFormatBody(formatRequests.get(0), 0);
        // The format call precedes the visible PUT and the _sync ledger append.
        FakeHttp.Request visibleUpdate = http.requests.stream()
                .filter(r -> "PUT".equals(r.method()) && r.url().contains("'Agosto%202026'!A"))
                .findFirst()
                .orElseThrow();
        FakeHttp.Request ledgerAppend = http.requests.stream()
                .filter(r -> r.url().endsWith("'_sync'!A2:B:append?valueInputOption=RAW"))
                .findFirst()
                .orElseThrow();
        assertTrue(http.requests.indexOf(formatRequests.get(0)) < http.requests.indexOf(visibleUpdate));
        assertTrue(http.requests.indexOf(formatRequests.get(0)) < http.requests.indexOf(ledgerAppend));
    }

    @Test
    void appendRowsFormatFailureThrowsBeforeVisibleWrite() {
        FakeHttp http = SheetsTestSupport.fakeHttp();
        SheetsTestSupport.stubExistingMonth(http, "Agosto 2026", SheetsTestSupport.HEADER_JSON);
        http.stub("/sheet-1:batchUpdate", 500, "{\"error\":{\"message\":\"boom\"}}");
        http.stub("/sheet-1/values/'_sync'!A2:B:append?valueInputOption=RAW", "{\"spreadsheetId\":\"sheet-1\"}");
        GoogleSheetsClient client = client(http);

        Bank2SheetsException error = assertThrows(
                Bank2SheetsException.class,
                () -> client.appendRows(
                        YearMonth.of(2026, 8),
                        List.of(new SheetRow(
                                LocalDate.of(2026, 8, 1), new BigDecimal("100"), "Nomina", "t1", "Otros"))));
        assertTrue(error.getMessage().contains("format fecha column failed"));
        assertTrue(error.getMessage().contains("500"));
        // No visible row and no ledger entry after a failed format call.
        assertTrue(http.requests.stream()
                .noneMatch(r -> "PUT".equals(r.method())
                        && r.url().endsWith("'Agosto%202026'!A2:D?valueInputOption=USER_ENTERED")));
        assertTrue(http.requests.stream().noneMatch(r -> r.url().endsWith("'_sync'!A2:B:append?valueInputOption=RAW")));
    }

    @Test
    void appendRowsAcceptsOwnerColumnsBeyondCategory() {
        FakeHttp http = SheetsTestSupport.fakeHttp();
        SheetsTestSupport.stubExistingMonth(http, "Agosto 2026", SheetsTestSupport.HEADER_JSON);
        http.stub("/sheet-1/values/'_sync'!A2:B:append?valueInputOption=RAW", "{\"spreadsheetId\":\"sheet-1\"}");
        GoogleSheetsClient client = client(http);

        client.appendRows(
                YearMonth.of(2026, 8),
                List.of(new SheetRow(LocalDate.of(2026, 8, 1), new BigDecimal("100"), "Nomina", "t1", "Otros")));

        // The guard probes exactly A1:D1 and the free-row scan reads exactly A2:D;
        // no request reads or writes column E+.
        assertTrue(http.requests.stream().anyMatch(r -> r.url().endsWith("'Agosto%202026'!A1:D1")));
        assertTrue(http.requests.stream().anyMatch(r -> r.url().endsWith("'Agosto%202026'!A2:D")));
        assertTrue(http.requests.stream().noneMatch(r -> r.url().contains("!A1:E1")));
        assertTrue(http.requests.stream().noneMatch(r -> r.url().contains("!A2:E")));
        // Visible PUT and _sync ledger append were both sent.
        FakeHttp.Request visibleUpdate = http.requests.stream()
                .filter(r -> "PUT".equals(r.method())
                        && r.url().endsWith("'Agosto%202026'!A2:D2?valueInputOption=USER_ENTERED"))
                .findFirst()
                .orElseThrow();
        JsonArray values =
                JsonParser.parseString(visibleUpdate.body()).getAsJsonObject().getAsJsonArray("values");
        assertEquals(1, values.size());
        assertEquals(4, values.get(0).getAsJsonArray().size());
        assertTrue(http.requests.stream().anyMatch(r -> r.url().endsWith("'_sync'!A2:B:append?valueInputOption=RAW")));
    }

    @Test
    void appendRowsWithEmptyDataAreaStartsAtRowTwo() {
        FakeHttp http = SheetsTestSupport.fakeHttp();
        SheetsTestSupport.stubExistingMonth(http, "Agosto 2026", SheetsTestSupport.HEADER_JSON);
        http.stub("/sheet-1/values/'_sync'!A2:B:append?valueInputOption=RAW", "{\"spreadsheetId\":\"sheet-1\"}");
        GoogleSheetsClient client = client(http);

        client.appendRows(
                YearMonth.of(2026, 8),
                List.of(new SheetRow(LocalDate.of(2026, 8, 1), new BigDecimal("100"), "Nomina", "t1", "Nómina")));

        FakeHttp.Request update = http.requests.stream()
                .filter(r -> "PUT".equals(r.method()))
                .findFirst()
                .orElseThrow();
        assertTrue(update.url().endsWith("'Agosto%202026'!A2:D2?valueInputOption=USER_ENTERED"));
    }

    @Test
    void appendRowsWithPayrollAtRowTwoStartsAtRowThree() {
        FakeHttp http = SheetsTestSupport.fakeHttp();
        SheetsTestSupport.stubExistingMonth(http, "Agosto 2026", SheetsTestSupport.HEADER_JSON);
        // Row 2 already holds the payroll row written by prependRows.
        http.stub(
                "/sheet-1/values/'Agosto%202026'!A2:D",
                "{\"values\":[[\"2026-08-27\",1599.8,\"'NÓMINA\",\"'Nómina\"]]}");
        http.stub("/sheet-1/values/'_sync'!A2:B:append?valueInputOption=RAW", "{\"spreadsheetId\":\"sheet-1\"}");
        GoogleSheetsClient client = client(http);

        client.appendRows(
                YearMonth.of(2026, 8),
                List.of(new SheetRow(LocalDate.of(2026, 8, 2), new BigDecimal("-3.20"), "Cafe", "t2", "Otros")));

        FakeHttp.Request update = http.requests.stream()
                .filter(r -> "PUT".equals(r.method()))
                .findFirst()
                .orElseThrow();
        // The populated payroll row is not rewritten: the write starts at row 3.
        assertTrue(update.url().endsWith("'Agosto%202026'!A3:D3?valueInputOption=USER_ENTERED"));
        JsonArray values =
                JsonParser.parseString(update.body()).getAsJsonObject().getAsJsonArray("values");
        assertEquals("2026-08-02", values.get(0).getAsJsonArray().get(0).getAsString());
    }

    @Test
    void appendRowsWithMultipleExistingRowsStartsAfterTheLastRow() {
        FakeHttp http = SheetsTestSupport.fakeHttp();
        SheetsTestSupport.stubExistingMonth(http, "Agosto 2026", SheetsTestSupport.HEADER_JSON);
        // Rows 2..4 already hold data (payroll at 2 plus two normal rows).
        http.stub("/sheet-1/values/'Agosto%202026'!A2:D", """
                {"values":[
                  ["2026-08-27",1599.8,"'NÓMINA","'Nómina"],
                  ["2026-08-01",-3.2,"'Cafe","'Otros"],
                  ["2026-08-02",-10,"'Tienda","'Otros"]
                ]}
                """);
        http.stub("/sheet-1/values/'_sync'!A2:B:append?valueInputOption=RAW", "{\"spreadsheetId\":\"sheet-1\"}");
        GoogleSheetsClient client = client(http);

        client.appendRows(
                YearMonth.of(2026, 8),
                List.of(new SheetRow(LocalDate.of(2026, 8, 3), new BigDecimal("5"), "Bar", "t3", "Otros")));

        FakeHttp.Request update = http.requests.stream()
                .filter(r -> "PUT".equals(r.method()))
                .findFirst()
                .orElseThrow();
        assertTrue(update.url().endsWith("'Agosto%202026'!A5:D5?valueInputOption=USER_ENTERED"));
    }

    @Test
    void appendRowsTreatsBlankTemplateRowsAsNoData() {
        FakeHttp http = SheetsTestSupport.fakeHttp();
        SheetsTestSupport.stubExistingMonth(http, "Agosto 2026", SheetsTestSupport.HEADER_JSON);
        // Template rows: row 2 has the payroll, rows 3..5 are blank A:D cells
        // (their E+ formulas are not part of the A2:D read).
        http.stub("/sheet-1/values/'Agosto%202026'!A2:D", """
                {"values":[
                  ["2026-08-27",1599.8,"'NÓMINA","'Nómina"],
                  ["","","",""],
                  [],
                  ["",null,"",""]
                ]}
                """);
        http.stub("/sheet-1/values/'_sync'!A2:B:append?valueInputOption=RAW", "{\"spreadsheetId\":\"sheet-1\"}");
        GoogleSheetsClient client = client(http);

        client.appendRows(
                YearMonth.of(2026, 8),
                List.of(new SheetRow(LocalDate.of(2026, 8, 2), new BigDecimal("-3.20"), "Cafe", "t2", "Otros")));

        FakeHttp.Request update = http.requests.stream()
                .filter(r -> "PUT".equals(r.method()))
                .findFirst()
                .orElseThrow();
        // Blank rows count as no data: the write fills the first free row (row 3).
        assertTrue(update.url().endsWith("'Agosto%202026'!A3:D3?valueInputOption=USER_ENTERED"));
    }

    @Test
    void appendRowsNeverReadsOrWritesBeyondColumnD() {
        FakeHttp http = SheetsTestSupport.fakeHttp();
        SheetsTestSupport.stubExistingMonth(http, "Agosto 2026", SheetsTestSupport.HEADER_JSON);
        http.stub(
                "/sheet-1/values/'Agosto%202026'!A2:D",
                "{\"values\":[[\"2026-08-27\",1599.8,\"'NÓMINA\",\"'Nómina\"]]}");
        http.stub("/sheet-1/values/'_sync'!A2:B:append?valueInputOption=RAW", "{\"spreadsheetId\":\"sheet-1\"}");
        GoogleSheetsClient client = client(http);

        client.appendRows(
                YearMonth.of(2026, 8),
                List.of(new SheetRow(LocalDate.of(2026, 8, 2), new BigDecimal("-3.20"), "Cafe", "t2", "Otros")));

        // Only A1:D1 (header) and A2:D (free-row scan) are read; the PUT covers
        // exactly A3:D3. No month-tab request touches column E+ or rewrites
        // populated rows.
        List<FakeHttp.Request> monthRequests = http.requests.stream()
                .filter(r -> r.url().contains("'Agosto%202026'!"))
                .toList();
        assertEquals(3, monthRequests.size());
        assertTrue(monthRequests.get(0).url().endsWith("'Agosto%202026'!A1:D1"));
        assertTrue(monthRequests.get(1).url().endsWith("'Agosto%202026'!A2:D"));
        assertTrue(monthRequests.get(2).url().endsWith("'Agosto%202026'!A3:D3?valueInputOption=USER_ENTERED"));
        FakeHttp.Request update = monthRequests.get(2);
        assertEquals("PUT", update.method());
    }

    @Test
    void appendRowsRejectsWrongFourCellHeader() {
        FakeHttp http = SheetsTestSupport.fakeHttp();
        SheetsTestSupport.stubExistingMonth(
                http, "Agosto 2026", "{\"values\":[[\"Fecha\",\"Descripción\",\"Importe\",\"Moneda\"]]}");
        http.stub("/sheet-1/values/'_sync'!A2:B:append?valueInputOption=RAW", "{\"spreadsheetId\":\"sheet-1\"}");
        GoogleSheetsClient client = client(http);

        Bank2SheetsException error = assertThrows(
                Bank2SheetsException.class,
                () -> client.appendRows(
                        YearMonth.of(2026, 8),
                        List.of(new SheetRow(
                                LocalDate.of(2026, 8, 1), new BigDecimal("100"), "Nomina", "t1", "Otros"))));
        assertTrue(error.getMessage().contains("unexpected header"));
        assertTrue(error.getMessage().contains("Fecha"));
        assertTrue(error.getMessage().contains("Movimientos"));
        assertTrue(error.getMessage().contains("Descripción"));
        assertTrue(error.getMessage().contains("Categoría"));
        assertTrue(error.getMessage().contains("_sync"));
        // Nothing was written to the tab and no format call was sent.
        assertTrue(http.requests.stream()
                .noneMatch(r -> "PUT".equals(r.method())
                        && r.url().endsWith("'Agosto%202026'!A2:D?valueInputOption=USER_ENTERED")));
        assertTrue(http.requests.stream().noneMatch(r -> r.url().endsWith("'_sync'!A2:B:append?valueInputOption=RAW")));
        assertTrue(http.requests.stream()
                .noneMatch(r -> r.body() != null && r.body().contains("repeatCell")));
    }

    @Test
    void appendRowsWithNoRowsDoesNothing() {
        FakeHttp http = SheetsTestSupport.fakeHttp();
        GoogleSheetsClient client = client(http);

        client.appendRows(YearMonth.of(2026, 8), List.of());

        assertTrue(http.requests.isEmpty());
    }

    @Test
    void createFailsFastWithoutServiceAccountConfig() {
        Bank2SheetsException error = assertThrows(
                Bank2SheetsException.class, () -> GoogleSheetsClient.create(new SheetsConfig("", "sheet-1")));
        assertTrue(error.getMessage().contains("GOOGLE_SERVICE_ACCOUNT_B64"));
    }

    @Test
    void createFailsFastWithoutSpreadsheetConfig() {
        Bank2SheetsException error = assertThrows(
                Bank2SheetsException.class,
                () -> GoogleSheetsClient.create(new SheetsConfig(SheetsTestSupport.serviceAccountB64(), "")));
        assertTrue(error.getMessage().contains("GOOGLE_SPREADSHEET_ID"));
    }

    @Test
    void invalidServiceAccountBase64Fails() {
        FakeHttp http = SheetsTestSupport.fakeHttp();
        GoogleSheetsClient client = new GoogleSheetsClient(new SheetsConfig("not-base64!!", "sheet-1"), http);

        Bank2SheetsException error =
                assertThrows(Bank2SheetsException.class, () -> client.existingTransactionIds(YearMonth.of(2026, 8)));
        assertTrue(error.getMessage().contains("GOOGLE_SERVICE_ACCOUNT_B64"));
    }

    @Test
    void serviceAccountWithoutCredentialsFails() {
        FakeHttp http = SheetsTestSupport.fakeHttp();
        String b64 =
                Base64.getEncoder().encodeToString("{\"type\":\"service_account\"}".getBytes(StandardCharsets.UTF_8));
        GoogleSheetsClient client = new GoogleSheetsClient(new SheetsConfig(b64, "sheet-1"), http);

        Bank2SheetsException error =
                assertThrows(Bank2SheetsException.class, () -> client.existingTransactionIds(YearMonth.of(2026, 8)));
        assertTrue(error.getMessage().contains("client_email"));
    }

    @Test
    void nonSuccessMetadataThrows() {
        FakeHttp http = SheetsTestSupport.fakeHttp();
        http.stub(SheetsTestSupport.SHEET_METADATA_PATH, 403, "{\"error\":{\"message\":\"permission denied\"}}");
        GoogleSheetsClient client = client(http);

        Bank2SheetsException error =
                assertThrows(Bank2SheetsException.class, () -> client.existingTransactionIds(YearMonth.of(2026, 8)));
        assertTrue(error.getMessage().contains("metadata failed"));
        assertTrue(error.getMessage().contains("403"));
    }

    @Test
    void nonSuccessCreateSheetThrows() {
        FakeHttp http = SheetsTestSupport.fakeHttp();
        SheetsTestSupport.stubSheetTitles(http, "Agosto 2026");
        http.stub("/sheet-1:batchUpdate", 500, "{\"error\":{\"message\":\"boom\"}}");
        GoogleSheetsClient client = client(http);

        Bank2SheetsException error =
                assertThrows(Bank2SheetsException.class, () -> client.existingTransactionIds(YearMonth.of(2026, 11)));
        assertTrue(error.getMessage().contains("add sheet failed"));
        assertTrue(error.getMessage().contains("500"));
    }

    @Test
    void nonSuccessDuplicateSheetThrows() {
        FakeHttp http = SheetsTestSupport.fakeHttp();
        SheetsTestSupport.stubSheetTitles(http, "Hoja 1");
        http.stub("/sheet-1:batchUpdate", 500, "{\"error\":{\"message\":\"boom\"}}");
        GoogleSheetsClient client = client(http);

        Bank2SheetsException error =
                assertThrows(Bank2SheetsException.class, () -> client.existingTransactionIds(YearMonth.of(2026, 11)));
        assertTrue(error.getMessage().contains("duplicate sheet failed"));
        assertTrue(error.getMessage().contains("500"));
    }

    @Test
    void nonSuccessReadThrows() {
        FakeHttp http = SheetsTestSupport.fakeHttp();
        SheetsTestSupport.stubSheetTitles(http, "Agosto 2026", "_sync");
        http.stub("/sheet-1/values/'_sync'!A:B", 403, "{\"error\":{\"message\":\"permission denied\"}}");
        GoogleSheetsClient client = client(http);

        Bank2SheetsException error =
                assertThrows(Bank2SheetsException.class, () -> client.existingTransactionIds(YearMonth.of(2026, 8)));
        assertTrue(error.getMessage().contains("403"));
    }

    @Test
    void nonSuccessVisibleUpdateThrows() {
        FakeHttp http = SheetsTestSupport.fakeHttp();
        SheetsTestSupport.stubSheetTitles(http, "Agosto 2026", "_sync");
        http.stub("/sheet-1:batchUpdate", "{\"spreadsheetId\":\"sheet-1\"}");
        http.stub("/sheet-1/values/'Agosto%202026'!A1:D1", SheetsTestSupport.HEADER_JSON);
        http.stub("/sheet-1/values/'Agosto%202026'!A2:D", "{}");
        http.stub(
                "/sheet-1/values/'Agosto%202026'!A2:D2?valueInputOption=USER_ENTERED",
                500, "{\"error\":{\"message\":\"boom\"}}");
        http.stub("/sheet-1/values/'_sync'!A:B", "{}");
        GoogleSheetsClient client = client(http);

        Bank2SheetsException error = assertThrows(
                Bank2SheetsException.class,
                () -> client.appendRows(
                        YearMonth.of(2026, 8),
                        List.of(new SheetRow(LocalDate.of(2026, 8, 1), new BigDecimal("1"), "Nomina", "t1", "Otros"))));
        assertTrue(error.getMessage().contains("update values failed"));
        assertTrue(error.getMessage().contains("500"));
        // No ledger entry after a failed visible write.
        assertTrue(http.requests.stream().noneMatch(r -> r.url().endsWith("'_sync'!A2:B:append?valueInputOption=RAW")));
    }

    @Test
    void protectCompletedMonthsWarnsOnWholeClosedSheet() {
        FakeHttp http = SheetsTestSupport.fakeHttp();
        SheetsTestSupport.stubProtectionMetadata(
                http, "{\"sheets\":[{\"properties\":{\"sheetId\":11,\"title\":\"Octubre 2026\"}}]}");
        http.stub("/sheet-1:batchUpdate", "{\"spreadsheetId\":\"sheet-1\"}");
        GoogleSheetsClient client = client(http);

        assertEquals(1, client.protectCompletedMonths(YearMonth.of(2026, 11)));

        assertEquals(
                1,
                http.requests.stream()
                        .filter(r -> r.url().contains(":batchUpdate"))
                        .count());
        FakeHttp.Request post = http.requests.stream()
                .filter(r -> r.url().contains(":batchUpdate"))
                .findFirst()
                .orElseThrow();
        assertEquals("POST", post.method());
        JsonObject protectedRange = JsonParser.parseString(post.body())
                .getAsJsonObject()
                .getAsJsonArray("requests")
                .get(0)
                .getAsJsonObject()
                .getAsJsonObject("addProtectedRange")
                .getAsJsonObject("protectedRange");
        assertEquals(true, protectedRange.get("warningOnly").getAsBoolean());
        assertEquals(11, protectedRange.getAsJsonObject("range").get("sheetId").getAsInt());
        assertFalse(protectedRange.getAsJsonObject("range").has("startRowIndex"));
        assertFalse(protectedRange.getAsJsonObject("range").has("startColumnIndex"));
    }

    @Test
    void protectCompletedMonthsSkipsCurrentAndFutureMonths() {
        FakeHttp http = SheetsTestSupport.fakeHttp();
        SheetsTestSupport.stubProtectionMetadata(
                http,
                "{\"sheets\":["
                        + "{\"properties\":{\"sheetId\":11,\"title\":\"Octubre 2026\"}},"
                        + "{\"properties\":{\"sheetId\":12,\"title\":\"Noviembre 2026\"}},"
                        + "{\"properties\":{\"sheetId\":13,\"title\":\"Diciembre 2026\"}}]}");
        http.stub("/sheet-1:batchUpdate", "{\"spreadsheetId\":\"sheet-1\"}");
        GoogleSheetsClient client = client(http);

        assertEquals(1, client.protectCompletedMonths(YearMonth.of(2026, 11)));

        String body = http.requests.stream()
                .filter(r -> r.url().contains(":batchUpdate"))
                .findFirst()
                .orElseThrow()
                .body();
        assertTrue(body.contains("\"sheetId\":11"));
        assertFalse(body.contains("\"sheetId\":12"));
        assertFalse(body.contains("\"sheetId\":13"));
    }

    @Test
    void protectCompletedMonthsIsIdempotentWhenAlreadyProtected() {
        FakeHttp http = SheetsTestSupport.fakeHttp();
        SheetsTestSupport.stubProtectionMetadata(
                http,
                "{\"sheets\":[{\"properties\":{\"sheetId\":11,\"title\":\"Octubre 2026\"},"
                        + "\"protectedRanges\":[{\"protectedRangeId\":7,\"warningOnly\":true}]}]}");
        GoogleSheetsClient client = client(http);

        assertEquals(0, client.protectCompletedMonths(YearMonth.of(2026, 11)));

        assertTrue(http.requests.stream().noneMatch(r -> r.url().contains(":batchUpdate")));
    }

    @Test
    void protectCompletedMonthsIgnoresNonMonthTabs() {
        FakeHttp http = SheetsTestSupport.fakeHttp();
        SheetsTestSupport.stubProtectionMetadata(
                http,
                "{\"sheets\":["
                        + "{\"properties\":{\"sheetId\":1,\"title\":\"_sync\"}},"
                        + "{\"properties\":{\"sheetId\":2,\"title\":\"Hoja 1\"}},"
                        + "{\"properties\":{\"sheetId\":11,\"title\":\"Octubre 2026\"}}]}");
        http.stub("/sheet-1:batchUpdate", "{\"spreadsheetId\":\"sheet-1\"}");
        GoogleSheetsClient client = client(http);

        assertEquals(1, client.protectCompletedMonths(YearMonth.of(2026, 11)));

        JsonArray requests = JsonParser.parseString(http.requests.stream()
                        .filter(r -> r.url().contains(":batchUpdate"))
                        .findFirst()
                        .orElseThrow()
                        .body())
                .getAsJsonObject()
                .getAsJsonArray("requests");
        assertEquals(1, requests.size());
        assertEquals(
                11,
                requests.get(0)
                        .getAsJsonObject()
                        .getAsJsonObject("addProtectedRange")
                        .getAsJsonObject("protectedRange")
                        .getAsJsonObject("range")
                        .get("sheetId")
                        .getAsInt());
    }

    @Test
    void protectCompletedMonthsBatchesMultipleClosedMonths() {
        FakeHttp http = SheetsTestSupport.fakeHttp();
        SheetsTestSupport.stubProtectionMetadata(
                http,
                "{\"sheets\":["
                        + "{\"properties\":{\"sheetId\":7,\"title\":\"Julio 2026\"}},"
                        + "{\"properties\":{\"sheetId\":11,\"title\":\"Octubre 2026\"}}]}");
        http.stub("/sheet-1:batchUpdate", "{\"spreadsheetId\":\"sheet-1\"}");
        GoogleSheetsClient client = client(http);

        assertEquals(2, client.protectCompletedMonths(YearMonth.of(2026, 11)));

        assertEquals(
                1,
                http.requests.stream()
                        .filter(r -> r.url().contains(":batchUpdate"))
                        .count());
        JsonArray requests = JsonParser.parseString(http.requests.stream()
                        .filter(r -> r.url().contains(":batchUpdate"))
                        .findFirst()
                        .orElseThrow()
                        .body())
                .getAsJsonObject()
                .getAsJsonArray("requests");
        assertEquals(2, requests.size());
        assertEquals(
                7,
                requests.get(0)
                        .getAsJsonObject()
                        .getAsJsonObject("addProtectedRange")
                        .getAsJsonObject("protectedRange")
                        .getAsJsonObject("range")
                        .get("sheetId")
                        .getAsInt());
        assertEquals(
                11,
                requests.get(1)
                        .getAsJsonObject()
                        .getAsJsonObject("addProtectedRange")
                        .getAsJsonObject("protectedRange")
                        .getAsJsonObject("range")
                        .get("sheetId")
                        .getAsInt());
    }

    @Test
    void protectCompletedMonthsDoesNothingWhenNoCandidate() {
        FakeHttp http = SheetsTestSupport.fakeHttp();
        SheetsTestSupport.stubProtectionMetadata(
                http, "{\"sheets\":[{\"properties\":{\"sheetId\":12,\"title\":\"Noviembre 2026\"}}]}");
        GoogleSheetsClient client = client(http);

        assertEquals(0, client.protectCompletedMonths(YearMonth.of(2026, 11)));

        assertTrue(http.requests.stream().noneMatch(r -> r.url().contains(":batchUpdate")));
    }

    @Test
    void protectCompletedMonthsNonSuccessMetadataThrows() {
        FakeHttp http = SheetsTestSupport.fakeHttp();
        http.stub(SheetsTestSupport.PROTECTION_METADATA_PATH, 403, "{\"error\":{\"message\":\"permission denied\"}}");
        GoogleSheetsClient client = client(http);

        Bank2SheetsException error =
                assertThrows(Bank2SheetsException.class, () -> client.protectCompletedMonths(YearMonth.of(2026, 11)));
        assertTrue(error.getMessage().contains("metadata failed"));
        assertTrue(error.getMessage().contains("403"));
    }

    @Test
    void protectCompletedMonthsNonSuccessBatchUpdateThrows() {
        FakeHttp http = SheetsTestSupport.fakeHttp();
        SheetsTestSupport.stubProtectionMetadata(
                http, "{\"sheets\":[{\"properties\":{\"sheetId\":11,\"title\":\"Octubre 2026\"}}]}");
        http.stub("/sheet-1:batchUpdate", 500, "{\"error\":{\"message\":\"boom\"}}");
        GoogleSheetsClient client = client(http);

        Bank2SheetsException error =
                assertThrows(Bank2SheetsException.class, () -> client.protectCompletedMonths(YearMonth.of(2026, 11)));
        assertTrue(error.getMessage().contains("protect month failed"));
        assertTrue(error.getMessage().contains("500"));
        assertTrue(http.requests.stream().anyMatch(r -> r.url().contains(":batchUpdate")));
    }

    // ---- prependRows ----

    /** Stubs the common "existing month tab with header, ledger empty" state for prepend tests. */
    private static void stubPrependMonth(FakeHttp http, String title, String headerJson) {
        SheetsTestSupport.stubExistingMonth(http, title, headerJson);
        String encoded = title.replace(" ", "%20");
        http.stub(
                "/sheet-1/values/'" + encoded + "'!A1:D:append?valueInputOption=RAW",
                "{\"spreadsheetId\":\"sheet-1\"}");
        http.stub(
                "/sheet-1/values/'" + encoded + "'!A2:D?valueInputOption=USER_ENTERED",
                "{\"spreadsheetId\":\"sheet-1\"}");
        http.stub(
                "/sheet-1/values/'" + encoded + "'!A2:D2",
                "{\"values\":[[\"2026-09-02\",-1,\"'Compra\",\"'Puntual\"]]}");
        http.stub("/sheet-1/values/'_sync'!A2:B:append?valueInputOption=RAW", "{\"spreadsheetId\":\"sheet-1\"}");
    }

    @Test
    void prependRowsInsertsRowsAtRowTwoAndWritesValues() {
        FakeHttp http = SheetsTestSupport.fakeHttp();
        stubPrependMonth(http, "Septiembre 2026", SheetsTestSupport.HEADER_JSON);
        GoogleSheetsClient client = client(http);

        client.prependRows(
                YearMonth.of(2026, 9),
                List.of(new SheetRow(LocalDate.of(2026, 8, 27), new BigDecimal("1500.00"), "Nómina", "p1", "Nómina")));

        // requests: 0=token, 1=metadata, 2=ledger read, 3=header read, 4=fecha format,
        // 5=A2:D2 read, 6=insert, 7=update, 8=ledger append
        assertEquals(9, http.requests.size());
        FakeHttp.Request insert = http.requests.get(6);
        assertEquals("POST", insert.method());
        assertEquals("https://sheets.googleapis.com/v4/spreadsheets/sheet-1:batchUpdate", insert.url());
        JsonObject insertRequest = JsonParser.parseString(insert.body())
                .getAsJsonObject()
                .getAsJsonArray("requests")
                .get(0)
                .getAsJsonObject()
                .getAsJsonObject("insertDimension");
        JsonObject range = insertRequest.getAsJsonObject("range");
        assertEquals(0, range.get("sheetId").getAsInt());
        assertEquals("ROWS", range.get("dimension").getAsString());
        assertEquals(1, range.get("startIndex").getAsInt());
        assertEquals(2, range.get("endIndex").getAsInt());
        assertFalse(range.has("inheritFromBefore"));
        assertEquals(false, insertRequest.get("inheritFromBefore").getAsBoolean());

        FakeHttp.Request update = http.requests.get(7);
        assertEquals("PUT", update.method());
        assertEquals(
                "https://sheets.googleapis.com/v4/spreadsheets/sheet-1/values/"
                        + "'Septiembre%202026'!A2:D?valueInputOption=USER_ENTERED",
                update.url());
        JsonArray values =
                JsonParser.parseString(update.body()).getAsJsonObject().getAsJsonArray("values");
        assertEquals(1, values.size());
        JsonArray first = values.get(0).getAsJsonArray();
        assertEquals("2026-08-27", first.get(0).getAsString());
        assertEquals(new BigDecimal("1500.00"), first.get(1).getAsBigDecimal());
        assertEquals("'Nómina", first.get(2).getAsString());
        assertEquals("'Nómina", first.get(3).getAsString());

        FakeHttp.Request ledgerAppend = http.requests.get(8);
        assertEquals("{\"values\":[[\"Septiembre 2026\",\"p1\"]]}", ledgerAppend.body());
        // No visible-row append: the narrow insertion exception writes via PUT, not :append.
        assertTrue(http.requests.stream()
                .noneMatch(r -> r.url().endsWith("'Septiembre%202026'!A1:D:append?valueInputOption=USER_ENTERED")));
    }

    @Test
    void prependRowsWritesHeaderWhenMissing() {
        FakeHttp http = SheetsTestSupport.fakeHttp();
        stubPrependMonth(http, "Septiembre 2026", "{}");
        GoogleSheetsClient client = client(http);

        client.prependRows(
                YearMonth.of(2026, 9),
                List.of(new SheetRow(LocalDate.of(2026, 8, 27), new BigDecimal("1500.00"), "Nómina", "p1", "Nómina")));

        // requests: 0=token, 1=metadata, 2=ledger read, 3=header read, 4=header append,
        // 5=fecha format, 6=A2:D2 read, 7=insert, 8=update, 9=ledger append
        assertEquals(10, http.requests.size());
        FakeHttp.Request headerAppend = http.requests.get(4);
        assertEquals("POST", headerAppend.method());
        assertTrue(headerAppend.url().endsWith("'Septiembre%202026'!A1:D:append?valueInputOption=RAW"));
        assertEquals(SheetsTestSupport.HEADER_JSON, headerAppend.body());
        FakeHttp.Request insert = http.requests.get(7);
        assertTrue(insert.body().contains("insertDimension"));
        // The RAW header append happens before the insertDimension.
        assertTrue(http.requests.indexOf(headerAppend) < http.requests.indexOf(insert));
    }

    @Test
    void prependRowsSortsRowsByDateAscending() {
        FakeHttp http = SheetsTestSupport.fakeHttp();
        stubPrependMonth(http, "Septiembre 2026", SheetsTestSupport.HEADER_JSON);
        GoogleSheetsClient client = client(http);

        client.prependRows(
                YearMonth.of(2026, 9),
                List.of(
                        new SheetRow(LocalDate.of(2026, 8, 29), new BigDecimal("20"), "Tarde", "p-late", "Otros"),
                        new SheetRow(LocalDate.of(2026, 8, 27), new BigDecimal("10"), "Temprano", "p-early", "Otros")));

        FakeHttp.Request update = http.requests.stream()
                .filter(r -> "PUT".equals(r.method()))
                .findFirst()
                .orElseThrow();
        JsonArray values =
                JsonParser.parseString(update.body()).getAsJsonObject().getAsJsonArray("values");
        assertEquals("2026-08-27", values.get(0).getAsJsonArray().get(0).getAsString());
        assertEquals("2026-08-29", values.get(1).getAsJsonArray().get(0).getAsString());
    }

    @Test
    void prependRowsWithNoRowsDoesNothing() {
        FakeHttp http = SheetsTestSupport.fakeHttp();
        GoogleSheetsClient client = client(http);

        client.prependRows(YearMonth.of(2026, 9), List.of());

        assertTrue(http.requests.isEmpty());
    }

    @Test
    void prependRowsWritesDirectlyAtRowTwoWhenRowTwoIsEmpty() {
        FakeHttp http = SheetsTestSupport.fakeHttp();
        stubPrependMonth(http, "Septiembre 2026", SheetsTestSupport.HEADER_JSON);
        http.stub("/sheet-1/values/'Septiembre%202026'!A2:D2", "{}");
        GoogleSheetsClient client = client(http);

        client.prependRows(
                YearMonth.of(2026, 9),
                List.of(new SheetRow(LocalDate.of(2026, 8, 27), new BigDecimal("1500.00"), "Nomina", "p1", "Nomina")));

        assertTrue(http.requests.stream()
                .noneMatch(r -> r.body() != null && r.body().contains("insertDimension")));
        FakeHttp.Request update = http.requests.stream()
                .filter(r -> "PUT".equals(r.method()))
                .findFirst()
                .orElseThrow();
        assertTrue(update.url().endsWith("'Septiembre%202026'!A2:D?valueInputOption=USER_ENTERED"));
        JsonArray values =
                JsonParser.parseString(update.body()).getAsJsonObject().getAsJsonArray("values");
        assertEquals("2026-08-27", values.get(0).getAsJsonArray().get(0).getAsString());
        FakeHttp.Request format = http.requests.stream()
                .filter(r -> r.body() != null && r.body().contains("repeatCell"))
                .findFirst()
                .orElseThrow();
        assertTrue(http.requests.indexOf(format) < http.requests.indexOf(update));
        assertTrue(http.requests.stream()
                .anyMatch(r ->
                        "POST".equals(r.method()) && r.url().endsWith("'_sync'!A2:B:append?valueInputOption=RAW")));
    }

    @Test
    void prependRowsRejectsLegacyHeader() {
        FakeHttp http = SheetsTestSupport.fakeHttp();
        stubPrependMonth(http, "Septiembre 2026", "{\"values\":[[\"Fecha\",\"Descripción\",\"Importe\",\"Moneda\"]]}");
        GoogleSheetsClient client = client(http);

        Bank2SheetsException error = assertThrows(
                Bank2SheetsException.class,
                () -> client.prependRows(
                        YearMonth.of(2026, 9),
                        List.of(new SheetRow(
                                LocalDate.of(2026, 8, 27), new BigDecimal("100"), "Nómina", "p1", "Nómina"))));
        assertTrue(error.getMessage().contains("unexpected header"));
        // Nothing was inserted or written to the legacy tab and no format call was sent.
        assertTrue(http.requests.stream()
                .noneMatch(r -> r.body() != null && r.body().contains("insertDimension")));
        assertTrue(http.requests.stream().noneMatch(r -> "PUT".equals(r.method())));
        assertTrue(http.requests.stream()
                .noneMatch(r -> r.body() != null && r.body().contains("repeatCell")));
    }

    @Test
    void prependRowsFormatsFechaColumnAsDdMmYyyy() {
        FakeHttp http = SheetsTestSupport.fakeHttp();
        stubPrependMonth(http, "Septiembre 2026", SheetsTestSupport.HEADER_JSON);
        GoogleSheetsClient client = client(http);

        client.prependRows(
                YearMonth.of(2026, 9),
                List.of(new SheetRow(LocalDate.of(2026, 8, 27), new BigDecimal("100"), "Nómina", "p1", "Nómina")));

        // Exactly one repeatCell batchUpdate, shaped for column A below the header.
        List<FakeHttp.Request> formatRequests = http.requests.stream()
                .filter(r -> r.body() != null && r.body().contains("repeatCell"))
                .toList();
        assertEquals(1, formatRequests.size());
        assertFechaFormatBody(formatRequests.get(0), 0);
        // The format call precedes the insertDimension and the visible PUT update.
        FakeHttp.Request insert = http.requests.stream()
                .filter(r -> r.body() != null && r.body().contains("insertDimension"))
                .findFirst()
                .orElseThrow();
        FakeHttp.Request update = http.requests.stream()
                .filter(r -> "PUT".equals(r.method()))
                .findFirst()
                .orElseThrow();
        assertTrue(http.requests.indexOf(formatRequests.get(0)) < http.requests.indexOf(insert));
        assertTrue(http.requests.indexOf(formatRequests.get(0)) < http.requests.indexOf(update));
    }

    @Test
    void prependRowsFormatFailureThrowsBeforeVisibleWrite() {
        FakeHttp http = SheetsTestSupport.fakeHttp();
        stubPrependMonth(http, "Septiembre 2026", SheetsTestSupport.HEADER_JSON);
        http.stub("/sheet-1:batchUpdate", 500, "{\"error\":{\"message\":\"boom\"}}");
        GoogleSheetsClient client = client(http);

        Bank2SheetsException error = assertThrows(
                Bank2SheetsException.class,
                () -> client.prependRows(
                        YearMonth.of(2026, 9),
                        List.of(new SheetRow(
                                LocalDate.of(2026, 8, 27), new BigDecimal("100"), "Nómina", "p1", "Nómina"))));
        assertTrue(error.getMessage().contains("format fecha column failed"));
        assertTrue(error.getMessage().contains("500"));
        // No insert, no visible write, and no ledger entry after a failed format call.
        assertTrue(http.requests.stream()
                .noneMatch(r -> r.body() != null && r.body().contains("insertDimension")));
        assertTrue(http.requests.stream().noneMatch(r -> "PUT".equals(r.method())));
        assertTrue(http.requests.stream().noneMatch(r -> r.url().endsWith("'_sync'!A2:B:append?valueInputOption=RAW")));
    }

    @Test
    void prependRowsNonSuccessInsertThrowsBeforeVisibleWrite() {
        FakeHttp http = SheetsTestSupport.fakeHttp();
        stubPrependMonth(http, "Septiembre 2026", SheetsTestSupport.HEADER_JSON);
        // First batchUpdate (fecha format) succeeds, the second (insert) fails.
        http.stubSequence(
                "/sheet-1:batchUpdate",
                new Response(200, "{\"spreadsheetId\":\"sheet-1\"}"),
                new Response(500, "{\"error\":{\"message\":\"boom\"}}"));
        GoogleSheetsClient client = client(http);

        Bank2SheetsException error = assertThrows(
                Bank2SheetsException.class,
                () -> client.prependRows(
                        YearMonth.of(2026, 9),
                        List.of(new SheetRow(
                                LocalDate.of(2026, 8, 27), new BigDecimal("100"), "Nómina", "p1", "Nómina"))));
        assertTrue(error.getMessage().contains("insert rows failed"));
        assertTrue(error.getMessage().contains("500"));
        // No visible write and no ledger append after a failed insert.
        assertTrue(http.requests.stream().noneMatch(r -> "PUT".equals(r.method())));
        assertTrue(http.requests.stream()
                .noneMatch(r -> r.url().endsWith("/values/'_sync'!A2:B:append?valueInputOption=RAW")));
    }

    @Test
    void prependRowsNonSuccessUpdateThrowsBeforeLedgerAppend() {
        FakeHttp http = SheetsTestSupport.fakeHttp();
        stubPrependMonth(http, "Septiembre 2026", SheetsTestSupport.HEADER_JSON);
        http.stub(
                "/sheet-1/values/'Septiembre%202026'!A2:D?valueInputOption=USER_ENTERED",
                500, "{\"error\":{\"message\":\"boom\"}}");
        GoogleSheetsClient client = client(http);

        Bank2SheetsException error = assertThrows(
                Bank2SheetsException.class,
                () -> client.prependRows(
                        YearMonth.of(2026, 9),
                        List.of(new SheetRow(
                                LocalDate.of(2026, 8, 27), new BigDecimal("100"), "Nómina", "p1", "Nómina"))));
        assertTrue(error.getMessage().contains("update values failed"));
        assertTrue(error.getMessage().contains("500"));
        // The insert may have happened (accepted blank-row trade-off), but no ledger data was appended.
        assertTrue(http.requests.stream()
                .noneMatch(r -> r.url().endsWith("/values/'_sync'!A2:B:append?valueInputOption=RAW")));
    }

    @Test
    void prependRowsUsesCreatedSheetIdFromBatchUpdateReply() {
        FakeHttp http = SheetsTestSupport.fakeHttp();
        SheetsTestSupport.stubSheetTitles(http, "Hoja 1");
        SheetsTestSupport.stubLedgerRead(http, "{}");
        http.stub(
                "/sheet-1:batchUpdate",
                "{\"replies\":[{\"duplicateSheet\":{\"properties\":{\"sheetId\":42,\"title\":\"Septiembre 2026\"}}}]}");
        http.stub("/sheet-1/values/'Septiembre%202026'!A1:D1", "{}");
        http.stub(
                "/sheet-1/values/'Septiembre%202026'!A1:D:append?valueInputOption=RAW",
                "{\"spreadsheetId\":\"sheet-1\"}");
        http.stub(
                "/sheet-1/values/'Septiembre%202026'!A2:D?valueInputOption=USER_ENTERED",
                "{\"spreadsheetId\":\"sheet-1\"}");
        http.stub(
                "/sheet-1/values/'Septiembre%202026'!A2:D2",
                "{\"values\":[[\"2026-09-02\",-1,\"'Compra\",\"'Puntual\"]]}");
        http.stub("/sheet-1/values/'_sync'!A1:B:append?valueInputOption=RAW", "{\"spreadsheetId\":\"sheet-1\"}");
        http.stub("/sheet-1/values/'_sync'!A2:B:append?valueInputOption=RAW", "{\"spreadsheetId\":\"sheet-1\"}");
        GoogleSheetsClient client = client(http);

        client.prependRows(
                YearMonth.of(2026, 9),
                List.of(new SheetRow(LocalDate.of(2026, 8, 27), new BigDecimal("100"), "Nómina", "p1", "Nómina")));

        FakeHttp.Request insert = http.requests.stream()
                .filter(r -> r.body() != null && r.body().contains("insertDimension"))
                .findFirst()
                .orElseThrow();
        JsonObject insertRequest = JsonParser.parseString(insert.body())
                .getAsJsonObject()
                .getAsJsonArray("requests")
                .get(0)
                .getAsJsonObject()
                .getAsJsonObject("insertDimension");
        assertEquals(42, insertRequest.getAsJsonObject("range").get("sheetId").getAsInt());
    }

    /**
     * Asserts the shape of the Fecha format batchUpdate: one repeatCell request
     * on column A below the header row, DATE format with the {@code dd/mm/yyyy}
     * Sheets pattern, and the {@code userEnteredFormat.numberFormat} fields mask.
     */
    private static void assertFechaFormatBody(FakeHttp.Request format, int expectedSheetId) {
        JsonObject body = JsonParser.parseString(format.body()).getAsJsonObject();
        JsonArray requests = body.getAsJsonArray("requests");
        assertEquals(1, requests.size());
        JsonObject repeatCell = requests.get(0).getAsJsonObject().getAsJsonObject("repeatCell");
        JsonObject range = repeatCell.getAsJsonObject("range");
        assertEquals(expectedSheetId, range.get("sheetId").getAsInt());
        assertEquals(1, range.get("startRowIndex").getAsInt());
        assertEquals(0, range.get("startColumnIndex").getAsInt());
        assertEquals(1, range.get("endColumnIndex").getAsInt());
        assertFalse(range.has("endRowIndex"));
        JsonObject numberFormat = repeatCell
                .getAsJsonObject("cell")
                .getAsJsonObject("userEnteredFormat")
                .getAsJsonObject("numberFormat");
        assertEquals("DATE", numberFormat.get("type").getAsString());
        assertEquals("dd/mm/yyyy", numberFormat.get("pattern").getAsString());
        assertEquals("userEnteredFormat.numberFormat", repeatCell.get("fields").getAsString());
    }

    // ---- verifyReadOnly (doctor preflight) ----

    @Test
    void verifyReadOnlyAcceptsTemplateAndMonthHeadersWithoutWrites() {
        FakeHttp http = SheetsTestSupport.fakeHttp();
        SheetsTestSupport.stubSheetTitles(http, "Plantilla", "Agosto 2026", "_sync");
        http.stub("/sheet-1/values/'Plantilla'!A1:D1", SheetsTestSupport.HEADER_JSON);
        http.stub("/sheet-1/values/'Agosto%202026'!A1:D1", SheetsTestSupport.HEADER_JSON);
        GoogleSheetsClient client = client(http);

        client.verifyReadOnly();

        assertTrue(http.requests.stream().anyMatch(r -> r.url().endsWith("/values/'Plantilla'!A1:D1")));
        assertTrue(http.requests.stream().anyMatch(r -> r.url().endsWith("/values/'Agosto%202026'!A1:D1")));
        assertTrue(http.requests.stream().noneMatch(r -> r.url().contains(":batchUpdate")));
        assertTrue(http.requests.stream().noneMatch(r -> r.url().contains(":append")));
        assertTrue(http.requests.stream().noneMatch(r -> "PUT".equals(r.method())));
    }

    @Test
    void verifyReadOnlyRejectsLegacyMonthHeaderWithoutWrites() {
        FakeHttp http = SheetsTestSupport.fakeHttp();
        SheetsTestSupport.stubSheetTitles(http, "Agosto 2026");
        http.stub(
                "/sheet-1/values/'Agosto%202026'!A1:D1",
                "{\"values\":[[\"Fecha\",\"Descripción\",\"Importe\",\"Moneda\"]]}");
        GoogleSheetsClient client = client(http);

        Bank2SheetsException error = assertThrows(Bank2SheetsException.class, client::verifyReadOnly);
        assertTrue(error.getMessage().contains("unexpected header"));
        assertTrue(http.requests.stream().noneMatch(r -> r.url().contains(":batchUpdate")));
        assertTrue(http.requests.stream().noneMatch(r -> r.url().contains(":append")));
        assertTrue(http.requests.stream().noneMatch(r -> "PUT".equals(r.method())));
    }

    @Test
    void verifyReadOnlyRejectsMismatchedTemplateHeader() {
        FakeHttp http = SheetsTestSupport.fakeHttp();
        SheetsTestSupport.stubSheetTitles(http, "Plantilla");
        http.stub(
                "/sheet-1/values/'Plantilla'!A1:D1",
                "{\"values\":[[\"Fecha\",\"Descripción\",\"Importe\",\"Moneda\"]]}");
        GoogleSheetsClient client = client(http);

        Bank2SheetsException error = assertThrows(Bank2SheetsException.class, client::verifyReadOnly);
        assertTrue(error.getMessage().contains("unexpected header"));
        assertTrue(http.requests.stream().noneMatch(r -> r.url().contains(":batchUpdate")));
        assertTrue(http.requests.stream().noneMatch(r -> r.url().contains(":append")));
        assertTrue(http.requests.stream().noneMatch(r -> "PUT".equals(r.method())));
    }

    @Test
    void verifyReadOnlyAllowsMissingHeader() {
        FakeHttp http = SheetsTestSupport.fakeHttp();
        SheetsTestSupport.stubSheetTitles(http, "Agosto 2026");
        http.stub("/sheet-1/values/'Agosto%202026'!A1:D1", "{}");
        GoogleSheetsClient client = client(http);

        client.verifyReadOnly();

        assertTrue(http.requests.stream().noneMatch(r -> r.url().contains(":batchUpdate")));
        assertTrue(http.requests.stream().noneMatch(r -> r.url().contains(":append")));
        assertTrue(http.requests.stream().noneMatch(r -> "PUT".equals(r.method())));
    }
}
