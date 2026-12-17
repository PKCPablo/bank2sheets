package bank2sheets.config;

import bank2sheets.Bank2SheetsException;
import java.util.Map;

/**
 * Runtime configuration assembled from environment variables. Credentials and
 * connection state are read at runtime and never stored in the repository; the
 * variable names are documented in the README configuration table.
 *
 * <p>{@code BANK2SHEETS_ACCOUNTS} holds a single {@code provider:accountId[:label]}
 * entry using the {@code enablebanking} provider (blank = no account configured).
 *
 * <p>The optional {@code ENABLE_BANKING_ASPSP_NAME}, {@code ENABLE_BANKING_ASPSP_COUNTRY}
 * and {@code ENABLE_BANKING_PSU_TYPE} variables configure the target ASPSP; blank values
 * are defaulted/normalized by {@link EnableBankingConfig} (BBVA/ES/personal).
 *
 * <p>The optional {@code BANK2SHEETS_PAYROLL_CONCEPT} enables payroll routing:
 * positive credits whose description contains the concept (case-insensitive)
 * are written to the next month's tab at row 2; blank disables the feature.
 *
 * <p>The optional {@code BANK2SHEETS_BALANCE_CONCEPT} enables balance routing:
 * transactions (any sign) whose description contains the concept
 * (case- and accent-insensitive) are written to the previous month's tab at the
 * end of its data; blank disables the feature.
 */
public record AppConfig(
        String enableBankingAppId,
        String enableBankingPrivateKeyB64,
        String enableBankingRedirectUrl,
        String enableBankingSessionId,
        String enableBankingAspspName,
        String enableBankingAspspCountry,
        String enableBankingPsuType,
        AccountConfig account,
        String payrollConcept,
        String balanceConcept) {

    /** Convenience constructor defaulting the ASPSP settings (blank -> BBVA/ES/personal) and both routing concepts (off). */
    public AppConfig(
            String enableBankingAppId,
            String enableBankingPrivateKeyB64,
            String enableBankingRedirectUrl,
            String enableBankingSessionId,
            AccountConfig account) {
        this(
                enableBankingAppId,
                enableBankingPrivateKeyB64,
                enableBankingRedirectUrl,
                enableBankingSessionId,
                "",
                "",
                "",
                account,
                "",
                "");
    }

    public static AppConfig fromEnv() {
        return fromEnv(System.getenv());
    }

    /** Returns a copy with the persisted Enable Banking session id replaced. */
    public AppConfig withProviderState(String sessionId) {
        return new AppConfig(
                enableBankingAppId,
                enableBankingPrivateKeyB64,
                enableBankingRedirectUrl,
                sessionId,
                enableBankingAspspName,
                enableBankingAspspCountry,
                enableBankingPsuType,
                account,
                payrollConcept,
                balanceConcept);
    }

    /**
     * The provider to use: the configured account's provider when
     * {@code BANK2SHEETS_ACCOUNTS} is set, otherwise inferred from the Enable
     * Banking credentials. Throws when neither is configured.
     */
    public String provider() {
        if (account != null) {
            return account.provider();
        }
        if (!enableBankingAppId.isBlank()) {
            return "enablebanking";
        }
        throw new Bank2SheetsException("no accounts or provider credentials configured; set BANK2SHEETS_ACCOUNTS "
                + "(e.g. enablebanking:<uuid>), or provider credentials (ENABLE_BANKING_APP_ID)");
    }

    /** The Enable Banking session id field (blank when unset). */
    public String providerId() {
        return enableBankingSessionId;
    }

    /** Enable Banking credentials validated by {@link EnableBankingConfig} (throws when blank). */
    public EnableBankingConfig enableBankingConfig() {
        return new EnableBankingConfig(
                enableBankingAppId,
                enableBankingPrivateKeyB64,
                enableBankingRedirectUrl,
                enableBankingAspspName,
                enableBankingAspspCountry,
                enableBankingPsuType);
    }

    static AppConfig fromEnv(Map<String, String> env) {
        return new AppConfig(
                env.getOrDefault("ENABLE_BANKING_APP_ID", ""),
                env.getOrDefault("ENABLE_BANKING_PRIVATE_KEY_B64", ""),
                env.getOrDefault("ENABLE_BANKING_REDIRECT_URL", ""),
                env.getOrDefault("ENABLE_BANKING_SESSION_ID", ""),
                env.getOrDefault("ENABLE_BANKING_ASPSP_NAME", ""),
                env.getOrDefault("ENABLE_BANKING_ASPSP_COUNTRY", ""),
                env.getOrDefault("ENABLE_BANKING_PSU_TYPE", ""),
                parseAccount(env.getOrDefault("BANK2SHEETS_ACCOUNTS", "")),
                env.getOrDefault("BANK2SHEETS_PAYROLL_CONCEPT", ""),
                env.getOrDefault("BANK2SHEETS_BALANCE_CONCEPT", ""));
    }

    /**
     * Parses the single {@code provider:accountId[:label]} entry. The optional
     * label is trimmed and may contain spaces or colons. Blank/whitespace-only
     * values and trailing commas parse as no account; more than one non-empty
     * entry fails fast (only one account is supported). Malformed entries and
     * unsupported providers fail fast.
     */
    static AccountConfig parseAccount(String raw) {
        String[] entries = raw.split(",", -1);
        AccountConfig parsed = null;
        for (String entry : entries) {
            String trimmed = entry.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            if (parsed != null) {
                throw new IllegalArgumentException(
                        "BANK2SHEETS_ACCOUNTS supports only one account (provider:accountId[:label]); found multiple entries");
            }
            String[] parts = trimmed.split(":", 3);
            if (parts.length < 2 || parts[0].isBlank() || parts[1].isBlank()) {
                throw new IllegalArgumentException(
                        "Invalid BANK2SHEETS_ACCOUNTS entry (expected provider:accountId[:label]): " + entry);
            }
            String provider = parts[0];
            String accountId = parts[1];
            String label = parts.length == 3 ? parts[2].trim() : "";
            if (!"enablebanking".equals(provider)) {
                throw new IllegalArgumentException("Unsupported provider: " + provider);
            }
            parsed = new AccountConfig(provider, accountId, label);
        }
        return parsed;
    }
}
