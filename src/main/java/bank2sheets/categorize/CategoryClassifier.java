package bank2sheets.categorize;

import bank2sheets.Bank2SheetsException;
import bank2sheets.model.Transaction;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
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

    public static final String FALLBACK_CATEGORY = "Puntual";

    private final List<Rule> rules;

    private CategoryClassifier(List<Rule> rules) {
        this.rules = rules;
    }

    /**
     * Loads the rules from a classpath resource (UTF-8); a missing resource is
     * a fail-fast configuration error.
     */
    public static CategoryClassifier fromResource(String path) {
        return fromLines(KeywordRules.resourceLines(path, "Category rules"));
    }

    /** Parses raw rule lines; malformed lines fail fast with the 1-based line number. */
    static CategoryClassifier fromLines(List<String> lines) {
        List<Rule> rules = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.isBlank() || line.stripLeading().startsWith("#")) {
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
        return new Rule(
                category, sign.charAt(0), KeywordRules.compileKeywords(keywordsField, "category rule", lineNumber));
    }

    /** Returns the first matching category in file order, or {@link #FALLBACK_CATEGORY}. */
    public String categorize(Transaction transaction) {
        String description = TextNormalizer.normalize(transaction.description());
        BigDecimal amount = transaction.amount() == null ? BigDecimal.ZERO : transaction.amount();
        for (Rule rule : rules) {
            if (rule.matchesSign(amount) && KeywordRules.anyMatch(rule.keywords(), description)) {
                return rule.category();
            }
        }
        return FALLBACK_CATEGORY;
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
