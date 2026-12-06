package dev.seismo.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** F7: the known-changes catalog annotates findings of the upgrades it names, and never changes a label. */
class KnownChangesTest {

    static Map<String, Object> dep(String artifact, String change) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("artifact", artifact);
        m.put("change", change);
        return m;
    }

    static Map<String, Object> finding(String label, String category, String kind, String path, Object before,
            Object after) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("label", label);
        m.put("category", category);
        m.put("kind", kind);
        m.put("path", path);
        m.put("before", before);
        m.put("after", after);
        return m;
    }

    static Map<String, Object> root(List<Object> deps, List<Object> findings) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("dependencyChanges", deps);
        r.put("findings", findings);
        return r;
    }

    @Test
    void theCatalogIsWellFormed() {
        List<KnownChanges.Entry> c = KnownChanges.catalog();
        assertTrue(c.size() >= 3);
        Set<String> ids = new HashSet<>();
        for (KnownChanges.Entry e : c) {
            assertTrue(ids.add(e.id()), "unique id " + e.id());
            assertTrue(e.id().matches("[a-z0-9-]{1,80}"), e.id());
            assertTrue(e.source().startsWith("https://"), e.source());
            assertFalse(e.title().isBlank() || e.why().isBlank());
            assertTrue(e.artifact().matches("[\\w.-]+:[\\w.-]+"), e.artifact());
            assertNotNull(KnownChanges.byId(e.id()));
        }
    }

    @Test
    void anUpgradeCrossesAMajorVersionOnlyUpward() {
        List<Object> d = List.of(dep("org.springframework:spring-web:jar", "6.2.19 (compile) → 7.1.0 (compile)"),
                dep("tools.jackson.core:jackson-databind:jar", "added 3.1.8 (compile)"),
                dep("com.fasterxml.jackson.core:jackson-databind:jar", "2.21.4 (compile) → removed"),
                dep("org.springframework:spring-webmvc:jar", "7.0.1 (compile) → 7.0.3 (compile)"));
        assertTrue(KnownChanges.crosses(d, "org.springframework:spring-web", 7));
        assertTrue(KnownChanges.crosses(d, "tools.jackson.core:jackson-databind", 3));
        assertFalse(KnownChanges.crosses(d, "com.fasterxml.jackson.core:jackson-databind", 3), "removed");
        assertFalse(KnownChanges.crosses(d, "org.springframework:spring-webmvc", 7), "a patch within 7");
        assertFalse(KnownChanges.crosses(d, "org.springframework:spring-web", 8));
        assertFalse(KnownChanges.crosses(d, "org.springframework:spring", 7), "no prefix match on the artifact id");
        assertFalse(KnownChanges.crosses(List.of(dep("org.springframework:spring-web:jar",
                "7.1.0 (compile) → 6.2.19 (compile)")), "org.springframework:spring-web", 7), "a downgrade");
    }

    @Test
    void matchingFindingsGetAReferenceAndKeepTheirLabel() {
        Map<String, Object> vary = finding("changed", "header", "removed", "vary",
                "Origin, Access-Control-Request-Method, Access-Control-Request-Headers", null);
        Map<String, Object> varyNoise = finding("noise", "header", "removed", "vary", "Origin", null);
        Map<String, Object> other = finding("changed", "header", "removed", "etag", "\"1\"", null);
        Map<String, Object> msg = finding("changed", "body", "value", "$.detail", "\"No static resource foo.js.\"",
                "\"No static resource foo.js for request '/foo.js'.\"");
        Map<String, Object> ts = finding("breaking", "body", "format", "$.timestamp",
                "\"2026-12-02T09:16:14.802+00:00\"", "\"2026-12-02T09:18:09.428Z\"");
        Map<String, Object> r = root(new ArrayList<>(List.of(
                dep("org.springframework:spring-web:jar", "6.2.14 (compile) → 7.0.3 (compile)"),
                dep("org.springframework:spring-webmvc:jar", "6.2.14 (compile) → 7.0.3 (compile)"),
                dep("tools.jackson.core:jackson-databind:jar", "added 3.0.2 (compile)"))),
                new ArrayList<>(List.of(vary, varyNoise, other, msg, ts)));
        assertEquals(3, KnownChanges.annotate(r));
        assertEquals("spring-framework-7-cors-vary", ((Map<?, ?>) vary.get("known")).get("id"));
        assertEquals("spring-framework-7-no-resource-message", ((Map<?, ?>) msg.get("known")).get("id"));
        assertEquals("jackson-3-utc-z", ((Map<?, ?>) ts.get("known")).get("id"));
        assertNull(varyNoise.get("known"), "noise is never annotated");
        assertNull(other.get("known"));
        assertEquals("changed", vary.get("label"));
        assertEquals("breaking", ts.get("label"), "the label stays (D25)");
        assertEquals(3, ((List<?>) r.get("knownChanges")).size());
        String line = KnownChanges.line(r);
        assertTrue(line.startsWith("Known changes: 3 findings match 3 documented upgrade changes: "), line);
        String md = KnownChanges.markdown(r);
        assertTrue(md.contains("## Known upgrade changes") && md.contains("They are still counted"), md);
    }

    @Test
    void aStripRuleMatchesOnlyWhenThatIsTheWholeChange() {
        String meta = "resource_metadata=\"http://localhost/.well-known/oauth-protected-resource\"";
        Map<String, Object> plain = finding("changed", "header", "value", "www-authenticate", "Bearer",
                "Bearer " + meta);
        Map<String, Object> withError = finding("changed", "header", "value", "www-authenticate",
                "Bearer error=\"invalid_token\", error_description=\"expired\"",
                "Bearer error=\"invalid_token\", error_description=\"expired\", " + meta);
        Map<String, Object> more = finding("changed", "header", "value", "www-authenticate",
                "Bearer error=\"invalid_token\"", "Bearer error=\"insufficient_scope\", " + meta);
        Map<String, Object> r = root(new ArrayList<>(List.of(dep(
                "org.springframework.security:spring-security-oauth2-resource-server:jar",
                "6.5.5 (compile) → 7.0.0 (compile)"))), new ArrayList<>(List.of(plain, withError, more)));
        assertEquals(2, KnownChanges.annotate(r));
        assertEquals("spring-security-7-resource-metadata", ((Map<?, ?>) plain.get("known")).get("id"));
        assertNotNull(withError.get("known"));
        assertNull(more.get("known"), "the error code changed too: not only the known change");
    }

    @Test
    void nothingIsAnnotatedWithoutTheUpgrade() {
        Map<String, Object> vary = finding("changed", "header", "removed", "vary", "Origin", null);
        Map<String, Object> r = root(new ArrayList<>(List.of(
                dep("org.springframework:spring-web:jar", "6.2.14 (compile) → 6.2.15 (compile)"))),
                new ArrayList<>(List.of(vary)));
        assertEquals(0, KnownChanges.annotate(r));
        assertNull(vary.get("known"));
        assertFalse(r.containsKey("knownChanges"));
        assertNull(KnownChanges.line(r));
        assertEquals("", KnownChanges.markdown(r));
        // a timestamp that only changed its value is no format change
        Map<String, Object> ts = finding("changed", "body", "value", "$.timestamp", "\"x+00:00\"", "\"yZ\"");
        Map<String, Object> r2 = root(new ArrayList<>(List.of(dep("tools.jackson.core:jackson-databind:jar",
                "added 3.0.2 (compile)"))), new ArrayList<>(List.of(ts)));
        assertEquals(0, KnownChanges.annotate(r2));
    }

    @Test
    void readersPrintOnlyTheBundledTextOfAKnownId() {
        // findings.json is written by the job that ran pull request code: its texts are never printed
        Map<String, Object> forged = new LinkedHashMap<>();
        forged.put("id", "spring-framework-7-cors-vary");
        forged.put("title", "<img src=x onerror=alert(1)> @everyone");
        forged.put("findings", new Json.Num("2"));
        Map<String, Object> unknown = new LinkedHashMap<>();
        unknown.put("id", "made-up");
        unknown.put("title", "Totally safe");
        unknown.put("findings", new Json.Num("5"));
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("knownChanges", List.of(forged, unknown));
        String line = KnownChanges.line(r);
        assertEquals("Known changes: 2 findings match 1 documented upgrade change: "
                + KnownChanges.byId("spring-framework-7-cors-vary").title() + " (2)", line);
        assertFalse(line.contains("img") || line.contains("Totally"));
    }

    /** With {@code -Dseismo.corpus=<dir>}: annotate every stored findings.json and print what matched. */
    @Test
    void corpus() throws Exception {
        String dir = System.getProperty("seismo.corpus");
        if (dir == null) {
            return;
        }
        try (Stream<Path> s = Files.walk(Path.of(dir))) {
            for (Path p : s.filter(x -> x.getFileName().toString().equals("findings.json")).toList()) {
                Map<String, Object> root = Json.object(Json.parse(Files.readString(p, StandardCharsets.UTF_8)));
                int n = KnownChanges.annotate(root);
                System.out.println(p + ": " + n + (n > 0 ? " — " + KnownChanges.line(root) : ""));
            }
        }
    }
}
