package dev.seismo.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class LockInTest {

    private static Map<String, Object> f(String category, String kind, String path, String before, String after) {
        Map<String, Object> m = new HashMap<>();
        m.put("id", "f-0123456789abcdef");
        m.put("category", category);
        m.put("kind", kind);
        m.put("path", path);
        m.put("before", before);
        m.put("after", after);
        m.put("endpoint", "GET /api/books/{id}");
        m.put("testId", "[engine:junit-jupiter]/[class:com.example.BookControllerTest]/[method:findsBook()]");
        return m;
    }

    private static String code(Map<String, Object> f) {
        LockIn.Assertion a = LockIn.of(f);
        return a == null ? null : a.code();
    }

    @Test
    void statusPinsTheBaselineCode() {
        LockIn.Assertion a = LockIn.of(f("status", "changed", null, "404", "500"));
        assertEquals(".andExpect(status().is(404))", a.code());
        assertEquals("assertEquals(404, status);", a.server());
    }

    @Test
    void bodyFieldsPinExistenceValueOrType() {
        assertEquals(".andExpect(jsonPath(\"$.instance\").exists())",
                code(f("body", "removed", "$.instance", "\"/x\"", null)));
        assertEquals(".andExpect(jsonPath(\"$.extra\").doesNotExist())", code(f("body", "added", "$.extra", null, "1")));
        assertEquals(".andExpect(jsonPath(\"$.title\").value(\"Not \\\"Found\\\"\"))",
                code(f("body", "changed", "$.title", "\"Not \\\"Found\\\"\"", "\"x\"")));
        assertEquals(".andExpect(jsonPath(\"$.count\").value(3))", code(f("body", "changed", "$.count", "3", "4")));
        assertEquals(".andExpect(jsonPath(\"$.id\").value(12345678901L))",
                code(f("body", "changed", "$.id", "12345678901", "1")));
        assertEquals(".andExpect(jsonPath(\"$.id\").isNumber())", code(f("body", "type", "$.id", "7", "\"7\"")));
        LockIn.Assertion n = LockIn.of(f("body", "changed", "$.detail", "null", "\"x\""));
        assertEquals(".andExpect(jsonPath(\"$.detail\").value(nullValue()))", n.code());
        assertTrue(n.imports().contains(LockIn.NULL_VALUE));
    }

    @Test
    void realServerFormUsesTheJsonPathHelperOnTheBody() {
        LockIn.Assertion a = LockIn.of(f("body", "removed", "$.instance", "\"/x\"", null));
        assertEquals("new JsonPathExpectationsHelper(\"$.instance\").exists(body);", a.server());
        assertTrue(a.imports().contains(LockIn.JSON_HELPER));
        assertEquals("new JsonPathExpectationsHelper(\"$.count\").assertValue(body, 3);",
                LockIn.of(f("body", "changed", "$.count", "3", "4")).server());
    }

    @Test
    void aTimestampPinsItsExactFormatSoAFormatChangeFails() {
        LockIn.Assertion a = LockIn.of(f("body", "format", "$.timestamp", "\"2026-12-06T06:54:50.909+00:00\"",
                "\"2026-12-06T06:55:28.776Z\""));
        String regex = LockIn.shape("2026-12-06T06:54:50.909+00:00");
        assertTrue("2027-01-31T23:59:59.001-05:00".matches(regex), regex);
        assertFalse("2026-12-06T06:55:28.776Z".matches(regex), regex);
        assertTrue(a.code().contains("matchesPattern(" + LockIn.lit(regex) + ")"), a.code());
        assertFalse(a.code().contains("2026"), a.code());
        assertTrue(a.imports().contains(LockIn.MATCHES_PATTERN));
        // the same format on both sides: no assertion tells them apart
        assertNull(LockIn.of(f("body", "changed", "$.timestamp", "\"2026-12-06T06:54:50.909Z\"",
                "\"2026-12-06T06:55:28.776Z\"")));
        String uuid = code(f("body", "changed", "$.ref", "\"123e4567-e89b-12d3-a456-426614174000\"", "7"));
        assertFalse(uuid.contains("123e4567"), uuid);
    }

    @Test
    void redactedValuesThatChangedHaveNoAssertion() {
        String r = "\"" + Redactor.REDACTED + "\"";
        assertNull(LockIn.of(f("body", "changed", "$.token", r, r)));
        assertNull(LockIn.of(f("header", "changed", "x-api-key", r, r)));
        assertEquals(".andExpect(jsonPath(\"$.token\").isString())", code(f("body", "changed", "$.token", r, "1")));
    }

    @Test
    void headersAndContentType() {
        assertEquals(".andExpect(header().doesNotExist(\"x-new\"))", code(f("header", "added", "x-new", null, "\"1\"")));
        assertEquals(".andExpect(header().exists(\"vary\"))", code(f("header", "removed", "vary", "\"Origin\"", null)));
        assertEquals(".andExpect(header().string(\"cache-control\", \"no-store\"))",
                code(f("header", "changed", "cache-control", "\"no-store\"", "\"no-cache\"")));
        assertEquals(".andExpect(content().contentTypeCompatibleWith(\"application/problem+json\"))",
                code(f("content-type", "changed", null, "\"application/problem+json;charset=UTF-8\"",
                        "\"application/json\"")));
        assertNull(LockIn.of(f("content-type", "changed", null, "\"application/json;charset=UTF-8\"",
                "\"application/json\"")), "only the charset changed");
    }

    @Test
    void noAssertionForTestOutcomesOrHashedBodies() {
        assertNull(LockIn.of(f("test", "regression", null, "\"passed\"", "\"failed\"")));
        assertNull(LockIn.of(f("body", "changed", "(body hash)", "\"sha256:ab\"", "\"sha256:cd\"")));
    }

    @Test
    void markdownGroupsByTestAndSkipsWhatItCannotPin() {
        Map<String, Object> root = Map.of("findings", List.of(f("status", "changed", null, "404", "500"),
                f("test", "regression", null, "\"passed\"", "\"failed\"")));
        String md = LockIn.markdown(root, List.of());
        assertTrue(md.contains("BookControllerTest"), md);
        assertTrue(md.contains("status().is(404)"), md);
        assertTrue(md.contains("assertEquals(404, status);"), md);
        assertTrue(md.contains("import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;"), md);
        assertTrue(md.contains("No assertion for 1 finding"), md);
        assertFalse(LockIn.markdown(root, List.of("f-ffffffffffffffff")).contains("status().is"));
    }

    @Test
    void theAcceptSnippetIsAValidConfig() {
        LocalDate today = LocalDate.of(2026, 12, 6);
        String snippet = LockIn.acceptSnippet(f("status", "changed", null, "404", "500"), today);
        SeismoConfig c = SeismoConfig.load("version: 1\n" + snippet.replace("<why this change is expected>", "ok"),
                ".seismo.yml", today);
        assertEquals(1, c.accept.size());
        assertEquals(today.plusDays(90), c.accept.get(0).expires());
    }
}
