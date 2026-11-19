package bank2sheets.categorize;

import bank2sheets.Bank2SheetsException;
import bank2sheets.model.Transaction;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Deterministic keyword classifier: maps a {@link Transaction} to the first
 * matching category from a tab-separated rules file, or to
 * {@link #FALLBACK_CATEGORY} when nothing matches.
 *
 * <p>Rules format (one per line, UTF-8, literal tabs, {@code #} comments and
 * blank lines ignored): {@code categoría<TAB>signo<TAB>palabras|clave|...},
 * where sign is {@code +} (credits only), {@code -} (debits only) or
 * {@code *} (any). Rules match in file order; first match wins.
 */
public final class CategoryClassifier {

    public static final String FALLBACK_CATEGORY = "Otros";

    private static final Pattern DIACRITICS = Pattern.compile("\\p{M}+");
    private static final Pattern COMMENT_OR_BLANK = Pattern.compile("\\s*(#.*)?");

    private final List<Rule> rules;

    private CategoryClassifier(List<Rule> rules) {
        this.rules = rules;
    }

    /**
     * Loads the rules from a classpath resource (UTF-8); a missing resource is
     * a fail-fast configuration error.
     */
    public static CategoryClassifier fromResource(String path) {
        if (path == null || path.isBlank()) {
            throw new Bank2SheetsException("Category rules resource path is blank");
        }
        InputStream stream = CategoryClassifier.class.getResourceAsStream(path);
        if (stream == null) {
            throw new Bank2SheetsException("Category rules resource not found: " + path);
        }
        List<String> lines;
        try (stream) {
            lines = new String(stream.readAllBytes(), StandardCharsets.UTF_8).lines().toList();
        } catch (IOException e) {
            throw new Bank2SheetsException("Cannot read category rules resource: " + path, e);
        }
        return fromLines(lines);
    }

    /** Parses raw rule lines; malformed lines fail fast with the 1-based line number. */
    static CategoryClassifier fromLines(List<String> lines) {
        List<Rule> rules = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (COMMENT_OR_BLANK.matcher(line).matches()) {
                continue;
            }
            rules.add(parseRule(line, i + 1));
        }
        return new CategoryClassifier(rules);
    }

    private static Rule parseRule(String line, int lineNumber) {
        String[] parts = line.split("\t", -1);
        if (parts.length != 3) {
            throw new Bank2SheetsException(
                    "Malformed category rule at line " + lineNumber + ": expected 3 tab-separated fields");
        }
        String category = parts[0].trim();
        String sign = parts[1].trim();
        String keywordsField = parts[2].trim();
        if (category.isEmpty()) {
            throw new Bank2SheetsException("Malformed category rule at line " + lineNumber + ": blank category");
        }
        if (sign.isEmpty()) {
            throw new Bank2SheetsException("Malformed category rule at line " + lineNumber + ": missing sign");
        }
        if (sign.length() != 1 || "+-*".indexOf(sign.charAt(0)) < 0) {
            throw new Bank2SheetsException(
                    "Malformed category rule at line " + lineNumber + ": unknown sign '" + sign + "'");
        }
        if (keywordsField.isEmpty()) {
            throw new Bank2SheetsException("Malformed category rule at line " + lineNumber + ": missing keywords");
        }
        List<String> keywords = new ArrayList<>();
        for (String keyword : keywordsField.split("\\|")) {
            String normalized = normalize(keyword);
            if (!normalized.isEmpty()) {
                keywords.add(normalized);
            }
        }
        if (keywords.isEmpty()) {
            throw new Bank2SheetsException("Malformed category rule at line " + lineNumber + ": missing keywords");
        }
        return new Rule(category, sign.charAt(0), compile(keywords));
    }

    private static List<Pattern> compile(List<String> keywords) {
        List<Pattern> patterns = new ArrayList<>(keywords.size());
        for (String keyword : keywords) {
            patterns.add(Pattern.compile("(?<![a-z0-9])" + Pattern.quote(keyword) + "(?![a-z0-9])"));
        }
        return patterns;
    }

    /** Returns the first matching category in file order, or {@link #FALLBACK_CATEGORY}. */
    public String categorize(Transaction transaction) {
        String description = normalize(transaction.description() == null ? "" : transaction.description());
        BigDecimal amount = transaction.amount() == null ? BigDecimal.ZERO : transaction.amount();
        for (Rule rule : rules) {
            if (!rule.matchesSign(amount)) {
                continue;
            }
            for (Pattern keyword : rule.keywords()) {
                if (keyword.matcher(description).find()) {
                    return rule.category();
                }
            }
        }
        return FALLBACK_CATEGORY;
    }

    private static String normalize(String text) {
        String stripped = Normalizer.normalize(text, Normalizer.Form.NFD);
        stripped = DIACRITICS.matcher(stripped).replaceAll("");
        return stripped.toLowerCase(Locale.ROOT).trim();
    }

    private record Rule(String category, char sign, List<Pattern> keywords) {

        boolean matchesSign(BigDecimal amount) {
            return switch (sign) {
                case '+' -> amount.signum() > 0;
                case '-' -> amount.signum() < 0;
                case '*' -> true;
                default -> throw new IllegalStateException("unreachable");
            };
        }
    }
}
