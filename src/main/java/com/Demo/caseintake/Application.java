package com.Demo.caseintake;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.google.genai.Client;
import com.google.genai.errors.ApiException;
import com.google.genai.types.GenerateContentConfig;
import com.google.genai.types.GenerateContentResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
public class Application {

    private static final Logger log = LoggerFactory.getLogger(Application.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String DEFAULT_MODEL = "gemini-3.8-flash";
    private static final Path DOC_DIR = Path.of("Doc");
    private static final Path CATALOG_DIR = Path.of("Catalogfile");
    private static final Path EXTRACTION_DIR = Path.of("extraction json");

    public static void main(String[] args) {
        SpringApplication.run(Application.class, args);
    }

    @Bean
    CommandLineRunner runExtraction() {
        return args -> {
            if (!"true".equalsIgnoreCase(System.getenv("RUN_EXTRACTION"))) {
                log.info("Skipping Gemini batch extraction (set RUN_EXTRACTION=true to run).");
                return;
            }

            Map<String, String> dotEnv = loadDotEnv(Path.of(".env"));
            String apiKey = firstNonBlank(System.getenv("GEMINI_API_KEY"), dotEnv.get("GEMINI_API_KEY"), "");
            if (apiKey.isBlank()) {
                log.warn("GEMINI_API_KEY is not set; skipping batch extraction.");
                return;
            }

            String modelName = firstNonBlank(
                    System.getenv("GEMINI_MODEL"),
                    dotEnv.get("GEMINI_MODEL"),
                    DEFAULT_MODEL);

            int maxRetries = Integer.parseInt(firstNonBlank(
                    System.getenv("GEMINI_MAX_RETRIES"),
                    dotEnv.get("GEMINI_MAX_RETRIES"),
                    "4"));

            String catalogContent = loadCatalog();
            List<Path> docFiles = listTextFiles(DOC_DIR);
            if (docFiles.isEmpty()) {
                log.warn("No .txt files found in {}", DOC_DIR.toAbsolutePath());
                return;
            }

            Files.createDirectories(EXTRACTION_DIR);
            Client client = Client.builder().apiKey(apiKey).build();

            for (Path docFile : docFiles) {
                String docId = stripExtension(docFile.getFileName().toString());
                String sourceText = Files.readString(docFile, StandardCharsets.UTF_8);

                try {
                    String rawJson = callGeminiWithRetry(client, modelName, catalogContent, docId, sourceText, maxRetries);
                    JsonNode parsed = MAPPER.readTree(stripMarkdownFence(rawJson));
                    ObjectNode normalized = normalizeExtraction(parsed, docId, modelName, sourceText);
                    Path outFile = EXTRACTION_DIR.resolve(docId + ".json");
                    Files.writeString(outFile, MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(normalized), StandardCharsets.UTF_8);
                    log.info("Wrote extraction for {} to {}", docId, outFile);
                } catch (Exception ex) {
                    log.error("Extraction failed for {}: {}", docId, ex.getMessage(), ex);
                }

                Thread.sleep(13_000L);
            }
        };
    }

    private String callGeminiWithRetry(
            Client client,
            String modelName,
            String catalogContent,
            String docId,
            String sourceText,
            int maxRetries) throws InterruptedException {

        String prompt = """
                You are a clinical safety case extraction engine.
                Extract fields defined in the catalog below from the document text.
                Return ONLY valid JSON with top-level keys:
                document_id, catalog_version, model, flags, cases.
                Each case object must have: case_index, label, fields.
                Each field entry under fields must have: status ("extracted" | "unknown" | "conflict"), value, confidence, and provenance (array of {quote, start, end} with exact 0-based character offsets in the source text).
                If a value is not present or is a wrong guess, mark status as "unknown" rather than guessing.

                CATALOG:
                %s

                DOCUMENT_ID: %s
                SOURCE_TEXT:
                %s
                """.formatted(catalogContent, docId, sourceText);

        GenerateContentConfig config = GenerateContentConfig.builder()
                .responseMimeType("application/json")
                .build();

        long backoffMs = 3_000L;
        for (int attempt = 1; attempt <= maxRetries; attempt++) {
            try {
                GenerateContentResponse response = client.models.generateContent(modelName, prompt, config);
                String text = response.text();
                if (text != null && !text.isBlank()) {
                    return text;
                }
                throw new IllegalStateException("Empty response from model");
            } catch (ApiException ex) {
                int code = ex.code();
                if ((code == 429 || code == 503 || code >= 500) && attempt < maxRetries) {
                    log.warn("Gemini transient error {} on attempt {}/{}; retrying in {} ms", code, attempt, maxRetries, backoffMs);
                    Thread.sleep(backoffMs);
                    backoffMs *= 2;
                } else {
                    throw ex;
                }
            }
        }
        throw new IllegalStateException("Exhausted retries for " + docId);
    }

    private ObjectNode normalizeExtraction(JsonNode parsed, String docId, String modelName, String sourceText) {
        ObjectNode root = parsed != null && parsed.isObject() ? (ObjectNode) parsed : MAPPER.createObjectNode();
        root.put("document_id", docId);
        if (!root.hasNonNull("catalog_version")) {
            root.put("catalog_version", "1.0");
        }
        root.put("model", "google/" + modelName);
        if (!root.has("flags") || !root.get("flags").isArray()) {
            root.putArray("flags");
        }

        ArrayNode casesNode = root.has("cases") && root.get("cases").isArray()
                ? (ArrayNode) root.get("cases")
                : root.putArray("cases");

        for (JsonNode caseNode : casesNode) {
            if (!caseNode.isObject()) {
                continue;
            }
            JsonNode fieldsNode = caseNode.get("fields");
            if (fieldsNode == null || !fieldsNode.isObject()) {
                continue;
            }
            fieldsNode.fields().forEachRemaining(entry -> {
                JsonNode fieldObj = entry.getValue();
                if (fieldObj != null && fieldObj.isObject() && fieldObj.has("provenance") && fieldObj.get("provenance").isArray()) {
                    for (JsonNode prov : fieldObj.get("provenance")) {
                        if (prov.isObject() && prov.hasNonNull("quote")) {
                            String quote = prov.get("quote").asText();
                            int start = prov.has("start") && prov.get("start").canConvertToInt() ? prov.get("start").asInt() : -1;
                            int end = prov.has("end") && prov.get("end").canConvertToInt() ? prov.get("end").asInt() : -1;
                            boolean validSpan = start >= 0
                                    && end > start
                                    && end <= sourceText.length()
                                    && sourceText.substring(start, end).equals(quote);
                            if (!validSpan) {
                                int idx = sourceText.indexOf(quote);
                                if (idx >= 0) {
                                    ((ObjectNode) prov).put("start", idx);
                                    ((ObjectNode) prov).put("end", idx + quote.length());
                                }
                            }
                        }
                    }
                }
            });
        }
        return root;
    }

    private String loadCatalog() throws IOException {
        if (!Files.isDirectory(CATALOG_DIR)) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        try (Stream<Path> stream = Files.list(CATALOG_DIR)) {
            List<Path> files = stream.filter(Files::isRegularFile).sorted().toList();
            for (Path file : files) {
                sb.append("--- ").append(file.getFileName()).append(" ---\n");
                sb.append(Files.readString(file, StandardCharsets.UTF_8)).append("\n\n");
            }
        }
        return sb.toString();
    }

    private List<Path> listTextFiles(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        try (Stream<Path> stream = Files.list(dir)) {
            return stream
                    .filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().toLowerCase().endsWith(".txt"))
                    .sorted()
                    .toList();
        }
    }

    private Map<String, String> loadDotEnv(Path envPath) {
        Map<String, String> values = new LinkedHashMap<>();
        if (!Files.exists(envPath)) {
            return values;
        }
        try {
            for (String line : Files.readAllLines(envPath, StandardCharsets.UTF_8)) {
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                    continue;
                }
                int eq = trimmed.indexOf('=');
                if (eq > 0) {
                    String key = trimmed.substring(0, eq).trim();
                    String val = trimmed.substring(eq + 1).trim();
                    if ((val.startsWith("\"") && val.endsWith("\"")) || (val.startsWith("'") && val.endsWith("'"))) {
                        val = val.substring(1, val.length() - 1);
                    }
                    values.put(key, val);
                }
            }
        } catch (IOException ex) {
            log.warn("Could not read .env file: {}", ex.getMessage());
        }
        return values;
    }

    private static String stripMarkdownFence(String raw) {
        String trimmed = raw.trim();
        if (trimmed.startsWith("```")) {
            int firstNewline = trimmed.indexOf('\n');
            if (firstNewline > 0) {
                trimmed = trimmed.substring(firstNewline + 1);
            }
            if (trimmed.endsWith("```")) {
                trimmed = trimmed.substring(0, trimmed.length() - 3).trim();
            }
        }
        return trimmed;
    }

    private static String stripExtension(String filename) {
        int dot = filename.lastIndexOf('.');
        return dot > 0 ? filename.substring(0, dot) : filename;
    }

    private static String firstNonBlank(String... candidates) {
        for (String candidate : candidates) {
            if (candidate != null && !candidate.isBlank()) {
                return candidate.trim();
            }
        }
        return "";
    }
}