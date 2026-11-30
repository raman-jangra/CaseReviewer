package com.Demo.caseintake;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/cases")
@CrossOrigin(origins = "http://localhost:4200")
public class ReviewController {

    private static final ObjectMapper MAPPER = new ObjectMapper()
            .enable(SerializationFeature.INDENT_OUTPUT);
    private static final Path DOC_DIR = Path.of("Doc");
    private static final Path EXTRACTION_DIR = Path.of("extraction json");

    @GetMapping
    public List<String> listDocuments() throws IOException {
        if (!Files.isDirectory(DOC_DIR)) {
            return List.of();
        }
        try (Stream<Path> stream = Files.list(DOC_DIR)) {
            return stream
                    .filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().toLowerCase().endsWith(".txt"))
                    .map(p -> {
                        String name = p.getFileName().toString();
                        return name.substring(0, name.lastIndexOf('.'));
                    })
                    .sorted()
                    .toList();
        }
    }

    @GetMapping("/{docId}")
    public ResponseEntity<Map<String, Object>> getCaseReview(@PathVariable String docId) throws IOException {
        Path txtPath = resolveDocFile(docId);
        Path jsonPath = resolveExtractionFile(docId);
        if (txtPath == null || jsonPath == null) {
            return ResponseEntity.notFound().build();
        }

        String text = Files.readString(txtPath, StandardCharsets.UTF_8);
        Object extraction = MAPPER.readValue(Files.readString(jsonPath, StandardCharsets.UTF_8), Object.class);

        return ResponseEntity.ok(Map.of(
                "docId", docId,
                "text", text,
                "extraction", extraction
        ));
    }

    @PostMapping("/{docId}")
    public ResponseEntity<Void> saveReviewedExtraction(
            @PathVariable String docId,
            @RequestBody Object updatedExtraction) throws IOException {
        Path jsonPath = resolveExtractionFile(docId);
        if (jsonPath == null) {
            Files.createDirectories(EXTRACTION_DIR);
            jsonPath = EXTRACTION_DIR.resolve(docId.toUpperCase() + ".json");
        }
        String pretty = MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(updatedExtraction);
        Files.writeString(jsonPath, pretty, StandardCharsets.UTF_8);
        return ResponseEntity.ok().build();
    }

    private Path resolveDocFile(String docId) {
        for (String candidate : List.of(docId + ".txt", docId.toLowerCase() + ".txt", docId.toUpperCase() + ".txt")) {
            Path p = DOC_DIR.resolve(candidate);
            if (Files.exists(p)) {
                return p;
            }
        }
        return null;
    }

    private Path resolveExtractionFile(String docId) {
        for (String candidate : List.of(docId + ".json", docId.toLowerCase() + ".json", docId.toUpperCase() + ".json")) {
            Path p = EXTRACTION_DIR.resolve(candidate);
            if (Files.exists(p)) {
                return p;
            }
        }
        return null;
    }
}
