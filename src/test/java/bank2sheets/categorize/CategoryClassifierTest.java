package bank2sheets.categorize;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import bank2sheets.Bank2SheetsException;
import bank2sheets.model.Transaction;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import org.junit.jupiter.api.Test;

class CategoryClassifierTest {

    private static final List<String> RULES = List.of(
            "# categoría<TAB>signo<TAB>palabras clave separadas por |",
            "",
            "Trabajo\t+\tnomina|nominas|salario|payroll",
            "Seguro\t-\tseguro",
            "Comida\t-\tmercadona",
            "Ahorro\t*\ttraspaso");

    private static Transaction tx(String description, String amount) {
        return new Transaction("t1", description, new BigDecimal(amount), "EUR", LocalDate.of(2026, 11, 19));
    }

    @Test
    void matchesCaseAndAccentInsensitively() {
        CategoryClassifier classifier = CategoryClassifier.fromLines(RULES);
        assertEquals("Trabajo", classifier.categorize(tx("NOMINA", "1500")));
        assertEquals("Trabajo", classifier.categorize(tx("Nómina ACME", "1500")));
    }

    @Test
    void signGuardRejectsNegativeCreditRule() {
        CategoryClassifier classifier = CategoryClassifier.fromLines(RULES);
        assertEquals("Puntual", classifier.categorize(tx("NOMINA", "-1500")));
    }

    @Test
    void firstMatchWinsInFileOrder() {
        CategoryClassifier classifier =
                CategoryClassifier.fromLines(List.of("Seguro\t-\tseguro", "Comida\t-\tseguro mercado"));
        assertEquals("Seguro", classifier.categorize(tx("SEGURO MERCADO", "-10")));
    }

    @Test
    void wholeWordMatchingAvoidsSubstrings() {
        CategoryClassifier classifier = CategoryClassifier.fromLines(RULES);
        assertEquals("Puntual", classifier.categorize(tx("MERCADONAZA", "-10")));
        assertEquals("Comida", classifier.categorize(tx("COMPRA MERCADONA", "-10")));
    }

    @Test
    void unmatchedDescriptionFallsBackToPuntual() {
        CategoryClassifier classifier = CategoryClassifier.fromLines(RULES);
        assertEquals("Puntual", classifier.categorize(tx("ALGO DESCONOCIDO", "-10")));
    }

    @Test
    void rejectsWrongFieldCountWithLineNumber() {
        Bank2SheetsException error =
                assertThrows(Bank2SheetsException.class, () -> CategoryClassifier.fromLines(List.of("Comida\t-")));
        assertTrue(error.getMessage().contains("line 1"));
    }

    @Test
    void rejectsUnknownSignWithLineNumber() {
        Bank2SheetsException error = assertThrows(
                Bank2SheetsException.class, () -> CategoryClassifier.fromLines(List.of("Comida\t?\tamazon")));
        assertTrue(error.getMessage().contains("line 1"));
    }

    @Test
    void rejectsBlankCategoryWithLineNumber() {
        Bank2SheetsException error =
                assertThrows(Bank2SheetsException.class, () -> CategoryClassifier.fromLines(List.of("\t-\tamazon")));
        assertTrue(error.getMessage().contains("line 1"));
    }

    @Test
    void rejectsMissingKeywordsWithLineNumber() {
        Bank2SheetsException error =
                assertThrows(Bank2SheetsException.class, () -> CategoryClassifier.fromLines(List.of("Comida\t-\t")));
        assertTrue(error.getMessage().contains("line 1"));
    }

    @Test
    void rejectsBlankResourcePath() {
        assertThrows(Bank2SheetsException.class, () -> CategoryClassifier.fromResource(" "));
    }

    @Test
    void rejectsMissingResource() {
        assertThrows(Bank2SheetsException.class, () -> CategoryClassifier.fromResource("/no-such-categories.tsv"));
    }

    @Test
    void defaultResourceLoadsAndCategorizes() {
        CategoryClassifier classifier = CategoryClassifier.fromResource("/categories.tsv");
        List<String> allowed = List.of(
                "Trabajo",
                "Alquiler",
                "Suministros",
                "Internet",
                "Comida",
                "ComFuera",
                "Actividades",
                "Gym",
                "Transporte",
                "Peluquero",
                "Seguro",
                "Puntual",
                "Ahorro");
        List<String> expected = List.of(
                "Trabajo", // Nomina ACME / +1500
                "Alquiler", // ALQUILER PISO / -900
                "Suministros", // IBERDROLA / -80
                "Internet", // VODAFONE / -35
                "Comida", // COMPRA MERCADONA / -42.10
                "ComFuera", // RESTAURANTE EL SOL / -25
                "ComFuera", // UBER EATS / -18 (precede Transporte)
                "Actividades", // NETFLIX / -12
                "Gym", // GYM / -20
                "Transporte", // RENFE / -30
                "Transporte", // UBER / -9
                "Peluquero", // PELUQUERIA PEPE / -15
                "Seguro", // SEGURO MAPFRE / -45
                "Puntual", // GASTO EXTRAORDINARIO / -50
                "Ahorro", // TRASPASO AHORRO / -100
                "Puntual", // PAGO HACIENDA / -100
                "Puntual", // COMPRA AMAZON / -20
                "Puntual"); // ALGO DESCONOCIDO / -10
        List<String> descriptions = List.of(
                "Nomina ACME",
                "ALQUILER PISO",
                "IBERDROLA",
                "VODAFONE",
                "COMPRA MERCADONA",
                "RESTAURANTE EL SOL",
                "UBER EATS",
                "NETFLIX",
                "GYM",
                "RENFE",
                "UBER",
                "PELUQUERIA PEPE",
                "SEGURO MAPFRE",
                "GASTO EXTRAORDINARIO",
                "TRASPASO AHORRO",
                "PAGO HACIENDA",
                "COMPRA AMAZON",
                "ALGO DESCONOCIDO");
        List<String> amounts = List.of(
                "1500", "-900", "-80", "-35", "-42.10", "-25", "-18", "-12", "-20", "-30", "-9", "-15", "-45", "-50",
                "-100", "-100", "-20", "-10");

        List<String> actual = new ArrayList<>();
        for (int i = 0; i < descriptions.size(); i++) {
            String category = classifier.categorize(tx(descriptions.get(i), amounts.get(i)));
            String description = descriptions.get(i);
            assertTrue(allowed.contains(category), () -> description + " -> " + category);
            actual.add(category);
        }
        assertEquals(expected, actual);
        // The representative cases cover all 13 values (the closed label set with Puntual as fallback).
        assertEquals(new HashSet<>(allowed), new HashSet<>(actual));
    }
}
