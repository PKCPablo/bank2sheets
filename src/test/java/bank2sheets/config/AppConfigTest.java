package bank2sheets.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import bank2sheets.Bank2SheetsException;
import java.util.Map;
import org.junit.jupiter.api.Test;

class AppConfigTest {

    @Test
    void emptyEnvironmentYieldsEmptyConfig() {
        AppConfig config = AppConfig.fromEnv(Map.of());
        assertEquals("", config.enableBankingAppId());
        assertEquals("", config.enableBankingPrivateKeyB64());
        assertEquals("", config.enableBankingRedirectUrl());
        assertEquals("", config.enableBankingSessionId());
        assertEquals("", config.enableBankingAspspName());
        assertEquals("", config.enableBankingAspspCountry());
        assertEquals("", config.enableBankingPsuType());
        assertTrue(config.account() == null);
    }

    @Test
    void parsesSingleEnableBankingAccount() {
        assertEquals(new AccountConfig("enablebanking", "uuid-1"), AppConfig.parseAccount("enablebanking:uuid-1"));
    }

    @Test
    void blankAndTrailingCommaValuesParseAsNoAccount() {
        assertNull(AppConfig.parseAccount(""));
        assertNull(AppConfig.parseAccount("   "));
        assertNull(AppConfig.parseAccount(" , ,"));
    }

    @Test
    void rejectsMultipleEntries() {
        IllegalArgumentException error = assertThrows(
                IllegalArgumentException.class,
                () -> AppConfig.parseAccount(" enablebanking:uuid-1 , enablebanking:uuid-2 ,"));
        assertTrue(error.getMessage().contains("only one account"));
    }

    @Test
    void parsesAccountLabel() {
        assertEquals(
                new AccountConfig("enablebanking", "uuid-1", "Cuenta Nóminas"),
                AppConfig.parseAccount("enablebanking:uuid-1:Cuenta Nóminas"));
    }

    @Test
    void rejectsMissingAccountIdWithLabel() {
        assertThrows(IllegalArgumentException.class, () -> AppConfig.parseAccount("enablebanking::Label"));
    }

    @Test
    void rejectsEntryWithoutProviderSeparator() {
        assertThrows(IllegalArgumentException.class, () -> AppConfig.parseAccount("uuid-1"));
    }

    @Test
    void rejectsEntryWithMissingAccountId() {
        assertThrows(IllegalArgumentException.class, () -> AppConfig.parseAccount("enablebanking:"));
    }

    @Test
    void rejectsUnsupportedProvider() {
        IllegalArgumentException error =
                assertThrows(IllegalArgumentException.class, () -> AppConfig.parseAccount("powens:uuid-1"));
        assertEquals("Unsupported provider: powens", error.getMessage());
    }

    @Test
    void providerInfersEnableBankingWhenAccountsEmpty() {
        AppConfig config = AppConfig.fromEnv(Map.of("ENABLE_BANKING_APP_ID", "eb-app-1"));
        assertEquals("enablebanking", config.provider());
    }

    @Test
    void providerFailsWithoutAccountsOrCredentials() {
        Bank2SheetsException error = assertThrows(
                Bank2SheetsException.class, () -> AppConfig.fromEnv(Map.of()).provider());
        assertTrue(error.getMessage().contains("BANK2SHEETS_ACCOUNTS"));
        assertTrue(error.getMessage().contains("ENABLE_BANKING_APP_ID"));
        assertFalse(error.getMessage().contains("SALTEDGE_APP_ID"));
    }

    @Test
    void readsAllEnableBankingValuesFromEnvironment() {
        AppConfig config = AppConfig.fromEnv(Map.of(
                "ENABLE_BANKING_APP_ID", "eb-app-1",
                "ENABLE_BANKING_PRIVATE_KEY_B64", "a2V5",
                "ENABLE_BANKING_REDIRECT_URL", "http://127.0.0.1:8765/bank2sheets/callback",
                "ENABLE_BANKING_SESSION_ID", "sess-1",
                "ENABLE_BANKING_ASPSP_NAME", " Santander ",
                "ENABLE_BANKING_ASPSP_COUNTRY", "es",
                "ENABLE_BANKING_PSU_TYPE", "Personal",
                "BANK2SHEETS_ACCOUNTS", "enablebanking:uuid-1"));
        assertEquals("eb-app-1", config.enableBankingAppId());
        assertEquals("a2V5", config.enableBankingPrivateKeyB64());
        assertEquals("http://127.0.0.1:8765/bank2sheets/callback", config.enableBankingRedirectUrl());
        assertEquals("sess-1", config.enableBankingSessionId());
        assertEquals(" Santander ", config.enableBankingAspspName());
        assertEquals("es", config.enableBankingAspspCountry());
        assertEquals("Personal", config.enableBankingPsuType());
        assertEquals(new AccountConfig("enablebanking", "uuid-1"), config.account());
        EnableBankingConfig ebConfig = config.enableBankingConfig();
        assertEquals("Santander", ebConfig.aspspName());
        assertEquals("ES", ebConfig.aspspCountry());
        assertEquals("personal", ebConfig.psuType());
    }

    @Test
    void payrollConceptDefaultsToBlank() {
        assertEquals("", AppConfig.fromEnv(Map.of()).payrollConcept());
    }

    @Test
    void readsPayrollConceptFromEnvironment() {
        AppConfig config = AppConfig.fromEnv(Map.of("BANK2SHEETS_PAYROLL_CONCEPT", "ACME S.L."));
        assertEquals("ACME S.L.", config.payrollConcept());
    }

    @Test
    void withProviderStatePreservesPayrollConcept() {
        AppConfig config = AppConfig.fromEnv(Map.of("BANK2SHEETS_PAYROLL_CONCEPT", "ACME S.L."));

        AppConfig updated = config.withProviderState("sess-2");

        assertEquals("sess-2", updated.enableBankingSessionId());
        assertEquals("ACME S.L.", updated.payrollConcept());
    }

    @Test
    void balanceConceptDefaultsToBlank() {
        assertEquals("", AppConfig.fromEnv(Map.of()).balanceConcept());
    }

    @Test
    void readsBalanceConceptFromEnvironment() {
        AppConfig config = AppConfig.fromEnv(Map.of("BANK2SHEETS_BALANCE_CONCEPT", "EQUILIBRIO DE CUENTAS"));
        assertEquals("EQUILIBRIO DE CUENTAS", config.balanceConcept());
    }

    @Test
    void withProviderStatePreservesBalanceConcept() {
        AppConfig config = AppConfig.fromEnv(Map.of(
                "BANK2SHEETS_PAYROLL_CONCEPT", "ACME S.L.",
                "BANK2SHEETS_BALANCE_CONCEPT", "EQUILIBRIO DE CUENTAS"));

        AppConfig updated = config.withProviderState("sess-2");

        assertEquals("sess-2", updated.enableBankingSessionId());
        assertEquals("ACME S.L.", updated.payrollConcept());
        assertEquals("EQUILIBRIO DE CUENTAS", updated.balanceConcept());
    }

    @Test
    void withProviderStatePreservesAspspSettings() {
        AppConfig config = AppConfig.fromEnv(Map.of(
                "ENABLE_BANKING_APP_ID", "eb-app-1",
                "ENABLE_BANKING_ASPSP_NAME", "Santander",
                "ENABLE_BANKING_ASPSP_COUNTRY", "ES",
                "ENABLE_BANKING_PSU_TYPE", "business"));

        AppConfig updated = config.withProviderState("sess-2");

        assertEquals("sess-2", updated.enableBankingSessionId());
        assertEquals("Santander", updated.enableBankingAspspName());
        assertEquals("ES", updated.enableBankingAspspCountry());
        assertEquals("business", updated.enableBankingPsuType());
    }
}
