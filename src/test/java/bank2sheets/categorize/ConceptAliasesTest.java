package bank2sheets.categorize;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import bank2sheets.Bank2SheetsException;
import java.util.List;
import org.junit.jupiter.api.Test;

class ConceptAliasesTest {

    private static final List<String> RULES = List.of(
            "# etiqueta<TAB>palabras clave separadas por |",
            "",
            "MERCADONA\tmercadona",
            "SEGURO ADESLAS\tadeslas|seguro adeslas",
            "SUKITO FOOD\tsukito",
            "GYM\tgym");

    @Test
    void matchesCaseAndAccentInsensitively() {
        ConceptAliases aliases = ConceptAliases.fromLines(RULES);
        assertEquals("MERCADONA", aliases.clean("MERCADONA AVDA. ..."));
        assertEquals("SEGURO ADESLAS", aliases.clean("SEGURO ADÉSLAS"));
    }

    @Test
    void firstMatchWinsInFileOrder() {
        ConceptAliases aliases = ConceptAliases.fromLines(List.of("Primero\tgym", "Segundo\tgym"));
        assertEquals("Primero", aliases.clean("GYM"));
    }

    @Test
    void stripsSolicitudRecibidaPrefix() {
        ConceptAliases aliases = ConceptAliases.fromLines(RULES);
        assertEquals("SUKITO FOOD", aliases.clean("SOLICITUD RECIBIDA: Gasto Sukito food benimagrell es"));
    }

    @Test
    void stripsEnviadoPrefix() {
        ConceptAliases aliases = ConceptAliases.fromLines(RULES);
        assertEquals("Sienna", aliases.clean("ENVIADO: Sienna"));
    }

    @Test
    void stripsRecibidoPrefix() {
        ConceptAliases aliases = ConceptAliases.fromLines(RULES);
        assertEquals("regalo yaya Navidad", aliases.clean("RECIBIDO: regalo yaya Navidad"));
    }

    @Test
    void unknownDescriptionReturnedUnchanged() {
        ConceptAliases aliases = ConceptAliases.fromLines(RULES);
        assertEquals("  Nomina agosto  ", aliases.clean("  Nomina agosto  "));
    }

    @Test
    void nullDescriptionBecomesEmpty() {
        ConceptAliases aliases = ConceptAliases.fromLines(RULES);
        assertEquals("", aliases.clean(null));
    }

    @Test
    void rejectsWrongFieldCountWithLineNumber() {
        Bank2SheetsException error =
                assertThrows(Bank2SheetsException.class, () -> ConceptAliases.fromLines(List.of("Comida")));
        assertTrue(error.getMessage().contains("line 1"));
        assertTrue(error.getMessage().contains("expected 2 tab-separated fields"));
    }

    @Test
    void rejectsBlankLabelWithLineNumber() {
        Bank2SheetsException error =
                assertThrows(Bank2SheetsException.class, () -> ConceptAliases.fromLines(List.of("\tgym")));
        assertTrue(error.getMessage().contains("line 1"));
        assertTrue(error.getMessage().contains("blank label"));
    }

    @Test
    void rejectsMissingKeywordsWithLineNumber() {
        Bank2SheetsException error =
                assertThrows(Bank2SheetsException.class, () -> ConceptAliases.fromLines(List.of("Comida\t")));
        assertTrue(error.getMessage().contains("line 1"));
        assertTrue(error.getMessage().contains("missing keywords"));
    }

    @Test
    void rejectsBlankResourcePath() {
        assertThrows(Bank2SheetsException.class, () -> ConceptAliases.fromResource(" "));
    }

    @Test
    void rejectsMissingResource() {
        assertThrows(Bank2SheetsException.class, () -> ConceptAliases.fromResource("/no-such-concepts.tsv"));
    }

    @Test
    void defaultResourceLoadsAndMapsKnownMerchants() {
        ConceptAliases aliases = ConceptAliases.fromResource("/concepts.tsv");
        assertEquals("CONSUM", aliases.clean("CONSUM SAN JUAN BENIMAGRELL ES"));
        assertEquals("MERCADONA", aliases.clean("MERCADONA AVDA. BENIDORM SAN JUAN DE AES"));
        assertEquals("TIGER", aliases.clean("TIGER AV. ESTACION, ALICAALICANTE/ALACES"));
        assertEquals("SUKITO FOOD", aliases.clean("SOLICITUD RECIBIDA: Gasto Sukito food benimagrell es"));
        assertEquals("BlaBlaCar", aliases.clean("BlaBlaCar"));
        assertEquals("Sienna", aliases.clean("ENVIADO: Sienna"));
    }
}
