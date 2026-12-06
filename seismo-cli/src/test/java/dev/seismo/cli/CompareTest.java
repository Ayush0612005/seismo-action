package dev.seismo.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.seismo.cli.Finding.Label;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CompareTest {

    @TempDir
    Path tmp;

    /** Builds one side's observations.jsonl. */
    final class Side {
        final List<String> lines = new ArrayList<>();
        final String name;

        Side(String name) {
            this.name = name;
        }

        Side test(String test, String status) {
            Map<String, Object> v = new LinkedHashMap<>();
            v.put("status", status);
            v.put("parallelConfigured", false);
            return add("test.outcome", id(test), id(test), v);
        }

        /** The whole test class failed (e.g. context did not start): container outcome, no test outcomes. */
        Side failedClass() {
            Map<String, Object> v = new LinkedHashMap<>();
            v.put("status", "FAILED");
            v.put("parallelConfigured", false);
            v.put("container", true);
            return add("test.outcome", CLASS_ID, CLASS_ID, v);
        }

        Side exchange(String test, String endpoint, int status, String contentType, String body) {
            return exchange(test, endpoint, status, contentType, body, "filter");
        }

        Side exchange(String test, String endpoint, int status, String contentType, String body, String capture) {
            Map<String, Object> v = new LinkedHashMap<>();
            v.put("capture", capture);
            v.put("method", endpoint.split(" ")[0]);
            v.put("endpoint", endpoint);
            v.put("dispatch", "REQUEST");
            v.put("status", new Json.Num(Integer.toString(status)));
            v.put("parallelConfigured", false);
            Map<String, Object> headers = new LinkedHashMap<>();
            headers.put("Content-Type", List.of(contentType));
            headers.put("Date", List.of("Wed, 02 Dec 2026 0" + lines.size() + ":00:00 GMT"));
            v.put("responseHeaders", headers);
            Map<String, Object> b = new LinkedHashMap<>();
            b.put("contentType", contentType);
            b.put("sha256", Integer.toHexString(body.hashCode()));
            b.put("json", contentType.contains("json"));
            b.put("text", body);
            v.put("responseBody", b);
            return add("http.exchange", id(test), id(test) + " | " + endpoint + " | 0", v);
        }

        Side endpoints(String... e) {
            Map<String, Object> v = new LinkedHashMap<>();
            v.put("bootVersion", "x");
            v.put("endpoints", List.of(e));
            return add("http.mappings", null, "http.mappings", v);
        }

        private Side add(String kind, String testId, String key, Map<String, Object> v) {
            Map<String, Object> o = new LinkedHashMap<>();
            o.put("schema", "seismo.observation/v1");
            o.put("kind", kind);
            o.put("seq", new Json.Num(Integer.toString(lines.size() + 1)));
            o.put("testId", testId);
            o.put("key", key);
            o.put("value", v);
            lines.add(Json.write(o));
            return this;
        }

        Observations load() throws Exception {
            Path dir = Files.createDirectories(tmp.resolve(name));
            Files.write(dir.resolve("observations.jsonl"), lines, StandardCharsets.UTF_8);
            Files.writeString(dir.resolve("manifest.json"), "{\"build\":\"ok\",\"commit\":\"abc\"}");
            return Observations.load(dir);
        }
    }

    static final String CLASS_ID = "[engine:junit-jupiter]/[class:x.OrderTest]";

    static String id(String test) {
        return CLASS_ID + "/[method:" + test + "()]";
    }

    private static final String ORDER = "{\"id\":1,\"amount\":12.50,\"createdAt\":\"2026-01-01T10:00:00Z\","
            + "\"seq\":%d,\"password\":\"hunter2\"}";

    private Side baseline(String name, int seq) {
        return new Side(name).endpoints("GET /api/orders/{id}", "GET /api/orders")
                .test("get", "SUCCESSFUL")
                .exchange("get", "GET /api/orders/{id}", 200, "application/json", String.format(ORDER, seq));
    }

    @Test
    void sameBehaviorGivesNoFindingsAndDateHeaderIsIgnored() throws Exception {
        Compare.Result r = Compare.compare(baseline("A", 1).load(), baseline("A2", 1).load(),
                baseline("B", 1).test("extra", "SUCCESSFUL").load());
        assertEquals(List.of(), r.findings());
        assertEquals(1, r.noise().compared());
        assertEquals(0, r.noise().differing());
    }

    @Test
    void valueThatDiffersBetweenAAndA2IsNoiseNotAFinding() throws Exception {
        Compare.Result r = Compare.compare(baseline("A", 1).load(), baseline("A2", 2).load(),
                baseline("B", 3).load());
        assertTrue(r.findings().isEmpty(), r.findings().toString());
        assertEquals(1, r.noiseSuppressed());
        assertEquals(1, r.noise().differing());
    }

    @Test
    void aRemovedFieldWhoseValueIsNoisyIsStillAFindingUnlessAOrA2LackedIt() throws Exception {
        // E2E 5 Dec 2026 (clubhub): $.instance holds a random slug on one endpoint; its removal on the candidate was
        // reported as inconclusive although A and A′ both had the field
        String noSeq = "{\"id\":1,\"amount\":12.50,\"createdAt\":\"2026-01-01T10:00:00Z\",\"password\":\"hunter2\"}";
        Side b = new Side("B").endpoints("GET /api/orders/{id}", "GET /api/orders").test("get", "SUCCESSFUL")
                .exchange("get", "GET /api/orders/{id}", 200, "application/json", noSeq);
        Compare.Result r = Compare.compare(baseline("A", 1).load(), baseline("A2", 2).load(), b.load());
        assertEquals(1, r.findings().size(), r.findings().toString());
        Finding f = r.findings().get(0);
        assertEquals("$.seq", f.path());
        assertEquals("removed", f.kind());
        assertEquals(Label.BREAKING, f.label());
        assertTrue(f.note().contains("A and A′ both had it"), f.note());
        // A′ itself lacked the field: whether it is there is not stable, so its removal cannot be judged
        Side a2 = new Side("A2b").endpoints("GET /api/orders/{id}", "GET /api/orders").test("get", "SUCCESSFUL")
                .exchange("get", "GET /api/orders/{id}", 200, "application/json", noSeq);
        Side b2 = new Side("B2").endpoints("GET /api/orders/{id}", "GET /api/orders").test("get", "SUCCESSFUL")
                .exchange("get", "GET /api/orders/{id}", 200, "application/json", noSeq);
        Compare.Result r2 = Compare.compare(baseline("A3", 1).load(), a2.load(), b2.load());
        assertEquals(Label.INCONCLUSIVE, r2.findings().get(0).label(), r2.findings().toString());
    }

    @Test
    void theSameListItemsInADifferentOrderInsideATextAreNoise() throws Exception {
        // E2E 5 Dec 2026 (clubhub): "Allowed file types: ..." built from a HashSet; A and A′ agreed by chance
        assertTrue(Compare.sameItemsReordered("Allowed file types: image/jpeg, image/png, image/webp",
                "Allowed file types: image/png, image/jpeg, image/webp"));
        assertTrue(Compare.sameItemsReordered("Allowed file types: image/webp, image/png, image/jpeg",
                "Allowed file types: image/png, image/jpeg, image/webp"));
        assertTrue(Compare.sameItemsReordered("roles a,b", "roles b,a"));
        assertFalse(Compare.sameItemsReordered("Alice owes Bob", "Bobby owes Ali"), "no list");
        assertFalse(Compare.sameItemsReordered("Alice owes Bob 5", "Bob owes Alice 5"), "words swapped, no list");
        assertFalse(Compare.sameItemsReordered("types: a, b, c", "types: a, b, d"), "an item changed");
        assertFalse(Compare.sameItemsReordered("types: a, b", "types: a, b"), "equal");
        assertFalse(Compare.sameItemsReordered("x: a, b.", "y: b, a."), "the text around the list changed");
        assertFalse(Compare.sameItemsReordered(1, 2));
        String msg = "{\"detail\":\"types: %s\"}";
        Function<String, Side> side = n -> new Side(n).endpoints("POST /api/f").test("up", "SUCCESSFUL")
                .exchange("up", "POST /api/f", 400, "application/json", String.format(msg,
                        n.equals("B") ? "png, jpeg, webp" : "jpeg, png, webp"));
        Compare.Result r = Compare.compare(side.apply("A").load(), side.apply("A2").load(), side.apply("B").load());
        assertTrue(r.findings().isEmpty(), r.findings().toString());
        assertEquals(1, r.noiseSuppressed());
    }

    @Test
    void whatACallReturnedAfterItsTestStartedFailingIsInconclusive() throws Exception {
        // E2E 5 Dec 2026 (repomind): McpServerIT failed on the candidate; its later calls looked like header changes
        Side b = new Side("B").endpoints("GET /api/orders/{id}", "GET /api/orders").test("get", "FAILED")
                .exchange("get", "GET /api/orders/{id}", 200, "application/json", String.format(ORDER, 7));
        Compare.Result r = Compare.compare(baseline("A", 1).load(), baseline("A2", 1).load(), b.load());
        Finding test = r.findings().stream().filter(f -> "test".equals(f.category())).findFirst().orElseThrow();
        assertEquals(Label.REGRESSION, test.label());
        Finding body = r.findings().stream().filter(f -> "body".equals(f.category())).findFirst().orElseThrow();
        assertEquals(Label.INCONCLUSIVE, body.label(), body.toString());
        assertTrue(body.note().contains("did not succeed on the candidate"), body.note());
    }

    @Test
    void theSameChangeInEveryElementOfAListIsOneFinding() throws Exception {
        // E2E 5 Dec 2026 (repomind): one renamed field in lists of 50 repositories was 301 findings
        Function<String, Side> side = n -> {
            String f = n.equals("B") ? "branch" : "defaultBranch";
            String list = "[" + String.join(",", java.util.Collections.nCopies(3, "{\"id\":1,\"" + f + "\":\"main\"}")) + "]";
            return new Side(n).endpoints("GET /api/repos").test("list", "SUCCESSFUL")
                    .exchange("list", "GET /api/repos", 200, "application/json", list);
        };
        Compare.Result r = Compare.compare(side.apply("A").load(), side.apply("A2").load(), side.apply("B").load());
        assertEquals(2, r.findings().size(), r.findings().toString());
        Finding removed = r.findings().stream().filter(f -> "removed".equals(f.kind())).findFirst().orElseThrow();
        assertEquals("$[0].defaultBranch", removed.path());
        assertEquals(Label.BREAKING, removed.label());
        assertTrue(removed.note().contains("3 elements") && removed.note().contains("$[*].defaultBranch"),
                removed.note());
        // different changes in different elements stay separate findings
        assertEquals(2, Compare.perElementOnce(List.of(
                new JsonDiff.Change("$[0].a", JsonDiff.Kind.VALUE, 1, 2),
                new JsonDiff.Change("$[1].a", JsonDiff.Kind.REMOVED, 1, null))).size());
    }

    @Test
    void aNumberInAFieldNamedLikeADurationIsNoise() throws Exception {
        // E2E 5 Dec 2026 (repomind): $.latencyMs 2011 vs 2010; A and A′ agreed by chance
        Json.Num one = new Json.Num("1");
        Json.Num two = new Json.Num("2");
        for (String p : List.of("$.latencyMs", "$.latestJob.elapsedSeconds", "$.durationMillis", "$[0].tookMs",
                "$.stats.responseTime", "$.uptime")) {
            assertTrue(Compare.isDuration(p, one, two), p);
        }
        for (String p : List.of("$.timeoutMs", "$.ttlSeconds", "$.count", "$.maxRetries", "$.amount")) {
            assertFalse(Compare.isDuration(p, one, two), p);
        }
        assertFalse(Compare.isDuration("$.latency", "fast", "slow"), "numbers only");
        String body = "{\"latencyMs\":%s}";
        Function<String, Side> side = n -> new Side(n).endpoints("GET /api/a").test("a", "SUCCESSFUL")
                .exchange("a", "GET /api/a", 200, "application/json", String.format(body, n.equals("B") ? 2010 : 2011));
        Compare.Result r = Compare.compare(side.apply("A").load(), side.apply("A2").load(), side.apply("B").load());
        assertTrue(r.findings().isEmpty(), r.findings().toString());
        assertEquals(1, r.noiseSuppressed());
    }

    @Test
    void withoutRepeatTheSameDifferenceIsReported() throws Exception {
        Compare.Result r = Compare.compare(baseline("A", 1).load(), null, baseline("B", 3).load());
        assertEquals(1, r.findings().size());
        assertEquals(Label.CHANGED, r.findings().get(0).label());
        assertFalse(r.repeatAvailable());
    }

    @Test
    void typeAndTimestampFormatChangesAreBreakingStatus5xxIsRegression() throws Exception {
        Side b = new Side("B").endpoints("GET /api/orders/{id}", "GET /api/orders")
                .test("get", "SUCCESSFUL").test("list", "SUCCESSFUL")
                .exchange("get", "GET /api/orders/{id}", 200, "application/json",
                        "{\"id\":1,\"amount\":\"12.50\",\"createdAt\":\"2026-01-01T10:00:00+00:00\",\"seq\":1,"
                                + "\"password\":\"hunter3\"}")
                .exchange("list", "GET /api/orders", 500, "application/json", "{}");
        Side a = baseline("A", 1).test("list", "SUCCESSFUL")
                .exchange("list", "GET /api/orders", 200, "application/json", "[]");
        Side a2 = baseline("A2", 1).test("list", "SUCCESSFUL")
                .exchange("list", "GET /api/orders", 200, "application/json", "[]");
        Compare.Result r = Compare.compare(a.load(), a2.load(), b.load());

        List<String> got = r.findings().stream()
                .map(f -> f.label() + " " + f.category() + " " + (f.path() == null ? "" : f.path()) + " " + f.kind())
                .toList();
        assertTrue(got.contains("REGRESSION status  changed"), got.toString());
        assertTrue(got.contains("BREAKING body $.amount type"), got.toString());
        assertTrue(got.contains("BREAKING body $.createdAt format"), got.toString());
        assertTrue(got.contains("CHANGED body $.password value"), got.toString());
        assertEquals(Label.REGRESSION, r.findings().get(0).label(), "most severe first");
    }

    @Test
    void failingCandidateTestIsRegressionAndFlakyTestMakesItsFindingsInconclusive() throws Exception {
        Side a = baseline("A", 1).test("flaky", "SUCCESSFUL").test("solid", "SUCCESSFUL")
                .exchange("flaky", "GET /api/orders", 200, "application/json", "[1]");
        Side a2 = baseline("A2", 1).test("flaky", "FAILED").test("solid", "SUCCESSFUL")
                .exchange("flaky", "GET /api/orders", 200, "application/json", "[1]");
        Side b = baseline("B", 1).test("flaky", "SUCCESSFUL").test("solid", "FAILED")
                .exchange("flaky", "GET /api/orders", 200, "application/json", "[2]");
        Compare.Result r = Compare.compare(a.load(), a2.load(), b.load());
        List<String> got = r.findings().stream()
                .map(f -> f.label() + " " + f.category() + " " + Report.shortTest(f.testId())).toList();
        assertEquals(List.of("REGRESSION test OrderTest#solid()", "INCONCLUSIVE body OrderTest#flaky()"), got);
    }

    @Test
    void testClassFailingOnBaselineMakesItsCandidateCallsInconclusiveNotNewBehavior() throws Exception {
        Side a = new Side("A").endpoints("GET /api/orders/{id}").failedClass();
        Side a2 = new Side("A2").endpoints("GET /api/orders/{id}").failedClass();
        Observations b = baseline("B", 1).load();
        Compare.Result r = Compare.compare(a.load(), a2.load(), b);
        List<String> got = r.findings().stream().map(f -> f.label() + " " + f.category() + " " + f.kind()).toList();
        assertTrue(got.contains("CHANGED test-class recovered"), got.toString());
        assertTrue(got.contains("INCONCLUSIVE call added"), got.toString());
        assertFalse(got.contains("CHANGED call added"), got.toString());
        String md = Report.markdown("verdict", r, a.load(), a2.load(), b);
        assertTrue(md.contains("Baseline problem: 1 test class"), md);
        assertTrue(md.contains("| Test classes that failed as a whole | 1 | 0 |"), md);
    }

    @Test
    void testClassFailingOnlyOnCandidateIsRegression() throws Exception {
        Side b = new Side("B").endpoints("GET /api/orders/{id}").failedClass();
        Compare.Result r = Compare.compare(baseline("A", 1).load(), baseline("A2", 1).load(), b.load());
        List<String> got = r.findings().stream().map(f -> f.label() + " " + f.category() + " " + f.kind()).toList();
        assertTrue(got.contains("REGRESSION test-class failed"), got.toString());
        assertEquals("OrderTest", Report.shortTest(CLASS_ID));
    }

    @Test
    void registeredEndpointsWithoutAnyExchangeAreReportedAsNotObserved() throws Exception {
        Observations a = new Side("A").endpoints("GET /api/orders/{id}").test("get", "SUCCESSFUL").load();
        Observations b = new Side("B").endpoints("GET /api/orders/{id}").test("get", "SUCCESSFUL").load();
        String md = Report.markdown("verdict", Compare.compare(a, null, b), a, null, b);
        assertTrue(md.contains("> Not observed: the baseline registered 1 endpoints"), md);
    }

    @Test
    void capturePathIsEvidenceNotBehavior() throws Exception {
        Side b = new Side("B").endpoints("GET /api/orders/{id}", "GET /api/orders").test("get", "SUCCESSFUL")
                .exchange("get", "GET /api/orders/{id}", 200, "application/json", String.format(ORDER, 1), "mockmvc");
        Compare.Result r = Compare.compare(baseline("A", 1).load(), baseline("A2", 1).load(), b.load());
        assertEquals(List.of(), r.findings(), "filter on the baseline, MockMvc handler on the candidate: same behavior");
    }

    private Side bodies(String name, String... bodies) {
        Side s = new Side(name).endpoints("POST /api/login");
        for (int i = 0; i < bodies.length; i++) {
            s.test("t" + i, "SUCCESSFUL").exchange("t" + i, "POST /api/login", 401, "application/json", bodies[i]);
        }
        return s;
    }

    @Test
    void collapsedSubtreesKeepLabelsRedactionAndAreGroupedOnlyWithTheSameShape() throws Exception {
        String before = "{\"token\":null,\"refreshToken\":null,\"userActive\":false,\"keep\":{\"x\":1,\"password\":\"p\"}}";
        String[] a = {before, before, "{\"errors\":[1,2]}", "{\"meta\":{}}"};
        String[] b = {"{\"code\":\"NOT_ACTIVE\",\"status\":401}", "{\"message\":\"m\",\"status\":401}",
                "{\"errors\":[]}", "{\"meta\":{\"page\":0,\"size\":1}}"};
        Compare.Result r = Compare.compare(bodies("A", a).load(), bodies("A2", a).load(), bodies("B", b).load());
        List<String> got = r.findings().stream().map(f -> f.label() + " " + f.path() + " " + f.kind()).sorted().toList();
        assertEquals(List.of("BREAKING $ replaced", "BREAKING $ replaced", "BREAKING $.errors removed",
                "CHANGED $.meta added"), got);

        String md = Report.markdown("v", r, bodies("A", a).load(), null, bodies("B", b).load());
        assertTrue(md.contains("body replaced `$` (no field in common; removed 4: keep, refreshToken, token, userActive;"
                + " added 2: code, status)"), md);
        assertTrue(md.contains("added 2: message, status)"), "different shapes are separate rows: " + md);
        assertTrue(md.contains("body removed `$.errors` (all 2 elements removed; array now empty)"), md);
        assertTrue(md.contains("body added `$.meta` (object was empty; 2 fields added: page, size)"), md);
        assertFalse(md.contains("\\\"p\\\"") || md.contains(":\"p\""), "a secret nested in a collapsed value is redacted: " + md);
        assertTrue(md.contains("<redacted>"), md);

        String json = Report.findingsJson("v", 0, r, bodies("A", a).load(), bodies("B", b).load());
        assertTrue(json.contains("\"replaced\""), json);
        assertTrue(json.contains("removed 4: keep, refreshToken, token, userActive"), "every field name is in the note");
    }

    @Test
    void reportIsIdenticalAcrossRepeatedComparisons() throws Exception {
        String[] a = {"{\"e\":{\"b\":1,\"a\":2},\"k\":{\"x\":1,\"y\":2}}"};
        String[] b = {"{\"e\":{},\"k\":{\"x\":3,\"y\":2,\"z\":1}}"};
        String first = null;
        for (int i = 0; i < 5; i++) {
            Observations oa = bodies("A" + i, a).load();
            Observations ob = bodies("B" + i, b).load();
            String md = Report.markdown("v", Compare.compare(oa, null, ob), oa, null, ob);
            if (first == null) {
                first = md;
            }
            assertEquals(first, md);
        }
        assertTrue(first.contains("body removed `$.e` (all 2 fields removed; object now empty: a, b)"), first);
        assertTrue(first.contains("body value `$.k.x`") && first.contains("body added `$.k.z`"), first);
    }

    @Test
    void setLikeHeadersCompareAsSets() {
        assertEquals(Compare.headerShape("allow", List.of("GET, POST")), Compare.headerShape("allow", List.of("POST,GET")));
        assertEquals(Compare.headerShape("location", List.of("/a/48ac1ad5-76a4-4325-9373-eb7c448ff49d")),
                Compare.headerShape("location", List.of("/a/738ec0ca-199c-4c00-8db0-6c9f546fe992")));
    }

    @Test
    void rateLimitCountersAreMaskedButLimitsAreNot() {
        // E2E 5 Dec 2026 (clubhub, springdoc bump): x-ratelimit-remaining 2998 vs 2996 was reported as a change
        assertEquals(Compare.headerShape("x-ratelimit-remaining", List.of("2998")),
                Compare.headerShape("x-ratelimit-remaining", List.of("2996")));
        assertEquals(Compare.headerShape("retry-after", List.of("30")), Compare.headerShape("retry-after", List.of("7")));
        assertEquals(Compare.headerShape("ratelimit", List.of("\"default\";r=50;t=30")),
                Compare.headerShape("ratelimit", List.of("\"default\";r=12;t=4")));
        assertNotEquals(Compare.headerShape("ratelimit", List.of("\"default\";r=50;t=30")),
                Compare.headerShape("ratelimit", List.of("\"burst\";r=50;t=30")), "the policy name still counts");
        assertNotEquals(Compare.headerShape("x-ratelimit-limit", List.of("3000")),
                Compare.headerShape("x-ratelimit-limit", List.of("300")), "a changed limit is a real change");
    }

    @Test
    void unmatchedPathsWithGeneratedIdsKeepOneNameAndSeparateCalls() {
        // E2E 5 Dec 2026 (clubhub): PATCH /api/platform/tenants/<random uuid>/plan, rejected before routing, became
        // "call added" + "call removed"
        String t = "[engine:junit-jupiter]/[class:x.T]/[method:m()]";
        Map<String, String> done = new java.util.HashMap<>();
        Map<String, Integer> calls = new java.util.HashMap<>();
        String k1 = Observations.unmatchedKey(t + " | PATCH UNMATCHED /api/t/385757a1-81ca-4f06-8984-5b83a2e10d2c/plan | 0",
                done, calls);
        String k2 = Observations.unmatchedKey(t + " | PATCH UNMATCHED /api/t/66cf73c8-0474-4176-844e-bb1253a63922/plan | 0",
                done, calls);
        assertEquals(t + " | PATCH UNMATCHED /api/t/<uuid>/plan | 0", k1);
        assertEquals(t + " | PATCH UNMATCHED /api/t/<uuid>/plan | 1", k2, "a second id in the same test stays a second call");
        assertEquals(k2 + " | error", Observations.unmatchedKey(t
                + " | PATCH UNMATCHED /api/t/66cf73c8-0474-4176-844e-bb1253a63922/plan | 0 | error", done, calls));
        // the other side, with other random ids, gets the same names
        Map<String, String> done2 = new java.util.HashMap<>();
        Map<String, Integer> calls2 = new java.util.HashMap<>();
        assertEquals(k1, Observations.unmatchedKey(t
                + " | PATCH UNMATCHED /api/t/0b2138a3-4d1d-43fe-a470-926533fe624e/plan | 0", done2, calls2));
        // no generated id: unchanged; short numbers stay significant
        assertEquals(t + " | GET UNMATCHED /api/x/5 | 2",
                Observations.unmatchedKey(t + " | GET UNMATCHED /api/x/5 | 2", done, calls));
        assertEquals("GET UNMATCHED /api/l/<n>", Observations.maskUnmatched("GET UNMATCHED /api/l/4823007530"));
        assertEquals("GET /api/x/{id}", Observations.maskUnmatched("GET /api/x/{id}"));
    }

    @Test
    void reportsRedactSensitiveFieldsAndNeverSaySafeToMerge() throws Exception {
        Observations a = baseline("A", 1).load();
        Observations b = baseline("B", 1).load();
        Side changed = new Side("B2").endpoints("GET /api/orders/{id}").test("get", "SUCCESSFUL")
                .exchange("get", "GET /api/orders/{id}", 200, "application/json",
                        "{\"user\":{\"email\":\"a@b.c\",\"name\":\"x\"},\"password\":\"hunter3\"}");
        Compare.Result r = Compare.compare(a, null, changed.load());
        String md = Report.markdown("verdict", r, a, null, b);
        String json = Report.findingsJson("verdict", 0, r, a, b);
        assertFalse(md.contains("hunter") || md.contains("a@b.c"), md);
        assertFalse(json.contains("hunter") || json.contains("a@b.c"), json);
        assertTrue(md.contains("<redacted>"), md);
        assertFalse(md.toLowerCase().contains("safe to merge\"") && !md.contains("never means"));
    }
}
