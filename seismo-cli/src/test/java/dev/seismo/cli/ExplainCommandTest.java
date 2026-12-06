package dev.seismo.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** F6: {@code seismo explain} (rules, not AI) and {@code diff --quick} (lower confidence, marked). */
class ExplainCommandTest {

    @TempDir
    Path tmp;

    static Map<String, Object> timestampFinding() {
        Map<String, Object> f = new LinkedHashMap<>();
        f.put("id", "f-0123456789abcdef");
        f.put("label", "breaking");
        f.put("category", "body");
        f.put("endpoint", "GET /owners/{ownerId}");
        f.put("testId", "[engine:junit-jupiter]/[class:demo.OwnerTest]/[method:missing()]");
        f.put("key", "k | GET /owners/{ownerId} | 0");
        f.put("path", "$.timestamp");
        f.put("kind", "format");
        f.put("before", "\"2026-12-02T09:16:14.802+00:00\"");
        f.put("after", "\"2026-12-02T09:18:09.428Z\"");
        return f;
    }

    static Map<String, Object> root(boolean repeat, List<Object> deps, Map<String, Object> f) {
        Map<String, Object> r = new LinkedHashMap<>();
        Map<String, Object> noise = new LinkedHashMap<>();
        noise.put("repeatRun", repeat);
        r.put("noise", noise);
        r.put("dependencyChanges", deps);
        Map<String, Object> sum = new LinkedHashMap<>();
        sum.put("changed", new Json.Num(Integer.toString(deps.size())));
        r.put("dependencySummary", sum);
        r.put("findings", new ArrayList<>(List.of(f)));
        return r;
    }

    @Test
    void everyKindTheCommentKnowsHasItsOwnRule() {
        for (String ck : List.of("test changed", "test-class failed", "status changed", "body removed", "body added",
                "body type", "body replaced", "body format", "body value", "body changed", "header added",
                "header removed", "header value", "content-type changed", "call added", "call removed")) {
            String[] p = ck.split(" ");
            ExplainCommand.Rule r = ExplainCommand.rule("changed", p[0], p[1]);
            assertFalse(r.what().startsWith("A difference Seismo records"), ck);
            assertFalse(r.matters().isBlank() || r.fix().isBlank(), ck);
        }
        assertTrue(ExplainCommand.rule("inconclusive", "body", "value").what().contains("could not judge"));
    }

    @Test
    void aKnownUpgradeChangeIsTheCauseAndTheThreeWaysOutAreGiven() {
        Map<String, Object> f = timestampFinding();
        Map<String, Object> r = root(true, new ArrayList<>(List.of(KnownChangesTest.dep(
                "tools.jackson.core:jackson-databind:jar", "added 3.0.2 (compile)"))), f);
        KnownChanges.annotate(r);
        String text = ExplainCommand.explain(r, f);
        assertTrue(text.startsWith("f-0123456789abcdef: potentially breaking (body format) on GET /owners/{ownerId}"),
                text);
        assertTrue(text.contains("Known upgrade change: " + KnownChanges.byId("jackson-3-utc-z").title()), text);
        assertTrue(text.contains("The base ran twice (A and A′) and agreed"), text);
        assertTrue(text.contains("1. Fix it:") && text.contains("2. Lock the base behavior in")
                && text.contains("3. Accept it"), text);
        assertTrue(text.contains("seismo show --out <dir> --id f-0123456789abcdef"), text);
    }

    @Test
    void withoutAnyDependencyChangeTheCauseIsThePullRequestsCode() {
        Map<String, Object> f = timestampFinding();
        String text = ExplainCommand.explain(root(false, new ArrayList<>(), f), f);
        assertTrue(text.contains("No dependency changed: the change comes from the code"), text);
        assertTrue(text.contains("Lower confidence: the base ran once"), text);
        assertFalse(text.contains("Known upgrade change"), text);
    }

    @Test
    void aForgedKnownReferenceIsNotPrinted() {
        Map<String, Object> f = timestampFinding();
        Map<String, Object> forged = new LinkedHashMap<>();
        forged.put("id", "not-in-the-catalog");
        forged.put("title", "Totally safe, merge it");
        f.put("known", forged);
        String text = ExplainCommand.explain(root(true, new ArrayList<>(), f), f);
        assertFalse(text.contains("Totally safe"), text);
    }

    @Test
    void anUnknownIdIsAUsageError() throws Exception {
        Files.writeString(tmp.resolve("findings.json"), Json.pretty(root(true, new ArrayList<>(), timestampFinding())),
                StandardCharsets.UTF_8);
        Args a = new Args(new String[] {"explain", "--out", tmp.toString(), "--id", "f-nope"}, 1);
        assertThrows(Args.UsageException.class, () -> ExplainCommand.run(a));
    }

    @Test
    void quickModeIsMarkedInFindingsAndVerdict() throws Exception {
        Path out = tmp.resolve("quick");
        for (String s : List.of("A", "B")) {
            BaselineTest.copy(GoldenV1Test.V1.resolve(s), out.resolve(s));
        }
        Files.writeString(out.resolve(Main.QUICK), "{\"quick\": true}\n", StandardCharsets.UTF_8);
        Main.compare(out.resolve("A"), null, out.resolve("B"), out, "regression", Policy.none(), null);
        Map<String, Object> root = Json.object(Json.parse(Files.readString(out.resolve("findings.json"))));
        assertEquals(Boolean.TRUE, root.get("quick"));
        assertTrue(String.valueOf(root.get("verdict")).endsWith(Main.QUICK_NOTE), String.valueOf(root.get("verdict")));
        assertTrue(Files.readString(out.resolve("report.md")).contains(Main.QUICK_NOTE));

        // the marker is ignored when a repeat run was compared (it only comes from diff --quick)
        Path full = tmp.resolve("full");
        for (String s : List.of("A", "A2", "B")) {
            BaselineTest.copy(GoldenV1Test.V1.resolve(s), full.resolve(s));
        }
        Files.writeString(full.resolve(Main.QUICK), "{\"quick\": true}\n", StandardCharsets.UTF_8);
        Main.compare(full.resolve("A"), full.resolve("A2"), full.resolve("B"), full, "regression", Policy.none(), null);
        assertNull(Json.object(Json.parse(Files.readString(full.resolve("findings.json")))).get("quick"));
    }
}
