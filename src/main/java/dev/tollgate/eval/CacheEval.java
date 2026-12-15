package dev.tollgate.eval;

import dev.tollgate.cache.EmbeddingClient;
import dev.tollgate.cache.GuardCheck;
import dev.tollgate.cache.SafetyGuard;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Measures the semantic cache on labelled question pairs, with and without the safety guard.
 *
 * <p>Input: a TSV file with columns label (1 = same answer is correct, 0 = needs a different answer),
 * category, question 1, question 2. Needs Ollama running with nomic-embed-text.
 *
 * <p>Run: {@code mvn -q compile exec:java -Dexec.args="data/eval/changed-detail-pairs.tsv"}
 */
public final class CacheEval {

    record Pair(boolean same, String category, String first, String second) {
    }

    record Scored(Pair pair, double similarity, List<GuardCheck> guardDifferences) {
        boolean hitWithoutGuard(double threshold) {
            return similarity >= threshold;
        }

        boolean hitWithGuard(double threshold) {
            return similarity >= threshold && guardDifferences.isEmpty();
        }
    }

    private static final double[] THRESHOLDS = {0.80, 0.85, 0.88, 0.90, 0.92, 0.94, 0.96};

    private CacheEval() {
    }

    public static void main(String[] args) throws IOException {
        if (args.length == 0) {
            System.err.println("Usage: CacheEval <pairs.tsv> [more.tsv ...]");
            System.exit(2);
        }
        String url = System.getProperty("ollama.url", "http://localhost:11434/v1");
        double chosen = Double.parseDouble(System.getProperty("threshold", "0.92"));
        EmbeddingClient embeddings = new EmbeddingClient(url, "nomic-embed-text", "clustering: ", Duration.ofSeconds(60));
        SafetyGuard guard = new SafetyGuard(EnumSet.allOf(GuardCheck.class));

        for (String file : args) {
            Path input = Path.of(file);
            List<Pair> pairs = read(input);
            List<Scored> scored = score(pairs, embeddings, guard);
            String report = report(input, scored, chosen);
            System.out.println(report);

            Path output = Path.of("data", "eval", "results",
                    input.getFileName().toString().replaceFirst("\\.tsv$", "") + ".md");
            Files.createDirectories(output.getParent());
            Files.writeString(output, report, StandardCharsets.UTF_8);
            System.out.println("Saved to " + output);
        }
    }

    static List<Pair> read(Path file) throws IOException {
        List<Pair> pairs = new ArrayList<>();
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            if (line.isBlank() || line.startsWith("#") || line.startsWith("label\t")) {
                continue;
            }
            String[] columns = line.split("\t");
            if (columns.length < 4) {
                throw new IllegalArgumentException("Expected 4 tab-separated columns: " + line);
            }
            pairs.add(new Pair("1".equals(columns[0].strip()), columns[1].strip(), columns[2].strip(), columns[3].strip()));
        }
        return pairs;
    }

    private static List<Scored> score(List<Pair> pairs, EmbeddingClient embeddings, SafetyGuard guard) {
        Map<String, float[]> vectors = new HashMap<>();
        int done = 0;
        for (Pair pair : pairs) {
            for (String text : List.of(pair.first(), pair.second())) {
                vectors.computeIfAbsent(text, t -> embeddings.embed(t).orElseThrow(() ->
                        new IllegalStateException("Embedding failed. Is Ollama running with nomic-embed-text?")));
            }
            if (++done % 100 == 0) {
                System.err.println("Embedded " + done + " of " + pairs.size() + " pairs");
            }
        }
        List<Scored> scored = new ArrayList<>();
        for (Pair pair : pairs) {
            scored.add(new Scored(pair, cosine(vectors.get(pair.first()), vectors.get(pair.second())),
                    guard.differences(pair.first(), pair.second())));
        }
        return scored;
    }

    static double cosine(float[] a, float[] b) {
        double dot = 0;
        double normA = 0;
        double normB = 0;
        for (int i = 0; i < a.length; i++) {
            dot += a[i] * b[i];
            normA += a[i] * a[i];
            normB += b[i] * b[i];
        }
        return dot / (Math.sqrt(normA) * Math.sqrt(normB));
    }

    private static String report(Path input, List<Scored> scored, double chosen) {
        List<Scored> same = scored.stream().filter(s -> s.pair().same()).toList();
        List<Scored> different = scored.stream().filter(s -> !s.pair().same()).toList();
        StringBuilder out = new StringBuilder();

        out.append("# Cache evaluation: ").append(input.getFileName()).append("\n\n")
                .append("Date: ").append(LocalDate.now()).append(". Embeddings: nomic-embed-text (Ollama). ")
                .append(same.size()).append(" same-meaning pairs, ")
                .append(different.size()).append(" different-meaning pairs.\n\n")
                .append("- **Hit rate:** share of same-meaning pairs the cache would answer (higher saves more).\n")
                .append("- **False hits:** share of different-meaning pairs that would get the wrong cached answer "
                        + "(lower is safer).\n\n");

        out.append("## By threshold\n\n")
                .append("| Threshold | Hit rate | False hits | Hit rate with guard | False hits with guard |\n")
                .append("|---|---|---|---|---|\n");
        for (double t : THRESHOLDS) {
            out.append(String.format(Locale.ROOT, "| %.2f | %s | %s | %s | %s |%n", t,
                    rate(same, s -> s.hitWithoutGuard(t)), rate(different, s -> s.hitWithoutGuard(t)),
                    rate(same, s -> s.hitWithGuard(t)), rate(different, s -> s.hitWithGuard(t))));
        }

        out.append(String.format(Locale.ROOT, "%n## What each guard check does at threshold %.2f%n%n", chosen))
                .append("| Check | Wrong answers it blocks | Correct hits it blocks |\n|---|---|---|\n");
        for (GuardCheck check : GuardCheck.values()) {
            long blocksWrong = different.stream()
                    .filter(s -> s.hitWithoutGuard(chosen) && s.guardDifferences().contains(check)).count();
            long blocksRight = same.stream()
                    .filter(s -> s.hitWithoutGuard(chosen) && s.guardDifferences().contains(check)).count();
            out.append("| ").append(check.name().toLowerCase(Locale.ROOT)).append(" | ").append(blocksWrong)
                    .append(" | ").append(blocksRight).append(" |\n");
        }

        Map<String, List<Scored>> byCategory = new LinkedHashMap<>();
        different.forEach(s -> byCategory.computeIfAbsent(s.pair().category(), c -> new ArrayList<>()).add(s));
        if (byCategory.size() > 1) {
            out.append(String.format(Locale.ROOT, "%n## Different-meaning pairs by category at %.2f%n%n", chosen))
                    .append("| Category | Pairs | False hits without guard | False hits with guard |\n|---|---|---|---|\n");
            byCategory.forEach((category, list) -> out.append("| ").append(category).append(" | ").append(list.size())
                    .append(" | ").append(list.stream().filter(s -> s.hitWithoutGuard(chosen)).count())
                    .append(" | ").append(list.stream().filter(s -> s.hitWithGuard(chosen)).count()).append(" |\n"));
        }

        List<Scored> slipped = different.stream().filter(s -> s.hitWithGuard(chosen)).limit(15).toList();
        out.append(String.format(Locale.ROOT, "%n## Wrong answers the guard still lets through at %.2f%n%n", chosen));
        if (slipped.isEmpty()) {
            out.append("None.\n");
        } else {
            out.append("| Similarity | Question | Cached question |\n|---|---|---|\n");
            slipped.forEach(s -> out.append(String.format(Locale.ROOT, "| %.3f | %s | %s |%n",
                    s.similarity(), s.pair().first(), s.pair().second())));
        }
        return out.toString();
    }

    private static String rate(List<Scored> pairs, java.util.function.Predicate<Scored> test) {
        if (pairs.isEmpty()) {
            return "n/a";
        }
        long count = pairs.stream().filter(test).count();
        return String.format(Locale.ROOT, "%.1f%% (%d)", 100.0 * count / pairs.size(), count);
    }
}
