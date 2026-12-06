package dev.seismo.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * F1c (D40): every conclusion of the "Seismo verdict" check run, with the gate on and off, and the cases where job 1
 * left no usable report (failed, timed out, cancelled, invalid or mismatched artifact).
 */
class CheckCommandTest {

    @TempDir
    Path tmp;

    private static final String SHA = "0123456789abcdef0123456789abcdef01234567";
    private static final String TEST = "[engine:junit-jupiter]/[class:x.ApiTest]/[method:get()]";

    private static String exchange(int seq, String endpoint, String body) {
        return "{\"schema\":\"seismo.observation/v1\",\"kind\":\"http.exchange\",\"seq\":" + seq + ",\"testId\":\""
                + TEST + "\",\"key\":" + Json.write(TEST + " | " + endpoint + " | 0") + ",\"value\":{\"endpoint\":"
                + Json.write(endpoint) + ",\"dispatch\":\"REQUEST\",\"status\":200,\"responseHeaders\":{},"
                + "\"responseBody\":{\"contentType\":\"application/json\",\"sha256\":\""
                + Integer.toHexString(body.hashCode()) + "\",\"json\":true,\"text\":" + Json.write(body) + "}}}";
    }

    private static List<String> side(String outcome, String body, boolean exchanges) {
        List<String> l = new ArrayList<>(List.of(
                "{\"schema\":\"seismo.observation/v1\",\"kind\":\"http.mappings\",\"seq\":0,\"testId\":null,\"key\":"
                        + "\"http.mappings\",\"value\":{\"bootVersion\":\"4.1.1\",\"endpoints\":"
                        + "[\"GET /a\",\"GET /b\",\"GET /c\"],\"mappings\":[]}}",
                "{\"schema\":\"seismo.observation/v1\",\"kind\":\"test.outcome\",\"seq\":1,\"testId\":\"" + TEST
                        + "\",\"key\":\"" + TEST + "\",\"value\":{\"status\":\"" + outcome + "\"}}"));
        if (exchanges) {
            l.add(exchange(2, "GET /a", body));
            l.add(exchange(3, "GET /b", "{}"));
        }
        return l;
    }

    /** Runs seismo compare on A = A′ and the given B, writes pr.json; returns the artifact folder. */
    private Path artifact(String name, List<String> b, String failOn, Integer minCoverage) throws Exception {
        Path out = tmp.resolve(name);
        List<String> a = side("SUCCESSFUL", "{\"v\":1}", true);
        for (String s : List.of("A", "A2", "B")) {
            Path dir = Files.createDirectories(out.resolve(s));
            FileUtil.writeLines(dir.resolve("observations.jsonl"), s.equals("B") ? b : a);
            Files.writeString(dir.resolve("manifest.json"), "{\"build\":\"ok\",\"label\":\"" + s
                    + "\",\"durationSeconds\":" + (s.equals("B") ? 200 : 100) + "}");
        }
        Main.compare(out.resolve("A"), out.resolve("A2"), out.resolve("B"), out, failOn, Policy.none(), minCoverage);
        Files.writeString(out.resolve("pr.json"), "{\"number\":7,\"headSha\":\"" + SHA + "\"}");
        return out;
    }

    private static CheckCommand.Verdict check(Path out, boolean gate) {
        return CheckCommand.verdict(out, gate, "success", SHA, "https://github.com/o/r/actions/runs/1");
    }

    private Path unchanged() throws Exception {
        return artifact("same", side("SUCCESSFUL", "{\"v\":1}", true), "regression", null);
    }

    private Path changedNotBlocking() throws Exception {
        return artifact("changed", side("SUCCESSFUL", "{\"v\":2}", true), "none", null);
    }

    private Path regression() throws Exception {
        return artifact("regression", side("FAILED", "{\"v\":1}", true), "regression", null);
    }

    private Path inconclusive() throws Exception {
        return artifact("inconclusive", side("SUCCESSFUL", "{\"v\":1}", false), "regression", null);
    }

    private Path lowCoverage() throws Exception {
        return artifact("low", side("SUCCESSFUL", "{\"v\":1}", true), "regression", 80);
    }

    // ------------------------------------------------------------------ gate on

    @Test
    void gateOnNothingCountedIsSuccessWithTheCoverageAndCostLines() throws Exception {
        CheckCommand.Verdict v = check(unchanged(), true);
        assertEquals("success", v.conclusion());
        assertEquals("No response changes in 2 of 3 endpoints called (1 test)", v.title());
        assertTrue(v.summary().contains("- Coverage: 2 of 3 registered endpoints called (66.6%)."), v.summary());
        assertTrue(v.summary().contains("- Tests: 1 of 1 passed on the base, 1 of 1 on this pull request."));
        assertTrue(v.summary().contains("- CI time: Seismo's test runs took about 7 min (A 2 min, A′ 2 min, B 3 min)."),
                v.summary());
        assertFalse(v.summary().toLowerCase().contains("safe to merge"));
    }

    @Test
    void gateOnFindingsThatDidNotBlockAreFailure() throws Exception {
        CheckCommand.Verdict v = check(changedNotBlocking(), true);
        assertEquals("failure", v.conclusion());
        assertTrue(v.summary().contains("With the gate on, any counted finding fails this check."), v.summary());
        assertTrue(v.summary().contains("| Label | Where |"), "the comment's table is in the summary");
    }

    @Test
    void gateOnRegressionIsFailure() throws Exception {
        assertEquals("failure", check(regression(), true).conclusion());
    }

    @Test
    void gateOnInconclusiveIsFailure() throws Exception {
        CheckCommand.Verdict v = check(inconclusive(), true);
        assertEquals("failure", v.conclusion());
        assertTrue(v.summary().contains("The comparison was inconclusive"), v.summary());
    }

    @Test
    void gateOnCoverageBelowMinimumIsFailure() throws Exception {
        CheckCommand.Verdict v = check(lowCoverage(), true);
        assertEquals("failure", v.conclusion());
        assertTrue(v.summary().contains("required 80%: **not reached**"), v.summary());
    }

    // ------------------------------------------------------------------ gate off (information only)

    @Test
    void gateOffKeepsNeutralForInformationOnlyOutcomes() throws Exception {
        assertEquals("success", check(unchanged(), false).conclusion());
        assertEquals("neutral", check(changedNotBlocking(), false).conclusion());
        assertEquals("neutral", check(inconclusive(), false).conclusion());
        assertEquals("failure", check(regression(), false).conclusion());
        assertEquals("failure", check(lowCoverage(), false).conclusion());
    }

    // ------------------------------------------------------------------ job 1 left no usable report

    @Test
    void noReportIsFailureWithTheReasonFromTheRunConclusion() throws Exception {
        Path empty = Files.createDirectories(tmp.resolve("empty"));
        for (boolean gate : List.of(true, false)) {
            assertEquals("failure", CheckCommand.verdict(empty, gate, "failure", SHA, null).conclusion());
        }
        assertTrue(CheckCommand.verdict(empty, true, "timed_out", SHA, null).summary().contains("timed out"));
        assertTrue(CheckCommand.verdict(empty, true, "cancelled", SHA, null).summary().contains("cancelled"));
        assertTrue(CheckCommand.verdict(empty, true, "failure", SHA, null).summary().contains("failed before"));
        assertTrue(CheckCommand.verdict(empty, false, "", SHA, null).summary().contains("failed before"));
        assertEquals("Seismo did not finish", CheckCommand.verdict(empty, true, "failure", SHA, null).title());
    }

    @Test
    void anInvalidOrForeignReportIsFailure() throws Exception {
        Path bad = Files.createDirectories(tmp.resolve("bad"));
        Files.writeString(bad.resolve("findings.json"), "{not json");
        assertEquals("failure", check(bad, false).conclusion());
        Files.writeString(bad.resolve("findings.json"), "{\"schema\":\"other/v1\"}");
        assertEquals("failure", check(bad, false).conclusion());
        Path ok = unchanged();
        CheckCommand.Verdict other = CheckCommand.verdict(ok, true, "success",
                "fedcba9876543210fedcba9876543210fedcba98", null);
        assertEquals("failure", other.conclusion());
        assertEquals("Seismo's report is for another commit", other.title());
        Files.delete(ok.resolve("pr.json"));
        assertEquals("failure", check(ok, true).conclusion(), "no pr.json: the commit cannot be confirmed");
    }

    @Test
    void theCommandAlwaysWritesItsFileAndValidatesItsOptions() throws Exception {
        Path empty = Files.createDirectories(tmp.resolve("e2"));
        Path file = tmp.resolve("check/check.json");
        assertEquals(0, CheckCommand.run(new Args(new String[] {"--out", empty.toString(), "--file", file.toString(),
                "--run-conclusion", "timed_out", "--head-sha", SHA}, 0)));
        Map<String, Object> m = Json.object(Json.parse(Files.readString(file)));
        assertEquals("failure", m.get("conclusion"));
        assertThrows(Args.UsageException.class, () -> CheckCommand.run(new Args(new String[] {"--out", "x", "--file",
                file.toString(), "--gate", "maybe"}, 0)));
        assertThrows(Args.UsageException.class, () -> CheckCommand.run(new Args(new String[] {"--out", "x", "--file",
                file.toString(), "--head-sha", "abc"}, 0)));
    }

    @Test
    void untrustedTextLosesMentionsLinksAndHtml() {
        String t = CheckCommand.safe("hi @team <b>see</b> [x](https://evil) !", 200);
        for (String bad : List.of("@", "<", ">", "](", "://", "!")) {
            assertFalse(t.contains(bad), bad + " in " + t);
        }
        assertFalse(CheckCommand.safe("@all", 50).contains("@"));
        assertEquals("Spring Boot 4.1.1 → 4.2.0: header `vary` removed on 45 endpoints",
                CheckCommand.safe("Spring Boot 4.1.1 → 4.2.0: header `vary` removed on 45 endpoints", 200));
        assertEquals(10, CheckCommand.safe("x".repeat(50), 10).length());
    }
}
