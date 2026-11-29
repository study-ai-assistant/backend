package ru.studyassistant.backend.llm;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import tools.jackson.databind.json.JsonMapper;

/** Принимает только определения, подтверждённые исходным текстом. */
final class GroundedTerms {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String EMPTY = "В материале нет определений ключевых терминов.";
    private GroundedTerms() { }

    static String extract(String source, String response, boolean intermediate) {
        try {
            var accepted = new ArrayList<Term>();
            String material = Normalizer.normalize(source, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
            for (Term term : read(response)) {
                String name = normalize(term.term());
                String quote = normalize(term.quote());
                if (name.isEmpty() || name.length() > 100 || quote.length() > 2000
                        || !isCompleteSentence(material, quote) || !quote.startsWith(name)
                        || quote.length() <= name.length()) {
                    continue;
                }
                char boundary = quote.charAt(name.length());
                // Не считаем «квота» началом слов «квотами» и т.п.
                if (Character.isLetterOrDigit(boundary)) { continue; }
                accepted.add(term);
            }
            return intermediate ? JSON.writeValueAsString(accepted) : format(accepted);
        } catch (RuntimeException exception) {
            throw new LlmUnavailableException(LlmUnavailableException.Reason.UNAVAILABLE);
        }
    }

    static String merge(String parts) {
        try {
            var terms = new ArrayList<Term>();
            for (String part : parts.split("(?m)^Часть \\d+:\\R")) {
                if (!part.isBlank()) { terms.addAll(read(part)); }
            }
            return format(terms);
        } catch (RuntimeException exception) {
            throw new LlmUnavailableException(LlmUnavailableException.Reason.UNAVAILABLE);
        }
    }

    private static List<Term> read(String response) {
        var array = JSON.readTree(response);
        if (!array.isArray() || array.size() > 8) { throw new IllegalArgumentException("Invalid terms"); }
        var terms = new ArrayList<Term>();
        for (var item : array) {
            if (!item.isObject() || !item.path("term").isString() || !item.path("quote").isString()) {
                throw new IllegalArgumentException("Invalid term");
            }
            terms.add(new Term(item.path("term").asText().strip(), item.path("quote").asText().strip()));
        }
        return terms;
    }

    private static String format(List<Term> terms) {
        var unique = new LinkedHashMap<String, String>();
        for (Term term : terms) {
            String quote = term.quote().replaceAll("[\\s\\p{Z}]+", " ").strip();
            String definition = quote.replaceFirst("(?iu)^" + java.util.regex.Pattern.quote(term.term())
                    + "(?:\\s*[-—–:]\\s*|\\s+(?:это\\s+)?)", "");
            // Сохраняем формулировку автора целиком: не генерируем новое определение.
            unique.putIfAbsent(normalize(term.term()), term.term() + " — " + definition);
        }
        return unique.isEmpty() ? EMPTY : LlmOutputFormatter.format(String.join("\n", unique.values()));
    }

    private static boolean isCompleteSentence(String source, String quote) {
        if (quote.isEmpty()) { return false; }
        String expression = java.util.Arrays.stream(quote.split(" "))
                .map(java.util.regex.Pattern::quote).collect(java.util.stream.Collectors.joining("[\\s\\p{Z}]+"));
        var matches = java.util.regex.Pattern.compile(expression).matcher(source);
        while (matches.find()) {
            int before = matches.start() - 1;
            while (before >= 0 && horizontalSpace(source.charAt(before))) { before--; }
            int after = matches.end();
            while (after < source.length() && horizontalSpace(source.charAt(after))) { after++; }
            boolean begins = before < 0 || ".!?\n\r".indexOf(source.charAt(before)) >= 0;
            boolean lineEnds = after == source.length() || "\n\r".indexOf(source.charAt(after)) >= 0;
            boolean sentenceEnds = ".!?".indexOf(quote.charAt(quote.length() - 1)) >= 0
                    && (matches.end() == source.length() || Character.isWhitespace(source.charAt(matches.end()))
                    || "\"»”".indexOf(source.charAt(matches.end())) >= 0);
            if (begins && (lineEnds || sentenceEnds)) { return true; }
        }
        return false;
    }

    private static boolean horizontalSpace(char value) {
        return value != '\n' && value != '\r' && (Character.isWhitespace(value) || Character.isSpaceChar(value));
    }

    private static String normalize(String value) {
        return Normalizer.normalize(value, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT)
                .replaceAll("[\\s\\p{Z}]+", " ").strip();
    }

    record Term(String term, String quote) { }
}
