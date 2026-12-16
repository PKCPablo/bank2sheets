package bank2sheets.categorize;

import bank2sheets.Bank2SheetsException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Merchant alias normalizer: maps a transaction description to a canonical
 * label from a tab-separated aliases file, and strips common transfer prefixes
 * ("SOLICITUD RECIBIDA: Gasto ", "ENVIADO: ", "RECIBIDO: ") when no alias
 * matches.
 *
 * <p>Aliases format (one per line, UTF-8, literal tabs, {@code #} comments and
 * blank lines ignored): {@code etiqueta<TAB>palabra|clave|...}. Rules match in
 * file order; first match wins.
 */
public final class ConceptAliases {

    private static final Pattern TRANSFER_PREFIX = Pattern.compile(
            "^\\s*(?:SOLICITUD RECIBIDA:\\s*Gasto\\s+|ENVIADO:\\s+|RECIBIDO:\\s+)",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    private final List<Rule> rules;

    private ConceptAliases(List<Rule> rules) {
        this.rules = rules;
    }

    /**
     * Loads the aliases from a classpath resource (UTF-8); a missing resource
     * is a fail-fast configuration error.
     */
    public static ConceptAliases fromResource(String path) {
        if (path == null || path.isBlank()) {
            throw new Bank2SheetsException("Concept aliases resource path is blank");
        }
        InputStream stream = ConceptAliases.class.getResourceAsStream(path);
        if (stream == null) {
            throw new Bank2SheetsException("Concept aliases resource not found: " + path);
        }
        List<String> lines;
        try (stream) {
            lines = new String(stream.readAllBytes(), StandardCharsets.UTF_8)
                    .lines()
                    .toList();
        } catch (IOException e) {
            throw new Bank2SheetsException("Cannot read concept aliases resource: " + path, e);
        }
        return fromLines(lines);
    }

    /** Parses raw alias lines; malformed lines fail fast with the 1-based line number. */
    static ConceptAliases fromLines(List<String> lines) {
        List<Rule> rules = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.isBlank() || line.stripLeading().startsWith("#")) {
                continue;
            }
            rules.add(parseRule(line, i + 1));
        }
        return new ConceptAliases(rules);
    }

    private static Rule parseRule(String line, int lineNumber) {
        String[] parts = line.split("\t", -1);
        if (parts.length != 2) {
            throw new Bank2SheetsException(
                    "Malformed concept alias at line " + lineNumber + ": expected 2 tab-separated fields");
        }
        String label = parts[0].trim();
        String keywordsField = parts[1].trim();
        if (label.isEmpty()) {
            throw new Bank2SheetsException("Malformed concept alias at line " + lineNumber + ": blank label");
        }
        List<Pattern> keywords = new ArrayList<>();
        for (String keyword : keywordsField.split("\\|")) {
            String normalized = TextNormalizer.normalize(keyword);
            if (!normalized.isEmpty()) {
                keywords.add(Pattern.compile("(?<![a-z0-9])" + Pattern.quote(normalized) + "(?![a-z0-9])"));
            }
        }
        if (keywords.isEmpty()) {
            throw new Bank2SheetsException("Malformed concept alias at line " + lineNumber + ": missing keywords");
        }
        return new Rule(label, keywords);
    }

    /**
     * Returns the canonical label when the description matches an alias
     * (after stripping a leading transfer prefix), otherwise the description
     * itself (or the stripped remainder).
     */
    public String clean(String description) {
        if (description == null) {
            return "";
        }
        String candidate = description;
        var matcher = TRANSFER_PREFIX.matcher(description);
        if (matcher.find()) {
            String remainder = description.substring(matcher.end()).trim();
            if (!remainder.isEmpty()) {
                candidate = remainder;
            }
        }
        String normalized = TextNormalizer.normalize(candidate);
        for (Rule rule : rules) {
            for (Pattern keyword : rule.keywords()) {
                if (keyword.matcher(normalized).find()) {
                    return rule.label();
                }
            }
        }
        return candidate;
    }

    private record Rule(String label, List<Pattern> keywords) {}
}
