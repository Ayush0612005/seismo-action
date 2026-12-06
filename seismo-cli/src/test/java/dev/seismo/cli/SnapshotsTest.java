package dev.seismo.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** B (D40): {@code seismo tests --snapshot}, plain JUnit snapshot classes from the baseline's raw observations. */
class SnapshotsTest {

    @TempDir
    Path tmp;

    private static final String TID = "[engine:junit-jupiter]/[class:com.acme.BookApiTest]/[method:%s()]";

    private static String exchange(int seq, String test, String method, String uri, String query, String params,
            String reqHeaders, String reqBody, int status, String dispatch, String resType, String resBody,
            int index) {
        String tid = TID.formatted(test);
        String endpoint = method + " " + uri.replaceAll("/\\d+", "/{id}");
        String key = tid + " | " + endpoint + " | " + index + ("ERROR".equals(dispatch) ? " | error" : "");
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("method", method);
        v.put("endpoint", endpoint);
        v.put("dispatch", dispatch);
        v.put("uri", uri);
        v.put("query", query);
        v.put("transport", "mock");
        v.put("attribution", "TEST");
        v.put("status", new Json.Num(Integer.toString(status)));
        v.put("requestHeaders", Json.parse(reqHeaders));
        if (params != null) {
            v.put("requestParams", Json.parse(params));
        }
        Map<String, Object> rb = new LinkedHashMap<>();
        rb.put("contentType", reqBody == null ? null : "application/json");
        rb.put("size", new Json.Num(reqBody == null ? "0" : Integer.toString(reqBody.length())));
        rb.put("json", reqBody != null);
        if (reqBody != null) {
            rb.put("text", reqBody);
        }
        v.put("requestBody", rb);
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("contentType", resType);
        res.put("size", new Json.Num(resBody == null ? "0" : Integer.toString(resBody.length())));
        res.put("json", resType != null && resType.contains("json"));
        if (resBody != null && resType != null && resType.contains("json")) {
            res.put("text", resBody);
        }
        v.put("responseBody", res);
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("schema", "seismo.observation/v1");
        r.put("kind", "http.exchange");
        r.put("seq", new Json.Num(Integer.toString(seq)));
        r.put("testId", tid);
        r.put("key", key);
        r.put("value", v);
        return Json.write(r);
    }

    private Path side(String name, String createdAt, String requestId) throws Exception {
        Path dir = Files.createDirectories(tmp.resolve(name));
        List<String> lines = new ArrayList<>();
        lines.add(exchange(1, "createAndRead", "POST", "/api/books", null, null, "{\"Content-Type\":[\"application/json\"]}",
                "{\"title\":\"Dune\"}", 201, "REQUEST", "application/json",
                "{\"id\":7,\"title\":\"Dune\",\"createdAt\":\"" + createdAt + "\",\"requestId\":\"" + requestId
                        + "\",\"tags\":[\"sf\",\"classic\"]}", 0));
        lines.add(exchange(2, "createAndRead", "GET", "/api/books/7", null, null, "{}", null, 200, "REQUEST",
                "application/json;charset=UTF-8", "{\"id\":7,\"title\":\"Dune\"}", 0));
        lines.add(exchange(3, "search", "GET", "/api/books", "q=dune", "{\"q\":[\"dune\"],\"page\":[\"2\"]}", "{}",
                null, 200, "REQUEST", "application/json", "[{\"id\":7}]", 0));
        lines.add(exchange(4, "secured", "GET", "/api/admin", null, null,
                "{\"Authorization\":[\"<redacted>\"]}", null, 200, "REQUEST", "application/json", "{\"ok\":true}", 0));
        lines.add(exchange(5, "missing", "GET", "/api/books/999", null, null, "{}", null, 404, "REQUEST", null,
                null, 0));
        lines.add(exchange(6, "missing", "GET", "/api/books/999", null, null, "{}", null, 404, "ERROR",
                "application/json", "{\"status\":404}", 0));
        lines.add(exchange(7, "page", "GET", "/", null, null, "{}", null, 200, "REQUEST", "text/html",
                "<html>hi</html>", 0));
        Files.write(dir.resolve("observations.jsonl"), lines, StandardCharsets.UTF_8);
        return dir;
    }

    private Map<String, String> generate() throws Exception {
        Path a = side("A", "2026-12-06T10:00:00.123Z", "r-1");
        Path a2 = side("A2", "2026-12-06T10:00:05.456Z", "r-2");
        return Snapshots.sources(a, a2, null, 4);
    }

    @Test
    void oneClassPerTestClassAndOneMethodPerTestInCallOrder() throws Exception {
        Map<String, String> src = generate();
        assertEquals(Set.of("BookApiTestSnapshotTest"), src.keySet());
        String s = src.get("BookApiTestSnapshotTest");
        assertTrue(s.startsWith("package com.acme;\n"), s);
        assertTrue(s.contains("import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;"), s);
        // its own context (fresh data, as the original class had) and the original test order (demo app check)
        assertTrue(s.contains("@SpringBootTest(properties = \"seismo.snapshot=BookApiTestSnapshotTest\")\n"
                + "@AutoConfigureMockMvc\n@TestMethodOrder(MethodOrderer.OrderAnnotation.class)\n"
                + "class BookApiTestSnapshotTest {"), s);
        assertTrue(s.indexOf("@Order(1)\n    void createAndRead()") > 0 && s.indexOf("@Order(2)\n    void search()") > 0,
                s);
        int post = s.indexOf("URI.create(\"/api/books\"))\n                .header(\"Content-Type\"");
        int get = s.indexOf("URI.create(\"/api/books/7\")");
        assertTrue(post > 0 && get > post, "the test's calls stay in their order\n" + s);
        assertTrue(s.contains(".content(\"{\\\"title\\\":\\\"Dune\\\"}\")"), s);
        assertTrue(s.contains(".andExpect(status().is(201))"), s);
    }

    @Test
    void volatileValuesArePatternsOrExistenceAndTheRestIsCompared() throws Exception {
        String s = generate().get("BookApiTestSnapshotTest");
        // the timestamp by its exact format, the per-run id by existence, the stable fields by value
        assertTrue(s.contains("jsonPath(\"$.createdAt\").value(matchesPattern("), s);
        assertTrue(s.contains("import static org.hamcrest.Matchers.matchesPattern;"), s);
        assertTrue(s.contains("jsonPath(\"$.requestId\").exists()"), s);
        assertTrue(s.contains("content().json(\"{\\\"id\\\":7,\\\"title\\\":\\\"Dune\\\",\\\"tags\\\":[\\\"sf\\\","
                + "\\\"classic\\\"]}\")"), s);
        assertFalse(s.contains("r-1"), "a value that differed between A and A′ is not pinned");
    }

    @Test
    void parametersReplaceTheQueryAndRedactedCredentialsDisableTheTest() throws Exception {
        String s = generate().get("BookApiTestSnapshotTest");
        assertTrue(s.contains("URI.create(\"/api/books\"))\n                .param(\"q\", \"dune\")\n"
                + "                .param(\"page\", \"2\"))"), s);
        int disabled = s.indexOf("@Disabled(\"the call sent Authorization, redacted at capture");
        assertTrue(disabled > 0 && s.indexOf("void secured()") > disabled, s);
        assertFalse(s.contains("<redacted>"), "a redacted value is never sent");
        assertTrue(s.contains("import org.junit.jupiter.api.Disabled;"), s);
    }

    @Test
    void errorPagesAndNonJsonBodiesAssertWhatMockMvcCanReproduce() throws Exception {
        String s = generate().get("BookApiTestSnapshotTest");
        String missing = s.substring(s.indexOf("void missing()"), s.indexOf("void page()"));
        assertTrue(missing.contains("status().is(404)") && missing.contains("error dispatch"), missing);
        assertFalse(missing.contains("content().json"), missing);
        String page = s.substring(s.indexOf("void page()"));
        assertTrue(page.contains("contentTypeCompatibleWith(\"text/html\")") && page.contains("not JSON"), page);
    }

    @Test
    void withoutARepeatRunOnlyShapesAreMasked() throws Exception {
        Path a = side("A", "2026-12-06T10:00:00.123Z", "r-1");
        String s = Snapshots.sources(a, null, "org.example", 3).get("BookApiTestSnapshotTest");
        assertTrue(s.startsWith("package org.example;"), s);
        assertTrue(s.contains("import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;"));
        assertTrue(s.contains("\\\"requestId\\\":\\\"r-1\\\""), s);
        assertTrue(s.contains("jsonPath(\"$.createdAt\").value(matchesPattern("), s);
    }

    @Test
    void anArrayWithAVolatileElementIsComparedByLength() {
        List<String> checks = new ArrayList<>();
        Set<String> statics = new TreeSet<>();
        Object kept = Snapshots.mask(Json.parse("{\"ids\":[\"a\",\"b\"],\"n\":1}"),
                Json.parse("{\"ids\":[\"a\",\"c\"],\"n\":1}"), "$", checks, statics);
        assertEquals("{\"n\":1}", Json.write(kept));
        assertEquals(List.of("jsonPath(\"$.ids\").value(org.hamcrest.Matchers.hasSize(2))"), checks);
    }

    @Test
    void theCommandWritesClassesAndNeverOverwrites() throws Exception {
        Path out = Files.createDirectories(tmp.resolve("out"));
        Files.writeString(out.resolve("findings.json"), "{\"schema\":\"seismo.findings/v1\",\"findings\":[]}");
        assertThrows(Args.UsageException.class, () -> Main.run(new String[] {"tests", "--out", out.toString(),
                "--snapshot"}), "no raw observations");
        Files.createDirectories(out.resolve("A"));
        Files.copy(side("x", "2026-12-06T10:00:00Z", "r").resolve("observations.jsonl"),
                out.resolve("A").resolve("observations.jsonl"));
        assertEquals(0, Main.run(new String[] {"tests", "--out", out.toString(), "--snapshot"}));
        assertTrue(Files.isRegularFile(out.resolve("snapshot-tests").resolve("BookApiTestSnapshotTest.java")));
        assertThrows(Args.UsageException.class, () -> Main.run(new String[] {"tests", "--out", out.toString(),
                "--snapshot"}), "an existing file is not overwritten");
    }
}
