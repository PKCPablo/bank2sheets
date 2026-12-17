package bank2sheets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import bank2sheets.CliTestSupport.Result;
import bank2sheets.config.AccountConfig;
import bank2sheets.config.AppConfig;
import bank2sheets.config.SheetsConfig;
import bank2sheets.http.FakeHttp;
import bank2sheets.http.HttpExchange.Response;
import bank2sheets.openbanking.enablebanking.AuthorizationCodeReceiver;
import bank2sheets.openbanking.enablebanking.EnableBankingClient;
import bank2sheets.sheets.GoogleSheetsClient;
import bank2sheets.sheets.SheetsTestSupport;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.YearMonth;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * End-to-end command tests: connect/fetch/sync driven through Main with a fake
 * HTTP backend and a temp runtime state file. No real credentials or network
 * calls.
 */
class MainCommandsTest {

    /** Single NOMINA transaction payload shared by the sync/fetch tests. */
    private static final String NOMINA_TRANSACTION_JSON = """
            {"transactions": [
              {"entry_reference": "ref-1", "credit_debit_indicator": "CRDT",
               "transaction_amount": {"amount": "1200.50", "currency": "EUR"},
               "remittance_information": ["Nomina"],
               "booking_date": "2026-08-01"}
            ]}
            """;

    /** Payroll credit plus a normal purchase, newest first, for the routing tests. */
    private static final String PAYROLL_ROUTING_TRANSACTION_JSON = """
            {"transactions": [
              {"entry_reference": "buy-1", "credit_debit_indicator": "DRDT",
               "transaction_amount": {"amount": "30.10", "currency": "EUR"},
               "remittance_information": ["Compra"],
               "booking_date": "2026-09-02"},
              {"entry_reference": "pay-1", "credit_debit_indicator": "CRDT",
               "transaction_amount": {"amount": "1599.80", "currency": "EUR"},
               "remittance_information": ["ACME S.L. NOMINA"],
               "booking_date": "2026-08-27"}
            ]}
            """;

    /** Only the payroll credit, for the feature-off, debit, December, and new-tab tests. */
    private static final String PAYROLL_ONLY_TRANSACTION_JSON = """
            {"transactions": [
              {"entry_reference": "pay-1", "credit_debit_indicator": "CRDT",
               "transaction_amount": {"amount": "1599.80", "currency": "EUR"},
               "remittance_information": ["ACME S.L. NOMINA"],
               "booking_date": "2026-08-27"}
            ]}
            """;

    @TempDir
    Path tempDir;

    // ---- Enable Banking command tests ----

    private static final String EB_BASE = "https://api.enablebanking.com";
    private static final long FIXED_NOW = 1_000_000_000L;

    @Test
    void enableBankingConnectPersistsSessionId() throws IOException {
        FakeHttp http = new FakeHttp(EB_BASE);
        http.stub(
                "/aspsps?country=ES&psu_type=personal&service=AIS",
                "{\"aspsps\": [{\"name\": \"BBVA\", \"country\": \"ES\","
                        + " \"maximum_consent_validity\": 15552000}]}");
        http.stub("/auth", "{\"url\": \"https://auth.enablebanking.com/authorize?x=1\"}");
        http.stub("/sessions", "{\"session_id\": \"sess-eb-1\"}");
        stubSession(http, "[]");
        Path stateFile = tempDir.resolve("state.properties");

        Result result = runEnableBanking(http, stateFile, enableBankingConfig(""), "connect");

        assertEquals(0, result.exitCode());
        assertTrue(result.stdout().contains("https://auth.enablebanking.com/authorize?x=1"));
        assertTrue(Files.readString(stateFile).contains("enablebanking.session_id=sess-eb-1"));
    }

    @Test
    void enableBankingConnectUsesConfiguredAspsp() throws IOException {
        FakeHttp http = new FakeHttp(EB_BASE);
        http.stub(
                "/aspsps?country=ES&psu_type=personal&service=AIS",
                "{\"aspsps\": [{\"name\": \"Santander\", \"country\": \"ES\","
                        + " \"maximum_consent_validity\": 2592000}]}");
        http.stub("/auth", "{\"url\": \"https://auth.enablebanking.com/authorize?x=1\"}");
        http.stub("/sessions", "{\"session_id\": \"sess-eb-1\"}");
        stubSession(http, "[]");
        Path stateFile = tempDir.resolve("state.properties");
        AppConfig santander = new AppConfig(
                "app-1",
                TestKeys.base64Pem(),
                "http://127.0.0.1:8765/bank2sheets/callback",
                "",
                "Santander",
                "ES",
                "personal",
                new AccountConfig("enablebanking", "uuid-1"),
                "",
                "");

        Result result = runEnableBanking(http, stateFile, santander, "connect");

        assertEquals(0, result.exitCode());
        assertEquals(
                EB_BASE + "/aspsps?country=ES&psu_type=personal&service=AIS",
                http.requests.get(0).url());
        assertTrue(Files.readString(stateFile).contains("enablebanking.session_id=sess-eb-1"));
    }

    @Test
    void enableBankingConnectWithoutAccountsListsAvailableAccounts() throws IOException {
        FakeHttp http = new FakeHttp(EB_BASE);
        http.stub(
                "/aspsps?country=ES&psu_type=personal&service=AIS",
                "{\"aspsps\": [{\"name\": \"BBVA\", \"country\": \"ES\","
                        + " \"maximum_consent_validity\": 15552000}]}");
        http.stub("/auth", "{\"url\": \"https://auth.enablebanking.com/authorize?x=1\"}");
        http.stub("/sessions", "{\"session_id\": \"sess-eb-1\"}");
        stubSession(http, "[\"uuid-1\"]");
        stubAccountDetails(http, "uuid-1", "Cuenta Nominas");
        Path stateFile = tempDir.resolve("state.properties");
        AppConfig noAccounts =
                new AppConfig("app-1", TestKeys.base64Pem(), "http://127.0.0.1:8765/bank2sheets/callback", "", null);

        Result result = runEnableBanking(http, stateFile, noAccounts, "connect");

        assertEquals(0, result.exitCode());
        assertTrue(Files.readString(stateFile).contains("enablebanking.session_id=sess-eb-1"));
        assertTrue(result.stdout().contains("Available accounts:"));
        assertTrue(result.stdout().contains("uuid-1 (Cuenta Nominas)"));
        assertTrue(result.stdout().contains("Set BANK2SHEETS_ACCOUNTS=enablebanking:<accountId>"));
    }

    @Test
    void enableBankingFetchPrintsNormalizedTransactions() throws IOException {
        FakeHttp http = new FakeHttp(EB_BASE);
        stubSession(http, "[\"uuid-1\"]");
        stubAccountDetails(http, "uuid-1", "Cuenta Nominas");
        http.stub("/accounts/uuid-1/transactions?transaction_status=BOOK", """
                {"transactions": [
                  {"entry_reference": "ref-1", "credit_debit_indicator": "CRDT",
                   "transaction_amount": {"amount": "1200.50", "currency": "EUR"},
                   "remittance_information": ["TRANSFERENCIAS // TRANSFERENCIA REALIZADA // GYM"],
                   "booking_date": "2026-08-01"}
                ]}
                """);
        Path stateFile = sessionState();

        Result result = runEnableBanking(http, stateFile, enableBankingConfig(""), "fetch");

        assertEquals(0, result.exitCode());
        assertTrue(result.stdout().contains("Account uuid-1 (Cuenta Nominas): 1 transaction(s)"));
        assertTrue(result.stdout().contains("\"id\":\"eb:ref-1:"));
        assertTrue(result.stdout()
                .contains("\"description\":\"GYM\",\"amount\":1200.50,\"currency\":\"EUR\","
                        + "\"madeOn\":\"2026-08-01\"}"));
    }

    @Test
    void enableBankingFetchUsesConceptAliasesAndPayrollLabel() throws IOException {
        FakeHttp http = new FakeHttp(EB_BASE);
        stubSession(http, "[\"uuid-1\"]");
        stubAccountDetails(http, "uuid-1", "Cuenta Nominas");
        http.stub("/accounts/uuid-1/transactions?transaction_status=BOOK", """
                {"transactions": [
                  {"entry_reference": "buy-1", "credit_debit_indicator": "DRDT",
                   "transaction_amount": {"amount": "30.10", "currency": "EUR"},
                   "remittance_information": ["MERCADONA AVDA. BENIDORM SAN JUAN DE AES"],
                   "booking_date": "2026-09-02"},
                  {"entry_reference": "pay-1", "credit_debit_indicator": "CRDT",
                   "transaction_amount": {"amount": "1599.80", "currency": "EUR"},
                   "remittance_information": ["ACME S.L. NOMINA"],
                   "booking_date": "2026-08-27"}
                ]}
                """);
        Path stateFile = sessionState();

        Result result = runEnableBanking(http, stateFile, enableBankingConfig("", "ACME S.L."), "fetch");

        assertEquals(0, result.exitCode());
        assertTrue(result.stdout().contains("\"description\":\"MERCADONA\""));
        assertTrue(result.stdout().contains("\"description\":\"NÓMINA\""));
    }

    @Test
    void enableBankingFetchMatchesPayrollConceptIgnoringAccents() throws IOException {
        FakeHttp http = new FakeHttp(EB_BASE);
        stubSession(http, "[\"uuid-1\"]");
        stubAccountDetails(http, "uuid-1", "Cuenta Nominas");
        http.stub("/accounts/uuid-1/transactions?transaction_status=BOOK", """
                {"transactions": [
                  {"entry_reference": "pay-1", "credit_debit_indicator": "CRDT",
                   "transaction_amount": {"amount": "1599.80", "currency": "EUR"},
                   "remittance_information": ["ACME S.L. Nomina"],
                   "booking_date": "2026-08-27"}
                ]}
                """);
        Path stateFile = sessionState();

        Result result = runEnableBanking(http, stateFile, enableBankingConfig("", "NÓMINA"), "fetch");

        assertEquals(0, result.exitCode());
        assertTrue(result.stdout().contains("\"description\":\"NÓMINA\""));
    }

    @Test
    void enableBankingSyncAppendsThenIsIdempotent() throws IOException {
        FakeHttp http = new FakeHttp(EB_BASE);
        stubSession(http, "[\"uuid-1\"]");
        stubAccountDetails(http, "uuid-1", "Cuenta Nominas");
        http.stub("/accounts/uuid-1/transactions?transaction_status=BOOK", """
                {"transactions": [
                  {"entry_reference": "ref-1", "credit_debit_indicator": "DBIT",
                   "transaction_amount": {"amount": "1200.50", "currency": "EUR"},
                   "remittance_information": ["TRANSFERENCIAS // TRANSFERENCIA REALIZADA // GYM"],
                   "booking_date": "2026-08-01"}
                ]}
                """);
        FakeHttp sheets = SheetsTestSupport.fakeHttp();
        stubSpreadsheetTitles(sheets, "Agosto 2026");
        stubMonthSheet(sheets, "Agosto 2026");
        Path stateFile = sessionState();
        AppConfig cfg = enableBankingConfig("sess-eb-1");
        Main main = mainFor(cfg, http, sheets, stateFile);

        Result first = CliTestSupport.capture(() -> main.dispatch(new String[] {"sync"}));
        assertEquals(0, first.exitCode());
        assertTrue(first.stdout().contains("appended 1 new row(s)"));
        String appendBody = sheets.requests.stream()
                .filter(r -> "PUT".equals(r.method()) && r.url().contains("'Agosto%202026'!A"))
                .findFirst()
                .orElseThrow()
                .body();
        assertEquals(
                "'GYM",
                JsonParser.parseString(appendBody)
                        .getAsJsonObject()
                        .getAsJsonArray("values")
                        .get(0)
                        .getAsJsonArray()
                        .get(2)
                        .getAsString());
        assertEquals(
                "'Gym",
                JsonParser.parseString(appendBody)
                        .getAsJsonObject()
                        .getAsJsonArray("values")
                        .get(0)
                        .getAsJsonArray()
                        .get(3)
                        .getAsString());
        assertEquals(
                "2026-08-01",
                JsonParser.parseString(appendBody)
                        .getAsJsonObject()
                        .getAsJsonArray("values")
                        .get(0)
                        .getAsJsonArray()
                        .get(0)
                        .getAsString());

        // The Fecha column format is applied before the visible append.
        FakeHttp.Request formatRequest = sheets.requests.stream()
                .filter(r -> "POST".equals(r.method()) && r.body().contains("repeatCell"))
                .findFirst()
                .orElseThrow();
        assertTrue(formatRequest.body().contains("dd/mm/yyyy"));
        assertTrue(sheets.requests.indexOf(formatRequest)
                < sheets.requests.indexOf(sheets.requests.stream()
                        .filter(r -> "PUT".equals(r.method()) && r.url().contains("'Agosto%202026'!A"))
                        .findFirst()
                        .orElseThrow()));
        int requestsAfterRun1 = sheets.requests.size();

        // Mark the appended TransactionId as already present in the ledger, then sync again.
        String ledgerBody = sheets.requests.stream()
                .filter(r -> "POST".equals(r.method()) && r.url().endsWith("'_sync'!A2:B:append?valueInputOption=RAW"))
                .findFirst()
                .orElseThrow()
                .body();
        String transactionId = JsonParser.parseString(ledgerBody)
                .getAsJsonObject()
                .getAsJsonArray("values")
                .get(0)
                .getAsJsonArray()
                .get(1)
                .getAsString();
        sheets.stub("/sheet-1/values/'_sync'!A:B", "{\"values\": [[\"Agosto 2026\",\"" + transactionId + "\"]]}");

        Result second = CliTestSupport.capture(() -> main.dispatch(new String[] {"sync"}));
        assertEquals(0, second.exitCode());
        assertTrue(second.stdout().contains("appended 0 new row(s), skipped 1 duplicate(s)"));
        assertFalse(second.stdout().contains("appended by month"));
        // A duplicate-only sync writes nothing, so it sends no repeatCell format call.
        assertTrue(sheets.requests.stream()
                .skip(requestsAfterRun1)
                .noneMatch(r -> r.body() != null && r.body().contains("repeatCell")));
    }

    @Test
    void enableBankingFetchFallsBackToAccountIdWhenNameBlank() throws IOException {
        FakeHttp http = new FakeHttp(EB_BASE);
        stubSession(http, "[\"uuid-1\"]");
        stubAccountDetails(http, "uuid-1", "");
        http.stub("/accounts/uuid-1/transactions?transaction_status=BOOK", NOMINA_TRANSACTION_JSON);
        Path stateFile = sessionState();

        Result result = runEnableBanking(http, stateFile, enableBankingConfig(""), "fetch");

        assertEquals(0, result.exitCode());
        assertTrue(result.stdout().contains("Account uuid-1 (uuid-1): 1 transaction(s)"));
    }

    @Test
    void enableBankingSyncMakesNoAccountNameCallsRegardlessOfLabel() throws IOException {
        FakeHttp http = new FakeHttp(EB_BASE);
        http.stub("/accounts/uuid-1/transactions?transaction_status=BOOK", NOMINA_TRANSACTION_JSON);
        FakeHttp sheets = SheetsTestSupport.fakeHttp();
        stubSpreadsheetTitles(sheets, "Agosto 2026");
        stubMonthSheet(sheets, "Agosto 2026");
        Path stateFile = sessionState();
        AppConfig cfg = enableBankingConfig("sess-eb-1");
        Main main = mainFor(cfg, http, sheets, stateFile);

        Result result = CliTestSupport.capture(() -> main.dispatch(new String[] {"sync"}));

        assertEquals(0, result.exitCode());
        String appendBody = sheets.requests.stream()
                .filter(r -> "PUT".equals(r.method()) && r.url().contains("'Agosto%202026'!A"))
                .findFirst()
                .orElseThrow()
                .body();
        assertEquals(
                "'Trabajo",
                JsonParser.parseString(appendBody)
                        .getAsJsonObject()
                        .getAsJsonArray("values")
                        .get(0)
                        .getAsJsonArray()
                        .get(3)
                        .getAsString());
        assertTrue(http.requests.stream()
                .noneMatch(r -> r.url().endsWith("/details") || r.url().endsWith("/sessions")));
    }

    @Test
    void enableBankingSyncCreatesOneTabPerMonthAndRoutesRows() throws IOException {
        FakeHttp http = new FakeHttp(EB_BASE);
        stubSession(http, "[\"uuid-1\"]");
        stubAccountDetails(http, "uuid-1", "Cuenta Nominas");
        http.stub("/accounts/uuid-1/transactions?transaction_status=BOOK", """
                {"transactions": [
                  {"entry_reference": "ref-1", "credit_debit_indicator": "CRDT",
                   "transaction_amount": {"amount": "1200.50", "currency": "EUR"},
                   "remittance_information": ["Nomina"],
                   "booking_date": "2026-07-31"},
                  {"entry_reference": "ref-2", "credit_debit_indicator": "DRDT",
                   "transaction_amount": {"amount": "30.10", "currency": "EUR"},
                   "remittance_information": ["Compra"],
                   "booking_date": "2026-08-01"}
                ]}
                """);
        FakeHttp sheets = SheetsTestSupport.fakeHttp();
        stubSpreadsheetTitles(sheets, "Hoja 1");
        stubMonthSheet(sheets, "Julio 2026");
        stubMonthSheet(sheets, "Agosto 2026");
        // Creation reply carries a sheetId so the Fecha format call can resolve the created tab;
        // stubbed last because stubMonthSheet/stubLedger re-stub the plain batchUpdate body.
        sheets.stub("/sheet-1:batchUpdate", "{\"replies\":[{\"duplicateSheet\":{\"properties\":{\"sheetId\":42}}}]}");
        Path stateFile = sessionState();
        AppConfig cfg = enableBankingConfig("sess-eb-1");
        Main main = mainFor(cfg, http, sheets, stateFile);

        Result first = CliTestSupport.capture(() -> main.dispatch(new String[] {"sync"}));
        assertEquals(0, first.exitCode());
        assertTrue(first.stdout().contains("appended 2 new row(s)"));
        assertTrue(
                first.stdout()
                        .contains(
                                "sync: appended by month: Julio 2026: 1 row(s) (Trabajo 1); Agosto 2026: 1 row(s) (Puntual 1)"));

        // Three creation bodies (one addSheet for _sync, two duplicateSheet for the months)
        // plus two repeatCell Fecha-format bodies for the visible writes.
        List<String> batchUpdates = sheets.requests.stream()
                .filter(r -> "POST".equals(r.method()) && r.url().endsWith("/sheet-1:batchUpdate"))
                .map(r -> r.body())
                .toList();
        assertEquals(5, batchUpdates.size());
        List<String> creations = batchUpdates.stream()
                .filter(body -> !body.contains("repeatCell"))
                .toList();
        assertEquals(3, creations.size());
        Set<String> duplicateTitles = new java.util.HashSet<>();
        Set<Integer> duplicateSourceIds = new java.util.HashSet<>();
        int addSheetCount = 0;
        for (String body : creations) {
            JsonObject request = JsonParser.parseString(body)
                    .getAsJsonObject()
                    .getAsJsonArray("requests")
                    .get(0)
                    .getAsJsonObject();
            if (request.has("addSheet")) {
                addSheetCount++;
                assertEquals(
                        "_sync",
                        request.getAsJsonObject("addSheet")
                                .getAsJsonObject("properties")
                                .get("title")
                                .getAsString());
            } else {
                JsonObject duplicate = request.getAsJsonObject("duplicateSheet");
                duplicateTitles.add(duplicate.get("newSheetName").getAsString());
                duplicateSourceIds.add(duplicate.get("sourceSheetId").getAsInt());
            }
        }
        assertEquals(1, addSheetCount);
        assertEquals(Set.of("Julio 2026", "Agosto 2026"), duplicateTitles);
        assertEquals(Set.of(0), duplicateSourceIds);

        // Two row-targeted PUTs; each contains exactly the row whose Fecha matches its tab.
        List<FakeHttp.Request> appends = sheets.requests.stream()
                .filter(r -> "PUT".equals(r.method()) && r.url().contains("!A2:D"))
                .toList();
        assertEquals(2, appends.size());
        for (FakeHttp.Request append : appends) {
            String expectedFecha = append.url().contains("'Julio%202026'!") ? "2026-07-31" : "2026-08-01";
            JsonArray rows =
                    JsonParser.parseString(append.body()).getAsJsonObject().getAsJsonArray("values");
            assertEquals(1, rows.size());
            assertEquals(expectedFecha, rows.get(0).getAsJsonArray().get(0).getAsString());
        }

        // Mark both months' ids as present in the ledger and re-stub metadata with the created tabs.
        stubSpreadsheetTitles(sheets, "Hoja 1", "Julio 2026", "Agosto 2026", "_sync");
        List<FakeHttp.Request> ledgerAppends = sheets.requests.stream()
                .filter(r -> "POST".equals(r.method()) && r.url().endsWith("'_sync'!A2:B:append?valueInputOption=RAW"))
                .toList();
        assertEquals(2, ledgerAppends.size());
        String julioId = JsonParser.parseString(ledgerAppends.get(0).body())
                .getAsJsonObject()
                .getAsJsonArray("values")
                .get(0)
                .getAsJsonArray()
                .get(1)
                .getAsString();
        String agostoId = JsonParser.parseString(ledgerAppends.get(1).body())
                .getAsJsonObject()
                .getAsJsonArray("values")
                .get(0)
                .getAsJsonArray()
                .get(1)
                .getAsString();
        sheets.stub(
                "/sheet-1/values/'_sync'!A:B",
                "{\"values\": [[\"Julio 2026\",\"" + julioId + "\"], [\"Agosto 2026\",\"" + agostoId + "\"]]}");

        Result second = CliTestSupport.capture(() -> main.dispatch(new String[] {"sync"}));
        assertEquals(0, second.exitCode());
        assertTrue(second.stdout().contains("appended 0 new row(s), skipped 2 duplicate(s)"));
        // No visible write on the second run, so no new format call: still 5 batchUpdates.
        assertEquals(
                5,
                sheets.requests.stream()
                        .filter(r -> "POST".equals(r.method()) && r.url().endsWith("/sheet-1:batchUpdate"))
                        .count());
    }

    @Test
    void enableBankingSyncWritesMonthRowsInDateOrder() throws IOException {
        FakeHttp http = new FakeHttp(EB_BASE);
        stubSession(http, "[\"uuid-1\"]");
        stubAccountDetails(http, "uuid-1", "Cuenta Nominas");
        http.stub("/accounts/uuid-1/transactions?transaction_status=BOOK", """
                {"transactions": [
                  {"entry_reference": "ref-1", "credit_debit_indicator": "DRDT",
                   "transaction_amount": {"amount": "10.00", "currency": "EUR"},
                   "remittance_information": ["Tarde"],
                   "booking_date": "2026-08-20"},
                  {"entry_reference": "ref-2", "credit_debit_indicator": "CRDT",
                   "transaction_amount": {"amount": "20.00", "currency": "EUR"},
                   "remittance_information": ["Temprano"],
                   "booking_date": "2026-08-03"}
                ]}
                """);
        FakeHttp sheets = SheetsTestSupport.fakeHttp();
        stubSpreadsheetTitles(sheets, "Agosto 2026");
        stubMonthSheet(sheets, "Agosto 2026");
        Path stateFile = sessionState();
        AppConfig cfg = enableBankingConfig("sess-eb-1");
        Main main = mainFor(cfg, http, sheets, stateFile);

        Result result = CliTestSupport.capture(() -> main.dispatch(new String[] {"sync"}));

        assertEquals(0, result.exitCode());
        List<FakeHttp.Request> appends = sheets.requests.stream()
                .filter(r -> "PUT".equals(r.method()) && r.url().contains("'Agosto%202026'!A"))
                .toList();
        assertEquals(1, appends.size());
        assertTrue(appends.get(0).url().endsWith("'Agosto%202026'!A2:D3?valueInputOption=USER_ENTERED"));
        JsonArray rows =
                JsonParser.parseString(appends.get(0).body()).getAsJsonObject().getAsJsonArray("values");
        assertEquals(2, rows.size());
        assertEquals("2026-08-03", rows.get(0).getAsJsonArray().get(0).getAsString());
        assertEquals("2026-08-20", rows.get(1).getAsJsonArray().get(0).getAsString());
    }

    @Test
    void enableBankingSyncReversesSameDayProviderOrder() throws IOException {
        FakeHttp http = new FakeHttp(EB_BASE);
        stubSession(http, "[\"uuid-1\"]");
        stubAccountDetails(http, "uuid-1", "Cuenta Nominas");
        http.stub("/accounts/uuid-1/transactions?transaction_status=BOOK", """
                {"transactions": [
                  {"entry_reference": "ref-1", "credit_debit_indicator": "DBIT",
                   "transaction_amount": {"amount": "10.00", "currency": "EUR"},
                   "remittance_information": ["Café"],
                   "booking_date": "2026-08-15"},
                  {"entry_reference": "ref-2", "credit_debit_indicator": "DBIT",
                   "transaction_amount": {"amount": "20.00", "currency": "EUR"},
                   "remittance_information": ["GYM"],
                   "booking_date": "2026-08-15"},
                  {"entry_reference": "ref-3", "credit_debit_indicator": "CRDT",
                   "transaction_amount": {"amount": "1200.50", "currency": "EUR"},
                   "remittance_information": ["Nómina"],
                   "booking_date": "2026-08-02"}
                ]}
                """);
        FakeHttp sheets = SheetsTestSupport.fakeHttp();
        stubSpreadsheetTitles(sheets, "Agosto 2026");
        stubMonthSheet(sheets, "Agosto 2026");
        Path stateFile = sessionState();
        AppConfig cfg = enableBankingConfig("sess-eb-1");
        Main main = mainFor(cfg, http, sheets, stateFile);

        Result result = CliTestSupport.capture(() -> main.dispatch(new String[] {"sync"}));

        assertEquals(0, result.exitCode());
        List<FakeHttp.Request> appends = sheets.requests.stream()
                .filter(r -> "PUT".equals(r.method()) && r.url().contains("'Agosto%202026'!A"))
                .toList();
        assertEquals(1, appends.size());
        assertTrue(appends.get(0).url().endsWith("'Agosto%202026'!A2:D4?valueInputOption=USER_ENTERED"));
        JsonArray rows =
                JsonParser.parseString(appends.get(0).body()).getAsJsonObject().getAsJsonArray("values");
        assertEquals(3, rows.size());
        assertEquals("2026-08-02", rows.get(0).getAsJsonArray().get(0).getAsString());
        assertEquals("2026-08-15", rows.get(1).getAsJsonArray().get(0).getAsString());
        assertEquals("2026-08-15", rows.get(2).getAsJsonArray().get(0).getAsString());
        assertEquals("'Nómina", rows.get(0).getAsJsonArray().get(2).getAsString());
        assertEquals("'Trabajo", rows.get(0).getAsJsonArray().get(3).getAsString());
        assertEquals("'GYM", rows.get(1).getAsJsonArray().get(2).getAsString());
        assertEquals("'Gym", rows.get(1).getAsJsonArray().get(3).getAsString());
        assertEquals("'Café", rows.get(2).getAsJsonArray().get(2).getAsString());
        assertEquals("'ComFuera", rows.get(2).getAsJsonArray().get(3).getAsString());
    }

    @Test
    void enableBankingSyncSkipsAppendForAllDuplicateMonth() throws IOException {
        FakeHttp http = new FakeHttp(EB_BASE);
        stubSession(http, "[\"uuid-1\"]");
        stubAccountDetails(http, "uuid-1", "Cuenta Nominas");
        http.stub("/accounts/uuid-1/transactions?transaction_status=BOOK", NOMINA_TRANSACTION_JSON);
        FakeHttp sheets = SheetsTestSupport.fakeHttp();
        stubSpreadsheetTitles(sheets, "Agosto 2026");
        stubMonthSheet(sheets, "Agosto 2026");
        Path stateFile = sessionState();
        AppConfig cfg = enableBankingConfig("sess-eb-1");
        Main main = mainFor(cfg, http, sheets, stateFile);

        // Run 1: appends the row; capture the appended id and the request count.
        Result first = CliTestSupport.capture(() -> main.dispatch(new String[] {"sync"}));
        assertEquals(0, first.exitCode());
        assertTrue(first.stdout().contains("appended 1 new row(s)"));
        String ledgerBody = sheets.requests.stream()
                .filter(r -> "POST".equals(r.method()) && r.url().endsWith("'_sync'!A2:B:append?valueInputOption=RAW"))
                .findFirst()
                .orElseThrow()
                .body();
        String transactionId = JsonParser.parseString(ledgerBody)
                .getAsJsonObject()
                .getAsJsonArray("values")
                .get(0)
                .getAsJsonArray()
                .get(1)
                .getAsString();
        int requestsAfterRun1 = sheets.requests.size();

        // Run 2: the ledger already holds the id; no visible append may happen.
        sheets.stub("/sheet-1/values/'_sync'!A:B", "{\"values\": [[\"Agosto 2026\",\"" + transactionId + "\"]]}");
        stubSpreadsheetTitles(sheets, "Agosto 2026", "_sync");

        Result second = CliTestSupport.capture(() -> main.dispatch(new String[] {"sync"}));
        assertEquals(0, second.exitCode());
        assertTrue(second.stdout().contains("appended 0 new row(s), skipped 1 duplicate(s)"));
        assertTrue(sheets.requests.stream()
                .skip(requestsAfterRun1)
                .noneMatch(r -> "PUT".equals(r.method()) && r.url().contains("'Agosto%202026'!A")));
    }

    @Test
    void enableBankingSyncRoutesPayrollToNextMonthAtRowTwo() throws IOException {
        FakeHttp http = new FakeHttp(EB_BASE);
        stubSession(http, "[\"uuid-1\"]");
        stubAccountDetails(http, "uuid-1", "Cuenta Nominas");
        http.stub("/accounts/uuid-1/transactions?transaction_status=BOOK", PAYROLL_ROUTING_TRANSACTION_JSON);
        FakeHttp sheets = SheetsTestSupport.fakeHttp();
        stubSpreadsheetTitles(sheets, "Septiembre 2026");
        stubMonthSheet(sheets, "Septiembre 2026");
        sheets.stub(
                "/sheet-1/values/'Septiembre%202026'!A2:D2",
                "{\"values\":[[\"2026-09-02\",-1,\"'Compra\",\"'Puntual\"]]}");
        sheets.stub(
                "/sheet-1/values/'Septiembre%202026'!A2:D?valueInputOption=USER_ENTERED",
                "{\"spreadsheetId\":\"sheet-1\"}");
        // After prependRows writes the payroll at row 2, the A2:D free-row read
        // must show it so the normal row lands at row 3.
        sheets.stub(
                "/sheet-1/values/'Septiembre%202026'!A2:D",
                "{\"values\":[[\"2026-08-27\",1599.8,\"'NÓMINA\",\"'Nómina\"]]}");
        Path stateFile = sessionState();
        AppConfig cfg = enableBankingConfig("sess-eb-1", "ACME S.L.");
        Main main = mainFor(cfg, http, sheets, stateFile);

        Result result = CliTestSupport.capture(() -> main.dispatch(new String[] {"sync"}));

        assertEquals(0, result.exitCode(), result.stderr());
        assertTrue(result.stdout().contains("appended 2 new row(s)"));
        assertTrue(
                result.stdout().contains("sync: appended by month: Septiembre 2026: 2 row(s) (Puntual 1, Trabajo 1)"));
        // The payroll is inserted at row 2 of the next month's tab, not appended to its own month.
        assertTrue(sheets.requests.stream().noneMatch(r -> r.url().contains("'Agosto%202026'")));
        FakeHttp.Request insert = sheets.requests.stream()
                .filter(r -> "POST".equals(r.method())
                        && r.url().endsWith("/sheet-1:batchUpdate")
                        && r.body().contains("insertDimension"))
                .findFirst()
                .orElseThrow();
        JsonObject insertDimension = JsonParser.parseString(insert.body())
                .getAsJsonObject()
                .getAsJsonArray("requests")
                .get(0)
                .getAsJsonObject()
                .getAsJsonObject("insertDimension");
        assertEquals(0, insertDimension.getAsJsonObject("range").get("sheetId").getAsInt());
        assertTrue(insertDimension.has("inheritFromBefore"));
        FakeHttp.Request put = sheets.requests.stream()
                .filter(r -> "PUT".equals(r.method())
                        && r.url().endsWith("'Septiembre%202026'!A2:D?valueInputOption=USER_ENTERED"))
                .findFirst()
                .orElseThrow();
        JsonArray payrollRow = JsonParser.parseString(put.body())
                .getAsJsonObject()
                .getAsJsonArray("values")
                .get(0)
                .getAsJsonArray();
        assertEquals("2026-08-27", payrollRow.get(0).getAsString());
        assertEquals(1599.80, payrollRow.get(1).getAsDouble());
        assertEquals("'NÓMINA", payrollRow.get(2).getAsString());
        FakeHttp.Request normalPut = sheets.requests.stream()
                .filter(r -> "PUT".equals(r.method())
                        && r.url().endsWith("'Septiembre%202026'!A3:D3?valueInputOption=USER_ENTERED"))
                .findFirst()
                .orElseThrow();
        JsonArray normalRow = JsonParser.parseString(normalPut.body())
                .getAsJsonObject()
                .getAsJsonArray("values")
                .get(0)
                .getAsJsonArray();
        assertEquals("2026-09-02", normalRow.get(0).getAsString());
        // prependRows runs first, so the first ledger row is the payroll; both rows land in Septiembre 2026.
        List<FakeHttp.Request> ledgerAppends = sheets.requests.stream()
                .filter(r -> "POST".equals(r.method()) && r.url().endsWith("'_sync'!A2:B:append?valueInputOption=RAW"))
                .toList();
        assertEquals(2, ledgerAppends.size());
        assertEquals(
                "Septiembre 2026",
                JsonParser.parseString(ledgerAppends.get(0).body())
                        .getAsJsonObject()
                        .getAsJsonArray("values")
                        .get(0)
                        .getAsJsonArray()
                        .get(0)
                        .getAsString());
        assertEquals(
                "Septiembre 2026",
                JsonParser.parseString(ledgerAppends.get(1).body())
                        .getAsJsonObject()
                        .getAsJsonArray("values")
                        .get(0)
                        .getAsJsonArray()
                        .get(0)
                        .getAsString());
    }

    @Test
    void enableBankingSyncPayrollIsIdempotent() throws IOException {
        FakeHttp http = new FakeHttp(EB_BASE);
        stubSession(http, "[\"uuid-1\"]");
        stubAccountDetails(http, "uuid-1", "Cuenta Nominas");
        http.stub("/accounts/uuid-1/transactions?transaction_status=BOOK", PAYROLL_ROUTING_TRANSACTION_JSON);
        FakeHttp sheets = SheetsTestSupport.fakeHttp();
        stubSpreadsheetTitles(sheets, "Septiembre 2026");
        stubMonthSheet(sheets, "Septiembre 2026");
        sheets.stub(
                "/sheet-1/values/'Septiembre%202026'!A2:D2",
                "{\"values\":[[\"2026-09-02\",-1,\"'Compra\",\"'Puntual\"]]}");
        sheets.stub(
                "/sheet-1/values/'Septiembre%202026'!A2:D?valueInputOption=USER_ENTERED",
                "{\"spreadsheetId\":\"sheet-1\"}");
        // After prependRows writes the payroll at row 2, the A2:D free-row read
        // must show it so the normal row lands at row 3.
        sheets.stub(
                "/sheet-1/values/'Septiembre%202026'!A2:D",
                "{\"values\":[[\"2026-08-27\",1599.8,\"'NÓMINA\",\"'Nómina\"]]}");
        Path stateFile = sessionState();
        AppConfig cfg = enableBankingConfig("sess-eb-1", "ACME S.L.");
        Main main = mainFor(cfg, http, sheets, stateFile);

        Result first = CliTestSupport.capture(() -> main.dispatch(new String[] {"sync"}));
        assertEquals(0, first.exitCode());
        assertTrue(first.stdout().contains("appended 2 new row(s)"));
        int requestsAfterRun1 = sheets.requests.size();

        // Re-stub the ledger with both ids from the first run's _sync appends.
        List<FakeHttp.Request> ledgerAppends = sheets.requests.stream()
                .filter(r -> "POST".equals(r.method()) && r.url().endsWith("'_sync'!A2:B:append?valueInputOption=RAW"))
                .toList();
        StringBuilder ledgerStub = new StringBuilder("{\"values\": [");
        for (int i = 0; i < ledgerAppends.size(); i++) {
            JsonArray row = JsonParser.parseString(ledgerAppends.get(i).body())
                    .getAsJsonObject()
                    .getAsJsonArray("values")
                    .get(0)
                    .getAsJsonArray();
            if (i > 0) {
                ledgerStub.append(", ");
            }
            ledgerStub
                    .append("[\"")
                    .append(row.get(0).getAsString())
                    .append("\",\"")
                    .append(row.get(1).getAsString())
                    .append("\"]");
        }
        ledgerStub.append("]}");
        sheets.stub("/sheet-1/values/'_sync'!A:B", ledgerStub.toString());

        Result second = CliTestSupport.capture(() -> main.dispatch(new String[] {"sync"}));
        assertEquals(0, second.exitCode());
        assertTrue(second.stdout().contains("appended 0 new row(s), skipped 2 duplicate(s)"));
        assertTrue(sheets.requests.stream()
                .skip(requestsAfterRun1)
                .noneMatch(r -> "POST".equals(r.method()) && r.body().contains("insertDimension")));
        assertTrue(sheets.requests.stream().skip(requestsAfterRun1).noneMatch(r -> "PUT".equals(r.method())));
    }

    @Test
    void enableBankingSyncWithoutPayrollConceptKeepsDateMonthRouting() throws IOException {
        FakeHttp http = new FakeHttp(EB_BASE);
        stubSession(http, "[\"uuid-1\"]");
        stubAccountDetails(http, "uuid-1", "Cuenta Nominas");
        http.stub("/accounts/uuid-1/transactions?transaction_status=BOOK", PAYROLL_ONLY_TRANSACTION_JSON);
        FakeHttp sheets = SheetsTestSupport.fakeHttp();
        stubSpreadsheetTitles(sheets, "Agosto 2026");
        stubMonthSheet(sheets, "Agosto 2026");
        Path stateFile = sessionState();
        AppConfig cfg = enableBankingConfig("sess-eb-1", "");
        Main main = mainFor(cfg, http, sheets, stateFile);

        Result result = CliTestSupport.capture(() -> main.dispatch(new String[] {"sync"}));

        assertEquals(0, result.exitCode(), result.stderr());
        assertTrue(result.stdout().contains("appended 1 new row(s)"));
        FakeHttp.Request put = sheets.requests.stream()
                .filter(r -> "PUT".equals(r.method()) && r.url().contains("'Agosto%202026'!A"))
                .findFirst()
                .orElseThrow();
        assertTrue(put.url().endsWith("'Agosto%202026'!A2:D2?valueInputOption=USER_ENTERED"));
        assertEquals(
                "2026-08-27",
                JsonParser.parseString(put.body())
                        .getAsJsonObject()
                        .getAsJsonArray("values")
                        .get(0)
                        .getAsJsonArray()
                        .get(0)
                        .getAsString());
        assertTrue(sheets.requests.stream()
                .noneMatch(r -> "POST".equals(r.method()) && r.body().contains("insertDimension")));
    }

    @Test
    void enableBankingSyncDebitWithPayrollConceptStaysInItsMonth() throws IOException {
        FakeHttp http = new FakeHttp(EB_BASE);
        stubSession(http, "[\"uuid-1\"]");
        stubAccountDetails(http, "uuid-1", "Cuenta Nominas");
        http.stub("/accounts/uuid-1/transactions?transaction_status=BOOK", """
                {"transactions": [
                  {"entry_reference": "pay-neg-1", "credit_debit_indicator": "DRDT",
                   "transaction_amount": {"amount": "-10.00", "currency": "EUR"},
                   "remittance_information": ["ACME S.L. cargo"],
                   "booking_date": "2026-08-28"}
                ]}
                """);
        FakeHttp sheets = SheetsTestSupport.fakeHttp();
        stubSpreadsheetTitles(sheets, "Agosto 2026");
        stubMonthSheet(sheets, "Agosto 2026");
        Path stateFile = sessionState();
        AppConfig cfg = enableBankingConfig("sess-eb-1", "ACME S.L.");
        Main main = mainFor(cfg, http, sheets, stateFile);

        Result result = CliTestSupport.capture(() -> main.dispatch(new String[] {"sync"}));

        assertEquals(0, result.exitCode(), result.stderr());
        assertTrue(result.stdout().contains("appended 1 new row(s)"));
        FakeHttp.Request put = sheets.requests.stream()
                .filter(r -> "PUT".equals(r.method()) && r.url().contains("'Agosto%202026'!A"))
                .findFirst()
                .orElseThrow();
        assertTrue(put.url().endsWith("'Agosto%202026'!A2:D2?valueInputOption=USER_ENTERED"));
        assertEquals(
                "2026-08-28",
                JsonParser.parseString(put.body())
                        .getAsJsonObject()
                        .getAsJsonArray("values")
                        .get(0)
                        .getAsJsonArray()
                        .get(0)
                        .getAsString());
        assertTrue(sheets.requests.stream()
                .noneMatch(r -> "POST".equals(r.method()) && r.body().contains("insertDimension")));
    }

    @Test
    void enableBankingSyncRoutesBalanceConceptToPreviousMonthEnd() throws IOException {
        FakeHttp http = new FakeHttp(EB_BASE);
        stubSession(http, "[\"uuid-1\"]");
        stubAccountDetails(http, "uuid-1", "Cuenta Nominas");
        // Newest first: a balance-matching debit dated in Octubre (accented/case
        // variant of the concept) plus a normal Septiembre purchase.
        http.stub("/accounts/uuid-1/transactions?transaction_status=BOOK", """
                {"transactions": [
                  {"entry_reference": "bal-1", "credit_debit_indicator": "DRDT",
                   "transaction_amount": {"amount": "50.00", "currency": "EUR"},
                   "remittance_information": ["EQUÍLIBRIO DE Cuentas"],
                   "booking_date": "2026-10-05"},
                  {"entry_reference": "buy-1", "credit_debit_indicator": "DRDT",
                   "transaction_amount": {"amount": "30.10", "currency": "EUR"},
                   "remittance_information": ["Compra"],
                   "booking_date": "2026-09-02"}
                ]}
                """);
        FakeHttp sheets = SheetsTestSupport.fakeHttp();
        stubSpreadsheetTitles(sheets, "Septiembre 2026");
        stubMonthSheet(sheets, "Septiembre 2026");
        // First A2:D read (normal pass) is empty -> normal row at row 2; second
        // read (balance pass) shows it -> balance row lands at row 3.
        sheets.stubSequence(
                "/sheet-1/values/'Septiembre%202026'!A2:D",
                new Response(200, "{}"),
                new Response(200, "{\"values\":[[\"2026-09-02\",-30.1,\"'Compra\",\"'Puntual\"]]}"));
        Path stateFile = sessionState();
        AppConfig cfg = enableBankingConfig("sess-eb-1", "", "EQUILIBRIO DE CUENTAS");
        Main main = mainFor(cfg, http, sheets, stateFile);

        Result result = CliTestSupport.capture(() -> main.dispatch(new String[] {"sync"}));

        assertEquals(0, result.exitCode(), result.stderr());
        assertTrue(result.stdout().contains("appended 2 new row(s)"));
        assertTrue(result.stdout().contains("Septiembre 2026: 2 row(s)"));
        // The normal row is written at A2:D2 of the target month.
        FakeHttp.Request normalPut = sheets.requests.stream()
                .filter(r -> "PUT".equals(r.method())
                        && r.url().endsWith("'Septiembre%202026'!A2:D2?valueInputOption=USER_ENTERED"))
                .findFirst()
                .orElseThrow();
        assertEquals(
                "2026-09-02",
                JsonParser.parseString(normalPut.body())
                        .getAsJsonObject()
                        .getAsJsonArray("values")
                        .get(0)
                        .getAsJsonArray()
                        .get(0)
                        .getAsString());
        // The balance row lands after it at A3:D3, keeping its real next-month Fecha
        // and the normal (non-NÓMINA) description.
        FakeHttp.Request balancePut = sheets.requests.stream()
                .filter(r -> "PUT".equals(r.method())
                        && r.url().endsWith("'Septiembre%202026'!A3:D3?valueInputOption=USER_ENTERED"))
                .findFirst()
                .orElseThrow();
        JsonArray balanceRow = JsonParser.parseString(balancePut.body())
                .getAsJsonObject()
                .getAsJsonArray("values")
                .get(0)
                .getAsJsonArray();
        assertEquals("2026-10-05", balanceRow.get(0).getAsString());
        assertEquals(50.00, balanceRow.get(1).getAsDouble());
        assertEquals("'EQUÍLIBRIO DE Cuentas", balanceRow.get(2).getAsString());
        // No balance row is written to the transaction's own month tab.
        assertTrue(sheets.requests.stream().noneMatch(r -> r.url().contains("'Octubre%202026'")));
        // Both rows are recorded in the ledger under the target month tab.
        List<FakeHttp.Request> ledgerAppends = sheets.requests.stream()
                .filter(r -> "POST".equals(r.method()) && r.url().endsWith("'_sync'!A2:B:append?valueInputOption=RAW"))
                .toList();
        assertEquals(2, ledgerAppends.size());
        for (FakeHttp.Request ledgerAppend : ledgerAppends) {
            assertEquals(
                    "Septiembre 2026",
                    JsonParser.parseString(ledgerAppend.body())
                            .getAsJsonObject()
                            .getAsJsonArray("values")
                            .get(0)
                            .getAsJsonArray()
                            .get(0)
                            .getAsString());
        }
    }

    @Test
    void enableBankingSyncBalanceConceptMatchesDebitsAndCredits() throws IOException {
        FakeHttp http = new FakeHttp(EB_BASE);
        stubSession(http, "[\"uuid-1\"]");
        stubAccountDetails(http, "uuid-1", "Cuenta Nominas");
        // One debit and one credit matching the balance concept; both route to M-1.
        http.stub("/accounts/uuid-1/transactions?transaction_status=BOOK", """
                {"transactions": [
                  {"entry_reference": "bal-credit", "credit_debit_indicator": "CRDT",
                   "transaction_amount": {"amount": "100.00", "currency": "EUR"},
                   "remittance_information": ["Equilibrio de cuentas"],
                   "booking_date": "2026-10-05"},
                  {"entry_reference": "bal-debit", "credit_debit_indicator": "DRDT",
                   "transaction_amount": {"amount": "50.00", "currency": "EUR"},
                   "remittance_information": ["EQUILIBRIO DE CUENTAS"],
                   "booking_date": "2026-10-03"}
                ]}
                """);
        FakeHttp sheets = SheetsTestSupport.fakeHttp();
        stubSpreadsheetTitles(sheets, "Septiembre 2026");
        stubMonthSheet(sheets, "Septiembre 2026");
        Path stateFile = sessionState();
        AppConfig cfg = enableBankingConfig("sess-eb-1", "", "EQUILIBRIO DE CUENTAS");
        Main main = mainFor(cfg, http, sheets, stateFile);

        Result result = CliTestSupport.capture(() -> main.dispatch(new String[] {"sync"}));

        assertEquals(0, result.exitCode(), result.stderr());
        assertTrue(result.stdout().contains("appended 2 new row(s)"));
        FakeHttp.Request put = sheets.requests.stream()
                .filter(r -> "PUT".equals(r.method()) && r.url().contains("'Septiembre%202026'!A"))
                .findFirst()
                .orElseThrow();
        assertTrue(put.url().endsWith("'Septiembre%202026'!A2:D3?valueInputOption=USER_ENTERED"));
        JsonArray rows = JsonParser.parseString(put.body()).getAsJsonObject().getAsJsonArray("values");
        assertEquals(2, rows.size());
        assertEquals("2026-10-03", rows.get(0).getAsJsonArray().get(0).getAsString());
        assertEquals("2026-10-05", rows.get(1).getAsJsonArray().get(0).getAsString());
        assertTrue(sheets.requests.stream().noneMatch(r -> r.url().contains("'Octubre%202026'")));
    }

    @Test
    void enableBankingSyncPayrollTakesPrecedenceOverBalanceConcept() throws IOException {
        FakeHttp http = new FakeHttp(EB_BASE);
        stubSession(http, "[\"uuid-1\"]");
        stubAccountDetails(http, "uuid-1", "Cuenta Nominas");
        // Positive credit matching both configured concepts: payroll wins.
        http.stub("/accounts/uuid-1/transactions?transaction_status=BOOK", """
                {"transactions": [
                  {"entry_reference": "pay-1", "credit_debit_indicator": "CRDT",
                   "transaction_amount": {"amount": "1599.80", "currency": "EUR"},
                   "remittance_information": ["ACME S.L. NOMINA Equilibrio de cuentas"],
                   "booking_date": "2026-08-27"}
                ]}
                """);
        FakeHttp sheets = SheetsTestSupport.fakeHttp();
        stubSpreadsheetTitles(sheets, "Septiembre 2026");
        stubMonthSheet(sheets, "Septiembre 2026");
        // Empty A2:D2 -> the payroll is written directly at row 2.
        sheets.stub("/sheet-1/values/'Septiembre%202026'!A2:D2", "{}");
        Path stateFile = sessionState();
        AppConfig cfg = enableBankingConfig("sess-eb-1", "ACME S.L.", "EQUILIBRIO DE CUENTAS");
        Main main = mainFor(cfg, http, sheets, stateFile);

        Result result = CliTestSupport.capture(() -> main.dispatch(new String[] {"sync"}));

        assertEquals(0, result.exitCode(), result.stderr());
        assertTrue(result.stdout().contains("appended 1 new row(s)"));
        // Payroll routing: next month's tab at row 2, NÓMINA display.
        FakeHttp.Request put = sheets.requests.stream()
                .filter(r -> "PUT".equals(r.method()) && r.url().contains("'Septiembre%202026'!A"))
                .findFirst()
                .orElseThrow();
        assertTrue(put.url().endsWith("'Septiembre%202026'!A2:D?valueInputOption=USER_ENTERED"));
        JsonArray row = JsonParser.parseString(put.body())
                .getAsJsonObject()
                .getAsJsonArray("values")
                .get(0)
                .getAsJsonArray();
        assertEquals("2026-08-27", row.get(0).getAsString());
        assertEquals("'NÓMINA", row.get(2).getAsString());
        // The balance concept did not route it to the previous month.
        assertTrue(sheets.requests.stream().noneMatch(r -> r.url().contains("'Agosto%202026'")));
        assertTrue(sheets.requests.stream()
                .noneMatch(r -> "POST".equals(r.method()) && r.body().contains("insertDimension")));
    }

    @Test
    void enableBankingSyncWithoutBalanceConceptKeepsDateMonthRouting() throws IOException {
        FakeHttp http = new FakeHttp(EB_BASE);
        stubSession(http, "[\"uuid-1\"]");
        stubAccountDetails(http, "uuid-1", "Cuenta Nominas");
        http.stub("/accounts/uuid-1/transactions?transaction_status=BOOK", """
                {"transactions": [
                  {"entry_reference": "bal-1", "credit_debit_indicator": "DRDT",
                   "transaction_amount": {"amount": "50.00", "currency": "EUR"},
                   "remittance_information": ["EQUILIBRIO DE CUENTAS"],
                   "booking_date": "2026-10-05"}
                ]}
                """);
        FakeHttp sheets = SheetsTestSupport.fakeHttp();
        stubSpreadsheetTitles(sheets, "Octubre 2026");
        stubMonthSheet(sheets, "Octubre 2026");
        Path stateFile = sessionState();
        AppConfig cfg = enableBankingConfig("sess-eb-1", "", "");
        Main main = mainFor(cfg, http, sheets, stateFile);

        Result result = CliTestSupport.capture(() -> main.dispatch(new String[] {"sync"}));

        assertEquals(0, result.exitCode(), result.stderr());
        assertTrue(result.stdout().contains("appended 1 new row(s)"));
        // Blank balance concept: the row keeps its own date-month tab.
        FakeHttp.Request put = sheets.requests.stream()
                .filter(r -> "PUT".equals(r.method()) && r.url().contains("'Octubre%202026'!A"))
                .findFirst()
                .orElseThrow();
        assertTrue(put.url().endsWith("'Octubre%202026'!A2:D2?valueInputOption=USER_ENTERED"));
        assertEquals(
                "2026-10-05",
                JsonParser.parseString(put.body())
                        .getAsJsonObject()
                        .getAsJsonArray("values")
                        .get(0)
                        .getAsJsonArray()
                        .get(0)
                        .getAsString());
        assertTrue(sheets.requests.stream().noneMatch(r -> r.url().contains("'Septiembre%202026'")));
    }

    @Test
    void enableBankingSyncRoutesDecemberPayrollToJanuary() throws IOException {
        FakeHttp http = new FakeHttp(EB_BASE);
        stubSession(http, "[\"uuid-1\"]");
        stubAccountDetails(http, "uuid-1", "Cuenta Nominas");
        http.stub(
                "/accounts/uuid-1/transactions?transaction_status=BOOK",
                PAYROLL_ONLY_TRANSACTION_JSON.replace("2026-08-27", "2026-12-30"));
        FakeHttp sheets = SheetsTestSupport.fakeHttp();
        stubSpreadsheetTitles(sheets, "Enero 2027");
        stubMonthSheet(sheets, "Enero 2027");
        sheets.stub(
                "/sheet-1/values/'Enero%202027'!A2:D2", "{\"values\":[[\"2027-01-02\",-1,\"'Compra\",\"'Puntual\"]]}");
        sheets.stub(
                "/sheet-1/values/'Enero%202027'!A2:D?valueInputOption=USER_ENTERED", "{\"spreadsheetId\":\"sheet-1\"}");
        Path stateFile = sessionState();
        AppConfig cfg = enableBankingConfig("sess-eb-1", "ACME S.L.");
        Main main = mainFor(cfg, http, sheets, stateFile);

        Result result = CliTestSupport.capture(() -> main.dispatch(new String[] {"sync"}));

        assertEquals(0, result.exitCode(), result.stderr());
        assertTrue(result.stdout().contains("appended 1 new row(s)"));
        assertTrue(sheets.requests.stream()
                .anyMatch(r -> "PUT".equals(r.method())
                        && r.url().endsWith("'Enero%202027'!A2:D?valueInputOption=USER_ENTERED")));
        FakeHttp.Request insert = sheets.requests.stream()
                .filter(r -> "POST".equals(r.method())
                        && r.url().endsWith("/sheet-1:batchUpdate")
                        && r.body().contains("insertDimension"))
                .findFirst()
                .orElseThrow();
        assertEquals(
                0,
                JsonParser.parseString(insert.body())
                        .getAsJsonObject()
                        .getAsJsonArray("requests")
                        .get(0)
                        .getAsJsonObject()
                        .getAsJsonObject("insertDimension")
                        .getAsJsonObject("range")
                        .get("sheetId")
                        .getAsInt());
    }

    @Test
    void enableBankingSyncInsertsPayrollIntoNewMonthTab() throws IOException {
        FakeHttp http = new FakeHttp(EB_BASE);
        stubSession(http, "[\"uuid-1\"]");
        stubAccountDetails(http, "uuid-1", "Cuenta Nominas");
        http.stub("/accounts/uuid-1/transactions?transaction_status=BOOK", PAYROLL_ONLY_TRANSACTION_JSON);
        FakeHttp sheets = SheetsTestSupport.fakeHttp();
        stubSpreadsheetTitles(sheets, "Hoja 1");
        stubLedger(sheets, "{}");
        // Override the plain batchUpdate reply so the duplicateSheet create records sheetId 42.
        sheets.stub(
                "/sheet-1:batchUpdate",
                "{\"replies\":[{\"duplicateSheet\":{\"properties\":{\"sheetId\":42,\"title\":\"Septiembre 2026\"}}}]}");
        sheets.stub("/sheet-1/values/'Septiembre%202026'!A1:D1", "{}");
        sheets.stub(
                "/sheet-1/values/'Septiembre%202026'!A1:D:append?valueInputOption=RAW",
                "{\"spreadsheetId\":\"sheet-1\"}");
        sheets.stub(
                "/sheet-1/values/'Septiembre%202026'!A2:D?valueInputOption=USER_ENTERED",
                "{\"spreadsheetId\":\"sheet-1\"}");
        sheets.stub("/sheet-1/values/'Septiembre%202026'!A2:D2", "{}");
        Path stateFile = sessionState();
        AppConfig cfg = enableBankingConfig("sess-eb-1", "ACME S.L.");
        Main main = mainFor(cfg, http, sheets, stateFile);

        Result result = CliTestSupport.capture(() -> main.dispatch(new String[] {"sync"}));

        assertEquals(0, result.exitCode(), result.stderr());
        assertTrue(result.stdout().contains("appended 1 new row(s)"));
        assertTrue(sheets.requests.stream()
                .noneMatch(r -> "POST".equals(r.method())
                        && r.url().endsWith("/sheet-1:batchUpdate")
                        && r.body().contains("insertDimension")));
        FakeHttp.Request format = sheets.requests.stream()
                .filter(r -> r.body() != null && r.body().contains("repeatCell"))
                .findFirst()
                .orElseThrow();
        assertTrue(format.body().contains("\"sheetId\":42"));
        assertTrue(sheets.requests.stream()
                .anyMatch(r -> "PUT".equals(r.method())
                        && r.url().endsWith("'Septiembre%202026'!A2:D?valueInputOption=USER_ENTERED")));
    }

    @Test
    void enableBankingSyncCreatesMonthTabsInChronologicalOrderWithPayrollRouting() throws IOException {
        FakeHttp http = new FakeHttp(EB_BASE);
        stubSession(http, "[\"uuid-1\"]");
        stubAccountDetails(http, "uuid-1", "Cuenta Nominas");
        // Normal Agosto debit plus the payroll credit; the payroll routes to Septiembre,
        // so the payroll month is written first but must not be created first.
        http.stub("/accounts/uuid-1/transactions?transaction_status=BOOK", """
                {"transactions": [
                  {"entry_reference": "buy-1", "credit_debit_indicator": "DRDT",
                   "transaction_amount": {"amount": "30.10", "currency": "EUR"},
                   "remittance_information": ["Compra"],
                   "booking_date": "2026-08-05"},
                  {"entry_reference": "pay-1", "credit_debit_indicator": "CRDT",
                   "transaction_amount": {"amount": "1599.80", "currency": "EUR"},
                   "remittance_information": ["ACME S.L. NOMINA"],
                   "booking_date": "2026-08-27"}
                ]}
                """);
        FakeHttp sheets = SheetsTestSupport.fakeHttp();
        stubSpreadsheetTitles(sheets, "Hoja 1");
        stubMonthSheet(sheets, "Agosto 2026");
        stubMonthSheet(sheets, "Septiembre 2026");
        sheets.stub(
                "/sheet-1/values/'Septiembre%202026'!A2:D?valueInputOption=USER_ENTERED",
                "{\"spreadsheetId\":\"sheet-1\"}");
        sheets.stub("/sheet-1/values/'Septiembre%202026'!A2:D2", "{}");
        // The two duplicateSheet creations consume the sequence; later batchUpdates
        // (addSheet _sync, repeatCell, insertDimension) fall back to the plain stub.
        sheets.stubSequence(
                "/sheet-1:batchUpdate",
                new Response(200, "{\"replies\":[{\"duplicateSheet\":{\"properties\":{\"sheetId\":41}}}]}"),
                new Response(200, "{\"replies\":[{\"duplicateSheet\":{\"properties\":{\"sheetId\":42}}}]}"));
        Path stateFile = sessionState();
        AppConfig cfg = enableBankingConfig("sess-eb-1", "ACME S.L.");
        Main main = mainFor(cfg, http, sheets, stateFile);

        Result result = CliTestSupport.capture(() -> main.dispatch(new String[] {"sync"}));

        assertEquals(0, result.exitCode(), result.stderr());
        assertTrue(result.stdout().contains("appended 2 new row(s)"));
        List<FakeHttp.Request> creations = sheets.requests.stream()
                .filter(r -> "POST".equals(r.method())
                        && r.url().endsWith("/sheet-1:batchUpdate")
                        && r.body().contains("\"duplicateSheet\""))
                .toList();
        List<String> createdTitles = creations.stream()
                .map(r -> JsonParser.parseString(r.body())
                        .getAsJsonObject()
                        .getAsJsonArray("requests")
                        .get(0)
                        .getAsJsonObject()
                        .getAsJsonObject("duplicateSheet")
                        .get("newSheetName")
                        .getAsString())
                .toList();
        // Tabs are created in ascending YearMonth order, not in write order.
        assertTrue(createdTitles.equals(List.of("Agosto 2026", "Septiembre 2026")), createdTitles.toString());
        List<Integer> createdIndexes = creations.stream()
                .map(r -> JsonParser.parseString(r.body())
                        .getAsJsonObject()
                        .getAsJsonArray("requests")
                        .get(0)
                        .getAsJsonObject()
                        .getAsJsonObject("duplicateSheet")
                        .get("insertSheetIndex")
                        .getAsInt())
                .toList();
        assertTrue(createdIndexes.equals(List.of(1, 2)), createdIndexes.toString());
        // _sync is created after the chronologically ordered month tabs.
        int lastDuplicate = -1;
        int syncCreate = -1;
        for (int i = 0; i < sheets.requests.size(); i++) {
            FakeHttp.Request r = sheets.requests.get(i);
            if (!"POST".equals(r.method()) || !r.url().endsWith("/sheet-1:batchUpdate")) {
                continue;
            }
            if (r.body().contains("\"duplicateSheet\"")) {
                lastDuplicate = i;
            }
            if (r.body().contains("\"addSheet\"") && r.body().contains("\"_sync\"")) {
                syncCreate = i;
            }
        }
        assertTrue(syncCreate > lastDuplicate);
        // Payroll (Septiembre, sheetId 42) is still written before the normal Agosto append.
        assertTrue(sheets.requests.stream()
                .noneMatch(r -> "POST".equals(r.method())
                        && r.url().endsWith("/sheet-1:batchUpdate")
                        && r.body().contains("insertDimension")));
        FakeHttp.Request put = sheets.requests.stream()
                .filter(r -> "PUT".equals(r.method())
                        && r.url().endsWith("'Septiembre%202026'!A2:D?valueInputOption=USER_ENTERED"))
                .findFirst()
                .orElseThrow();
        FakeHttp.Request agostoPut = sheets.requests.stream()
                .filter(r -> "PUT".equals(r.method())
                        && r.url().endsWith("'Agosto%202026'!A2:D2?valueInputOption=USER_ENTERED"))
                .findFirst()
                .orElseThrow();
        FakeHttp.Request septiembrePut = sheets.requests.stream()
                .filter(r -> "PUT".equals(r.method())
                        && r.url().endsWith("'Septiembre%202026'!A2:D?valueInputOption=USER_ENTERED"))
                .findFirst()
                .orElseThrow();
        assertTrue(sheets.requests.indexOf(septiembrePut) < sheets.requests.indexOf(agostoPut));
    }

    @Test
    void enableBankingSyncProtectsClosedMonthsAfterAppend() throws IOException {
        FakeHttp http = new FakeHttp(EB_BASE);
        stubSession(http, "[\"uuid-1\"]");
        stubAccountDetails(http, "uuid-1", "Cuenta Nominas");
        http.stub("/accounts/uuid-1/transactions?transaction_status=BOOK", """
                {"transactions": [
                  {"entry_reference": "ref-1", "credit_debit_indicator": "CRDT",
                   "transaction_amount": {"amount": "1200.50", "currency": "EUR"},
                   "remittance_information": ["Nomina"],
                   "booking_date": "2026-10-15"}
                ]}
                """);
        FakeHttp sheets = SheetsTestSupport.fakeHttp();
        stubSpreadsheetTitles(sheets, "Octubre 2026", "_sync");
        stubMonthSheet(sheets, "Octubre 2026");
        SheetsTestSupport.stubProtectionMetadata(
                sheets, "{\"sheets\":[{\"properties\":{\"sheetId\":7,\"title\":\"Octubre 2026\"}}]}");
        Path stateFile = sessionState();
        AppConfig cfg = enableBankingConfig("sess-eb-1");
        Main main = new Main(
                c -> enableBankingClient(c, http),
                () -> cfg,
                () -> new GoogleSheetsClient(SheetsTestSupport.config(), sheets),
                stateFile,
                () -> {},
                () -> YearMonth.of(2026, 11));

        Result result = CliTestSupport.capture(() -> main.dispatch(new String[] {"sync"}));

        assertEquals(0, result.exitCode());
        assertTrue(result.stdout().contains("protected 1 closed month tab(s)"));
        List<FakeHttp.Request> protectionUpdates = sheets.requests.stream()
                .filter(r -> "POST".equals(r.method())
                        && r.url().endsWith("/sheet-1:batchUpdate")
                        && r.body().contains("addProtectedRange"))
                .toList();
        assertEquals(1, protectionUpdates.size());
        JsonObject protectedRange = JsonParser.parseString(
                        protectionUpdates.get(0).body())
                .getAsJsonObject()
                .getAsJsonArray("requests")
                .get(0)
                .getAsJsonObject()
                .getAsJsonObject("addProtectedRange")
                .getAsJsonObject("protectedRange");
        assertEquals(7, protectedRange.getAsJsonObject("range").get("sheetId").getAsInt());
        assertTrue(protectedRange.get("warningOnly").getAsBoolean());
        FakeHttp.Request put = sheets.requests.stream()
                .filter(r -> "PUT".equals(r.method()) && r.url().contains("'Octubre%202026'!A"))
                .findFirst()
                .orElseThrow();
        int putIndex = sheets.requests.indexOf(put);
        assertTrue(sheets.requests.indexOf(protectionUpdates.get(0)) > putIndex);
    }

    @Test
    void syncLeavesCurrentMonthUnprotected() throws IOException {
        FakeHttp http = new FakeHttp(EB_BASE);
        stubSession(http, "[\"uuid-1\"]");
        stubAccountDetails(http, "uuid-1", "Cuenta Nominas");
        http.stub("/accounts/uuid-1/transactions?transaction_status=BOOK", """
                {"transactions": [
                  {"entry_reference": "ref-1", "credit_debit_indicator": "CRDT",
                   "transaction_amount": {"amount": "1200.50", "currency": "EUR"},
                   "remittance_information": ["Nomina"],
                   "booking_date": "2026-11-01"}
                ]}
                """);
        FakeHttp sheets = SheetsTestSupport.fakeHttp();
        stubSpreadsheetTitles(sheets, "Noviembre 2026", "_sync");
        stubMonthSheet(sheets, "Noviembre 2026");
        SheetsTestSupport.stubProtectionMetadata(
                sheets, "{\"sheets\":[{\"properties\":{\"sheetId\":9,\"title\":\"Noviembre 2026\"}}]}");
        Path stateFile = sessionState();
        AppConfig cfg = enableBankingConfig("sess-eb-1");
        Main main = new Main(
                c -> enableBankingClient(c, http),
                () -> cfg,
                () -> new GoogleSheetsClient(SheetsTestSupport.config(), sheets),
                stateFile,
                () -> {},
                () -> YearMonth.of(2026, 11));

        Result result = CliTestSupport.capture(() -> main.dispatch(new String[] {"sync"}));

        assertEquals(0, result.exitCode(), result.stderr());
        assertTrue(result.stdout().contains("protected 0 closed month tab(s)"));
        assertTrue(sheets.requests.stream()
                .filter(r -> "POST".equals(r.method()) && r.url().endsWith("/sheet-1:batchUpdate"))
                .noneMatch(r -> r.body().contains("addProtectedRange")));
    }

    @Test
    void enableBankingConnectWithoutCredentialsExitsNonZero() {
        FakeHttp http = new FakeHttp(EB_BASE);
        Path stateFile = tempDir.resolve("state.properties");
        AppConfig noCredentials = new AppConfig("", "", "", "", new AccountConfig("enablebanking", "uuid-1"));

        Result result = runEnableBanking(http, stateFile, noCredentials, "connect");

        assertEquals(1, result.exitCode());
        assertTrue(result.stderr().contains("ENABLE_BANKING_APP_ID"));
    }

    @Test
    void fetchWithoutConnectionExitsNonZero() {
        FakeHttp http = new FakeHttp(EB_BASE);
        Path stateFile = tempDir.resolve("missing.properties");

        Result result = runEnableBanking(http, stateFile, enableBankingConfig(""), "fetch");

        assertEquals(1, result.exitCode());
        assertTrue(result.stderr().contains("run `connect` once"));
        assertTrue(result.stderr().contains("ENABLE_BANKING_SESSION_ID"));
    }

    @Test
    void fetchWithoutAccountsExitsNonZero() {
        FakeHttp http = new FakeHttp(EB_BASE);
        Path stateFile = tempDir.resolve("state.properties");
        AppConfig noAccounts =
                new AppConfig("app-1", TestKeys.base64Pem(), "http://127.0.0.1:8765/bank2sheets/callback", "", null);

        Result result = runEnableBanking(http, stateFile, noAccounts, "fetch");

        assertEquals(1, result.exitCode());
        assertTrue(result.stderr().contains("no account configured"));
    }

    @Test
    void fetchIgnoresLegacySaltEdgeStateKey() throws IOException {
        FakeHttp http = new FakeHttp(EB_BASE);
        stubSession(http, "[\"uuid-1\"]");
        stubAccountDetails(http, "uuid-1", "Cuenta Nominas");
        http.stub("/accounts/uuid-1/transactions?transaction_status=BOOK", NOMINA_TRANSACTION_JSON);
        Path stateFile = tempDir.resolve("state.properties");
        Files.writeString(stateFile, "saltedge.connection_id=conn-1\nenablebanking.session_id=sess-eb-1\n");

        Result result = runEnableBanking(http, stateFile, enableBankingConfig(""), "fetch");

        assertEquals(0, result.exitCode());
        assertTrue(result.stdout().contains("Account uuid-1 (Cuenta Nominas): 1 transaction(s)"));
    }

    @Test
    void syncWithoutSheetsConfigExitsNonZero() {
        FakeHttp http = new FakeHttp(EB_BASE);
        Path stateFile = tempDir.resolve("state.properties");

        Result result = CliTestSupport.capture(() -> new Main(
                        c -> enableBankingClient(c, http),
                        () -> enableBankingConfig("sess-eb-1"),
                        () -> GoogleSheetsClient.create(new SheetsConfig("", "")),
                        stateFile,
                        () -> {})
                .dispatch(new String[] {"sync"}));

        assertEquals(1, result.exitCode());
        assertTrue(result.stderr().contains("GOOGLE_SERVICE_ACCOUNT_B64"));
    }

    @Test
    void syncWithSheetsErrorExitsNonZero() throws IOException {
        FakeHttp http = new FakeHttp(EB_BASE);
        stubSession(http, "[\"uuid-1\"]");
        stubAccountDetails(http, "uuid-1", "Cuenta Nominas");
        http.stub("/accounts/uuid-1/transactions?transaction_status=BOOK", NOMINA_TRANSACTION_JSON);
        FakeHttp sheets = SheetsTestSupport.fakeHttp();
        stubSpreadsheetTitles(sheets, "Agosto 2026");
        stubLedger(sheets, "{}");
        sheets.stub("/sheet-1/values/'_sync'!A:B", 403, "{\"error\":{\"message\":\"permission denied\"}}");
        Path stateFile = sessionState();

        Result result = runEnableBanking(http, sheets, stateFile, enableBankingConfig(""), "sync");

        assertEquals(1, result.exitCode());
        assertTrue(result.stderr().contains("Google Sheets read failed"));
    }

    @Test
    void syncWithoutConnectionExitsNonZero() {
        FakeHttp http = new FakeHttp(EB_BASE);
        Path stateFile = tempDir.resolve("missing.properties");

        Result result = runEnableBanking(http, stateFile, enableBankingConfig(""), "sync");

        assertEquals(1, result.exitCode());
        assertTrue(result.stderr().contains("run `connect` once"));
    }

    @Test
    void enableBankingFetchWithProviderErrorExitsNonZero() throws IOException {
        FakeHttp http = new FakeHttp(EB_BASE);
        http.responses.put(
                "/accounts/uuid-1/transactions?transaction_status=BOOK", new Response(500, "{\"error\": \"boom\"}"));
        Path stateFile = sessionState();

        Result result = runEnableBanking(http, stateFile, enableBankingConfig(""), "fetch");

        assertEquals(1, result.exitCode());
        assertTrue(result.stderr().contains("Enable Banking request failed"));
    }

    @Test
    void enableBankingSyncWithRateLimitExitsNonZeroAndExplains() throws IOException {
        FakeHttp http = new FakeHttp(EB_BASE);
        stubSession(http, "[\"uuid-1\"]");
        stubAccountDetails(http, "uuid-1", "Cuenta Nominas");
        http.responses.put(
                "/accounts/uuid-1/transactions?transaction_status=BOOK",
                new Response(
                        429,
                        "{\"code\":429,\"message\":\"[HUB046] Allowed number of accesses exceeded for consent.\","
                                + "\"detail\":{\"message\":\"[HUB046] Allowed number of accesses exceeded for consent.\","
                                + "\"error_name\":\"RateLimitException\",\"error_data\":{}},"
                                + "\"error\":\"ASPSP_RATE_LIMIT_EXCEEDED\"}"));
        Path stateFile = sessionState();

        Result result = runEnableBanking(http, stateFile, enableBankingConfig(""), "sync");

        assertEquals(1, result.exitCode());
        assertTrue(result.stderr().contains("sync:"));
        assertTrue(result.stderr().contains("ASPSP_RATE_LIMIT_EXCEEDED"));
        assertTrue(result.stderr().contains("background AIS access allowance"));
    }

    @Test
    void doctorReportsOkWithoutBankCalls() {
        FakeHttp http = new FakeHttp(EB_BASE);
        FakeHttp sheets = SheetsTestSupport.fakeHttp();
        stubSpreadsheetTitles(sheets, "Hoja 1", "Agosto 2026");
        sheets.stub("/sheet-1/values/'Hoja%201'!A1:D1", SheetsTestSupport.HEADER_JSON);
        sheets.stub("/sheet-1/values/'Agosto%202026'!A1:D1", SheetsTestSupport.HEADER_JSON);
        Path stateFile = tempDir.resolve("state.properties");

        Result result = runEnableBanking(http, sheets, stateFile, enableBankingConfig("sess-eb-1"), "doctor");

        assertEquals(0, result.exitCode(), result.stderr());
        assertTrue(result.stdout().contains("doctor: OK Enable Banking configuration and signing key"));
        assertTrue(result.stdout().contains("doctor: OK Google Sheets access and headers"));
        assertTrue(result.stdout().contains("doctor: all checks passed"));
        // No Enable Banking endpoint was called: doctor spends no bank access.
        assertTrue(http.requests.isEmpty());
        // Only token/metadata/header GETs: no Sheets write of any kind.
        assertTrue(sheets.requests.stream().noneMatch(r -> r.url().contains(":batchUpdate")));
        assertTrue(sheets.requests.stream().noneMatch(r -> r.url().contains(":append")));
        assertTrue(sheets.requests.stream().noneMatch(r -> "PUT".equals(r.method())));
    }

    @Test
    void doctorFailsOnUnexpectedHeaderWithoutBankCalls() {
        FakeHttp http = new FakeHttp(EB_BASE);
        FakeHttp sheets = SheetsTestSupport.fakeHttp();
        stubSpreadsheetTitles(sheets, "Agosto 2026");
        sheets.stub(
                "/sheet-1/values/'Agosto%202026'!A1:D1",
                "{\"values\":[[\"Fecha\",\"Descripción\",\"Importe\",\"Moneda\"]]}");
        Path stateFile = tempDir.resolve("state.properties");

        Result result = runEnableBanking(http, sheets, stateFile, enableBankingConfig("sess-eb-1"), "doctor");

        assertEquals(1, result.exitCode());
        assertTrue(result.stderr().contains("doctor:"));
        assertTrue(result.stderr().contains("unexpected header"));
        assertTrue(http.requests.isEmpty());
        assertTrue(sheets.requests.stream().noneMatch(r -> r.url().contains(":batchUpdate")));
        assertTrue(sheets.requests.stream().noneMatch(r -> r.url().contains(":append")));
        assertTrue(sheets.requests.stream().noneMatch(r -> "PUT".equals(r.method())));
    }

    /** Enable Banking config with valid credentials and the given session id (blank = unset). */
    private static AppConfig enableBankingConfig(String sessionId) {
        return enableBankingConfig(sessionId, "");
    }

    /** Same as above with a payroll concept (blank = payroll routing off). */
    private static AppConfig enableBankingConfig(String sessionId, String payrollConcept) {
        return enableBankingConfig(sessionId, payrollConcept, "");
    }

    /** Same as above with a payroll and a balance concept (blank = routing off). */
    private static AppConfig enableBankingConfig(String sessionId, String payrollConcept, String balanceConcept) {
        return new AppConfig(
                "app-1",
                TestKeys.base64Pem(),
                "http://127.0.0.1:8765/bank2sheets/callback",
                sessionId,
                "",
                "",
                "",
                new AccountConfig("enablebanking", "uuid-1"),
                payrollConcept,
                balanceConcept);
    }

    /** Writes the runtime state file with the Enable Banking session id and returns its path. */
    private Path sessionState() throws IOException {
        Path stateFile = tempDir.resolve("state.properties");
        Files.writeString(stateFile, "enablebanking.session_id=sess-eb-1\n");
        return stateFile;
    }

    private static Result runEnableBanking(FakeHttp http, Path stateFile, AppConfig config, String... args) {
        return runEnableBanking(http, SheetsTestSupport.fakeHttp(), stateFile, config, args);
    }

    private static Result runEnableBanking(
            FakeHttp http, FakeHttp sheets, Path stateFile, AppConfig config, String... args) {
        return CliTestSupport.capture(
                () -> mainFor(config, http, sheets, stateFile).dispatch(args));
    }

    /** Main wired with the Enable Banking client and the given Sheets fake backend. */
    private static Main mainFor(AppConfig cfg, FakeHttp http, FakeHttp sheets, Path stateFile) {
        return new Main(
                c -> enableBankingClient(c, http),
                () -> cfg,
                () -> new GoogleSheetsClient(SheetsTestSupport.config(), sheets),
                stateFile,
                () -> {});
    }

    /** Builds the Enable Banking client with a fake HTTP backend and a state-echoing receiver. */
    private static EnableBankingClient enableBankingClient(AppConfig config, FakeHttp http) {
        EnableBankingClient client =
                new EnableBankingClient(config.enableBankingConfig(), http, echoStateReceiver(http), () -> FIXED_NOW);
        if (!config.enableBankingSessionId().isBlank()) {
            client.setSessionId(config.enableBankingSessionId());
        }
        return client;
    }

    /** Receiver that echoes the real state generated by connect() from the recorded /auth request. */
    private static AuthorizationCodeReceiver echoStateReceiver(FakeHttp http) {
        return () -> {
            String authBody = http.requests.stream()
                    .filter(r -> r.url().endsWith("/auth"))
                    .findFirst()
                    .orElseThrow()
                    .body();
            String state = JsonParser.parseString(authBody)
                    .getAsJsonObject()
                    .get("state")
                    .getAsString();
            return "https://cb?code=the-code&state=" + state;
        };
    }

    /** Stubs the session response with the given JSON array of account ids. */
    private static void stubSession(FakeHttp http, String accountsJson) {
        http.stub("/sessions/sess-eb-1", "{\"status\": \"AUTHORIZED\", \"accounts\": " + accountsJson + "}");
    }

    /** Stubs the account-details response for one account id. */
    private static void stubAccountDetails(FakeHttp http, String uuid, String name) {
        http.stub("/accounts/" + uuid + "/details", "{\"name\": \"" + name + "\"}");
    }

    /** Stubs the spreadsheet metadata response with the given tab titles. */
    private static void stubSpreadsheetTitles(FakeHttp sheets, String... titles) {
        SheetsTestSupport.stubToken(sheets);
        SheetsTestSupport.stubSheetTitles(sheets, titles);
        SheetsTestSupport.stubProtectionMetadata(sheets, "{}");
    }

    /** Stubs one existing month tab: header row, empty ledger, empty A2:D read, and a visible-PUT prefix. */
    private static void stubMonthSheet(FakeHttp sheets, String title) {
        String encoded = title.replace(" ", "%20");
        sheets.stub("/sheet-1/values/'" + encoded + "'!A1:D1", SheetsTestSupport.HEADER_JSON);
        stubLedger(sheets, "{}");
        sheets.stub("/sheet-1/values/'" + encoded + "'!A2:D", "{}");
        // The visible PUT range depends on the computed start row, so match by prefix.
        sheets.stubPrefix("/sheet-1/values/'" + encoded + "'!A", "{\"spreadsheetId\":\"sheet-1\"}");
    }

    /** Stubs the hidden _sync ledger: tab creation, read range, header append, and data append. */
    private static void stubLedger(FakeHttp sheets, String dataJson) {
        sheets.stub("/sheet-1:batchUpdate", "{\"spreadsheetId\":\"sheet-1\"}");
        sheets.stub("/sheet-1/values/'_sync'!A:B", dataJson);
        sheets.stub("/sheet-1/values/'_sync'!A1:B:append?valueInputOption=RAW", "{\"spreadsheetId\":\"sheet-1\"}");
        sheets.stub("/sheet-1/values/'_sync'!A2:B:append?valueInputOption=RAW", "{\"spreadsheetId\":\"sheet-1\"}");
    }
}
