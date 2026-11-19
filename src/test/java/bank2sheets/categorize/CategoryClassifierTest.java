package bank2sheets.categorize;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import bank2sheets.Bank2SheetsException;
import bank2sheets.model.Transaction;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.Test;

class CategoryClassifierTest {

    private static final List<String> RULES = List.of(
            "# categoría<TAB>signo<TAB>palabras clave separadas por |",
            "",
            "Nómina\t+\tnomina|nominas|salario|payroll",
            "Impuestos\t-\taeat|hacienda|tribut|seguridad social|tgss",
            "Compras\t-\tamazon|zara",
            "Transferencias\t*\ttransferencia|bizum");

    private static Transaction tx(String description, String amount) {
        return new Transaction("t1", description, new BigDecimal(amount), "EUR", LocalDate.of(2026, 11, 19));
    }

    @Test
    void matchesCaseAndAccentInsensitively() {
        CategoryClassifier classifier = CategoryClassifier.fromLines(RULES);
        assertEquals("Nómina", classifier.categorize(tx("NOMINA", "1500")));
        assertEquals("Nómina", classifier.categorize(tx("Nómina ACME", "1500")));
    }

    @Test
    void signGuardRejectsNegativeCreditRule() {
        CategoryClassifier classifier = CategoryClassifier.fromLines(RULES);
        assertEquals("Otros", classifier.categorize(tx("NOMINA", "-1500")));
    }

    @Test
    void firstMatchWinsInFileOrder() {
        CategoryClassifier classifier = CategoryClassifier.fromLines(List.of(
                "Impuestos\t-\thacienda",
                "Compras\t-\thacienda tienda"));
        assertEquals("Impuestos", classifier.categorize(tx("PAGO HACIENDA TIENDA", "-10")));
    }

    @Test
    void wholeWordMatchingAvoidsSubstrings() {
        CategoryClassifier classifier = CategoryClassifier.fromLines(RULES);
        assertEquals("Otros", classifier.categorize(tx("ZARAGOZA", "-10")));
        assertEquals("Compras", classifier.categorize(tx("COMPRA ZARA", "-10")));
    }

    @Test
    void unmatchedDescriptionFallsBackToOtros() {
        CategoryClassifier classifier = CategoryClassifier.fromLines(RULES);
        assertEquals("Otros", classifier.categorize(tx("ALGO DESCONOCIDO", "-10")));
    }

    @Test
    void rejectsWrongFieldCountWithLineNumber() {
        Bank2SheetsException error = assertThrows(Bank2SheetsException.class,
                () -> CategoryClassifier.fromLines(List.of("Compras\t-")));
        assertTrue(error.getMessage().contains("line 1"));
    }

    @Test
    void rejectsUnknownSignWithLineNumber() {
        Bank2SheetsException error = assertThrows(Bank2SheetsException.class,
                () -> CategoryClassifier.fromLines(List.of("Compras\t?\tamazon")));
        assertTrue(error.getMessage().contains("line 1"));
    }

    @Test
    void rejectsBlankCategoryWithLineNumber() {
        Bank2SheetsException error = assertThrows(Bank2SheetsException.class,
                () -> CategoryClassifier.fromLines(List.of("\t-\tamazon")));
        assertTrue(error.getMessage().contains("line 1"));
    }

    @Test
    void rejectsMissingKeywordsWithLineNumber() {
        Bank2SheetsException error = assertThrows(Bank2SheetsException.class,
                () -> CategoryClassifier.fromLines(List.of("Compras\t-\t")));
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
        String category = classifier.categorize(tx("COMPRA MERCADONA", "-42.10"));
        assertTrue(category != null && !category.isBlank());
    }
}
