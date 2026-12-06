package dev.seismo.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.seismo.cli.ProtocolSchemas.Doc;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Step 1b: the protocol schemas. What we emit today must satisfy the published (lenient) schema in docs/protocol and
 * its strict test-only variant, so that adding, renaming or dropping an emitted field fails here until the schemas
 * are updated on purpose. Older artifacts must still satisfy the lenient schema. Broken documents must fail.
 */
class SchemaConformanceTest {

    static final Path FIXTURES = Path.of("src", "test", "resources", "protocol", "fixtures");

    @TempDir
    Path tmp;

    // ------------------------------------------------------------------ the schemas themselves

    @Test
    void publishedSchemasUseDraft202012AndUrnIds() throws Exception {
        for (Doc d : Doc.values()) {
            Map<String, Object> s = Json.object(Json.parse(
                    Files.readString(ProtocolSchemas.PUBLISHED.resolve(d.name + "-v1.schema.json"))));
            assertEquals("https://json-schema.org/draft/2020-12/schema", s.get("$schema"), d.name);
            assertEquals("urn:seismo:protocol:" + d.name + ":v1", s.get("$id"), d.name);
            assertFalse(Files.readString(ProtocolSchemas.PUBLISHED.resolve(d.name + "-v1.schema.json"))
                    .contains("\"additionalProperties\": false"), d.name + " must stay lenient");
        }
    }

    // ------------------------------------------------------------------ our current output

    @Test
    void depRecordsWrittenBySeismoRunAreCurrent() {
        String line = RunCommand.depRecord(1, new String[] {"org.springframework:spring-web:jar", "7.0.3", "compile"});
        assertEquals(List.of(), ProtocolSchemas.currentOutputErrors(Doc.OBSERVATION, line), line);
    }

    @Test
    void manifestWrittenBySeismoRunIsCurrent() throws Exception {
        Path side = Files.createDirectories(tmp.resolve("B"));
        FileUtil.writeLines(side.resolve("observations.jsonl"), currentFixtureLines());
        Observations obs = Observations.load(side);
        for (boolean capture : new boolean[] {true, false}) {
            RunCommand.Options o = new RunCommand.Options(tmp, "HEAD", capture ? "B" : "N", tmp, "mvn", "test",
                    List.of(), null, false, capture);
            Map<String, Object> man = RunCommand.manifest(o, "0123456789abcdef0123456789abcdef01234567",
                    Instant.parse("2026-12-04T10:00:00Z"), Instant.parse("2026-12-04T10:02:00Z"),
                    Duration.ofSeconds(100), List.of("D:\\tools\\apache-maven\\bin\\mvn.cmd", "-B", "test"), 0,
                    "Apache Maven 3.9.11\nJava version: 21.0.5, vendor: X, runtime: /opt/jdk", obs,
                    new TreeSet<>(List.of("postgres:16")));
            String json = Json.pretty(man);
            assertEquals(List.of(), ProtocolSchemas.currentOutputErrors(Doc.MANIFEST, json), json);
            // no local paths in artifacts: an absolute --mvn is recorded by file name only
            assertEquals(List.of("mvn.cmd", "-B", "test"), man.get("command"), json);
            assertFalse(json.contains("/opt/jdk"), json);
        }
    }

    @Test
    void aGradleManifestIsCurrentAndHasNoLocalPaths() throws Exception {
        // F8: runner java-gradle, gradle version line, maven null, the init script and wrapper by file name only
        Path side = Files.createDirectories(tmp.resolve("G"));
        FileUtil.writeLines(side.resolve("observations.jsonl"), currentFixtureLines());
        Observations obs = Observations.load(side);
        RunCommand.Options o = new RunCommand.Options(tmp, "HEAD", "B", tmp, "mvn", "test", List.of(), null, false,
                true);
        String version = "\n------------------------------------------------------------\nGradle 8.14.3\n"
                + "------------------------------------------------------------\n\nBuild time:   2025-07-04\n"
                + "Kotlin:        2.0.21\nLauncher JVM:  21.0.9 (Eclipse Adoptium 21.0.9+10-LTS)\n"
                + "Daemon JVM:    /usr/lib/jvm/temurin-21 (no JDK specified, using current Java home)\n";
        Map<String, Object> man = RunCommand.manifest(o, "0123456789abcdef0123456789abcdef01234567",
                Instant.parse("2026-12-06T10:00:00Z"), Instant.parse("2026-12-06T10:02:00Z"),
                Duration.ofSeconds(100), List.of("/home/runner/work/_temp/out/.work/B/gradlew", "--no-daemon", "-I",
                        "/home/runner/work/_temp/out/.work/seismo-init-B.gradle", "test", "--continue"), 0,
                version, obs, new TreeSet<>(), Build.GRADLE);
        String json = Json.pretty(man);
        assertEquals(List.of(), ProtocolSchemas.currentOutputErrors(Doc.MANIFEST, json), json);
        assertEquals("java-gradle", man.get("runner"));
        assertEquals("Gradle 8.14.3", man.get("gradle"));
        assertEquals(null, man.get("maven"));
        assertEquals("Java version: 21.0.9, vendor: Eclipse Adoptium", man.get("java")); // Maven's form (F8)
        assertEquals(List.of("gradlew", "--no-daemon", "-I", "seismo-init-B.gradle", "test", "--continue"),
                man.get("command"), json);
        assertFalse(json.contains("/home/runner") || json.contains("/usr/lib/jvm"), json);
    }

    @Test
    void currentObservationFixtureIsCurrent() throws Exception {
        for (String line : currentFixtureLines()) {
            assertEquals(List.of(), ProtocolSchemas.currentOutputErrors(Doc.OBSERVATION, line), line);
        }
    }

    /** A comparison producing every finding category, as {@code seismo compare} writes it. */
    @Test
    void findingsJsonWrittenBySeismoCompareIsCurrent() throws Exception {
        Path out = tmp.resolve("out");
        String ok = outcome("get()", "SUCCESSFUL", false);
        List<String> base = List.of(mappings(), ok, outcome("flaky()", "SUCCESSFUL", false),
                exchange("get()", "GET /a", 200, "application/json", "{\"n\":1}", Map.of()),
                exchange("get()", "GET /b", 200, "application/json", "{}", Map.of("Vary", "Origin")),
                exchange("get()", "GET /c", 200, "application/json", "{}", Map.of()),
                exchange("get()", "GET /d", 200, "application/json", "{}", Map.of()),
                exchange("get()", "GET /e", 200, "application/json", "{}", Map.of()));
        List<String> cand = List.of(mappings(), ok, outcome("flaky()", "FAILED", false),
                outcome("", "FAILED", true),
                exchange("get()", "GET /a", 200, "application/json", "{\"n\":\"1\"}", Map.of()),
                exchange("get()", "GET /b", 200, "application/json", "{}", Map.of()),
                exchange("get()", "GET /c", 500, "application/json", "{}", Map.of()),
                exchange("get()", "GET /d", 200, "text/plain", "{}", Map.of()),
                exchange("get()", "GET /f", 200, "application/json", "{}", Map.of()));
        for (String name : List.of("A", "A2")) {
            sideDir(out, name, base);
        }
        sideDir(out, "B", cand);
        Main.compare(out.resolve("A"), out.resolve("A2"), out.resolve("B"), out, "regression");
        String json = Files.readString(out.resolve("findings.json"), StandardCharsets.UTF_8);
        assertEquals(List.of(), ProtocolSchemas.currentOutputErrors(Doc.FINDINGS, json), json);

        TreeSet<String> categories = new TreeSet<>();
        for (Object f : (List<?>) Json.object(Json.parse(json)).get("findings")) {
            categories.add((String) Json.object(f).get("category"));
        }
        assertEquals(new TreeSet<>(List.of("body", "call", "content-type", "header", "status", "test",
                "test-class")), categories, json);
        // the input sides are written in the current capture format too
        for (String l : Files.readAllLines(out.resolve("B").resolve("observations.jsonl"))) {
            assertEquals(List.of(), ProtocolSchemas.currentOutputErrors(Doc.OBSERVATION, l), l);
        }
    }

    // ------------------------------------------------------------------ older artifacts

    @Test
    void legacyArtifactsPassTheLenientSchemaButNotTheStrictOne() throws Exception {
        for (String line : Files.readAllLines(FIXTURES.resolve("legacy/observations.jsonl"))) {
            assertEquals(List.of(), ProtocolSchemas.errors(ProtocolSchemas.lenient(Doc.OBSERVATION), line), line);
            assertFalse(ProtocolSchemas.errors(ProtocolSchemas.strict(Doc.OBSERVATION), line).isEmpty(), line);
        }
        for (Doc d : List.of(Doc.MANIFEST, Doc.FINDINGS)) {
            String json = Files.readString(FIXTURES.resolve("legacy/" + d.name + ".json"));
            assertEquals(List.of(), ProtocolSchemas.errors(ProtocolSchemas.lenient(d), json), d.name);
            assertFalse(ProtocolSchemas.errors(ProtocolSchemas.strict(d), json).isEmpty(), d.name);
        }
    }

    // ------------------------------------------------------------------ broken documents

    static Stream<String> broken() throws Exception {
        return names("broken");
    }

    @ParameterizedTest
    @MethodSource("broken")
    void brokenDocumentsFailTheLenientSchema(String name) throws Exception {
        String json = Files.readString(FIXTURES.resolve("broken/" + name + ".json"));
        List<String> errors = ProtocolSchemas.errors(ProtocolSchemas.lenient(doc(name)), json);
        String expect = Files.readAllLines(FIXTURES.resolve("broken/" + name + ".expect")).get(0).strip();
        assertFalse(errors.isEmpty(), name + " passed the lenient schema");
        assertTrue(errors.stream().anyMatch(e -> e.contains(expect)), name + ": " + errors);
    }

    static Stream<String> strictOnly() throws Exception {
        return names("strict-only");
    }

    /** An emitted field added, renamed or dropped without a schema update: fine for readers, caught for us. */
    @ParameterizedTest
    @MethodSource("strictOnly")
    void unannouncedEmitterChangesFailTheStrictSchemaOnly(String name) throws Exception {
        String json = Files.readString(FIXTURES.resolve("strict-only/" + name + ".json"));
        Doc d = doc(name);
        String expect = Files.readAllLines(FIXTURES.resolve("strict-only/" + name + ".expect")).get(0).strip();
        if (!name.equals("findings-renamed-field")) {
            assertEquals(List.of(), ProtocolSchemas.errors(ProtocolSchemas.lenient(d), json), name);
        }
        List<String> errors = ProtocolSchemas.errors(ProtocolSchemas.strict(d), json);
        assertTrue(errors.stream().anyMatch(e -> e.contains(expect)), name + ": " + errors);
    }

    // ------------------------------------------------------------------ helpers

    private static Stream<String> names(String dir) throws Exception {
        try (Stream<Path> s = Files.list(FIXTURES.resolve(dir))) {
            List<String> out = new ArrayList<>();
            s.map(p -> p.getFileName().toString()).filter(n -> n.endsWith(".json")).sorted()
                    .forEach(n -> out.add(n.substring(0, n.length() - ".json".length())));
            assertFalse(out.isEmpty(), dir);
            return out.stream();
        }
    }

    private static Doc doc(String name) {
        return name.startsWith("obs-") ? Doc.OBSERVATION : name.startsWith("manifest-") ? Doc.MANIFEST : Doc.FINDINGS;
    }

    private static List<String> currentFixtureLines() throws Exception {
        return Files.readAllLines(FIXTURES.resolve("current/observations.jsonl")).stream()
                .filter(l -> !l.isBlank()).toList();
    }

    private static void sideDir(Path out, String name, List<String> lines) throws Exception {
        Path dir = Files.createDirectories(out.resolve(name));
        List<String> numbered = new ArrayList<>();
        int seq = 0;
        for (String l : lines) {
            numbered.add(l.replace("\"seq\":0,", "\"seq\":" + ++seq + ","));
        }
        FileUtil.writeLines(dir.resolve("observations.jsonl"), numbered);
        Files.writeString(dir.resolve("manifest.json"), "{\"build\":\"ok\",\"label\":\"" + name + "\"}");
    }

    private static final String CLASS = "[engine:junit-jupiter]/[class:x.ApiTest]";
    private static final String SHA = "0".repeat(64);

    private static String testId(String method) {
        return method.isEmpty() ? CLASS : CLASS + "/[method:" + method + "]";
    }

    private static String mappings() {
        return "{\"schema\":\"seismo.observation/v1\",\"kind\":\"http.mappings\",\"seq\":0,\"testId\":null,\"key\":"
                + "\"http.mappings\",\"value\":{\"springVersion\":\"7.0.3\",\"bootVersion\":\"4.0.2\",\"endpoints\":"
                + "[\"GET /a\",\"GET /b\",\"GET /c\",\"GET /d\",\"GET /e\",\"GET /f\"],\"mappings\":[]}}";
    }

    private static String outcome(String method, String status, boolean container) {
        String id = testId(method);
        return "{\"schema\":\"seismo.observation/v1\",\"kind\":\"test.outcome\",\"seq\":0,\"testId\":" + Json.write(id)
                + ",\"key\":" + Json.write(id) + ",\"value\":{\"status\":\"" + status + "\",\"displayName\":\""
                + method + "\",\"legacyName\":\"" + method + "\",\"throwable\":"
                + ("SUCCESSFUL".equals(status) ? "null" : "\"java.lang.AssertionError: boom\"")
                + ",\"parallelConfigured\":false,\"container\":" + container + "}}";
    }

    private static String exchange(String method, String endpoint, int status, String contentType, String body,
            Map<String, String> headers) {
        String id = testId(method);
        StringBuilder h = new StringBuilder("{\"Content-Type\":[" + Json.write(contentType) + "]");
        headers.forEach((k, v) -> h.append(',').append(Json.write(k)).append(":[").append(Json.write(v)).append(']'));
        h.append('}');
        boolean json = contentType.contains("json");
        String path = endpoint.substring(endpoint.indexOf(' ') + 1);
        return "{\"schema\":\"seismo.observation/v1\",\"kind\":\"http.exchange\",\"seq\":0,\"testId\":"
                + Json.write(id) + ",\"key\":" + Json.write(id + " | " + endpoint + " | 0") + ",\"value\":{"
                + "\"method\":\"GET\",\"pathPattern\":" + Json.write(path) + ",\"endpoint\":" + Json.write(endpoint)
                + ",\"dispatch\":\"REQUEST\",\"uri\":" + Json.write(path) + ",\"query\":null,\"transport\":\"mock\","
                + "\"attribution\":\"thread\",\"capture\":\"filter\",\"parallelConfigured\":false,\"status\":" + status
                + ",\"exception\":null,\"requestHeaders\":{},\"requestBody\":{\"contentType\":null,\"size\":0,"
                + "\"sha256\":\"" + SHA + "\",\"json\":false},\"responseHeaders\":" + h + ",\"responseBody\":{"
                + "\"contentType\":" + Json.write(contentType) + ",\"size\":" + body.length() + ",\"sha256\":\""
                + SHA + "\",\"json\":" + json + (json ? ",\"text\":" + Json.write(body) : "") + "}}}";
    }
}
