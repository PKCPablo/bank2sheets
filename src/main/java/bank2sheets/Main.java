package bank2sheets;

import bank2sheets.categorize.CategoryClassifier;
import bank2sheets.categorize.ConceptAliases;
import bank2sheets.categorize.TextNormalizer;
import bank2sheets.config.AccountConfig;
import bank2sheets.config.AppConfig;
import bank2sheets.config.EnableBankingConfig;
import bank2sheets.config.RuntimeState;
import bank2sheets.config.SheetsConfig;
import bank2sheets.http.Rs256Jwt;
import bank2sheets.model.Account;
import bank2sheets.model.Transaction;
import bank2sheets.openbanking.ProviderSources;
import bank2sheets.openbanking.TransactionSource;
import bank2sheets.sheets.GoogleSheetsClient;
import bank2sheets.sheets.SheetRow;
import com.google.gson.JsonObject;
import java.io.Console;
import java.nio.file.Path;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Command line entrypoint for bank2sheets.
 *
 * <p>Dispatch plus the {@code connect}/{@code fetch}/{@code sync}/{@code doctor}
 * commands live here. Credentials are read from the environment at runtime, never stored in
 * the repository. Only the Enable Banking session id is persisted, in a
 * gitignored runtime state file.
 */
public final class Main {

    private static final String STATE_FILE = "bank2sheets-state.properties";

    private static final String PAYROLL_DESCRIPTION = "NÓMINA";

    private static final String USAGE = """
            Usage: bank2sheets <command>

            Commands:
              connect   Authorize a bank account (one-time AIS-only consent)
              fetch     Fetch transactions for the configured account and print them as JSON
              sync      Fetch transactions and sync new ones to Google Sheets (idempotent)
              doctor    Validate configuration and Google Sheets access without calling the bank
              help      Show this help

            Configuration is read from environment variables at runtime.
            Enable Banking:
              ENABLE_BANKING_APP_ID, ENABLE_BANKING_PRIVATE_KEY_B64, ENABLE_BANKING_REDIRECT_URL
              ENABLE_BANKING_SESSION_ID (optional once `connect` has run)
              ENABLE_BANKING_ASPSP_NAME, ENABLE_BANKING_ASPSP_COUNTRY, ENABLE_BANKING_PSU_TYPE
                                    (optional bank selection; default BBVA/ES/personal)
            Shared:
              BANK2SHEETS_ACCOUNTS  single provider:accountId[:label] entry
                                    (e.g. enablebanking:<uuid>)
              GOOGLE_SERVICE_ACCOUNT_B64, GOOGLE_SPREADSHEET_ID (required for `sync`)
            """;

    private final Function<AppConfig, TransactionSource> sources;
    private final Supplier<AppConfig> config;
    private final Supplier<GoogleSheetsClient> sheets;
    private final RuntimeState state;
    private final Runnable waitForEnter;
    private final Supplier<YearMonth> currentMonth;
    /** Deterministic transaction classifier; rules ship inside the JAR. */
    private final CategoryClassifier classifier = CategoryClassifier.fromResource("/categories.tsv");
    /** Deterministic display-concept aliases; rules ship inside the JAR. */
    private final ConceptAliases concepts = ConceptAliases.fromResource("/concepts.tsv");

    /**
     * @param sources factory for the provider client (tests inject a fake HTTP backend)
     * @param config config provider (tests inject a fixed config; real runs read the environment)
     * @param sheets factory for the Google Sheets client (tests inject a fake HTTP backend)
     * @param stateFile runtime state file that {@code connect} writes to (gitignored)
     * @param waitForEnter interactive pause between printing the URL and confirming the connection
     */
    Main(
            Function<AppConfig, TransactionSource> sources,
            Supplier<AppConfig> config,
            Supplier<GoogleSheetsClient> sheets,
            Path stateFile,
            Runnable waitForEnter) {
        this(sources, config, sheets, stateFile, waitForEnter, YearMonth::now);
    }

    /**
     * Same as above with an injectable current month, so tests can pin the
     * month used by the post-append protection pass in {@code sync}.
     */
    Main(
            Function<AppConfig, TransactionSource> sources,
            Supplier<AppConfig> config,
            Supplier<GoogleSheetsClient> sheets,
            Path stateFile,
            Runnable waitForEnter,
            Supplier<YearMonth> currentMonth) {
        this.sources = sources;
        this.config = config;
        this.sheets = sheets;
        this.state = new RuntimeState(stateFile);
        this.waitForEnter = waitForEnter;
        this.currentMonth = currentMonth;
    }

    public static void main(String[] args) {
        System.exit(run(args));
    }

    /**
     * Dispatches to the requested subcommand and returns the process exit code.
     * Split from {@link #main(String[])} so tests exercise it without System.exit.
     */
    public static int run(String[] args) {
        return new Main(
                        ProviderSources::create,
                        AppConfig::fromEnv,
                        () -> GoogleSheetsClient.create(SheetsConfig.fromEnv()),
                        Path.of(STATE_FILE),
                        Main::interactiveWait)
                .dispatch(args);
    }

    int dispatch(String[] args) {
        if (args.length == 0 || "help".equals(args[0])) {
            System.out.print(USAGE);
            return 0;
        }
        switch (args[0]) {
            case "connect" -> {
                return connect();
            }
            case "fetch" -> {
                return fetch();
            }
            case "sync" -> {
                return sync();
            }
            case "doctor" -> {
                return doctor();
            }
            default -> {
                System.err.println("Unknown command: " + args[0]);
                System.err.print(USAGE);
                return 1;
            }
        }
    }

    /** One-time AIS consent: print the authorization URL, then persist the active connection id. */
    private int connect() {
        AppConfig cfg = config.get();
        try {
            String provider = cfg.provider();
            TransactionSource source = sources.apply(cfg);
            String connectUrl = source.connect();
            System.out.println("Open this URL in your browser and authorize your bank (read-only consent):");
            System.out.println();
            System.out.println("  " + connectUrl);
            System.out.println();
            waitForEnter.run();
            String connectionId = source.findConnectionId();
            if (!source.isActive(connectionId)) {
                System.err.println("connect: connection " + connectionId + " is not active yet; "
                        + "complete the authorization and run `connect` again");
                return 1;
            }
            state.save(provider, connectionId);
            System.out.println("Connected. Connection id " + connectionId + " saved to " + state.file());
            try {
                TransactionSource connected = sources.apply(cfg.withProviderState(connectionId));
                System.out.println("Available accounts:");
                for (Account account : connected.listAccounts()) {
                    System.out.println(
                            "  " + account.id() + (account.name().isBlank() ? "" : " (" + account.name() + ")"));
                }
                System.out.println("Set BANK2SHEETS_ACCOUNTS=" + provider + ":<accountId> for `fetch`/`sync`.");
            } catch (Bank2SheetsException | IllegalStateException e) {
                System.err.println("connect: could not list accounts: " + e.getMessage());
            }
            return 0;
        } catch (Bank2SheetsException | IllegalStateException e) {
            System.err.println("connect: " + e.getMessage());
            return 1;
        }
    }

    /** Fetches transactions for the configured account and prints them as JSON lines. */
    private int fetch() {
        AppConfig resolved = requireFetchConfig("fetch");
        if (resolved == null) {
            return 1;
        }
        try {
            TransactionSource source = sources.apply(resolved);
            AccountConfig account = resolved.account();
            List<Transaction> transactions = source.fetchTransactions(account.providerAccountId());
            String name = displayName(account, source);
            System.out.println("Account " + account.providerAccountId() + " (" + name + "): " + transactions.size()
                    + " transaction(s)");
            String payrollConcept = normalizedPayrollConcept(resolved);
            for (Transaction transaction : transactions) {
                System.out.println(
                        toJson(transaction, displayDescription(transaction, isPayroll(transaction, payrollConcept))));
            }
            return 0;
        } catch (Bank2SheetsException | IllegalStateException e) {
            System.err.println("fetch: " + e.getMessage());
            return 1;
        }
    }

    /**
     * Read-only preflight: validates local Enable Banking config/signing key,
     * account/session presence, and Google Sheets auth/metadata/headers without
     * calling Enable Banking or writing to Sheets.
     */
    private int doctor() {
        AppConfig resolved = requireFetchConfig("doctor");
        if (resolved == null) {
            return 1;
        }
        try {
            EnableBankingConfig cfg = resolved.enableBankingConfig();
            Rs256Jwt.encode("{}", "{}", cfg.privateKeyPem());
            System.out.println("doctor: OK Enable Banking configuration and signing key");
            sheets.get().verifyReadOnly();
            System.out.println("doctor: OK Google Sheets access and headers");
            System.out.println("doctor: all checks passed");
            return 0;
        } catch (Bank2SheetsException | IllegalStateException e) {
            System.err.println("doctor: " + e.getMessage());
            return 1;
        }
    }

    /** Prefers the env id; falls back to the provider id persisted by {@code connect}. */
    private AppConfig withProviderState(AppConfig cfg) {
        String provider = cfg.provider();
        if (!cfg.providerId().isBlank()) {
            return cfg;
        }
        String stored = state.read(provider);
        return stored == null ? cfg : cfg.withProviderState(stored);
    }

    /**
     * Guards shared by {@code fetch} and {@code sync}: accounts, provider state,
     * and provider credentials must be configured. Prints the command-prefixed
     * error and returns {@code null} when a guard fails.
     */
    private AppConfig requireFetchConfig(String command) {
        AppConfig cfg = config.get();
        if (cfg.account() == null) {
            System.err.println(
                    command + ": no account configured; set BANK2SHEETS_ACCOUNTS " + "(e.g. enablebanking:<uuid>)");
            return null;
        }
        AppConfig resolved = withProviderState(cfg);
        if (resolved.providerId().isBlank()) {
            System.err.println(command + ": no connection; run `connect` once or set ENABLE_BANKING_SESSION_ID");
            return null;
        }
        return resolved;
    }

    /**
     * Fetches transactions for the configured account and appends the ones not
     * already present in their month tab. Each row is routed to the tab titled
     * with the Spanish month name and year (e.g. {@code Enero 2026}, from
     * {@code madeOn()}); tabs are created on demand. Each month's new rows are
     * appended in ascending {@code Fecha} order. Dedupe is exact on the
     * transaction id against the hidden {@code _sync} ledger (per month tab),
     * plus an in-run id set, so repeated runs append nothing new (idempotency).
     * Same-date rows are written in reverse provider order (chronological,
     * under the newest-first provider contract); {@code fetch} is unchanged and
     * keeps printing the raw provider order.
     *
     * <p>Payroll routing: when {@code BANK2SHEETS_PAYROLL_CONCEPT} is set
     * (non-blank), positive credits whose description contains the concept
     * (case- and accent-insensitive) are routed to the <em>next</em> month's tab
     * ({@code madeOn} month + 1) and inserted at row 2 via
     * {@link GoogleSheetsClient#prependRows}, so the payroll sits above the
     * month's existing rows; payroll months are processed before the normal
     * months. With no concept configured the behavior is identical to the
     * append-only routing.
     *
     * <p>Balance routing: when {@code BANK2SHEETS_BALANCE_CONCEPT} is set
     * (non-blank), non-payroll transactions of any sign whose description
     * contains the concept (case- and accent-insensitive) are routed to the
     * <em>previous</em> month's tab ({@code madeOn} month - 1) and appended
     * after the normal rows at the end of its data via the regular
     * {@link GoogleSheetsClient#appendRows} free-row path; the row keeps its
     * real {@code Fecha} (the next-month date). Payroll matching is evaluated
     * first, so a transaction matching both concepts stays payroll. With no
     * concept configured the behavior is identical to the append-only routing.
     * After appending, a warning-only protection pass
     * marks every closed month tab (see
     * {@link GoogleSheetsClient#protectCompletedMonths}).
     * Exits 0 on success and 1 on missing configuration or
     * provider/Sheets errors.
     */
    private int sync() {
        AppConfig resolved = requireFetchConfig("sync");
        if (resolved == null) {
            return 1;
        }
        try {
            GoogleSheetsClient sheetsClient = sheets.get();
            TransactionSource source = sources.apply(resolved);
            AccountConfig account = resolved.account();
            String payrollConcept = normalizedPayrollConcept(resolved);
            String balanceConcept = normalizedBalanceConcept(resolved);
            Map<YearMonth, List<SheetRow>> payrollByMonth = new TreeMap<>();
            Map<YearMonth, List<SheetRow>> balanceByMonth = new TreeMap<>();
            Map<YearMonth, List<SheetRow>> byMonth = new TreeMap<>();
            Set<String> seen = new HashSet<>();
            List<Transaction> accountTransactions = source.fetchTransactions(account.providerAccountId());
            int fetched = accountTransactions.size();
            // The provider lists newest first; reverse so same-date rows read chronologically.
            for (Transaction transaction : accountTransactions.reversed()) {
                if (!seen.add(transaction.id())) {
                    continue;
                }
                String categoria = classifier.categorize(transaction);
                boolean payroll = isPayroll(transaction, payrollConcept);
                boolean balance = !payroll && isBalance(transaction, balanceConcept);
                SheetRow row = new SheetRow(
                        transaction.madeOn(),
                        transaction.amount(),
                        displayDescription(transaction, payroll),
                        transaction.id(),
                        categoria);
                if (payroll) {
                    payrollByMonth
                            .computeIfAbsent(
                                    YearMonth.from(transaction.madeOn()).plusMonths(1), m -> new ArrayList<>())
                            .add(row);
                } else if (balance) {
                    balanceByMonth
                            .computeIfAbsent(
                                    YearMonth.from(transaction.madeOn()).minusMonths(1), m -> new ArrayList<>())
                            .add(row);
                } else {
                    byMonth.computeIfAbsent(YearMonth.from(transaction.madeOn()), m -> new ArrayList<>())
                            .add(row);
                }
            }
            // Pre-create all needed month tabs in ascending YearMonth order so
            // new tabs appear chronologically regardless of payroll or balance
            // routing (payroll months are written first but must not be created
            // first).
            Set<YearMonth> monthsToEnsure = new TreeSet<>();
            monthsToEnsure.addAll(payrollByMonth.keySet());
            monthsToEnsure.addAll(balanceByMonth.keySet());
            monthsToEnsure.addAll(byMonth.keySet());
            for (YearMonth month : monthsToEnsure) {
                sheetsClient.ensureMonthTab(month);
            }
            Map<YearMonth, List<SheetRow>> appendedByMonth = new TreeMap<>();
            appendNew(sheetsClient, payrollByMonth, true, appendedByMonth);
            appendNew(sheetsClient, byMonth, false, appendedByMonth);
            // Balance rows land after the normal rows of the same run, at the
            // end of the target month's data.
            appendNew(sheetsClient, balanceByMonth, false, appendedByMonth);
            int appended =
                    appendedByMonth.values().stream().mapToInt(List::size).sum();
            int protectedMonths = sheetsClient.protectCompletedMonths(currentMonth.get());
            System.out.println("sync: fetched " + fetched + " transaction(s), appended " + appended
                    + " new row(s), skipped " + (fetched - appended) + " duplicate(s), protected "
                    + protectedMonths + " closed month tab(s)");
            if (!appendedByMonth.isEmpty()) {
                System.out.println(appendedBreakdown(appendedByMonth));
            }
            return 0;
        } catch (Bank2SheetsException | IllegalStateException e) {
            System.err.println("sync: " + e.getMessage());
            return 1;
        }
    }

    /** Payroll match: configured concept, positive amount, and normalized description containing it (case/accent-insensitive). */
    private static boolean isPayroll(Transaction transaction, String concept) {
        return transaction.amount().signum() > 0 && matchesConcept(transaction, concept);
    }

    /**
     * Balance match: configured concept and normalized description containing it
     * (case/accent-insensitive), for either transaction sign. Payroll is
     * evaluated first, so a payroll match never reaches this check.
     */
    private static boolean isBalance(Transaction transaction, String concept) {
        return matchesConcept(transaction, concept);
    }

    /** Shared concept match: non-blank normalized concept contained in the normalized description. */
    private static boolean matchesConcept(Transaction transaction, String concept) {
        return !concept.isBlank()
                && TextNormalizer.normalize(transaction.description()).contains(concept);
    }

    /**
     * Writes each month's fresh rows (deduped against the {@code _sync}
     * ledger), prepending them at row 2 when {@code prepend} is set (payroll)
     * and appending otherwise; records the fresh rows written in
     * {@code appendedByMonth}, grouped by month.
     */
    private static void appendNew(
            GoogleSheetsClient sheetsClient,
            Map<YearMonth, List<SheetRow>> byMonth,
            boolean prepend,
            Map<YearMonth, List<SheetRow>> appendedByMonth) {
        for (Map.Entry<YearMonth, List<SheetRow>> entry : byMonth.entrySet()) {
            YearMonth month = entry.getKey();
            Set<String> existing = sheetsClient.existingTransactionIds(month);
            List<SheetRow> fresh = new ArrayList<>();
            for (SheetRow row : entry.getValue()) {
                if (existing.add(row.transactionId())) {
                    fresh.add(row);
                }
            }
            if (!fresh.isEmpty()) {
                if (prepend) {
                    sheetsClient.prependRows(month, fresh);
                } else {
                    sheetsClient.appendRows(month, fresh);
                }
                appendedByMonth
                        .computeIfAbsent(month, ignored -> new ArrayList<>())
                        .addAll(fresh);
            }
        }
    }

    /** Builds the per-month/category breakdown line for freshly appended rows. */
    private static String appendedBreakdown(Map<YearMonth, List<SheetRow>> appendedByMonth) {
        List<String> months = new ArrayList<>();
        for (Map.Entry<YearMonth, List<SheetRow>> entry : appendedByMonth.entrySet()) {
            Map<String, Integer> categories = new TreeMap<>();
            for (SheetRow row : entry.getValue()) {
                categories.merge(row.categoria(), 1, Integer::sum);
            }
            List<String> categoryParts = new ArrayList<>();
            for (Map.Entry<String, Integer> category : categories.entrySet()) {
                categoryParts.add(category.getKey() + " " + category.getValue());
            }
            months.add(GoogleSheetsClient.tabTitle(entry.getKey()) + ": "
                    + entry.getValue().size() + " row(s) (" + String.join(", ", categoryParts) + ")");
        }
        return "sync: appended by month: " + String.join("; ", months);
    }

    /**
     * Display name for the single configured account: the configured label when
     * non-blank (no provider calls spent), else the provider display name from
     * one {@code listAccounts()} lookup, falling back to the account id.
     */
    private static String displayName(AccountConfig account, TransactionSource source) {
        String label = account.label();
        if (!label.isBlank()) {
            return label;
        }
        String name = source.listAccounts().stream()
                .filter(a -> a.id().equals(account.providerAccountId()))
                .map(Account::name)
                .findFirst()
                .orElse("");
        return name.isBlank() ? account.providerAccountId() : name;
    }

    /** Display description: payroll matches become NÓMINA; otherwise apply concept aliases. */
    private String displayDescription(Transaction transaction, boolean payroll) {
        return payroll ? PAYROLL_DESCRIPTION : concepts.clean(transaction.description());
    }

    private static String normalizedPayrollConcept(AppConfig config) {
        return TextNormalizer.normalize(config.payrollConcept());
    }

    private static String normalizedBalanceConcept(AppConfig config) {
        return TextNormalizer.normalize(config.balanceConcept());
    }

    private static String toJson(Transaction transaction, String description) {
        JsonObject json = new JsonObject();
        json.addProperty("id", transaction.id());
        json.addProperty("description", description);
        json.addProperty("amount", transaction.amount());
        json.addProperty("currency", transaction.currency());
        json.addProperty("madeOn", transaction.madeOn().toString());
        return json.toString();
    }

    /** Waits for Enter only when running in an interactive terminal. */
    private static void interactiveWait() {
        Console console = System.console();
        if (console != null) {
            console.readLine("After completing the authorization, press Enter to continue...");
        }
    }
}
