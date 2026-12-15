package dev.tollgate.cache;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Details that two questions must share before one may reuse the other's answer. Each check pulls
 * its kind of detail out of a question; two questions pass a check when it pulls out the same list.
 */
public enum GuardCheck {

    /** Numbers and IDs: "order 4812", "AWB123456", "10:30", "1,000", "two". */
    NUMBERS {
        private static final Pattern TOKEN = Pattern.compile("[\\p{L}\\p{N}_-]*\\p{N}[\\p{L}\\p{N}_.,:/-]*");
        private static final Pattern WORD = Pattern.compile(
                "\\b(zero|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|twenty|thirty"
                        + "|forty|fifty|hundred|thousand|million|billion|first|second|third)\\b",
                Pattern.CASE_INSENSITIVE);

        @Override
        List<String> extract(String text) {
            List<String> found = new ArrayList<>();
            Matcher token = TOKEN.matcher(text);
            while (token.find()) {
                found.add(token.group()
                        .toLowerCase(Locale.ROOT)
                        .replaceAll("[.,:/-]+$", "")
                        .replaceAll("(?<=\\d),(?=\\d)", ""));
            }
            Matcher word = WORD.matcher(text);
            while (word.find()) {
                found.add(word.group().toLowerCase(Locale.ROOT));
            }
            return sorted(found);
        }
    },

    /** Emails and web addresses. */
    CONTACTS {
        private static final Pattern PATTERN = Pattern.compile(
                "[\\w.+-]+@[\\w-]+(?:\\.[\\w-]+)+|https?://[^\\s\"'<>]+", Pattern.CASE_INSENSITIVE);

        @Override
        List<String> extract(String text) {
            List<String> found = new ArrayList<>();
            Matcher matcher = PATTERN.matcher(text);
            while (matcher.find()) {
                found.add(matcher.group().toLowerCase(Locale.ROOT).replaceAll("[.,;:!?)]+$", ""));
            }
            return sorted(found);
        }
    },

    /** Text in double quotes or backticks: Translate "good morning". */
    QUOTES {
        private static final Pattern PATTERN = Pattern.compile("\"([^\"]+)\"|“([^”]+)”|`([^`]+)`");

        @Override
        List<String> extract(String text) {
            List<String> found = new ArrayList<>();
            Matcher matcher = PATTERN.matcher(text);
            while (matcher.find()) {
                for (int group = 1; group <= 3; group++) {
                    if (matcher.group(group) != null) {
                        found.add(matcher.group(group).strip().toLowerCase(Locale.ROOT));
                    }
                }
            }
            return sorted(found);
        }
    },

    /** Whether the question is negated at all: "delivered" vs "not delivered". */
    NEGATION {
        private static final Pattern PATTERN = Pattern.compile(
                "\\b(not|no|never|none|nothing|nobody|nowhere|neither|nor|without|cannot)\\b|n['’]t\\b",
                Pattern.CASE_INSENSITIVE);

        @Override
        List<String> extract(String text) {
            return PATTERN.matcher(text).find() ? List.of("negated") : List.of();
        }
    },

    /**
     * Names: capitalised words that aren't the first word of a sentence ("Paris", "Google", "AWS").
     * The first word is skipped because every sentence starts with a capital.
     *
     * <p>A name only blocks a match when it appears nowhere in the other question, in any case or
     * position. People capitalise inconsistently ("UPSC" vs "upsc"), and a name can open a sentence
     * ("PostgreSQL vs MySQL"); comparing name lists exactly refused many correct matches.
     */
    NAMES {
        private static final Pattern SENTENCE_BREAK = Pattern.compile("(?<=[.!?])\\s+");
        private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}'’-]+");
        private static final Set<String> IGNORED = Set.of("I", "I'm", "I've", "I'd", "I'll", "I’m", "I’ve");

        @Override
        List<String> extract(String text) {
            List<String> found = new ArrayList<>();
            for (String sentence : SENTENCE_BREAK.split(text)) {
                Matcher word = WORD.matcher(sentence);
                boolean first = true;
                while (word.find()) {
                    String w = word.group();
                    if (!first && Character.isUpperCase(w.codePointAt(0)) && !IGNORED.contains(w)) {
                        found.add(normalise(w));
                    }
                    first = false;
                }
            }
            return sorted(found);
        }

        @Override
        boolean differs(String a, String b) {
            return !allWords(b).containsAll(extract(a)) || !allWords(a).containsAll(extract(b));
        }

        private Set<String> allWords(String text) {
            Set<String> words = new java.util.HashSet<>();
            Matcher word = WORD.matcher(text);
            while (word.find()) {
                words.add(normalise(word.group()));
            }
            return words;
        }

        private String normalise(String word) {
            return word.toLowerCase(Locale.ROOT).replaceAll("['’]s$", "");
        }
    };

    abstract List<String> extract(String text);

    /** Whether two questions differ in this kind of detail. By default: the details found must match exactly. */
    boolean differs(String a, String b) {
        return !extract(a).equals(extract(b));
    }

    private static List<String> sorted(List<String> values) {
        values.removeIf(String::isEmpty);
        values.sort(null);
        return values;
    }
}
