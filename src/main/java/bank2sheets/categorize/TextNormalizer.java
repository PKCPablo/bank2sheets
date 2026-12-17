package bank2sheets.categorize;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Shared case- and accent-insensitive normalization for rule matching, also
 * used by payroll concept matching in {@code Main}.
 */
public final class TextNormalizer {

    private static final Pattern DIACRITICS = Pattern.compile("\\p{M}+");

    private TextNormalizer() {}

    /** NFD-strips diacritics, lowercases, and trims. */
    public static String normalize(String text) {
        String stripped = Normalizer.normalize(text == null ? "" : text, Normalizer.Form.NFD);
        stripped = DIACRITICS.matcher(stripped).replaceAll("");
        return stripped.toLowerCase(Locale.ROOT).trim();
    }
}
