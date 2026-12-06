package dev.seismo.capture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Exercises the filter through standalone MockMvc with the filter added by hand, and the real JUnit listener: this
 * module's own {@code META-INF/services} registers {@link SeismoTestListener} for these tests too, so test ids
 * come from the launcher exactly as they would in an app.
 */
class SeismoCaptureFilterTest {

    static Path dir;
    MockMvc mvc;

    @RestController
    static class OrderController {
        @GetMapping("/api/orders/{id}")
        Map<String, Object> order(@PathVariable("id") String id) {
            return Map.of("id", id, "amount", 12.5, "note", "café \"quoted\"");
        }

        @PostMapping("/api/orders")
        Map<String, Object> create(@RequestBody Map<String, Object> body) {
            return Map.of("created", body.get("item"));
        }
    }

    @BeforeAll
    static void enableCapture() throws Exception {
        dir = Files.createDirectories(Path.of("target", "capture-test"));
        try (var files = Files.list(dir)) {
            for (Path p : files.toList()) {
                Files.delete(p);
            }
        }
        System.setProperty(CaptureSettings.DIR_PROPERTY, dir.toString());
        ObservationWriter.resetGlobal();
    }

    @AfterAll
    static void disableCapture() {
        ObservationWriter.resetGlobal();
        System.clearProperty(CaptureSettings.DIR_PROPERTY);
    }

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new OrderController())
                .addFilters(new SeismoCaptureFilter(1024))
                .build();
    }

    @Test
    void capturesJsonExchangeWithTestIdPatternAndCallIndex() throws Exception {
        mvc.perform(get("/api/orders/7").header("Authorization", "Bearer secret-token"))
                .andExpect(status().isOk())
                .andExpect(result -> assertTrue(result.getResponse().getContentAsString(StandardCharsets.UTF_8).contains("\"id\":\"7\"")));
        mvc.perform(get("/api/orders/8")).andExpect(status().isOk());

        List<String> lines = exchangesOf("capturesJsonExchangeWithTestIdPatternAndCallIndex");
        assertEquals(2, lines.size(), lines.toString());
        String first = lines.get(0);
        assertTrue(first.contains("\"schema\":\"seismo.observation/v1\""), first);
        assertTrue(first.contains("\"pathPattern\":\"/api/orders/{id}\""), first);
        assertTrue(first.contains("| GET /api/orders/{id} | 0\""), first);
        assertTrue(lines.get(1).contains("| GET /api/orders/{id} | 1\""), lines.get(1));
        assertTrue(first.contains("\"attribution\":\"TEST\""), first);
        assertTrue(first.contains("\"transport\":\"mock\""), first);
        assertTrue(first.contains("\"status\":200"), first);
        assertTrue(first.contains("\"Authorization\":[\"<redacted>\"]"), first);
        assertTrue(!first.contains("secret-token"), "token must never reach disk");
        // JSON body kept as UTF-8 text, its quotes escaped once more inside the JSONL string
        assertTrue(first.contains("café \\\\\\\"quoted\\\\\\\""), first);
    }

    @Test
    void capturesRequestBodyAndKeepsResponseIntact() throws Exception {
        mvc.perform(post("/api/orders").contentType(MediaType.APPLICATION_JSON).content("{\"item\":\"book\"}"))
                .andExpect(status().isOk())
                .andExpect(result -> assertEquals("{\"created\":\"book\"}", result.getResponse().getContentAsString(StandardCharsets.UTF_8)));

        List<String> lines = exchangesOf("capturesRequestBodyAndKeepsResponseIntact");
        assertEquals(1, lines.size(), lines.toString());
        assertTrue(lines.get(0).contains("{\\\"item\\\":\\\"book\\\"}"), lines.get(0));
    }

    @Test
    void largeJsonBodyIsHashedWithPreviewOnly() {
        SeismoCaptureFilter f = new SeismoCaptureFilter(10);
        String body = f.body("{\"a\":\"0123456789\"}".getBytes(StandardCharsets.UTF_8), "application/json");
        assertTrue(body.contains("\"truncated\":true"), body);
        assertTrue(!body.contains("\"text\""), body);
        String binary = f.body(new byte[] {1, 2, 3}, "application/octet-stream");
        assertTrue(binary.contains("\"json\":false") && !binary.contains("preview"), binary);
    }

    private static List<String> exchangesOf(String testMethod) throws Exception {
        try (var files = Files.list(dir)) {
            return files.flatMap(SeismoCaptureFilterTest::lines)
                    .filter(l -> l.contains("\"kind\":\"http.exchange\""))
                    .filter(l -> l.contains("[method:" + testMethod + "()]"))
                    .toList();
        }
    }

    private static java.util.stream.Stream<String> lines(Path p) {
        try {
            return Files.readAllLines(p, StandardCharsets.UTF_8).stream();
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }
}
