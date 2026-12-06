package dev.seismo.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code report.html} (step 2b): captured values are inert text, a strict CSP, no network, full values, the same
 * bytes for the same {@code findings.json}, and the same counts as {@code report.md}.
 */
class ReportHtmlTest {

    @TempDir
    Path tmp;

    /** Every tag the page may contain; anything else means captured text became markup. */
    static final Set<String> ALLOWED_TAGS = Set.of("html", "head", "meta", "title", "style", "body", "main", "h1",
            "h2", "h3", "p", "strong", "span", "div", "br", "table", "tr", "th", "td", "section", "header",
            "article", "code", "pre", "details", "summary", "label", "input", "ul", "li", "footer", "script", "mark");

    private static final Pattern TAG = Pattern.compile("<(/?)([a-zA-Z][a-zA-Z0-9]*)([^<>]*)>");

    static final String SCRIPT = "<script>alert(1)</script>";
    static final String IMG = "<img src=x onerror=alert(1)>";
    static final String SVG = "\"><svg onload=alert(1)>";
    static final String CLOSE = "</details></pre></td><script src=https://evil.example/x.js></script>";

    // ------------------------------------------------------------------ hostile input

    @Test
    void hostileCapturedValuesRenderAsInertText() {
        Map<String, Object> f = finding("breaking", "body", "GET /api/x" + SVG, "$.a['" + IMG + "']", SCRIPT, IMG);
        f.put("testId", "[engine:junit-jupiter]/[class:com.x.T]/[method:t" + CLOSE + "()]");
        f.put("note", "'onmouseover='alert(1)");
        f.put("repeat", SCRIPT);
        f.put("key", "GET /api/x" + SVG);
        Map<String, Object> ignored = finding("changed", "header", "GET /y", "x-h", "\"a\"", "\"b\"");
        ignored.put("policy", policy("ignored", "ignore[0]", "reason " + SCRIPT, null));
        Map<String, Object> root = root(List.of(f, ignored));
        root.put("verdict", "1 breaking " + SCRIPT);
        Map<String, Object> config = config("flag");
        config.put("unusedRules", List.of(ruleRef("accept[0]" + IMG, 4)));
        root.put("config", config);
        root.put("uncovered", List.of("GET /z" + SVG));
        root.put("dependencyChanges", List.of(Map.of("artifact", "g:a" + IMG, "change", "1 → 2" + SCRIPT)));
        root.put("inconclusive", null);

        String html = ReportHtml.render(root);

        assertEquals(1, count(html, "<script"), "only our own script element");
        assertFalse(html.contains("<img") || html.contains("<svg") || html.contains("<script src"), html);
        assertTrue(html.contains("&lt;script&gt;alert(1)&lt;/script&gt;"));
        assertTrue(html.contains("&lt;img src=x onerror=alert(1)&gt;"));
        assertTrue(html.contains("&quot;&gt;&lt;svg onload=alert(1)&gt;"));
        assertTrue(html.contains("&#39;onmouseover=&#39;alert(1)"));
        for (Matcher m = TAG.matcher(html); m.find();) {
            assertTrue(ALLOWED_TAGS.contains(m.group(2).toLowerCase()), "unexpected tag " + m.group());
            String attrs = m.group(3);
            assertFalse(Pattern.compile("(?i)\\son[a-z]+\\s*=").matcher(attrs).find(), "event handler: " + m.group());
            assertFalse(Pattern.compile("(?i)\\s(style|src|href|action|formaction|srcdoc)\\s*=").matcher(attrs).find(),
                    "attribute: " + m.group());
        }
        assertEquals(count(html, "<details"), count(html, "</details>"), "captured text closed no element");
        assertEquals(count(html, "<pre"), count(html, "</pre>"));
    }

    @Test
    void controlCharactersAreShownNotEmitted() {
        assertEquals("a\\u0000b\\u001bc\\u0085d", ReportHtml.esc("a\u0000b\u001bc\u0085d"));
        assertEquals("&amp;&lt;&gt;&quot;&#39;", ReportHtml.esc("&<>\"'"));
        assertEquals("x�y", ReportHtml.esc("x\uD800y"), "a lone surrogate is replaced");
        assertEquals("ok 😀", ReportHtml.esc("ok 😀"), "a surrogate pair is kept");
    }

    @Test
    void labelsBecomeClassesOnlyFromOurOwnList() {
        assertEquals("breaking", ReportHtml.labelClass("breaking"));
        assertEquals("other", ReportHtml.labelClass("x\" onclick=\"alert(1)"));
        assertEquals("other", ReportHtml.labelClass(null));
    }

    // ------------------------------------------------------------------ CSP, offline

    @Test
    void aStrictContentSecurityPolicyAllowsOnlyTheInlineStyleAndScriptByHash() throws Exception {
        String html = golden().html;
        assertTrue(html.contains("<meta http-equiv=\"Content-Security-Policy\" content=\"" + ReportHtml.CSP + "\">"));
        assertTrue(ReportHtml.CSP.startsWith("default-src 'none'; "));
        for (String d : List.of("img-src 'none'", "font-src 'none'", "connect-src 'none'", "object-src 'none'",
                "base-uri 'none'", "form-action 'none'", "frame-src 'none'")) {
            assertTrue(ReportHtml.CSP.contains(d), d);
        }
        assertFalse(ReportHtml.CSP.contains("unsafe-inline") || ReportHtml.CSP.contains("unsafe-eval")
                || ReportHtml.CSP.contains("http") || ReportHtml.CSP.contains("*"));
        String style = between(html, "<style>", "</style>");
        String script = between(html, "<script>", "</script>");
        assertEquals(ReportHtml.CSS, style);
        assertEquals(ReportHtml.JS, script);
        assertTrue(ReportHtml.CSP.contains("style-src '" + ReportHtml.sha256(style) + "'"));
        assertTrue(ReportHtml.CSP.contains("script-src '" + ReportHtml.sha256(script) + "'"));
        assertEquals(1, count(html, "<style"));
        assertEquals(1, count(html, "<script"));
        assertFalse(script.contains("innerHTML") || script.contains("outerHTML") || script.contains("eval")
                || script.contains("document.write") || script.contains("fetch") || script.contains("XMLHttpRequest"));
    }

    @Test
    void noExternalResourcesAndNoUrls() throws Exception {
        // captured values may contain URLs as escaped text (the header fixture does); markup, CSS and script never do
        for (String html : List.of(golden().html, header().html)) {
            for (String tag : List.of("<link", "<iframe", "<img", "<form", "<object", "<embed", "<base", "<a ")) {
                assertFalse(html.contains(tag), tag);
            }
            for (String code : List.of(between(html, "<style>", "</style>"), between(html, "<script>", "</script>"))) {
                for (String banned : List.of("http", "//", "@import", "@font-face", "url(")) {
                    assertFalse(code.contains(banned), banned);
                }
            }
            for (Matcher m = TAG.matcher(html); m.find();) {
                assertFalse(m.group(3).contains("//") || m.group(3).contains("http:") || m.group(3).contains("https:"),
                        "URL in a tag: " + m.group());
            }
            assertFalse(Pattern.compile("<[^>]*\\son[a-z]+=").matcher(html).find(), "no event handler in any tag");
        }
        assertTrue(header().html.contains("resource_metadata=\\&quot;http://localhost/"), "captured URL kept as text");
    }

    // ------------------------------------------------------------------ content

    @Test
    void longValuesAppearInFullAndAreFolded() {
        String longValue = "\"" + "x".repeat(300) + "-DIFFERENT-HERE\"";
        Map<String, Object> f = finding("changed", "header", "GET /api/account", "www-authenticate", "\"short\"",
                longValue);
        String html = ReportHtml.render(root(List.of(f)));
        assertTrue(text(html).contains(ReportHtml.esc(longValue)), "the full value, not a 120-character cut");
        assertTrue(html.contains("(" + longValue.length() + " characters; show all)"));
        assertTrue(html.contains("<details class=\"fold\">"));
    }

    @Test
    void eachActiveFindingOffersTheAssertionThatPinsTheBaseline() {
        Map<String, Object> f = finding("changed", "header", "GET /api/account", "cache-control", "\"no-store\"",
                "\"no-cache\"");
        String html = ReportHtml.render(root(List.of(f)));
        assertTrue(html.contains("Lock it in or accept it"), html);
        assertTrue(html.contains(ReportHtml.esc(".andExpect(header().string(\"cache-control\", \"no-store\"))")), html);
    }

    @Test
    void reportMdExcerptsShowTheFirstDifference() {
        String a = "\"" + "x".repeat(300) + "-old\"";
        String b = "\"" + "x".repeat(300) + "-new\"";
        String[] ex = Report.excerpts(a, b);
        assertTrue(ex[0].contains("-old") && ex[1].contains("-new"), ex[0] + " / " + ex[1]);
        assertTrue(ex[0].startsWith("…") && ex[0].length() <= 121 + 1);
        assertArrayEquals(new String[] {"\"a\"", "\"b\""}, Report.excerpts("\"a\"", "\"b\""));
        String[] added = Report.excerpts("null", "\"" + "y".repeat(200) + "\"");
        assertEquals("null", added[0]);
        assertTrue(added[1].endsWith("…") && added[1].length() <= 121 && added[1].length() > 100, added[1]);
    }

    @Test
    void reportMdExcerptsStartAtTheRealDifferenceNotAtAMaskedTimestamp() {
        // step 2c: a corpus app's www-authenticate rows; the first raw difference is the expiry time
        String[] ex = Report.excerpts(TextDiffTest.A, TextDiffTest.B);
        assertTrue(ex[1].contains("resource_metadata"), ex[1]);
        assertTrue(ex[0].length() <= 122 && ex[1].length() <= 122, ex[0] + " / " + ex[1]);
        assertTrue(ex[0].contains("rfc6750"), "A starts where B's addition sits: " + ex[0]);
        assertFalse(ex[0].matches("(?s)^…\\d.*"), "never starts inside a timestamp: " + ex[0]);
    }

    @Test
    void verdictExitCodeInconclusiveReasonAndEnvironment() throws Exception {
        Map<String, Object> root = root(List.of());
        root.put("exitCode", new Json.Num("2"));
        root.put("verdict", "Inconclusive: the last record is cut off.");
        Map<String, Object> inc = new LinkedHashMap<>();
        inc.put("code", "record-truncated");
        inc.put("side", "A2");
        inc.put("file", "observations.jsonl");
        inc.put("line", new Json.Num("83"));
        inc.put("message", "the last record is cut off");
        root.put("inconclusive", inc);
        String html = ReportHtml.render(root);
        assertTrue(html.contains("Exit code <strong>2</strong> (inconclusive)"), html);
        assertTrue(html.contains("code record-truncated · side A2 · file observations.jsonl · line 83"), html);

        String g = golden().html;
        Map<String, Object> envA = Json.object(Json.object(golden().root.get("environment")).get("A"));
        assertTrue(g.contains("<th>Spring Boot</th><td class=\"mono\">" + ReportHtml.esc(envA.get("springBoot"))));
        assertTrue(g.contains("<th>Java</th><td class=\"mono\">" + ReportHtml.esc(envA.get("java"))));
        assertTrue(g.contains("<th>Container images</th>"));
        assertTrue(g.contains("Baseline repeat (A′)"), "A′ column with a repeat run");
    }

    @Test
    void everyFindingHasItsIdAndShowCommandAndItsThreeValues() throws Exception {
        Rendered r = golden();
        List<Map<String, Object>> fs = GoldenV1Test.findings(r.root);
        assertFalse(fs.isEmpty());
        for (Map<String, Object> f : fs) {
            assertTrue(r.html.contains("seismo show --out . --id " + f.get("id")), (String) f.get("id"));
            // marks split a value into elements; without tags the value reads in full
            assertTrue(text(r.html).contains(ReportHtml.esc(f.get("before"))), (String) f.get("before"));
            assertTrue(text(r.html).contains(ReportHtml.esc(f.get("after"))), (String) f.get("after"));
            assertTrue(f.containsKey("repeat"));
        }
        assertTrue(count(r.html, "<th>Repeat (A′)</th>") >= count(r.html, "<article"), "an A′ row in every entry");
    }

    @Test
    void acceptedIsACollapsedSectionWithReasonAndExpiryIgnoredHasCountsUnusedRulesAndUncoveredAreListed() {
        Map<String, Object> acc = finding("breaking", "body", "GET /api/orders", "$.amount", "12.50", "12.5");
        acc.put("policy", policy("accepted", "accept[0]", "Jackson 3 drops trailing zeros", "2027-01-31"));
        Map<String, Object> ign1 = finding("changed", "header", "GET /a", "vary", "\"a\"", "\"b\"");
        ign1.put("policy", policy("ignored", "ignore[0]", "test case", null));
        Map<String, Object> ign2 = finding("changed", "header", "GET /b", "vary", "\"a\"", "\"b\"");
        ign2.put("policy", policy("ignored", "ignore[0]", "test case", null));
        Map<String, Object> root = root(List.of(acc, ign1, ign2));
        Map<String, Object> config = config("base");
        config.put("unusedRules", List.of(ruleRef("unordered[0]", 9)));
        config.put("expired", List.of(Map.of("rule", "accept[1]", "line", new Json.Num("7"), "expires", "2026-11-01",
                "matched", new Json.Num("3"))));
        root.put("config", config);
        root.put("uncovered", List.of("DELETE /api/orders/{id}"));
        String html = ReportHtml.render(root);

        assertTrue(html.contains("<details class=\"section\"><summary>Accepted by config: 1 finding(s), not counted"
                + "</summary>"), html);
        assertFalse(html.contains("<details class=\"section\" open"), "collapsed");
        assertTrue(html.contains("Jackson 3 drops trailing zeros (until 2027-01-31), 1 finding(s)."), html);
        assertTrue(html.contains("<p>Ignored by config: 2 finding(s), not counted.</p>"), html);
        assertTrue(html.contains("<tr><td><code>ignore[0]</code></td><td class=\"num\">3</td><td>test case</td>"
                + "<td class=\"num\">2</td></tr>"), html);
        assertTrue(html.contains("<li><code>unordered[0]</code> (line 9)</li>"), html);
        assertTrue(html.contains("<code>accept[1]</code> (line 7) expired on 2026-11-01; the 3 finding(s)"), html);
        assertTrue(html.contains("<li><code>DELETE /api/orders/{id}</code></li>"), html);
        assertEquals(0, count(findingsSection(html), "<article"), "accepted and ignored are not findings to review");
    }

    @Test
    void anOlderFindingsJsonWithoutTheNewFieldsStillRenders() throws Exception {
        Map<String, Object> root = root(List.of(finding("changed", "status", "GET /x", null, "200", "404")));
        root.remove("environment");
        root.remove("uncovered");
        root.remove("dependencyChanges");
        root.remove("config");
        String html = ReportHtml.render(root);
        assertEquals(3, count(html, "Not recorded in this findings.json."), html);
    }

    // ------------------------------------------------------------------ readability (owner's review, 5 Dec 2026)

    static final String WWW_A = "\"Bearer error=\\\"invalid_token\\\", error_description=\\\"Jwt expired at "
            + "2026-12-04T14:04:05Z\\\", error_uri=\\\"https://tools.ietf.org/html/rfc6750#section-3.1\\\"\"";

    static Map<String, Object> www(String test, String time, String metadataTail) {
        String a = WWW_A.replace("14:04:05", time);
        String b = a.substring(0, a.length() - 1) + metadataTail + "\"";
        Map<String, Object> f = finding("changed", "header", "GET UNMATCHED /api/authenticate", "www-authenticate",
                a, b);
        f.put("testId", "[engine:junit-jupiter]/[class:com.x.TokenIT]/[method:" + test + "()]");
        f.put("id", String.format("f-%016x", (long) (test + time).hashCode() & 0xffffffffL));
        return f;
    }

    static final String META = ", resource_metadata=\\\"http://localhost/.well-known/oauth-protected-resource\\\"";

    @Test
    void findingsIdenticalAfterMaskingFoldAndListEveryTestWithItsRawValues() {
        Map<String, Object> f1 = www("expired", "14:04:05", META);
        Map<String, Object> f2 = www("malformed", "14:07:28", META);
        String html = ReportHtml.render(root(List.of(f1, f2)));
        String section = findingsSection(html);
        assertEquals(1, count(section, "<article"), "one entry");
        assertTrue(section.contains("data-n=\"2\""));
        assertTrue(section.contains("Seen in <strong>2 tests</strong>; " + ReportHtml.MASKED_NOTE + "."), section);
        assertTrue(section.contains("All 2 tests: their values, ids and show commands"));
        String t = text(section);
        for (Map<String, Object> f : List.of(f1, f2)) {
            assertTrue(section.contains("seismo show --out . --id " + f.get("id")), "every id stays");
            assertTrue(t.contains(ReportHtml.esc(f.get("before"))), "raw A of each test");
            assertTrue(t.contains(ReportHtml.esc(f.get("after"))), "raw B of each test");
        }
        assertTrue(t.contains("14:04:05") && t.contains("14:07:28"), "each test's own timestamp");
        assertTrue(t.contains("TokenIT#expired()") && t.contains("TokenIT#malformed()"));

        Map<String, Object> same1 = finding("changed", "header", "GET /x", "vary", "\"Origin\"", "null");
        same1.put("kind", "removed");
        same1.put("testId", "[class:T]/[method:a()]");
        Map<String, Object> same2 = new LinkedHashMap<>(same1);
        same2.put("testId", "[class:T]/[method:b()]");
        same2.put("id", "f-00000000000000aa");
        String identical = findingsSection(ReportHtml.render(root(List.of(same1, same2))));
        assertTrue(identical.contains("Seen in <strong>2 tests</strong>; identical values."), identical);
    }

    @Test
    void findingsThatDifferInANonMaskedPartDoNotFold() {
        Map<String, Object> f1 = www("expired", "14:04:05", META);
        Map<String, Object> f2 = www("malformed", "14:07:28", META);
        f2.put("before", ((String) f2.get("before")).replace("Jwt expired", "Malformed token"));
        f2.put("repeat", f2.get("before"));
        f2.put("after", ((String) f2.get("after")).replace("Jwt expired", "Malformed token"));
        String section = findingsSection(ReportHtml.render(root(List.of(f1, f2))));
        assertEquals(2, count(section, "<article"), "different text: two entries");
        assertFalse(section.contains(ReportHtml.MASKED_NOTE));
        assertEquals(0, count(section, "data-n=\"2\""));

        Map<String, Object> g1 = www("a", "14:04:05", META);
        Map<String, Object> g2 = www("b", "14:04:05", META.replace("localhost", "otherhost"));
        assertEquals(2, count(findingsSection(ReportHtml.render(root(List.of(g1, g2)))), "<article"),
                "a different added part never folds");
    }

    @Test
    void theAddedTextIsMarkedAndATimestampOnlyDimmedAlsoInTheFoldedPreview() {
        Map<String, Object> f = www("expired", "14:04:05", META);
        f.put("after", ((String) f.get("after")).replace("14:04:05", "14:07:28"));
        String html = findingsSection(ReportHtml.render(root(List.of(f)))); // the legend has sample marks
        String metaHtml = ReportHtml.esc(META);
        assertEquals(2, count(html, "<mark class=\"add\">" + metaHtml + "</mark>"), "in the preview and the full value");
        assertTrue(html.contains("<span class=\"masked\">2026-12-04T14:07:28Z</span>"));
        assertFalse(html.contains("<mark class=\"add\">2026"), "a timestamp is not a change");
        assertFalse(html.contains("<mark class=\"del\">"), "nothing removed from A");
        String preview = between(html, "<span class=\"preview mono\">", "</span> (");
        assertTrue(preview.contains("resource_metadata"), "visible without expanding: " + preview);
    }

    @Test
    void aHostileDifferingPartStaysEscapedInsideItsMark() {
        Map<String, Object> f = finding("changed", "body", "GET /x", "$.a", "\"x\"",
                "\"x" + SCRIPT + IMG + "\"");
        String html = ReportHtml.render(root(List.of(f)));
        assertTrue(html.contains("<mark class=\"add\">"), html);
        assertEquals(1, count(html, "<script"));
        assertFalse(html.contains("<img"));
        for (Matcher m = TAG.matcher(html); m.find();) {
            assertTrue(ALLOWED_TAGS.contains(m.group(2).toLowerCase()), "unexpected tag " + m.group());
            assertFalse(Pattern.compile("(?i)\\son[a-z]+\\s*=").matcher(m.group(3)).find(), m.group());
        }
        assertEquals(count(html, "<mark"), count(html, "</mark>"));
    }

    @Test
    void missingValuesShowAsAbsentButAJsonNullStaysNull() {
        Map<String, Object> added = finding("changed", "header", "GET /x", "x-new", "null", "\"1\"");
        added.put("kind", "added");
        Map<String, Object> removed = finding("changed", "header", "GET /y", "vary", "\"Origin\"", "null");
        removed.put("kind", "removed");
        Map<String, Object> jsonNull = finding("breaking", "body", "GET /z", "$.v", "null", "\"s\"");
        jsonNull.put("kind", "type");
        jsonNull.put("repeat", "null");
        String html = ReportHtml.render(root(List.of(added, removed, jsonNull)));
        assertEquals(2, count(html, "<span class=\"absent\">(absent)</span>") - count(html,
                "<th>Repeat (A′)</th><td><span class=\"absent\">"), "A of the added header, B of the removed one");
        assertTrue(html.contains("<th>Baseline (A)</th><td><pre><mark class=\"del\">null</mark></pre>"), html);
    }

    @Test
    void legendDescribesTheLabelsAsTheyAreAssignedToday() throws Exception {
        String html = golden().html;
        assertTrue(html.contains("<strong>changed</strong>: a difference that is not noise and was not classified "
                + "as a regression or potentially breaking"), html);
        for (String gone : List.of("unexplained", "known-change", "known change", "catalog")) {
            assertFalse(html.toLowerCase().contains(gone), gone);
        }
        assertTrue(html.contains("<strong>A′</strong>: the baseline run a second time"));
    }

    @Test
    void breakingIsShownAsPotentiallyBreakingButEmittedAsBreaking() throws Exception {
        // step 2b′ (D39): the emitted label and --fail-on value stay "breaking"; users read "potentially breaking"
        Map<String, Object> f = finding("breaking", "body", "GET /api/x", "$.a", "1", "\"1\"");
        Map<String, Object> rt = root(List.of(f));
        rt.put("verdict", "1 finding"); // the helper's verdict is hostile test text, not Seismo's wording
        String html = ReportHtml.render(rt);
        String visible = text(html.replaceAll("(?s)<style>.*?</style>|<script>.*?</script>", "")).replace("potentially breaking", "").replace("Potentially breaking", "")
                .replace("breaking in findings.json", "");
        assertFalse(Pattern.compile("\\bbreaking\\b").matcher(visible).find(),
                "no visible bare 'breaking' besides the legend's code name: " + visible);
        assertTrue(html.contains("<span class=\"badge breaking\">potentially breaking</span>"), html);
        assertTrue(html.contains("data-label=\"breaking\""), "the data value is the emitted label");
        Rendered g = golden();
        assertTrue(g.md.contains("potentially breaking"), g.md);
        String md = g.md.replace("potentially breaking", "").replace("Potentially breaking", "");
        assertFalse(Pattern.compile("\\bbreaking\\b").matcher(md).find(), g.md);
        assertEquals("potentially breaking", Finding.Label.BREAKING.term());
        assertEquals("changed", Finding.Label.CHANGED.term());
    }

    @Test
    void unmatchedEndpointsAreShownWithTheirPathAndNoRouteMatched() {
        assertEquals("GET /api/authenticate (no route matched)",
                ReportHtml.endpointTitle("GET UNMATCHED /api/authenticate"));
        assertEquals("GET /api/x", ReportHtml.endpointTitle("GET /api/x"));
        String html = ReportHtml.render(root(List.of(www("t", "14:04:05", META))));
        assertTrue(html.contains("<h3>GET /api/authenticate (no route matched)</h3>"), html);
    }

    @Test
    void whatChangedNamesTheBootChangeAndTheKindsWithAFilterEach() throws Exception {
        Rendered r = header();
        Map<String, Object> env = Json.object(r.root.get("environment"));
        Object ba = Json.object(env.get("A")).get("springBoot");
        Object bb = Json.object(env.get("B")).get("springBoot");
        String box = between(r.html, "<div class=\"box what\">", "</div>\n<");
        assertTrue(box.contains("Spring Boot " + (java.util.Objects.equals(ba, bb) ? ba + " on both sides" : ba
                + " → " + bb)), box);
        assertTrue(box.contains("header value <code>www-authenticate</code>"), box);
        // every kind filter and entry kind is one of ours, and every entry's kind has a filter
        Set<String> filters = new java.util.HashSet<>();
        for (Matcher m = Pattern.compile("data-kindfilter=\"([^\"]*)\"").matcher(r.html); m.find();) {
            assertTrue(m.group(1).matches("all|k\\d+"), m.group(1));
            filters.add(m.group(1));
        }
        Matcher kinds = Pattern.compile("data-kind=\"([^\"]*)\"").matcher(findingsSection(r.html));
        int entries = 0;
        while (kinds.find()) {
            assertTrue(filters.contains(kinds.group(1)), kinds.group(1));
            entries++;
        }
        assertEquals(count(findingsSection(r.html), "<article"), entries);

        List<Map<String, Object>> many = new ArrayList<>();
        for (int i = 0; i < ReportHtml.TOP_KINDS + 3; i++) {
            many.add(finding("changed", "header", "GET /k", "x-h" + i, "\"a\"", "\"b\""));
        }
        String html = ReportHtml.render(root(many));
        assertTrue(html.contains("<summary>3 more kind(s)</summary>"), html);
        assertEquals(ReportHtml.TOP_KINDS + 3 + 1, count(html, "data-kindfilter="));
    }

    @Test
    void everyTableScrollsInItsOwnBox() throws Exception {
        for (Rendered r : List.of(golden(), header(), policyApplied())) {
            assertEquals(count(r.html, "<table"), count(r.html, "<div class=\"scroll\"><table")
                    + count(r.html, "<div class=\"scroll kinds\"><table"), "a wrapper around every table");
        }
        assertTrue(ReportHtml.CSS.contains(".scroll{overflow-x:auto"));
        assertFalse(ReportHtml.CSS.contains("break-all"), "lines break at natural points first");
    }

    // ------------------------------------------------------------------ counts and determinism

    @Test
    void findingCountsPerLabelEqualReportMd() throws Exception {
        for (Rendered r : List.of(golden(), header(), policyApplied())) {
            Matcher m = Pattern.compile("Findings: (\\d+) regression, (\\d+) potentially breaking, (\\d+) changed, "
                    + "(\\d+) inconclusive").matcher(r.md);
            assertTrue(m.find(), r.md);
            String section = findingsSection(r.html);
            for (int i = 0; i < ReportHtml.LABELS.size(); i++) {
                String l = ReportHtml.LABELS.get(i);
                assertEquals(Integer.parseInt(m.group(i + 1)), findings(section, l), l);
            }
        }
    }

    @Test
    void theSameFindingsJsonGivesTheSameBytes() throws Exception {
        Rendered one = golden();
        Rendered two = golden();
        byte[] a = Files.readAllBytes(one.dir.resolve("report.html"));
        assertArrayEquals(a, Files.readAllBytes(two.dir.resolve("report.html")), "two comparisons");
        Path copy = tmp.resolve("elsewhere").resolve("deeper");
        Files.createDirectories(copy);
        Files.copy(one.dir.resolve("findings.json"), copy.resolve("findings.json"));
        assertEquals(0, ReportCommand.run(new Args(new String[] {"report", "--out", copy.toString()}, 1)));
        assertArrayEquals(a, Files.readAllBytes(copy.resolve("report.html")), "seismo report in another folder");
        String text = new String(a, StandardCharsets.UTF_8);
        assertFalse(text.contains("\r"));
        assertFalse(Pattern.compile("20\\d\\d-\\d\\d-\\d\\dT\\d\\d:").matcher(text).find(), "no timestamps");
        assertFalse(text.contains(one.dir.toString()) || text.contains(tmp.toString()), "no local paths");
    }

    @Test
    void seismoReportRejectsWhatIsNotFindingsV1() throws Exception {
        Path d = tmp.resolve("bad");
        Files.createDirectories(d);
        Args args = new Args(new String[] {"report", "--out", d.toString()}, 1);
        assertTrue(assertThrows(Args.UsageException.class, () -> ReportCommand.run(args)).getMessage()
                .contains("not found"));
        Files.writeString(d.resolve("findings.json"), "{\"schema\": \"seismo.findings/v2\"}");
        assertTrue(assertThrows(Args.UsageException.class, () -> ReportCommand.run(args)).getMessage()
                .contains("upgrade seismo"));
        Files.writeString(d.resolve("findings.json"), "{not json");
        assertTrue(assertThrows(Args.UsageException.class, () -> ReportCommand.run(args)).getMessage()
                .contains("not valid JSON"));
        assertFalse(Files.exists(d.resolve("report.html")));
    }

    // ------------------------------------------------------------------ helpers

    record Rendered(Path dir, String html, String md, Map<String, Object> root) {
    }

    private int runs;

    Rendered compare(Path sides, Path config) throws Exception {
        Path out = tmp.resolve("out" + runs++);
        Main.compare(sides.resolve("A"), sides.resolve("A2"), sides.resolve("B"), out, "regression", config);
        return new Rendered(out, Files.readString(out.resolve("report.html"), StandardCharsets.UTF_8),
                Files.readString(out.resolve("report.md"), StandardCharsets.UTF_8),
                GoldenV1Test.json(out.resolve("findings.json")));
    }

    Rendered golden() throws Exception {
        return compare(GoldenV1Test.V1, null);
    }

    Rendered header() throws Exception {
        return compare(HeaderFindingFixtureTest.FIXTURE, null);
    }

    Rendered policyApplied() throws Exception {
        Path cfg = tmp.resolve("cfg" + runs++).resolve("seismo.yml");
        Files.createDirectories(cfg.getParent());
        Files.writeString(cfg, """
                version: 1
                accept:
                  - endpoint: "GET /api/orders"
                    path: "$[*].amount"
                    reason: number format
                    expires: 2027-01-15
                """);
        return compare(GoldenV1Test.V1, cfg);
    }

    static String findingsSection(String html) {
        int from = html.indexOf("<section id=\"findings\">");
        int to = html.indexOf("<h2>Config results</h2>");
        if (to < 0) {
            to = html.indexOf("<h2>Endpoints no test exercised");
        }
        return html.substring(from, to);
    }

    static int count(String s, String part) {
        int n = 0;
        for (int i = s.indexOf(part); i >= 0; i = s.indexOf(part, i + part.length())) {
            n++;
        }
        return n;
    }

    /** The page's text with every tag removed (entities stay escaped). */
    static String text(String html) {
        return html.replaceAll("<[^<>]*>", "");
    }

    /** Findings (not entries) with this label in a findings section: the sum of the entries' {@code data-n}. */
    static int findings(String section, String label) {
        int n = 0;
        Matcher m = Pattern.compile("data-label=\"" + label + "\"[^>]*data-n=\"(\\d+)\"").matcher(section);
        while (m.find()) {
            n += Integer.parseInt(m.group(1));
        }
        return n;
    }

    static String between(String s, String open, String close) {
        int a = s.indexOf(open) + open.length();
        return s.substring(a, s.indexOf(close, a));
    }

    static Map<String, Object> root(List<Map<String, Object>> findings) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("schema", "seismo.findings/v1");
        root.put("tool", "seismo test");
        root.put("verdict", "verdict");
        root.put("exitCode", new Json.Num("0"));
        root.put("inconclusiveReason", null);
        root.put("inconclusive", null);
        root.put("counts", new LinkedHashMap<>(Map.of("noise", new Json.Num("0"))));
        Map<String, Object> noise = new LinkedHashMap<>();
        noise.put("repeatRun", true);
        noise.put("exchangesCompared", new Json.Num("1"));
        noise.put("exchangesDiffering", new Json.Num("0"));
        root.put("noise", noise);
        root.put("environment", null);
        root.put("dependencyChanges", List.of());
        root.put("uncovered", List.of());
        root.put("config", config("none"));
        root.put("findings", new ArrayList<Object>(findings));
        return root;
    }

    static Map<String, Object> config(String status) {
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("status", status);
        c.put("source", "none".equals(status) ? null : new LinkedHashMap<>(Map.of("file", ".seismo.yml")));
        c.put("headDiffers", false);
        c.put("unusedRules", List.of());
        c.put("expiringSoon", List.of());
        c.put("expired", List.of());
        return c;
    }

    static Map<String, Object> ruleRef(String rule, int line) {
        return Map.of("rule", rule, "line", new Json.Num(Integer.toString(line)));
    }

    static Map<String, Object> policy(String action, String rule, String reason, String expires) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("action", action);
        p.put("rule", rule);
        p.put("reason", reason);
        p.put("expires", expires);
        p.put("source", Map.of("file", ".seismo.yml", "line", new Json.Num("3")));
        return p;
    }

    static Map<String, Object> finding(String label, String category, String endpoint, String path, String before,
            String after) {
        Map<String, Object> f = new LinkedHashMap<>();
        f.put("id", String.format("f-%016x", (long) (endpoint + path + before + after).hashCode() & 0xffffffffL));
        f.put("label", label);
        f.put("category", category);
        f.put("endpoint", endpoint);
        f.put("testId", null);
        f.put("key", endpoint);
        f.put("path", path);
        f.put("kind", "value");
        f.put("before", before);
        f.put("repeat", before);
        f.put("after", after);
        f.put("note", null);
        f.put("evidence", List.of());
        f.put("policy", null);
        return f;
    }

}
