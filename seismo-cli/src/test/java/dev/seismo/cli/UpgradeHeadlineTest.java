package dev.seismo.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** F1a: upgrades named from the resolved dependencies, direct vs transitive, and the headline. */
class UpgradeHeadlineTest {

    @TempDir
    Path tmp;

    private static final String TEST = "[engine:junit-jupiter]/[class:x.ApiTest]/[method:get()]";

    private static String exchange(int seq, String endpoint, String path, boolean error, String body) {
        String key = TEST + " | " + endpoint + " | " + (error ? "error" : "0");
        return "{\"schema\":\"seismo.observation/v1\",\"kind\":\"http.exchange\",\"seq\":" + seq + ",\"testId\":\""
                + TEST + "\",\"key\":" + Json.write(key) + ",\"value\":{\"endpoint\":"
                + Json.write(endpoint) + ",\"dispatch\":\"" + (error ? "ERROR" : "REQUEST") + "\",\"status\":404,"
                + "\"responseHeaders\":{\"Content-Type\":[\"application/problem+json\"]},\"responseBody\":"
                + "{\"contentType\":\"application/problem+json\",\"sha256\":\"" + Integer.toHexString(body.hashCode())
                + "\",\"json\":true,\"text\":" + Json.write(body) + "}}}";
    }

    private static String outcome(int seq) {
        return "{\"schema\":\"seismo.observation/v1\",\"kind\":\"test.outcome\",\"seq\":" + seq + ",\"testId\":\""
                + TEST + "\",\"key\":\"" + TEST + "\",\"value\":{\"status\":\"SUCCESSFUL\"}}";
    }

    private static String mappings(String boot) {
        return "{\"schema\":\"seismo.observation/v1\",\"kind\":\"http.mappings\",\"seq\":0,\"testId\":null,\"key\":"
                + "\"http.mappings\",\"value\":{\"bootVersion\":\"" + boot + "\",\"endpoints\":"
                + "[\"GET /api/a\",\"GET /api/b\",\"GET /api/c\"],\"mappings\":[]}}";
    }

    private static String dep(int seq, String artifact, String version, Boolean direct) {
        return RunCommand.depRecord(seq, new String[] {artifact, version, "compile"}, direct);
    }

    private Path side(Path out, String name, List<String> lines) throws Exception {
        Path dir = Files.createDirectories(out.resolve(name));
        FileUtil.writeLines(dir.resolve("observations.jsonl"), lines);
        Files.writeString(dir.resolve("manifest.json"), "{\"build\":\"ok\",\"label\":\"" + name + "\"}");
        return dir;
    }

    private static List<String> lines(String boot, String web, String lib, Boolean known, String... bodies) {
        List<String> l = new ArrayList<>(List.of(mappings(boot), outcome(1)));
        l.add(exchange(2, "GET /api/a", "/api/a", false, bodies[0]));
        l.add(exchange(3, "GET /api/b", "/api/b", false, bodies[1]));
        l.add(dep(1, "org.springframework.boot:spring-boot-starter-web:jar", boot, known == null ? null : true));
        l.add(dep(2, "org.springframework:spring-web:jar", web, known == null ? null : false));
        l.add(dep(3, "com.example:client:jar", lib, known == null ? null : true));
        return l;
    }

    private static final String A_A = "{\"status\":404,\"instance\":\"/api/a\"}";
    private static final String A_B = "{\"status\":404,\"instance\":\"/api/b\"}";

    private Map<String, Object> compare(List<String> a, List<String> b) throws Exception {
        Path out = tmp.resolve("out");
        side(out, "A", a);
        side(out, "A2", a);
        side(out, "B", b);
        Main.compare(out.resolve("A"), out.resolve("A2"), out.resolve("B"), out, "none");
        return Json.object(Json.parse(Files.readString(out.resolve("findings.json"))));
    }

    @SuppressWarnings("unchecked")
    private static List<Object> list(Object o) {
        return (List<Object>) o;
    }

    @Test
    void anUpgradeThatDropsAFieldIsNamedWithTheUpgradeAndTheField() throws Exception {
        Map<String, Object> root = compare(
                lines("4.1.1", "7.0.1", "1.0", true, A_A, A_B),
                lines("4.2.0", "7.0.2", "1.1", true, "{\"status\":404}", "{\"status\":404}"));
        assertEquals("Spring Boot 4.1.1 → 4.2.0 and 1 more upgrade: error responses on 2 endpoints no longer "
                + "contain `instance`", root.get("headline"));
        Map<String, Object> sum = Json.object(root.get("dependencySummary"));
        assertEquals("3", sum.get("changed").toString());
        assertEquals("2", sum.get("direct").toString());
        assertEquals("1", sum.get("transitive").toString());
        List<Object> ups = list(root.get("upgrades"));
        assertEquals(2, ups.size());
        assertEquals("Spring Boot", Json.object(ups.get(0)).get("name"));
        assertEquals("com.example:client", Json.object(ups.get(1)).get("name"));
        String md = Files.readString(tmp.resolve("out/report.md"));
        assertTrue(md.startsWith("# Seismo report\n\n## Spring Boot 4.1.1 → 4.2.0 and 1 more upgrade: "), md);
        assertTrue(md.contains("3 dependencies changed (1 transitive)."), md);
        assertTrue(md.contains("`org.springframework:spring-web:jar`: 7.0.1 (compile) → 7.0.2 (compile) (transitive)"),
                md);
        String html = Files.readString(tmp.resolve("out/report.html"));
        assertTrue(html.contains("<p class=\"headline\">Spring Boot 4.1.1 → 4.2.0"), html);
        assertTrue(html.contains("(1 transitive)"));
    }

    @Test
    void nothingChangedGivesTheCoverageAndNoUpgradeWithoutDependencyChanges() throws Exception {
        Map<String, Object> root = compare(
                lines("4.1.1", "7.0.1", "1.0", true, A_A, A_B),
                lines("4.1.1", "7.0.1", "1.0", true, A_A, A_B));
        assertEquals("No response changes in 2 of 3 endpoints called (1 test)", root.get("headline"));
        assertTrue(list(root.get("upgrades")).isEmpty());
        assertEquals("0", Json.object(root.get("dependencySummary")).get("changed").toString());
    }

    @Test
    void anUpgradeWithNoObservedChangeSaysSoWithTheCoverage() throws Exception {
        Map<String, Object> root = compare(
                lines("4.1.1", "7.0.1", "1.0", true, A_A, A_B),
                lines("4.1.2", "7.0.2", "1.0", true, A_A, A_B));
        assertEquals("Spring Boot 4.1.1 → 4.1.2: no response changes in 2 of 3 endpoints called (1 test)",
                root.get("headline"));
    }

    @Test
    void olderRecordsWithoutDirectLeaveTheSplitUnknownAndNameOnlySpringBoot() throws Exception {
        Map<String, Object> root = compare(
                lines("4.1.1", "7.0.1", "1.0", null, A_A, A_B),
                lines("4.2.0", "7.0.2", "1.1", null, A_A, A_B));
        Map<String, Object> sum = Json.object(root.get("dependencySummary"));
        assertEquals("3", sum.get("changed").toString());
        assertNull(sum.get("transitive"));
        assertEquals(1, list(root.get("upgrades")).size());
        for (Object d : list(root.get("dependencyChanges"))) {
            assertNull(Json.object(d).get("direct"));
        }
        assertTrue(Files.readString(tmp.resolve("out/report.md")).contains("3 dependencies changed."));
    }

    @Test
    void directChangesOfOneGroupBetweenTheSameVersionsAreOneUpgrade() {
        List<Upgrades.Change> cs = List.of(
                new Upgrades.Change("com.fasterxml.jackson.core:jackson-databind:jar", "2.19.0 (compile)",
                        "2.19.1 (compile)", true),
                new Upgrades.Change("com.fasterxml.jackson.core:jackson-core:jar", "2.19.0 (compile)",
                        "2.19.1 (compile)", true),
                new Upgrades.Change("org.acme:a:jar", "1 (compile)", "2 (compile)", true),
                new Upgrades.Change("org.acme:b:jar", "1 (compile)", "3 (compile)", true),
                new Upgrades.Change("org.acme:c:jar", "1 (compile)", "1 (test)", true),
                new Upgrades.Change("org.other:t:jar", "1 (compile)", "2 (compile)", false));
        List<Upgrades.Upgrade> ups = Upgrades.upgrades(cs, null, null);
        assertEquals(List.of("Jackson 2.19.0 → 2.19.1", "org.acme:a 1 → 2", "org.acme:b 1 → 3"),
                ups.stream().map(Upgrades.Upgrade::text).toList());
        assertEquals(2, ups.get(0).artifacts());
    }

    @Test
    void fieldNamesComeFromTheLastPathSegment() {
        assertEquals("instance", Headline.field("$.instance"));
        assertEquals("field", Headline.field("$.errors[3].field"));
        assertEquals("a b", Headline.field("$['a b']"));
        assertEquals("items", Headline.field("$.items[0]"));
        assertNull(Headline.field("$"));
    }
}
