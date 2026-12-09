package com.springairag.core.kg;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Extracts normalized candidate entity alias terms from a natural-language or
 * identifier-bearing query for exact B-tree lookup against {@code rag_kg_entity_alias.alias_norm}.
 */
public final class GraphSeedTermExtractor {

    private static final int MAX_TERMS = 24;
    private static final Pattern TOKEN_PATTERN =
            Pattern.compile("[A-Za-z0-9_.-]+|[\\p{IsHan}]{2,}");
    private static final Pattern CAMEL_SPLIT =
            Pattern.compile("(?<=[a-z0-9])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])");
    private static final Set<String> STOP_WORDS = Set.of(
            "the", "and", "for", "with", "from", "that", "this", "what", "which",
            "when", "where", "how", "does", "are", "was", "were", "can", "will",
            "into", "about", "after", "before", "between", "under", "over"
    );

    private GraphSeedTermExtractor() {
    }

    public static List<String> extract(String query) {
        if (query == null || query.isBlank()) {
            return List.of();
        }
        LinkedHashSet<String> terms = new LinkedHashSet<>();
        Matcher matcher = TOKEN_PATTERN.matcher(query);
        List<String> rawTokens = new ArrayList<>();
        while (matcher.find()) {
            String token = matcher.group();
            if (token.length() < 2) {
                continue;
            }
            rawTokens.add(token);
            String lower = token.toLowerCase(Locale.ROOT);
            if (!STOP_WORDS.contains(lower)) {
                addTerm(terms, lower);
            }
            // Split dotted qualified names like Order.Confirm -> order.confirm, order, confirm
            if (token.contains(".")) {
                for (String part : token.split("\\.")) {
                    String p = part.trim().toLowerCase(Locale.ROOT);
                    if (p.length() >= 2 && !STOP_WORDS.contains(p)) {
                        addTerm(terms, p);
                    }
                }
            }
            // Split CamelCase identifiers like OrderConfirmed -> "order confirmed", "order", "confirmed"
            String[] camelParts = CAMEL_SPLIT.split(token);
            if (camelParts.length > 1) {
                String spaced = String.join(" ", camelParts).toLowerCase(Locale.ROOT);
                addTerm(terms, spaced);
                for (String cp : camelParts) {
                    String c = cp.toLowerCase(Locale.ROOT);
                    if (c.length() >= 2 && !STOP_WORDS.contains(c)) {
                        addTerm(terms, c);
                    }
                }
            }
            if (terms.size() >= MAX_TERMS) {
                break;
            }
        }
        // Also form adjacent bigrams for multi-word entity names like "order confirmed"
        for (int i = 0; i + 1 < rawTokens.size() && terms.size() < MAX_TERMS; i++) {
            String a = rawTokens.get(i).toLowerCase(Locale.ROOT);
            String b = rawTokens.get(i + 1).toLowerCase(Locale.ROOT);
            if (!STOP_WORDS.contains(a) && !STOP_WORDS.contains(b)) {
                addTerm(terms, a + " " + b);
                addTerm(terms, a + b);
            }
        }
        return List.copyOf(terms);
    }

    public static String normalizeAlias(String raw) {
        if (raw == null) {
            return "";
        }
        return raw.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    private static void addTerm(LinkedHashSet<String> terms, String term) {
        if (terms.size() < MAX_TERMS && term != null && !term.isBlank()) {
            terms.add(term);
        }
    }
}
