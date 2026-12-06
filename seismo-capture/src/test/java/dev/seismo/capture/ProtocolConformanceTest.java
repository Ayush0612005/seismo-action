package dev.seismo.capture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;
import com.networknt.schema.ValidationMessage;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Step 1b: every record seismo-capture writes satisfies the published schema (docs/protocol) and its strict
 * test-only variant (seismo-cli/src/test/resources/protocol/strict), so a field added, renamed or dropped in a
 * record fails here until the schemas are updated on purpose. Real Boot 3.5 context, filters on; the second test
 * runs after the first, so the first one's {@code test.outcome} record is on disk by then.
 */
@WebMvcTest
@AutoConfigureMockMvc(addFilters = true)
@ContextConfiguration(classes = ProtocolConformanceTest.Api.class)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ProtocolConformanceTest {

    private static final Path PUBLISHED = Path.of("..", "docs", "protocol", "observation-v1.schema.json");
    private static final Path STRICT = Path.of("..", "seismo-cli", "src", "test", "resources", "protocol", "strict",
            "observation-v1.strict.schema.json");

    static Path dir;

    @RestController
    static class Api {
        @GetMapping("/api/items/{id}")
        Map<String, Object> item(@PathVariable("id") String id) {
            if (id.equals("0")) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "missing");
            }
            return Map.of("id", id);
        }

        @PostMapping("/api/items")
        Map<String, Object> create(@RequestBody Map<String, Object> body) {
            return Map.of("created", body.get("name"));
        }

        @GetMapping("/api/big")
        List<String> big() {
            return List.of("x".repeat(200), "y".repeat(200));
        }

        @GetMapping(value = "/api/text", produces = MediaType.TEXT_PLAIN_VALUE)
        String text() {
            return "plain";
        }
    }

    @Autowired
    MockMvc mvc;

    @BeforeAll
    static void enableCapture() throws Exception {
        dir = CaptureDir.enable("capture-protocol");
        System.setProperty(CaptureSettings.MAX_BODY_PROPERTY, "100"); // so /api/big is stored truncated
    }

    @AfterAll
    static void disableCapture() {
        System.clearProperty(CaptureSettings.MAX_BODY_PROPERTY);
        CaptureDir.disable();
    }

    @Test
    @Order(1)
    void exercise() throws Exception {
        mvc.perform(get("/api/items/5").header("Authorization", "Bearer secret")).andExpect(status().isOk());
        mvc.perform(post("/api/items").contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"a\"}"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/big")).andExpect(status().isOk());
        mvc.perform(get("/api/text").queryParam("q", "1")).andExpect(status().isOk());
        mvc.perform(get("/api/items/0")).andExpect(status().isNotFound());
    }

    @Test
    @Order(2)
    void everyRecordWrittenSoFarSatisfiesThePublishedAndTheStrictSchema() throws Exception {
        JsonSchemaFactory f = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012);
        JsonSchema published;
        JsonSchema strict;
        try (InputStream a = Files.newInputStream(PUBLISHED); InputStream b = Files.newInputStream(STRICT)) {
            published = f.getSchema(a);
            strict = f.getSchema(b);
        }
        ObjectMapper json = new ObjectMapper();
        List<String> lines = new ArrayList<>();
        try (Stream<Path> files = Files.list(dir)) {
            for (Path p : files.toList()) {
                lines.addAll(Files.readAllLines(p, StandardCharsets.UTF_8));
            }
        }
        TreeSet<String> kinds = new TreeSet<>();
        boolean truncated = false;
        List<String> errors = new ArrayList<>();
        for (String line : lines) {
            JsonNode node = json.readTree(line);
            kinds.add(node.get("kind").asText());
            truncated |= line.contains("\"truncated\":true");
            for (ValidationMessage m : published.validate(node)) {
                errors.add("published: " + m.getMessage() + " in " + line);
            }
            for (ValidationMessage m : strict.validate(node)) {
                errors.add("strict: " + m.getMessage() + " in " + line);
            }
        }
        assertEquals(List.of(), errors);
        assertTrue(kinds.containsAll(List.of("http.exchange", "test.outcome")), kinds.toString());
        assertTrue(truncated, "no truncated body was captured");
        assertTrue(lines.size() >= 6, lines.toString()); // 5 exchanges and at least one outcome
    }
}
