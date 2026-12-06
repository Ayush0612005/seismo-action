package dev.seismo.cli;

import static dev.seismo.cli.ReportHtmlTest.finding;
import static dev.seismo.cli.ReportHtmlTest.root;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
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
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The PR comment (step 2c): built from an untrusted findings.json, so nothing in it may act as markdown. */
class CommentCommandTest {

    @TempDir
    Path tmp;

    static final String HOSTILE = "x` @octocat [click](https://evil.example/a) ![t](https://evil.example/p.png) "
            + "<img src=x onerror=alert(1)> <!-- seismo --> | ``` ** # \n done";

    /** Text outside code spans, with the code spans removed (the parts GitHub interprets as markdown). */
    static String outsideCode(String md) {
        StringBuilder sb = new StringBuilder();
        int i = 0;
        while (i < md.length()) {
            if (md.charAt(i) == '`') {
                int n = 0;
                while (i + n < md.length() && md.charAt(i + n) == '`') {
                    n++;
                }
                String fence = "`".repeat(n);
                int end = md.indexOf(fence, i + n);
                while (end >= 0 && end + n < md.length() && md.charAt(end + n) == '`') {
                    end = md.indexOf(fence, end + n + 1);
                }
                if (end < 0) {
                    sb.append(md.substring(i));
                    break;
                }
                i = end + n;
            } else {
                sb.append(md.charAt(i++));
            }
        }
        return sb.toString();
    }

    @Test
    void hostileValuesStayInsideCodeSpans() {
        Map<String, Object> f = finding("changed", "body", "GET UNMATCHED /a" + HOSTILE, "$.x" + HOSTILE,
                "\"" + HOSTILE + "\"", "\"y" + HOSTILE + "\"");
        f.put("kind", "value" + HOSTILE);
        Map<String, Object> r = root(List.of(f));
        r.put("verdict", "PWNED @octocat [x](https://evil.example)");
        String md = CommentCommand.render(r, "https://github.com/o/r/actions/runs/1", 60_000);
        String outside = outsideCode(md);
        assertTrue(outside.contains("[this run](https://github.com/o/r/actions/runs/1)"), "our own link only");
        outside = outside.replace("[this run](https://github.com/o/r/actions/runs/1)", "");
        for (String bad : List.of("@octocat", "evil.example", "<img", "onerror", "PWNED", "](", "![")) {
            assertFalse(outside.contains(bad), bad + " outside code: " + outside);
        }
        assertTrue(md.startsWith(CommentCommand.MARKER + "\n"));
        assertEquals(1, count(outsideCode(md), CommentCommand.MARKER), "the marker appears once outside values");
        // one table row per line: a newline or pipe in a value never breaks the table
        long rows = md.lines().filter(l -> l.startsWith("| changed |")).count();
        assertEquals(1, rows, md);
        Matcher cells = Pattern.compile("(?<!\\\\)\\|").matcher(md.lines().filter(l -> l.startsWith("| changed |"))
                .findFirst().orElseThrow());
        int pipes = 0;
        while (cells.find()) {
            pipes++;
        }
        assertEquals(7, pipes, "6 cells");
    }

    static int count(String s, String part) {
        return s.split(Pattern.quote(part), -1).length - 1;
    }

    @Test
    void codeSpansUseALongerFenceThanAnyBacktickRunInside() {
        assertEquals("`a`", CommentCommand.code("a"));
        assertEquals("``a`b``", CommentCommand.code("a`b"));
        assertEquals("```` ``` ````", CommentCommand.code("```"));
        assertEquals("`a\\|b\\u000a`", CommentCommand.code("a|b\n"));
    }

    @Test
    void countsAndHeadlineAreRecomputedAndUseTheUserFacingTerms() {
        Map<String, Object> brk = finding("breaking", "body", "GET /api/x", "$.a", "1", "\"1\"");
        Map<String, Object> chg = finding("changed", "body", "GET /api/x", "$.b", "1", "2");
        Map<String, Object> acc = finding("regression", "status", "GET /api/y", null, "200", "500");
        acc.put("policy", Map.of("action", "accepted"));
        Map<String, Object> r = root(List.of(brk, chg, acc));
        r.put("counts", Map.of("regression", new Json.Num("99")));
        String md = CommentCommand.render(r, null, 60_000);
        assertTrue(md.contains("### Seismo: 1 potentially breaking change(s)"), md);
        assertTrue(md.contains("Findings to review: 0 regression, 1 potentially breaking, 1 changed, 0 inconclusive."),
                md);
        assertTrue(md.contains("| potentially breaking | `GET /api/x` |"), md);
        assertFalse(md.contains("99"), "counts come from the findings, not the counts field");
        assertFalse(md.contains("GET /api/y"), "accepted findings are not in the comment");
        assertFalse(md.contains("this run"), "no run link without --run-url");
    }

    @Test
    void aCommentWithOnlyInconclusiveFindingsSaysNothingCouldBeJudged() {
        // E2E 5 Dec 2026 (clubhub PR 2): a polling test made the baseline disagree with itself
        Map<String, Object> f = finding("inconclusive", "call", "GET /api/notifications", null, null, "200");
        String md = CommentCommand.render(root(List.of(f)), null, 60_000);
        assertTrue(md.contains("### Seismo: 1 difference(s) that could not be judged\n"), md);
        assertTrue(md.contains("No change was found that could be judged."), md);
        assertFalse(md.contains("behavior differences to review"), md);
        Map<String, Object> chg = finding("changed", "body", "GET /api/x", "$.b", "1", "2");
        String mixed = CommentCommand.render(root(List.of(f, chg)), null, 60_000);
        assertTrue(mixed.contains("### Seismo: behavior differences to review\n"), mixed);
        assertFalse(mixed.contains("No change was found"), mixed);
    }

    static Map<String, Object> tests(String baseTotal, String baseOk, String candTotal, String candOk) {
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("baseline", Map.of("total", new Json.Num(baseTotal), "successful", new Json.Num(baseOk)));
        t.put("candidate", Map.of("total", new Json.Num(candTotal), "successful", new Json.Num(candOk)));
        return t;
    }

    @Test
    void whenEveryTestPassesTheCommentSaysSoFirstAndExplainsTheRows() {
        // polish before outside testers (5 Dec 2026): the value of Seismo in the first line
        Map<String, Object> rm = finding("breaking", "body", "GET /api/repos", "$[0].defaultBranch", "\"main\"",
                null);
        rm.put("kind", "removed");
        Map<String, Object> add = finding("changed", "body", "GET /api/repos", "$[0].branch", null, "\"main\"");
        add.put("kind", "added");
        Map<String, Object> r = root(List.of(rm, add));
        r.put("tests", tests("132", "132", "132", "132"));
        r.put("coverage", Map.of("registeredEndpoints", new Json.Num("14"), "exercisedEndpointsBaseline",
                new Json.Num("13"), "exercisedEndpointsCandidate", new Json.Num("13")));
        String md = CommentCommand.render(r, null, 60_000);
        assertTrue(md.contains("\n\n**All 132 tests pass on the base and on this pull request**, yet the HTTP "
                + "responses they received changed. No test failed on these differences.\n\n"), md);
        assertTrue(md.contains("| `body removed $[0].defaultBranch` | `\"main\"` | (absent) |"), md);
        assertTrue(md.contains("| `body added $[0].branch` | (absent) | `\"main\"` |"), md);
        assertTrue(md.contains("**What these mean**\n\n- *body removed*: a field the base returned is gone"), md);
        assertTrue(md.contains("- *body added*: a new field"), md);
        assertTrue(md.contains("13 of 14 registered endpoints were called by the tests; Seismo sees only those. "
                + "The other one is listed as uncovered in the report."), md);
        // a different number of tests per side
        r.put("tests", tests("130", "130", "132", "132"));
        assertTrue(CommentCommand.render(r, null, 60_000)
                .contains("**All tests pass on the base (130) and on this pull request (132)**, yet"), md);
    }

    @Test
    void aNewTestOnItsOwnIsNotCalledAChangedResponse() {
        // tester-flow check on the demo app (5 Dec 2026): a feature pull request whose only finding is the new
        // test's call must not say "yet the HTTP responses they received changed"
        Map<String, Object> call = finding("changed", "call", "GET /api/books", null, null, "200");
        call.put("kind", "added");
        Map<String, Object> r = root(List.of(call));
        r.put("tests", tests("7", "7", "8", "8"));
        String md = CommentCommand.render(r, null, 60_000);
        assertFalse(md.contains("tests pass"), md);
        assertTrue(md.contains("- *call added / removed*"), md);
        Map<String, Object> st = finding("breaking", "status", "GET /api/x", null, "200", "404");
        r = root(List.of(call, st));
        r.put("tests", tests("7", "7", "8", "8"));
        assertTrue(CommentCommand.render(r, null, 60_000).contains("**All tests pass on the base (7) and on this "
                + "pull request (8)**, yet"));
    }

    @Test
    void aLocalCommentPointsToTheOutputFolderNotToAnArtifact() {
        Map<String, Object> chg = finding("changed", "body", "GET /api/x", "$.b", "1", "2");
        String local = CommentCommand.render(root(List.of(chg)), null, 60_000);
        assertTrue(local.contains("are in the output folder, next to this file."), local);
        assertFalse(local.contains("artifact"), local);
        String ci = CommentCommand.render(root(List.of(chg)), "https://github.com/o/r/actions/runs/1", 60_000);
        assertTrue(ci.contains("are in the `seismo-report` artifact of [this run](https://github.com/o/r/actions/runs/1)."),
                ci);
    }

    @Test
    void theTestsLineIsLeftOutUnlessEveryTestPassedAndTheCountsAreSane() {
        Map<String, Object> chg = finding("changed", "body", "GET /api/x", "$.b", "1", "2");
        for (Map<String, Object> t : List.of(tests("10", "10", "10", "9"), tests("10", "9", "10", "10"),
                tests("0", "0", "0", "0"), tests("10", "11", "10", "10"), tests("-1", "-1", "10", "10"),
                tests("99999999999", "99999999999", "10", "10"))) {
            Map<String, Object> r = root(List.of(chg));
            r.put("tests", t);
            String md = CommentCommand.render(r, null, 60_000);
            assertFalse(md.contains("tests pass"), t + ": " + md);
        }
        Map<String, Object> r = root(List.of(chg));
        r.put("tests", Map.of("baseline", "PWNED @octocat", "candidate", List.of()));
        assertFalse(CommentCommand.render(r, null, 60_000).contains("PWNED"));
        // a regression: the rows say what failed, not "all tests pass"
        Map<String, Object> reg = finding("regression", "test", null, null, "\"SUCCESSFUL\"", "\"FAILED\"");
        reg.put("kind", "changed");
        Map<String, Object> r2 = root(List.of(reg, chg));
        r2.put("tests", tests("10", "10", "10", "10"));
        String md = CommentCommand.render(r2, null, 60_000);
        assertFalse(md.contains("tests pass"), md);
        assertTrue(md.contains("- *test changed*: a test that passes on the base fails on this pull request."), md);
    }

    @Test
    void everyKindSeismoEmitsHasAMeaning() {
        for (String ck : List.of("test changed", "test-class failed", "body removed", "body added", "body type",
                "body replaced", "body format", "body value", "body changed", "status changed", "header added",
                "header removed", "header value", "content-type changed", "content-type format", "call added",
                "call removed")) {
            String[] p = ck.split(" ");
            assertNotNull(CommentCommand.meaning("changed", p[0], p[1]), ck);
        }
        assertNotNull(CommentCommand.meaning("inconclusive", "body", "value"));
        assertNull(CommentCommand.meaning("changed", "body", "unknown-kind"), "unknown codes add nothing");
    }

    @Test
    void excerptsShowTheRealDifference() {
        Map<String, Object> f = finding("changed", "header", "GET UNMATCHED /api/authenticate", "www-authenticate",
                TextDiffTest.A, TextDiffTest.B);
        String md = CommentCommand.render(root(List.of(f)), null, 60_000);
        assertTrue(md.contains("resource_metadata"), md);
    }

    @Test
    void longCommentsAreCutWithACountOfWhatIsLeft() {
        List<Map<String, Object>> many = new ArrayList<>();
        for (int i = 0; i < 60; i++) {
            many.add(finding("changed", "body", "GET /api/e" + i, "$.v" + i, "\"" + "a".repeat(100) + "\"",
                    "\"" + "b".repeat(100) + "\""));
        }
        String md = CommentCommand.render(root(many), null, 60_000);
        assertEquals(CommentCommand.MAX_ROWS, md.lines().filter(l -> l.startsWith("| changed |")).count());
        assertTrue(md.contains("40 more row(s) in the report artifact."), md);
        String small = CommentCommand.render(root(many), null, 3_000);
        assertTrue(small.length() <= 3_000, Integer.toString(small.length()));
        assertTrue(small.contains("more row(s) in the report artifact."), small);
    }

    @Test
    void oneChangeOnManyEndpointsIsOneRow() {
        // E2E 5 Dec 2026 (clubhub, Boot 4.1 -> 4.2): ProblemDetail $.instance removed on 36 endpoints filled all 20
        // rows and 23 more; report.md already showed it as one row "+35 more endpoints"
        List<Map<String, Object>> fs = new ArrayList<>();
        for (int i = 0; i < 36; i++) {
            fs.add(finding("breaking", "body", "GET /api/e" + i, "$.instance", "\"/api/e" + i + "\"", null));
        }
        fs.add(finding("breaking", "body", "GET /api/e0", "$.instance", "\"/api/e0?x\"", null)); // same endpoint again
        fs.forEach(f -> f.put("kind", "removed"));
        fs.add(finding("changed", "body", "GET /api/list", "$.items[0].name", "\"a\"", "\"b\""));
        fs.add(finding("changed", "body", "GET /api/list", "$.items[3].name", "\"c\"", "\"d\""));
        String md = CommentCommand.render(root(fs), null, 60_000);
        List<String> rows = md.lines().filter(l -> l.startsWith("| potentially breaking |")).toList();
        assertEquals(1, rows.size(), md);
        assertTrue(rows.get(0).contains("| `GET /api/e0` +35 more endpoints | `body removed $.instance` |"), rows.get(0));
        assertTrue(rows.get(0).endsWith("| 37 |"), rows.get(0));
        List<String> changed = md.lines().filter(l -> l.startsWith("| changed |")).toList();
        assertEquals(1, changed.size(), "array members are one row: " + md);
        assertTrue(changed.get(0).contains("`body value $.items[*].name`") && changed.get(0).endsWith("| 2 |"), md);
        assertFalse(md.contains("more row(s)"), md);
    }

    @Test
    void noActiveFindingMeansNothingToPostAndAnOldCommentFileIsRemoved() throws Exception {
        Map<String, Object> acc = finding("changed", "body", "GET /api/y", "$.a", "1", "2");
        acc.put("policy", Map.of("action", "ignored"));
        assertNull(CommentCommand.render(root(List.of(acc)), null, 60_000));
        Path out = tmp.resolve("out");
        Files.createDirectories(out);
        Files.writeString(out.resolve("findings.json"), Json.write(root(List.of(acc))));
        Files.writeString(out.resolve("comment.md"), "old");
        assertEquals(CommentCommand.NOTHING_TO_POST, Main.run(new String[] {"comment", "--out", out.toString()}));
        assertFalse(Files.exists(out.resolve("comment.md")));

        Files.writeString(out.resolve("findings.json"), Json.write(root(List.of(finding("changed", "body",
                "GET /api/y", "$.a", "1", "2")))));
        assertEquals(0, Main.run(new String[] {"comment", "--out", out.toString(), "--run-url",
            "https://github.com/o/r/actions/runs/7"}));
        assertTrue(Files.readString(out.resolve("comment.md"), StandardCharsets.UTF_8).contains("runs/7"));
    }

    @Test
    void anInconclusiveComparisonSaysSoAndListsNoFindings() {
        // E2E 5 Dec 2026 (a test repository, PR 5): a head that did not compile was posted as "17 changed"
        List<Map<String, Object>> diffs = new ArrayList<>();
        for (int i = 0; i < 17; i++) {
            diffs.add(finding("changed", "status", "GET /api/e" + i, null, "200", "null"));
        }
        Map<String, Object> r = root(diffs);
        Map<String, Object> inc = new LinkedHashMap<>();
        inc.put("code", "build-failed");
        inc.put("side", "B");
        inc.put("message", "PWNED @octocat [x](https://evil.example)");
        r.put("inconclusive", inc);
        String md = CommentCommand.render(r, null, 60_000);
        assertTrue(md.startsWith(CommentCommand.MARKER + "\n### Seismo: inconclusive\n"), md);
        assertTrue(md.contains("the build of the candidate (this pull request) failed"), md);
        assertTrue(md.contains("17 difference(s) recorded in this run are not listed here"), md);
        assertFalse(md.contains("| changed |") || md.contains("Findings to review"), md);
        assertFalse(md.contains("PWNED") || md.contains("evil.example"), "the free-text message is never posted");
        // posted even when there is no finding at all (an old "differences" comment must not stay up)
        Map<String, Object> none = root(List.of());
        none.put("inconclusive", Map.of("code", "no-exchanges", "side", "B"));
        String empty = CommentCommand.render(none, null, 60_000);
        assertTrue(empty != null && empty.contains("no HTTP exchange was captured on the candidate"), empty);
        Map<String, Object> unknown = root(List.of());
        unknown.put("inconclusive", Map.of("code", "something-new", "side", "zz"));
        assertTrue(CommentCommand.render(unknown, null, 60_000).contains("the comparison could not be judged."));
    }

    @Test
    void aConfigOnTheHeadOnlyIsNamedInTheComment() {
        Map<String, Object> r = root(List.of(finding("breaking", "body", "GET /api/x", "$.a", "1", "\"1\"")));
        r.put("config", Map.of("status", "head-only", "headDiffers", false, "message", "PWNED"));
        String md = CommentCommand.render(r, null, 60_000);
        assertTrue(md.contains("`.seismo.yml` was found on this pull request's head only and was **not applied**"), md);
        assertFalse(md.contains("PWNED"));
        r.put("config", Map.of("status", "base", "headDiffers", true));
        assertTrue(CommentCommand.render(r, null, 60_000).contains("the base version was applied"));
        r.put("config", Map.of("status", "base", "headDiffers", false));
        assertFalse(CommentCommand.render(r, null, 60_000).contains(".seismo.yml"));
    }

    @Test
    void aFindingOnTheErrorPageSaysSoAsInTheReport() {
        // E2E 5 Dec 2026 (PR 1): report.md said "(error page)", the comment did not
        Map<String, Object> f = finding("breaking", "body", "GET /api/books/{id}", "$.timestamp", "\"a\"", "\"b\"");
        f.put("key", "t | GET /api/books/{id} | 0 | error");
        assertTrue(CommentCommand.render(root(List.of(f)), null, 60_000)
                .contains("| `GET /api/books/{id}` (error page) |"));
        f.put("key", "t | GET /api/books/{id} | 0");
        assertFalse(CommentCommand.render(root(List.of(f)), null, 60_000).contains("error page"));
    }

    @Test
    void untrustedInputIsRefusedWhenItIsNotFindingsV1OrTheRunUrlIsNotPlain() throws Exception {
        Path out = tmp.resolve("bad");
        Files.createDirectories(out);
        Files.writeString(out.resolve("findings.json"), "{\"schema\":\"something/v1\"}");
        assertThrows(Args.UsageException.class, () -> Main.run(new String[] {"comment", "--out", out.toString()}));
        Files.writeString(out.resolve("findings.json"), "not json");
        assertThrows(Args.UsageException.class, () -> Main.run(new String[] {"comment", "--out", out.toString()}));
        Files.writeString(out.resolve("findings.json"), Json.write(root(List.of())));
        assertThrows(Args.UsageException.class, () -> Main.run(new String[] {"comment", "--out", out.toString(),
            "--run-url", "javascript:alert(1)"}));
        assertThrows(Args.UsageException.class, () -> Main.run(new String[] {"comment", "--out", out.toString(),
            "--run-url", "https://x.example/a) [y](https://z"}));
    }
}
