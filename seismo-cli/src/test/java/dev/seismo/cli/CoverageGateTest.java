package dev.seismo.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** F1b: {@code --min-coverage}, the share of registered endpoints the tests called. */
class CoverageGateTest {

    @TempDir
    Path tmp;

    @Test
    void parsesWholePercentsAndRejectsTheRest() {
        assertNull(CoverageGate.parse(null));
        assertNull(CoverageGate.parse(""));
        assertEquals(80, CoverageGate.parse("80"));
        assertEquals(0, CoverageGate.parse("0"));
        assertEquals(100, CoverageGate.parse("100"));
        for (String bad : List.of("101", "-1", "80%", "79.5", "abc")) {
            assertThrows(Args.UsageException.class, () -> CoverageGate.parse(bad), bad);
        }
    }

    @Test
    void theGateComparesExactlyNotTheRoundedPercent() {
        // 7996 of 10000 = 79.96%: shown as 79.9%, and below 80
        CoverageGate g = new CoverageGate(10000, 7996, 80);
        assertEquals("79.9", g.percent().toPlainString());
        assertFalse(g.passed());
        assertTrue(new CoverageGate(10, 8, 80).passed());
        assertEquals("80%", new CoverageGate(10, 8, 80).percentText());
        assertFalse(new CoverageGate(10, 7, 80).passed());
        assertNull(new CoverageGate(10, 7, null).passed());
        assertNull(new CoverageGate(10, 7, null).failure());
        assertTrue(new CoverageGate(0, 0, 0).passed());
        assertFalse(new CoverageGate(0, 0, 1).passed());
        assertTrue(new CoverageGate(3, 3, 100).passed());
        assertEquals("Coverage 70% (7 of 10 endpoints called) is below the required 80% (--min-coverage). Blocking.",
                new CoverageGate(10, 7, 80).failure());
    }

    // ------------------------------------------------------------------ end to end through seismo compare

    private static final String TEST = "[engine:junit-jupiter]/[class:x.ApiTest]/[method:get()]";

    private static String exchange(int seq, String endpoint) {
        return "{\"schema\":\"seismo.observation/v1\",\"kind\":\"http.exchange\",\"seq\":" + seq + ",\"testId\":\""
                + TEST + "\",\"key\":" + Json.write(TEST + " | " + endpoint + " | 0") + ",\"value\":{\"endpoint\":"
                + Json.write(endpoint) + ",\"dispatch\":\"REQUEST\",\"status\":200,\"responseHeaders\":{},"
                + "\"responseBody\":{\"contentType\":\"application/json\",\"sha256\":\"ab\",\"json\":true,"
                + "\"text\":\"{}\"}}}";
    }

    private static final List<String> SIDE = List.of(
            "{\"schema\":\"seismo.observation/v1\",\"kind\":\"http.mappings\",\"seq\":0,\"testId\":null,\"key\":"
                    + "\"http.mappings\",\"value\":{\"bootVersion\":\"4.1.1\",\"endpoints\":"
                    + "[\"GET /a\",\"GET /b\",\"GET /c\"],\"mappings\":[]}}",
            "{\"schema\":\"seismo.observation/v1\",\"kind\":\"test.outcome\",\"seq\":1,\"testId\":\"" + TEST
                    + "\",\"key\":\"" + TEST + "\",\"value\":{\"status\":\"SUCCESSFUL\"}}",
            exchange(2, "GET /a"), exchange(3, "GET /b"));

    private int compare(Path out, Integer min) throws Exception {
        for (String s : List.of("A", "A2", "B")) {
            Path dir = Files.createDirectories(out.resolve(s));
            FileUtil.writeLines(dir.resolve("observations.jsonl"), SIDE);
            Files.writeString(dir.resolve("manifest.json"), "{\"build\":\"ok\",\"label\":\"" + s + "\"}");
        }
        return Main.compare(out.resolve("A"), out.resolve("A2"), out.resolve("B"), out, "regression",
                Policy.none(), min);
    }

    private static Map<String, Object> coverage(Path out) throws Exception {
        return Json.object(Json.object(Json.parse(Files.readString(out.resolve("findings.json")))).get("coverage"));
    }

    @Test
    void reachedGatePassesAndIsRecorded() throws Exception {
        Path out = tmp.resolve("ok");
        assertEquals(0, compare(out, 60)); // 2 of 3 = 66.6%
        Map<String, Object> c = coverage(out);
        assertEquals("66.6", c.get("percent").toString());
        assertEquals("60", c.get("minimum").toString());
        assertEquals(Boolean.TRUE, c.get("passed"));
        assertTrue(Files.readString(out.resolve("report.html")).contains("required 60%: reached"));
    }

    @Test
    void coverageBelowTheGateBlocksEvenWithoutFindings() throws Exception {
        Path out = tmp.resolve("low");
        assertEquals(1, compare(out, 70));
        Map<String, Object> root = Json.object(Json.parse(Files.readString(out.resolve("findings.json"))));
        assertEquals(Boolean.FALSE, Json.object(root.get("coverage")).get("passed"));
        assertTrue(root.get("verdict").toString().endsWith(
                "Coverage 66.6% (2 of 3 endpoints called) is below the required 70% (--min-coverage). Blocking."),
                root.get("verdict").toString());
    }

    @Test
    void withoutAGateNothingChanges() throws Exception {
        Path out = tmp.resolve("none");
        assertEquals(0, compare(out, null));
        Map<String, Object> c = coverage(out);
        assertNull(c.get("minimum"));
        assertNull(c.get("passed"));
        assertEquals("66.6", c.get("percent").toString());
    }
}
