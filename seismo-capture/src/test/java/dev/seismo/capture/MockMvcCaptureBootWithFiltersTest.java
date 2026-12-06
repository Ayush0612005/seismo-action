package dev.seismo.capture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Real Spring Boot 3.5 context, MockMvc built by Boot, filters on (Boot's default): the servlet filter observes, the result handler (also registered) must not duplicate. Capture is enabled before the context starts, as
 * Seismo's runner does through the environment.
 */
@WebMvcTest
@AutoConfigureMockMvc(addFilters = true)
@ContextConfiguration(classes = MockMvcCaptureBootWithFiltersTest.Api.class)
class MockMvcCaptureBootWithFiltersTest {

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
    }

    @Autowired
    MockMvc mvc;

    @BeforeAll
    static void enableCapture() throws IOException {
        dir = CaptureDir.enable("capture-boot-true");
    }

    @AfterAll
    static void disableCapture() {
        CaptureDir.disable();
    }

    @Test
    void bootBuiltMockMvcExchangesAreRecordedOnceEach() throws Exception {
        mvc.perform(get("/api/items/5")).andExpect(status().isOk());
        mvc.perform(get("/api/items/5")).andExpect(status().isOk());
        mvc.perform(get("/api/items/0")).andExpect(status().isNotFound());

        List<String> lines = CaptureDir.exchangesOf(dir, "bootBuiltMockMvcExchangesAreRecordedOnceEach");
        assertEquals(3, lines.size(), lines.toString());
        for (int i = 0; i < 3; i++) {
            assertTrue(lines.get(i).contains("| GET /api/items/{id} | " + i + "\""), lines.get(i));
            assertTrue(lines.get(i).contains("\"capture\":\"filter\""), lines.get(i));
        }
        assertTrue(lines.get(2).contains("\"status\":404"), lines.get(2));
    }
}
