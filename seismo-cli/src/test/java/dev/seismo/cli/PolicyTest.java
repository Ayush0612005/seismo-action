package dev.seismo.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.seismo.cli.ProtocolSchemas.Doc;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * .seismo.yml applied by {@code seismo compare --config}: ignore, accept (by id and by place, expiry, the 14-day
 * warning), unused rules, unordered arrays and redaction. Sides are copies of the golden v1 artifacts (5 findings:
 * {@code $.amount} 12.50 → 12.5 on {@code GET /api/orders/{id}} and {@code $[0].amount} on {@code GET /api/orders}),
 * edited where a test needs another difference. The candidate ran on 2026-12-04, which is "today" for expiry.
 */
class PolicyTest {

    @TempDir
    Path tmp;

    // ------------------------------------------------------------------ ignore

    @Test
    void anIgnoredHeaderFindingIsListedWithItsRuleButNotCounted() throws Exception {
        Path sides = HeaderFindingFixtureTest.FIXTURE;
        Out o = compare(sides, """
                version: 1
                ignore:
                  - header: WWW-Authenticate
                    reason: Spring Security 7 adds resource_metadata
                """);
        assertEquals(0, o.exit);
        Map<String, Object> h = o.findings().stream().filter(f -> "header".equals(f.get("category"))).findFirst()
                .orElseThrow();
        Map<String, Object> p = Json.object(h.get("policy"));
        assertEquals("ignored", p.get("action"));
        assertEquals("ignore[0]", p.get("rule"));
        assertEquals("Spring Security 7 adds resource_metadata", p.get("reason"));
        assertNull(p.get("expires"));
        Map<String, Object> src = Json.object(p.get("source"));
        assertEquals("seismo.yml", src.get("file"));
        assertNull(src.get("commit"), "given with --config: the commit is not known");
        assertEquals(3, Json.integer(src, "line", -1));
        assertEquals("changed", h.get("label"), "the label stays as classified");
        Map<String, Object> config = o.config();
        assertEquals("flag", config.get("status"));
        assertEquals(1, Json.integer(config, "ignored", -1));
        assertTrue(o.md.contains("## Ignored by config (not counted)"), o.md);
        assertTrue(o.md.contains("`ignore[0]` (line 3): Spring Security 7 adds resource_metadata, 1 finding(s)."), o.md);
        assertTrue(o.md.contains("5 changed"), "the 5 body findings still count: " + o.md);
        assertTrue(o.verdict().endsWith("1 more finding(s) ignored or accepted by config."), o.verdict());
        assertStrict(o);
    }

    // ------------------------------------------------------------------ accept

    @Test
    void acceptByIdAndByEndpointAndPath() throws Exception {
        Out o = compare(GoldenV1Test.V1, """
                version: 1
                accept:
                  - id: f-c4a40e498cb45f56
                    reason: list amount format, intended
                    expires: 2027-01-31
                  - endpoint: "GET /api/orders/*"
                    path: "$.amount"
                    reason: amount is now a plain number
                    expires: 2027-02-28
                """);
        assertEquals(0, o.exit);
        for (Map<String, Object> f : o.findings()) {
            Map<String, Object> p = Json.object(f.get("policy"));
            assertEquals("accepted", p.get("action"), f.toString());
            assertEquals(f.get("id").equals("f-c4a40e498cb45f56") ? "accept[0]" : "accept[1]", p.get("rule"));
        }
        assertEquals(5, Json.integer(o.config(), "accepted", -1));
        assertEquals("No findings left to review; 5 finding(s) ignored or accepted by config.", o.verdict());
        assertTrue(o.md.contains("## Accepted by config (not counted)"));
        assertTrue(o.md.contains("`accept[1]` (line 6): amount is now a plain number (until 2027-02-28), 4 finding(s)."),
                o.md);
        assertEquals(List.of(), Json.object(o.config()).get("unusedRules"));
        assertStrict(o);
    }

    @Test
    void anAcceptedRegressionNoLongerBlocksButKeepsItsLabel() throws Exception {
        Path sides = copy(GoldenV1Test.V1, "B", r -> outcome(r, "createsAndListsOrders()", "FAILED"));
        Out before = compare(sides, null);
        assertEquals(1, before.exit, before.verdict());
        String id = (String) before.findings().stream().filter(f -> "regression".equals(f.get("label"))).findFirst()
                .orElseThrow().get("id");
        Out after = compare(sides, "version: 1\naccept:\n  - id: " + id
                + "\n    reason: test is being rewritten\n    expires: 2026-12-31\n");
        assertEquals(0, after.exit, after.verdict());
        Map<String, Object> f = after.byId(id);
        assertEquals("regression", f.get("label"));
        assertEquals("accepted", Json.object(f.get("policy")).get("action"));
        assertEquals(1, Json.integer(Json.object(after.root.get("counts")), "regression", -1),
                "counts keep their meaning: all listed findings by label");
        assertStrict(after);
    }

    @Test
    void anExpiredAcceptanceSuppressesNothingAndIsReported() throws Exception {
        Path sides = copy(GoldenV1Test.V1, "B", r -> outcome(r, "createsAndListsOrders()", "FAILED"));
        String id = (String) compare(sides, null).findings().stream()
                .filter(f -> "regression".equals(f.get("label"))).findFirst().orElseThrow().get("id");
        Out o = compare(sides, "version: 1\naccept:\n  - id: " + id + "\n    reason: r\n    expires: 2026-12-03\n");
        assertEquals(1, o.exit, "the acceptance expired the day before the candidate ran");
        assertNull(o.byId(id).get("policy"));
        List<Object> expired = list(o.config().get("expired"));
        assertEquals(1, expired.size());
        assertEquals(1, Json.integer(Json.object(expired.get(0)), "matched", -1));
        assertTrue(o.md.contains("## Expired acceptances\n\n- `accept[0]` (line 3) expired on 2026-12-03; the 1 "
                + "finding(s) it matches count again."), o.md);
        assertEquals(List.of(), o.config().get("unusedRules"), "an expired acceptance is not an unused rule");
        // valid on its last day
        assertEquals(0, compare(sides, "version: 1\naccept:\n  - id: " + id + "\n    reason: r\n    expires: 2026-12-04\n").exit);
    }

    @Test
    void anAcceptanceExpiringWithin14DaysIsWarnedAbout() throws Exception {
        String yaml = "version: 1\naccept:\n  - id: f-c4a40e498cb45f56\n    reason: r\n    expires: 2026-12-18\n";
        Out o = compare(GoldenV1Test.V1, yaml);
        assertTrue(o.md.contains("> Acceptance `accept[0]` (line 3) expires on 2026-12-18, within 14 days."), o.md);
        assertEquals(1, list(o.config().get("expiringSoon")).size());
        Out later = compare(GoldenV1Test.V1, yaml.replace("2026-12-18", "2026-12-19"));
        assertFalse(later.md.contains("within 14 days"), later.md);
        assertEquals(List.of(), later.config().get("expiringSoon"));
    }

    // ------------------------------------------------------------------ unused rules

    @Test
    void rulesThatMatchNothingAreListedAsUnused() throws Exception {
        Out o = compare(GoldenV1Test.V1, """
                version: 1
                ignore:
                  - endpoint: "GET /api/nothing"
                  - path: "$.amount"
                accept:
                  - id: f-0000000000000000
                    reason: r
                    expires: 2027-01-01
                redact:
                  - field: "no_such_field"
                  - field: "item"
                unordered:
                  - path: "$.nothing"
                """);
        assertTrue(o.md.contains("## Unused rules\n\nThese `.seismo.yml` rules matched nothing in this comparison.\n\n"
                + "- `ignore[0]` (line 3)\n- `accept[0]` (line 6)\n- `redact[0]` (line 10)\n- `unordered[0]` (line 13)\n"),
                o.md);
        List<String> unused = new ArrayList<>();
        for (Object r : list(o.config().get("unusedRules"))) {
            unused.add((String) Json.object(r).get("rule"));
        }
        assertEquals(List.of("ignore[0]", "accept[0]", "redact[0]", "unordered[0]"), unused);
        assertStrict(o);
    }

    // ------------------------------------------------------------------ unordered

    @Test
    void unorderedArraysIgnoreOrderButNotContent() throws Exception {
        Path sides = copy(GoldenV1Test.V1, "B", r -> {
            Map<String, Object> v = Json.object(r.get("value"));
            if (v != null && "GET /api/orders".equals(v.get("endpoint"))) {
                Map<String, Object> body = Json.object(v.get("responseBody"));
                List<Object> list = new ArrayList<>(list(Json.parse((String) body.get("text"))));
                Collections.reverse(list);
                body.put("text", Json.write(list));
            }
            return r;
        });
        Out plain = compare(sides, null);
        assertTrue(plain.findings().stream().anyMatch(f -> "$[0].id".equals(f.get("path"))), "order shows as values");
        Out o = compare(sides, "version: 1\nunordered:\n  - endpoint: \"GET /api/orders\"\n    path: \"$\"\n");
        List<Map<String, Object>> list = o.findings().stream()
                .filter(f -> "GET /api/orders".equals(f.get("endpoint"))).toList();
        // the reordered pen order is no change; the book order (12.50 → 12.5) differs, so it is removed and added
        assertEquals(List.of("removed $[0]", "added $[1]"),
                list.stream().map(f -> f.get("kind") + " " + f.get("path")).toList(), list.toString());
        assertEquals("array compared without order", list.get(0).get("note"));
        assertEquals(List.of(), o.config().get("unusedRules"));
        assertEquals(4, o.findings().size() - list.size(), "the other endpoints are compared as before");
    }

    // ------------------------------------------------------------------ redaction

    @Test
    void redactedValuesNeverAppearInFindingsJsonReportMdReportHtmlOrShow() throws Exception {
        Out o = compare(GoldenV1Test.V1, """
                version: 1
                redact:
                  - path: "$.amount"
                  - path: "$[*].amount"
                  - field: "item"
                """);
        // step 2b: report.html is in the grep too
        String html = Files.readString(o.dir.resolve("report.html"), StandardCharsets.UTF_8);
        assertTrue(html.contains(ReportHtml.esc(Redactor.REDACTED)), "report.html shows the redacted values");
        StringBuilder all = new StringBuilder(o.json).append(o.md).append(html);
        for (Map<String, Object> f : o.findings()) {
            assertEquals(Redactor.REDACTED, f.get("before"));
            GoldenV1Test.Shown s = GoldenV1Test.show("--out", o.dir.toString(), "--id", (String) f.get("id"),
                    "--base", GoldenV1Test.V1.resolve("A").toString(), "--base-repeat",
                    GoldenV1Test.V1.resolve("A2").toString(), "--candidate", GoldenV1Test.V1.resolve("B").toString());
            assertEquals(0, s.exit(), s.text());
            all.append(s.text());
        }
        // "pen" only in quotes (bare, it is part of ordinary words); the rest are distinctive as they are
        for (String secret : List.of("12.5", "1.20", "3.40", "book", "\"pen\"", "\\\"pen\\\"", "cup")) {
            assertFalse(all.toString().contains(secret), secret + " appears in an output");
        }
        assertTrue(all.toString().contains(Redactor.REDACTED));
        assertEquals(3, list(o.config().get("redact")).size(), "recorded for seismo show");
    }

    static final String EMAIL = "jane.doe@example.com";
    static final String JWT = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJqYW5lIn0.c2lnbmF0dXJlLXNlY3JldA";
    static final String QUERY_SECRET = "s3cretKey42";

    @Test
    void unmatchedRequestPathsAndQueriesAreRedactedInEveryOutput() throws Exception {
        // step 2b″: GET /api/orders/{id} becomes an unmatched request whose raw path holds an email and a JWT
        Path to = tmp.resolve("unmatched");
        for (String s : List.of("A", "A2", "B")) {
            Files.createDirectories(to.resolve(s));
            Path from = GoldenV1Test.V1.resolve(s);
            Files.copy(from.resolve("manifest.json"), to.resolve(s).resolve("manifest.json"));
            List<String> out = new ArrayList<>();
            for (String l : Files.readAllLines(from.resolve("observations.jsonl"))) {
                Map<String, Object> r = Json.object(Json.parse(l));
                Map<String, Object> v = Json.object(r.get("value"));
                if ("http.exchange".equals(r.get("kind")) && "GET /api/orders/{id}".equals(v.get("endpoint"))) {
                    String raw = "/api/users/" + EMAIL + "/token/" + JWT + "/orders/"
                            + ((String) v.get("uri")).replaceFirst("^.*/", "");
                    String ep = "GET UNMATCHED " + raw;
                    v.put("pathPattern", null);
                    v.put("endpoint", ep);
                    v.put("uri", raw);
                    v.put("query", "api_key=" + QUERY_SECRET + "&page=2");
                    r.put("key", ((String) r.get("key")).replace("GET /api/orders/{id}", ep));
                }
                out.add(Json.write(r));
            }
            Files.writeString(to.resolve(s).resolve("observations.jsonl"), String.join("\n", out) + "\n");
        }
        Out o = compare(to, null);
        Out again = compare(to, null);
        String html = Files.readString(o.dir.resolve("report.html"), StandardCharsets.UTF_8);
        StringBuilder all = new StringBuilder(o.json).append(o.md).append(html);
        List<Map<String, Object>> unmatched = o.findings().stream()
                .filter(f -> f.get("endpoint") != null && ((String) f.get("endpoint")).contains("UNMATCHED")).toList();
        assertFalse(unmatched.isEmpty(), "the edited endpoint still has findings");
        for (Map<String, Object> f : unmatched) {
            assertTrue(((String) f.get("endpoint")).matches("GET UNMATCHED /api/users/<redacted>/token/<redacted>/orders/\\d+"),
                    (String) f.get("endpoint"));
            assertTrue(((String) f.get("key")).contains("| GET UNMATCHED /api/users/<redacted>/token/<redacted>/"),
                    (String) f.get("key"));
            GoldenV1Test.Shown s = GoldenV1Test.show("--out", o.dir.toString(), "--id", (String) f.get("id"),
                    "--base", to.resolve("A").toString(), "--base-repeat", to.resolve("A2").toString(),
                    "--candidate", to.resolve("B").toString());
            assertEquals(0, s.exit(), s.text());
            assertTrue(s.text().contains("api_key=<redacted>&page=2"), s.text());
            all.append(s.text());
        }
        assertEquals(o.findings().stream().map(f -> f.get("id")).toList(),
                again.findings().stream().map(f -> f.get("id")).toList(), "the same input gives the same ids");
        for (String secret : List.of(EMAIL, "jane.doe", JWT, "eyJhbGciOiJIUzI1NiJ9", QUERY_SECRET)) {
            assertFalse(all.toString().contains(secret), secret + " appears in an output");
        }
        assertTrue(html.matches("(?s).*GET /api/users/&lt;redacted&gt;/token/&lt;redacted&gt;/orders/\\d+ \\(no route matched\\).*"));
    }

    @Test
    void pathAndQueryRulesFollowTheFieldNameRulesPlusShapes() throws Exception {
        Redactor rd = Redactor.DEFAULT;
        assertEquals("/api/reset-token/<redacted>/x", rd.redactPath("/api/reset-token/abc123/x"),
                "a segment after a sensitive name");
        assertEquals("/api/users/<redacted>", rd.redactPath("/api/users/jane%40example.com"), "percent-encoded email");
        assertEquals("/api/orders/42", rd.redactPath("/api/orders/42"));
        assertEquals("/", rd.redactPath("/"));
        assertEquals("password=<redacted>&q=shoes&x", rd.redactQuery("password=hunter2&q=shoes&x"));
        assertEquals("next=<redacted>", rd.redactQuery("next=" + JWT), "a JWT under any name");
        assertEquals("/a?apiKey=<redacted>", rd.redactUri("/a?apiKey=1"));
        assertEquals("POST UNMATCHED /api/session/<redacted>", rd.redactUnmatched("POST UNMATCHED /api/session/" + JWT));
        assertEquals("GET /api/users/{login}", rd.redactUnmatched("GET /api/users/{login}"), "route patterns as is");
        assertNull(rd.redactUnmatched(null));
        Redactor custom = new Redactor(SeismoConfig.load("version: 1\nredact:\n  - field: tenant\n", "t",
                java.time.LocalDate.of(2026, 12, 5)).redact);
        assertEquals("/api/tenant/<redacted>/items", custom.redactPath("/api/tenant/acme/items"),
                "a config field rule names a path segment too");
        assertEquals("/api/tenant/acme/items", rd.redactPath("/api/tenant/acme/items"));
    }

    @Test
    void showFailsClosedWhenTheRecordedRedactRulesCannotBeRead() throws Exception {
        Out o = compare(GoldenV1Test.V1, "version: 1\nredact:\n  - field: item\n");
        Path out = o.dir;
        Files.writeString(out.resolve("findings.json"), o.json.replace("\"field\": \"item\"", "\"field\": 7"));
        Args.UsageException e = org.junit.jupiter.api.Assertions.assertThrows(Args.UsageException.class,
                () -> GoldenV1Test.show("--out", out.toString(), "--id", "f-303fb8f7134eb831", "--base",
                        GoldenV1Test.V1.resolve("A").toString(), "--base-repeat", GoldenV1Test.V1.resolve("A2").toString(),
                        "--candidate", GoldenV1Test.V1.resolve("B").toString()));
        assertTrue(e.getMessage().contains("refusing to print records"), e.getMessage());
    }

    // ------------------------------------------------------------------ head-only (seismo diff decides; see DiffConfigTest)

    @Test
    void aHeadOnlyConfigIsNotAppliedAndTheReportSaysSo() throws Exception {
        Path out = tmp.resolve("head-only");
        Main.compare(GoldenV1Test.V1.resolve("A"), GoldenV1Test.V1.resolve("A2"), GoldenV1Test.V1.resolve("B"), out,
                "regression", Policy.headOnly());
        String md = Files.readString(out.resolve("report.md"));
        assertTrue(md.contains("> config found on head only; merge it first to apply."), md);
        Map<String, Object> config = Json.object(GoldenV1Test.json(out.resolve("findings.json")).get("config"));
        assertEquals("head-only", config.get("status"));
        assertEquals(Policy.HEAD_ONLY_MESSAGE, config.get("message"));
        assertEquals(5, GoldenV1Test.findings(GoldenV1Test.json(out.resolve("findings.json"))).stream()
                .filter(f -> f.get("policy") == null).count());
    }

    // ------------------------------------------------------------------ helpers

    record Out(Path dir, int exit, String json, String md, Map<String, Object> root) {
        List<Map<String, Object>> findings() {
            return GoldenV1Test.findings(root);
        }

        Map<String, Object> config() {
            return Json.object(root.get("config"));
        }

        String verdict() {
            return (String) root.get("verdict");
        }

        Map<String, Object> byId(String id) {
            return findings().stream().filter(f -> id.equals(f.get("id"))).findFirst().orElseThrow();
        }
    }

    private int runs;

    Out compare(Path sides, String yaml) throws Exception {
        Path dir = tmp.resolve("out" + runs++);
        Path cfg = null;
        if (yaml != null) {
            cfg = tmp.resolve("cfg" + runs).resolve("seismo.yml");
            Files.createDirectories(cfg.getParent());
            Files.writeString(cfg, yaml);
        }
        int exit = Main.compare(sides.resolve("A"), sides.resolve("A2"), sides.resolve("B"), dir, "regression", cfg);
        String json = Files.readString(dir.resolve("findings.json"), StandardCharsets.UTF_8);
        return new Out(dir, exit, json, Files.readString(dir.resolve("report.md"), StandardCharsets.UTF_8),
                Json.object(Json.parse(json)));
    }

    @SuppressWarnings("unchecked")
    static List<Object> list(Object o) {
        return (List<Object>) o;
    }

    static void assertStrict(Out o) {
        assertEquals(List.of(), ProtocolSchemas.errors(ProtocolSchemas.strict(Doc.FINDINGS), o.json));
    }

    /** A copy of the three sides with every record of {@code side} passed through {@code edit}. */
    Path copy(Path from, String side, UnaryOperator<Map<String, Object>> edit) throws Exception {
        Path to = tmp.resolve("sides" + runs++);
        for (String s : List.of("A", "A2", "B")) {
            Files.createDirectories(to.resolve(s));
            Files.copy(from.resolve(s).resolve("manifest.json"), to.resolve(s).resolve("manifest.json"));
            List<String> lines = Files.readAllLines(from.resolve(s).resolve("observations.jsonl"));
            if (s.equals(side)) {
                List<String> edited = new ArrayList<>();
                for (String l : lines) {
                    edited.add(Json.write(edit.apply(Json.object(Json.parse(l)))));
                }
                lines = edited;
            }
            Files.writeString(to.resolve(s).resolve("observations.jsonl"), String.join("\n", lines) + "\n");
        }
        try (Stream<Path> s = Files.list(to)) {
            assertEquals(3, s.count());
        }
        return to;
    }

    static Map<String, Object> outcome(Map<String, Object> r, String method, String status) {
        if ("test.outcome".equals(r.get("kind")) && ((String) r.get("testId")).endsWith("[method:" + method + "]")) {
            Json.object(r.get("value")).put("status", status);
        }
        return r;
    }
}
