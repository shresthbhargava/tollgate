package dev.tollgate.eval;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Downloads a balanced sample of Quora Question Pairs (GLUE QQP, validation split) from the
 * Hugging Face dataset viewer API and writes it in CacheEval's TSV format.
 *
 * <p>Run: {@code mvn -q compile exec:java -Dexec.mainClass=dev.tollgate.eval.QqpSample -Dexec.args="500"}
 */
public final class QqpSample {

    private static final String API = "https://datasets-server.huggingface.co/rows"
            + "?dataset=nyu-mll%2Fglue&config=qqp&split=validation";
    private static final int PAGE = 100;

    private QqpSample() {
    }

    public static void main(String[] args) throws IOException, InterruptedException {
        int perLabel = args.length > 0 ? Integer.parseInt(args[0]) : 500;
        Path output = Path.of("data", "eval", "qqp-sample.tsv");
        HttpClient http = HttpClient.newHttpClient();
        JsonMapper json = JsonMapper.builder().build();

        int total = page(http, json, 0, 1).path("num_rows_total").intValue();
        int pages = Math.max(1, (perLabel * 2 * 3) / PAGE);
        List<String> same = new ArrayList<>();
        List<String> different = new ArrayList<>();

        for (int i = 0; i < pages && (same.size() < perLabel || different.size() < perLabel); i++) {
            // Spread pages across the whole split instead of taking only the start.
            int offset = (int) ((long) total * i / pages);
            JsonNode rows = page(http, json, offset, PAGE).path("rows");
            for (int r = 0; r < rows.size(); r++) {
                JsonNode row = rows.get(r).path("row");
                String q1 = clean(row.path("question1").asString());
                String q2 = clean(row.path("question2").asString());
                if (q1.isEmpty() || q2.isEmpty()) {
                    continue;
                }
                boolean duplicate = row.path("label").intValue() == 1;
                List<String> bucket = duplicate ? same : different;
                if (bucket.size() < perLabel) {
                    bucket.add((duplicate ? "1" : "0") + "\tqqp\t" + q1 + "\t" + q2);
                }
            }
            System.err.println("Fetched page " + (i + 1) + ": " + same.size() + " same, " + different.size() + " different");
        }

        List<String> lines = new ArrayList<>();
        lines.add("# Quora Question Pairs (GLUE QQP validation split), balanced sample of " + perLabel + " per label.");
        lines.add("# Source: https://huggingface.co/datasets/nyu-mll/glue");
        lines.add("label\tcategory\tquestion1\tquestion2");
        lines.addAll(same);
        lines.addAll(different);
        Files.createDirectories(output.getParent());
        Files.write(output, lines, StandardCharsets.UTF_8);
        System.out.println("Wrote " + (same.size() + different.size()) + " pairs to " + output);
    }

    private static JsonNode page(HttpClient http, JsonMapper json, int offset, int length)
            throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(API + "&offset=" + offset + "&length=" + length))
                .header("User-Agent", "tollgate-eval")
                .build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IOException("Dataset API returned " + response.statusCode());
        }
        return json.readTree(response.body());
    }

    private static String clean(String text) {
        return text == null ? "" : text.replaceAll("[\\t\\r\\n]+", " ").strip();
    }
}
