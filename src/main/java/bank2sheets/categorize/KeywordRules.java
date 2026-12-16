package bank2sheets.categorize;

import bank2sheets.Bank2SheetsException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Shared helpers for the TSV keyword catalogs ({@code categories.tsv} and
 * {@code concepts.tsv}): classpath loading, bounded whole-word regex
 * compilation, and normalized first-match scanning.
 */
final class KeywordRules {

    private KeywordRules() {}

    /**
     * Loads all lines of a UTF-8 classpath resource; a blank path, missing
     * resource, or read failure fails fast with a clear message.
     */
    static List<String> resourceLines(String path, String label) {
        if (path == null || path.isBlank()) {
            throw new Bank2SheetsException(label + " resource path is blank");
        }
        InputStream stream = KeywordRules.class.getResourceAsStream(path);
        if (stream == null) {
            throw new Bank2SheetsException(label + " resource not found: " + path);
        }
        try (stream) {
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8)
                    .lines()
                    .toList();
        } catch (IOException e) {
            throw new Bank2SheetsException("Cannot read " + label.toLowerCase(Locale.ROOT) + " resource: " + path, e);
        }
    }

    /**
     * Splits a pipe-separated keyword field, normalizes each non-blank keyword,
     * and compiles bounded whole-word patterns; blank keywords are ignored and
     * an empty result fails fast.
     */
    static List<Pattern> compileKeywords(String keywordsField, String ruleLabel, int lineNumber) {
        List<Pattern> patterns = new ArrayList<>();
        for (String keyword : keywordsField.split("\\|")) {
            String normalized = TextNormalizer.normalize(keyword);
            if (!normalized.isEmpty()) {
                patterns.add(Pattern.compile("(?<![a-z0-9])" + Pattern.quote(normalized) + "(?![a-z0-9])"));
            }
        }
        if (patterns.isEmpty()) {
            throw new Bank2SheetsException("Malformed " + ruleLabel + " at line " + lineNumber + ": missing keywords");
        }
        return patterns;
    }

    /** True when any compiled keyword matches the already-normalized text. */
    static boolean anyMatch(List<Pattern> patterns, String normalized) {
        for (Pattern pattern : patterns) {
            if (pattern.matcher(normalized).find()) {
                return true;
            }
        }
        return false;
    }
}
