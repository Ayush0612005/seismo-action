package dev.seismo.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.seismo.cli.Finding.Label;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Report-only grouping of sibling fields (option B, 4 Dec 2026): rows in report.md change, findings and
 * findings.json never do.
 */
class ReportGroupingTest {

    @TempDir
    Path tmp;

    static final String EMPTY_SHA = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";

    /** One side: calls are {test, endpoint, status, body}; a body of "" is an empty non-JSON body. */
    Observations side(String name, String[][] calls) throws Exception {
        List<String> lines = new ArrayList<>();
        int seq = 0;
        for (String[] c : calls) {
            String testId = "[engine:junit-jupiter]/[class:x.ApiTest]/[method:" + c[0] + "()]";
            Map<String, Object> outcome = new LinkedHashMap<>();
            outcome.put("status", "SUCCESSFUL");
            lines.add(line(++seq, "test.outcome", testId, testId, outcome));
            boolean empty = c[3].isEmpty();
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("contentType", empty ? null : "application/json");
            body.put("size", new Json.Num(Integer.toString(c[3].getBytes(StandardCharsets.UTF_8).length)));
            body.put("sha256", empty ? EMPTY_SHA : "abcdef0123456789" + Integer.toHexString(c[3].hashCode()));
            body.put("json", !empty);
            if (!empty) {
                body.put("text", c[3]);
            }
            Map<String, Object> v = new LinkedHashMap<>();
            v.put("method", c[1].split(" ")[0]);
            v.put("endpoint", c[1]);
            v.put("dispatch", "REQUEST");
            v.put("status", new Json.Num(c[2]));
            Map<String, Object> headers = new LinkedHashMap<>();
            if (!empty) {
                headers.put("Content-Type", List.of("application/json"));
            }
            v.put("responseHeaders", headers);
            v.put("responseBody", body);
            lines.add(line(++seq, "http.exchange", testId, testId + " | " + c[1] + " | 0", v));
        }
        Path dir = Files.createDirectories(tmp.resolve(name));
        Files.write(dir.resolve("observations.jsonl"), lines, StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("manifest.json"), "{\"build\":\"ok\",\"commit\":\"abc\"}");
        return Observations.load(dir);
    }

    private static String line(int seq, String kind, String testId, String key, Map<String, Object> v) {
        Map<String, Object> o = new LinkedHashMap<>();
        o.put("schema", "seismo.observation/v1");
        o.put("kind", kind);
        o.put("seq", new Json.Num(Integer.toString(seq)));
        o.put("testId", testId);
        o.put("key", key);
        o.put("value", v);
        return Json.write(o);
    }

    record Run(Compare.Result r, String md, String json) {
    }

    Run run(String[][] a, String[][] b) throws Exception {
        String n = "r" + Files.list(tmp).count();
        Observations oa = side(n + "A", a);
        Observations ob = side(n + "B", b);
        Compare.Result r = Compare.compare(oa, null, ob);
        return new Run(r, Report.markdown("v", r, oa, null, ob), Report.findingsJson("v", 0, r, oa, ob));
    }

    private static List<String> rows(String md) {
        return md.lines().filter(l -> l.startsWith("| `")).toList();
    }

    private static final String OLD_ERR = "{\"status\":400,\"err\":{\"field\":\"name\",\"code\":\"x\",\"args\":null,\"objectName\":\"req\"}}";
    private static final String NEW_ERR = "{\"status\":400,\"err\":{\"field\":\"name\"}}";

    // ------------------------------------------------------------------ grouping

    @Test
    void siblingFieldsOfOneCallAreOneRowAndEveryFindingStays() throws Exception {
        Run x = run(new String[][] {{"t", "POST /a", "400", OLD_ERR}}, new String[][] {{"t", "POST /a", "400", NEW_ERR}});
        assertEquals(3, x.r().findings().size(), "findings are unchanged: one per removed field");
        assertEquals(3, x.json().split("\"removed\"").length - 1, x.json());
        List<String> rows = rows(x.md());
        assertEquals(1, rows.size(), x.md());
        assertTrue(rows.get(0).contains("body removed 3 fields in `$.err`: args, code, objectName (kept: field)"), rows.get(0));
        assertTrue(rows.get(0).contains("| example: {\"field\":\"name\",\"code\":\"x\""), rows.get(0));
        assertTrue(rows.get(0).contains("| example: {\"field\":\"name\"} | 1 |"), "seen in counts calls: " + rows.get(0));
    }

    @Test
    void identicalChangeOnSeveralEndpointsIsOneRowWithMoreEndpoints() throws Exception {
        Run x = run(new String[][] {{"t1", "POST /a", "400", OLD_ERR}, {"t2", "PUT /b", "400", OLD_ERR},
                        {"t3", "PUT /c", "400", OLD_ERR}},
                new String[][] {{"t1", "POST /a", "400", NEW_ERR}, {"t2", "PUT /b", "400", NEW_ERR},
                        {"t3", "PUT /c", "400", NEW_ERR}});
        assertEquals(9, x.r().findings().size());
        List<String> rows = rows(x.md());
        assertEquals(1, rows.size(), x.md());
        assertTrue(rows.get(0).startsWith("| `POST /a` +2 more endpoints | body removed 3 fields in `$.err`"), rows.get(0));
        assertTrue(rows.get(0).contains("| 3 | `ApiTest#t1()` |"), rows.get(0));
    }

    @Test
    void differentFieldSetsParentsAndUnrelatedEndpointsStaySeparate() throws Exception {
        Run x = run(new String[][] {
                        {"t1", "POST /a", "400", "{\"err\":{\"id\":1,\"a\":1,\"b\":2}}"},
                        {"t2", "POST /b", "400", "{\"err\":{\"id\":1,\"a\":1,\"c\":2}}"},
                        {"t3", "POST /c", "400", "{\"other\":{\"id\":1,\"a\":1,\"b\":2}}"},
                        {"t4", "GET /d", "200", "{\"v\":1}"}},
                new String[][] {
                        {"t1", "POST /a", "400", "{\"err\":{\"id\":1}}"},
                        {"t2", "POST /b", "400", "{\"err\":{\"id\":1}}"},
                        {"t3", "POST /c", "400", "{\"other\":{\"id\":1}}"},
                        {"t4", "GET /d", "200", "{\"v\":2}"}});
        List<String> rows = rows(x.md());
        assertEquals(4, rows.size(), x.md());
        assertTrue(x.md().contains("| `POST /a` | body removed 2 fields in `$.err`: a, b (kept: id)"), x.md());
        assertTrue(x.md().contains("| `POST /b` | body removed 2 fields in `$.err`: a, c (kept: id)"), x.md());
        assertTrue(x.md().contains("| `POST /c` | body removed 2 fields in `$.other`: a, b (kept: id)"), x.md());
        assertTrue(x.md().contains("| `GET /d` | body value `$.v` | 1 | 2 |"), x.md());
    }

    @Test
    void breakingAndChangedSiblingsAreSeparateRowsInTheirOwnSections() throws Exception {
        Run x = run(new String[][] {{"t", "POST /a", "400", "{\"e\":{\"keep\":1,\"a\":1,\"b\":2}}"}},
                new String[][] {{"t", "POST /a", "400", "{\"e\":{\"keep\":1,\"c\":1,\"d\":2}}"}});
        String md = x.md();
        int breaking = md.indexOf("## Potentially breaking");
        int changed = md.indexOf("## Other changes");
        int removedRow = md.indexOf("body removed 2 fields in `$.e`: a, b (kept: keep)");
        int addedRow = md.indexOf("body added 2 fields in `$.e`: c, d (kept: keep)");
        assertTrue(breaking >= 0 && changed > breaking, md);
        assertTrue(removedRow > breaking && removedRow < changed, md);
        assertTrue(addedRow > changed, md);
        assertEquals(List.of(Label.BREAKING, Label.BREAKING, Label.CHANGED, Label.CHANGED),
                x.r().findings().stream().map(Finding::label).sorted().toList(), "labels unchanged");
    }

    @Test
    void valueAndTypeChangesInsideAGroupedObjectKeepTheirOwnRows() throws Exception {
        Run x = run(new String[][] {{"t", "POST /a", "400", "{\"e\":{\"keep\":1,\"n\":1,\"t\":1,\"a\":1,\"b\":2}}"}},
                new String[][] {{"t", "POST /a", "400", "{\"e\":{\"keep\":1,\"n\":2,\"t\":\"1\"}}"}});
        List<String> rows = rows(x.md());
        assertEquals(3, rows.size(), x.md());
        assertTrue(x.md().contains("body value `$.e.n` | 1 | 2"), x.md());
        assertTrue(x.md().contains("body type `$.e.t` | 1 | \"1\""), x.md());
        assertTrue(x.md().contains("body removed 2 fields in `$.e`: a, b (kept: keep, n, t)"), x.md());
    }

    // ------------------------------------------------------------------ "Seen in" = distinct calls

    @Test
    void repeatedFindingsWithinOneCallCountOnce() throws Exception {
        // one call, three array elements each gaining a field: one row, seen in 1 call. Since 5 Dec 2026 (repomind)
        // the same change in every element of one response is one finding, not 3
        Run one = run(new String[][] {{"t", "GET /a", "200", "{\"items\":[{\"id\":1},{\"id\":2},{\"id\":3}]}"}},
                new String[][] {{"t", "GET /a", "200", "{\"items\":[{\"id\":1,\"p\":0},{\"id\":2,\"p\":0},{\"id\":3,\"p\":0}]}"}});
        assertEquals(1, one.r().findings().size());
        List<String> rows = rows(one.md());
        assertEquals(1, rows.size(), one.md());
        assertTrue(rows.get(0).contains("body added `$.items[0].p` (the same change in 3 elements of this response ($.items[*].p)) | null | 0 | 1 |"), rows.get(0));

        // the same in two calls: seen in 2
        Run two = run(new String[][] {{"t1", "GET /a", "200", "{\"items\":[{\"id\":1},{\"id\":2}]}"},
                        {"t2", "GET /a", "200", "{\"items\":[{\"id\":1},{\"id\":2}]}"}},
                new String[][] {{"t1", "GET /a", "200", "{\"items\":[{\"id\":1,\"p\":0},{\"id\":2,\"p\":0}]}"},
                        {"t2", "GET /a", "200", "{\"items\":[{\"id\":1,\"p\":0},{\"id\":2,\"p\":0}]}"}});
        assertEquals(2, two.r().findings().size());
        assertTrue(rows(two.md()).get(0).contains("| null | 0 | 2 |"), two.md());
        assertTrue(two.md().contains("\"Seen in\" counts distinct calls"), two.md());
    }

    @Test
    void groupedAndOrdinaryRowsCountCallsTheSameWay() {
        String k1 = "[engine:junit-jupiter]/[class:x.ApiTest]/[method:a()] | GET /a | 0";
        String k2 = "[engine:junit-jupiter]/[class:x.ApiTest]/[method:b()] | GET /a | 0";
        List<Finding> g = List.of(
                new Finding(Label.CHANGED, "body", "GET /a", null, k1, "$.x[0].p", "added", null, 1, null),
                new Finding(Label.CHANGED, "body", "GET /a", null, k1, "$.x[1].p", "added", null, 1, null),
                new Finding(Label.CHANGED, "body", "GET /a", null, k2, "$.x[0].p", "added", null, 1, null));
        assertEquals(2, Report.calls(g));
        List<Finding> tests = List.of(
                new Finding(Label.CHANGED, "test", null, "t1", null, null, "removed", "SUCCESSFUL", null, null),
                new Finding(Label.CHANGED, "test", null, "t2", null, null, "removed", "SUCCESSFUL", null, null));
        assertEquals(2, Report.calls(tests), "test rows count distinct tests");
    }

    // ------------------------------------------------------------------ long sections are folded, never cut

    private static String[][] calls(int n, int value) {
        String[][] c = new String[n][];
        for (int i = 0; i < n; i++) {
            c[i] = new String[] {"t" + i, "GET /e" + String.format("%02d", i), "200", "{\"v\":" + value + "}"};
        }
        return c;
    }

    @Test
    void rowsBeyondTheLimitAreFoldedWithTheirSizeStatedAndNoneAreDropped() throws Exception {
        Run x = run(calls(45, 1), calls(45, 2));
        assertEquals(45, x.r().findings().size());
        String md = x.md();
        assertEquals(45, rows(md).size(), "every row is in the report");
        for (int i = 0; i < 45; i++) {
            assertTrue(md.contains("| `GET /e" + String.format("%02d", i) + "` |"), "row " + i);
        }
        int details = md.indexOf("<details>");
        assertTrue(md.contains("> 5 more rows (5 findings) in this section are folded below to keep the report short. "
                + "Every finding is also listed in findings.json."), md);
        assertTrue(md.contains("<summary>Show 5 more rows (5 findings)</summary>"), md);
        assertTrue(md.indexOf("| `GET /e39` |") < details && md.indexOf("| `GET /e40` |") > details, md);
        assertTrue(md.indexOf("</details>") > md.indexOf("| `GET /e44` |"), md);
        assertFalse(md.contains("more groups in findings.json"), md);
    }

    @Test
    void sectionsWithinTheLimitHaveNoFold() throws Exception {
        String md = run(calls(40, 1), calls(40, 2)).md();
        assertEquals(40, rows(md).size());
        assertFalse(md.contains("<details>"), md);
    }

    // ------------------------------------------------------------------ exclusions

    @Test
    void onlyAddedOrRemovedObjectFieldsAreEverGrouped() {
        String k = "[engine:junit-jupiter]/[class:x.ApiTest]/[method:t()] | GET /a | 0";
        List<Finding> excluded = List.of(
                new Finding(Label.CHANGED, "body", "GET /a", null, k, "$.e.v", "value", 1, 2, null),
                new Finding(Label.BREAKING, "body", "GET /a", null, k, "$.e.t", "type", 1, "1", null),
                new Finding(Label.BREAKING, "body", "GET /a", null, k, "$.e.d", "format", "x", "y", null),
                new Finding(Label.BREAKING, "body", "GET /a", null, k, "$", "replaced", Map.of("a", 1), Map.of("b", 1), "n"),
                new Finding(Label.BREAKING, "body", "GET /a", null, k, "$.e", "removed", Map.of("a", 1), Map.of(), "n"),
                new Finding(Label.CHANGED, "body", "GET /a", null, k, "$.list[2]", "added", null, 3, null),
                new Finding(Label.CHANGED, "body", "GET /a", null, k, null, "changed", "sha256:a", "sha256:b", "n"),
                new Finding(Label.REGRESSION, "status", "GET /a", null, k, null, "changed", 200, 500, null),
                new Finding(Label.CHANGED, "header", "GET /a", null, k, "x-a", "removed", "1", null, null),
                new Finding(Label.BREAKING, "content-type", "GET /a", null, k, "content-type", "changed", "a", "b", null),
                new Finding(Label.CHANGED, "call", "GET /a", null, k, null, "added", null, 200, null));
        Map<String, TreeSet<String>> sets = Report.siblingFieldSets(excluded);
        assertTrue(sets.isEmpty(), sets.toString());
        for (Finding f : excluded) {
            assertNull(Report.siblingGroupKey(f, sets), f.toString());
        }
        Finding field = new Finding(Label.CHANGED, "body", "GET /a", null, k, "$.e['x-y']", "added", null, 1, null);
        assertEquals(Map.of(Label.CHANGED + "|" + k + "|$.e|added|null", new TreeSet<>(List.of("x-y"))),
                Report.siblingFieldSets(List.of(field)), "quoted member names are fields");
    }

    @Test
    void collapsedSubtreeStaysOneRowAndIsNotRegrouped() throws Exception {
        Run x = run(new String[][] {{"t", "POST /a", "401", "{\"token\":null,\"userActive\":false}"}},
                new String[][] {{"t", "POST /a", "401", "{\"code\":\"X\",\"status\":401}"}});
        assertEquals(1, x.r().findings().size());
        assertTrue(x.md().contains("body replaced `$` (no field in common; removed 2: token, userActive; added 2: code, "
                + "status)"), x.md());
    }

    // ------------------------------------------------------------------ redaction, empty bodies, determinism

    @Test
    void examplesAreRedacted() throws Exception {
        Run x = run(new String[][] {{"t", "POST /a", "200", "{\"user\":{\"id\":1,\"password\":\"hunter2\",\"a\":1,\"b\":2}}"}},
                new String[][] {{"t", "POST /a", "200", "{\"user\":{\"id\":1,\"password\":\"hunter3\"}}"}});
        assertTrue(x.md().contains("body removed 2 fields in `$.user`: a, b (kept: id, password)"), x.md());
        assertFalse(x.md().contains("hunter"), x.md());
        assertTrue(x.md().contains("\"password\":\"<redacted>\""), x.md());
    }

    @Test
    void emptyBodyTransitionReadsAsWordsInTheReportAndKeepsHashesInFindingsJson() throws Exception {
        Run x = run(new String[][] {{"t", "GET /a", "404", ""}},
                new String[][] {{"t", "GET /a", "404", "{\"error\":\"x\"}"}});
        String row = rows(x.md()).stream().filter(r -> r.contains("compared by hash")).findFirst().orElseThrow();
        assertTrue(row.contains("| (empty) | application/json, 13 bytes (sha256:abcdef012345) |"), row);
        assertTrue(x.json().contains("sha256:e3b0c44298fc"), "evidence keeps the hash: " + x.json());
        assertEquals("sha256:e3b0c44298fc", x.r().findings().stream().filter(f -> "body".equals(f.category()) && "changed".equals(f.kind()))
                .findFirst().orElseThrow().before());
    }

    @Test
    void reportDoesNotDependOnFieldOrderOrRepetition() throws Exception {
        String[][] b = {{"t", "POST /a", "400", NEW_ERR}};
        String first = run(new String[][] {{"t", "POST /a", "400", OLD_ERR}}, b).md();
        String reordered = run(new String[][] {{"t", "POST /a", "400",
                "{\"err\":{\"objectName\":\"req\",\"args\":null,\"field\":\"name\",\"code\":\"x\"},\"status\":400}"}}, b).md();
        String row = rows(first).get(0);
        assertTrue(rows(reordered).get(0).contains("body removed 3 fields in `$.err`: args, code, objectName (kept: field)"),
                reordered);
        assertEquals(row.substring(0, row.indexOf("| example")),
                rows(reordered).get(0).substring(0, rows(reordered).get(0).indexOf("| example")));
        for (int i = 0; i < 5; i++) {
            assertEquals(first, run(new String[][] {{"t", "POST /a", "400", OLD_ERR}}, b).md());
        }
    }
}
