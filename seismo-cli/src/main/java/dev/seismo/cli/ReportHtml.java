package dev.seismo.cli;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * {@code report.html} (step 2b): one self-contained, offline page built only from a parsed {@code findings.json}.
 *
 * <p>Security rules:
 * <ul>
 * <li>every value from {@code findings.json} is written through {@link #esc}, in text and in attribute values alike;
 * no captured value ever becomes a URL, a tag name, an attribute name, a class, a data value or script;</li>
 * <li>no inline event handlers and no {@code style} attributes; the one {@code <style>} and the one {@code <script>}
 * are constants allowed by hash in a Content-Security-Policy that also forbids every external source and every
 * network request;</li>
 * <li>the script only toggles {@code hidden} on elements and scrolls; it never writes HTML.</li>
 * </ul>
 * Deterministic: the same {@code findings.json} gives the same bytes (no clock, no randomness, LF line ends).
 * Values are already redacted in {@code findings.json} (D26); nothing else is read.
 *
 * <p>Readability (owner's review, 5 Dec 2026): a "What changed" box with the most frequent kinds of change and a
 * filter per kind; findings that are identical after masking fold into one entry listing every test with its raw
 * values; differences are marked ({@link TextDiff}); missing values show as "(absent)"; a legend.
 */
final class ReportHtml {

    /** Values longer than this (in characters) are folded in a {@code <details>} element. */
    static final int FOLD_AT = 160;

    /** Characters shown before the first difference in a folded value's preview. */
    static final int PREVIEW_LEAD = 50;

    /** Kinds of change listed in the "What changed" box before the rest are folded. */
    static final int TOP_KINDS = 8;

    static final String MASKED_NOTE = "values differ only in masked parts (timestamps, ids)";

    static final List<String> LABELS = List.of("regression", "breaking", "changed", "inconclusive");

    private static final Map<String, String> TITLES = Map.of(
            "regression", "Regression",
            "breaking", "Potentially breaking",
            "changed", "Other change",
            "inconclusive", "Inconclusive");

    static final String CSS = """
            :root{color-scheme:light;--fg:#1f2328;--muted:#59636e;--line:#d1d9e0;--bg:#fff;--soft:#f6f8fa;\
            --reg:#b42318;--brk:#b54708;--chg:#175cd3;--inc:#475467;--add:#dafbe1;--del:#ffebe9;--alt:#fff8c5}
            *{box-sizing:border-box}
            body{margin:0;background:var(--bg);color:var(--fg);\
            font:14px/1.5 system-ui,-apple-system,"Segoe UI",Roboto,"Helvetica Neue",Arial,sans-serif}
            main{max-width:1120px;margin:0 auto;padding:24px 20px 48px}
            h1{font-size:22px;margin:0 0 4px}
            h2{font-size:17px;margin:32px 0 10px;padding-bottom:4px;border-bottom:1px solid var(--line)}
            h3{font-size:14px;margin:0;font-family:ui-monospace,SFMono-Regular,Consolas,"Liberation Mono",monospace;\
            overflow-wrap:anywhere}
            p{margin:6px 0}
            .muted{color:var(--muted)}
            .headline{font-size:20px;font-weight:700;margin:8px 0 4px}
            .verdict{font-size:16px;font-weight:600;margin:12px 0 4px}
            .box{border:1px solid var(--line);border-left:4px solid var(--inc);background:var(--soft);\
            padding:10px 14px;margin:12px 0;border-radius:4px}
            .box.warn{border-left-color:var(--brk)}
            .box.bad{border-left-color:var(--reg)}
            .box.what{border-left-color:var(--chg)}
            .scroll{overflow-x:auto;max-width:100%}
            table{border-collapse:collapse;width:100%;margin:6px 0}
            th,td{border:1px solid var(--line);padding:5px 8px;text-align:left;vertical-align:top}
            th{background:var(--soft);font-weight:600}
            td.num{text-align:right;font-variant-numeric:tabular-nums}
            code,pre,.mono{font-family:ui-monospace,SFMono-Regular,Consolas,"Liberation Mono",monospace;font-size:13px;\
            overflow-wrap:anywhere}
            pre{margin:0;white-space:pre-wrap;overflow-wrap:anywhere}
            code.cmd{user-select:all;background:var(--soft);border:1px solid var(--line);padding:1px 5px;\
            border-radius:3px;overflow-wrap:anywhere}
            mark{color:inherit;border-radius:2px;padding:0 1px}
            mark.add{background:var(--add);outline:1px solid #1a7f37}
            mark.del{background:var(--del);outline:1px solid #cf222e}
            mark.alt{background:var(--alt);outline:1px solid #9a6700}
            .masked{color:var(--muted)}
            .absent{color:var(--muted);font-style:italic}
            .filters{display:flex;flex-wrap:wrap;gap:14px;margin:8px 0 14px}
            .filters label,.kinds label{cursor:pointer}
            .legend{margin:8px 0;padding-left:20px;color:var(--muted);font-size:13px}
            section.endpoint{border:1px solid var(--line);border-radius:6px;margin:14px 0;overflow:hidden}
            section.endpoint>header{background:var(--soft);padding:8px 12px;border-bottom:1px solid var(--line)}
            article.finding{padding:10px 12px;border-top:1px solid var(--line)}
            section.endpoint>header+article.finding{border-top:0}
            .head{display:flex;flex-wrap:wrap;gap:8px;align-items:baseline}
            .badge{display:inline-block;font-size:12px;font-weight:600;padding:0 7px;border-radius:10px;\
            border:1px solid currentColor}
            .badge.regression{color:var(--reg)}
            .badge.breaking{color:var(--brk)}
            .badge.changed{color:var(--chg)}
            .badge.inconclusive,.badge.other{color:var(--inc)}
            .vals th{width:110px}
            .vals td{overflow-wrap:anywhere}
            details>summary{cursor:pointer}
            details.fold>summary{color:var(--muted)}
            details[open]>summary .preview{display:none}
            details.section{margin:14px 0}
            details.section>summary{font-size:15px;font-weight:600}
            .occ{border-top:1px dashed var(--line);padding:8px 0 4px}
            ul{margin:6px 0;padding-left:22px}
            h3.sub{font-family:inherit;font-size:14px;margin:18px 0 6px}
            footer{margin-top:36px;color:var(--muted);font-size:13px}
            [hidden]{display:none!important}
            """;

    static final String JS = """
            (function () {
              var boxes = document.querySelectorAll('input[data-filter]');
              var kinds = document.querySelectorAll('input[data-kindfilter]');
              var findings = document.getElementById('findings');
              function kind() {
                for (var i = 0; i < kinds.length; i++) { if (kinds[i].checked) { return kinds[i].getAttribute('data-kindfilter'); } }
                return 'all';
              }
              function apply() {
                var on = {};
                for (var i = 0; i < boxes.length; i++) { on[boxes[i].getAttribute('data-filter')] = boxes[i].checked; }
                var k = kind();
                var items = document.querySelectorAll('#findings article.finding');
                for (var j = 0; j < items.length; j++) {
                  items[j].hidden = on[items[j].getAttribute('data-label')] === false
                      || (k !== 'all' && items[j].getAttribute('data-kind') !== k);
                }
                var groups = document.querySelectorAll('#findings section.endpoint');
                for (var g = 0; g < groups.length; g++) {
                  groups[g].hidden = groups[g].querySelector('article.finding:not([hidden])') === null;
                }
              }
              for (var b = 0; b < boxes.length; b++) { boxes[b].addEventListener('change', apply); }
              for (var r = 0; r < kinds.length; r++) {
                kinds[r].addEventListener('change', function () { apply(); if (findings) { findings.scrollIntoView(); } });
              }
              apply();
            })();
            """;

    /** The exact policy written into the page. */
    static final String CSP = "default-src 'none'; style-src '" + sha256(CSS) + "'; script-src '" + sha256(JS)
            + "'; img-src 'none'; font-src 'none'; connect-src 'none'; media-src 'none'; object-src 'none'; "
            + "frame-src 'none'; worker-src 'none'; manifest-src 'none'; base-uri 'none'; form-action 'none'";

    private ReportHtml() {
    }

    static String sha256(String s) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            return "sha256-" + Base64.getEncoder().encodeToString(h);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    // ------------------------------------------------------------------ escaping

    /**
     * HTML-escapes text for element content and quoted attribute values. Control characters (other than tab and
     * newline) are shown as a backslash-u escape, so nothing invisible reaches the page.
     */
    static String esc(Object o) {
        if (o == null) {
            return "";
        }
        String s = o.toString();
        StringBuilder sb = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&' -> sb.append("&amp;");
                case '<' -> sb.append("&lt;");
                case '>' -> sb.append("&gt;");
                case '"' -> sb.append("&quot;");
                case '\'' -> sb.append("&#39;");
                case '\n', '\t' -> sb.append(c);
                default -> {
                    if (c < 0x20 || c == 0x7f || (c >= 0x80 && c < 0xa0)) {
                        sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else if (Character.isSurrogate(c) && !(Character.isHighSurrogate(c) && i + 1 < s.length()
                            && Character.isLowSurrogate(s.charAt(i + 1)))
                            && !(Character.isLowSurrogate(c) && i > 0 && Character.isHighSurrogate(s.charAt(i - 1)))) {
                        sb.append('�');
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.toString();
    }

    /** A label as a CSS class / data value: one of ours, else {@code other} (never a captured string). */
    static String labelClass(Object label) {
        return label != null && LABELS.contains(label.toString()) ? label.toString() : "other";
    }

    /** {@code GET UNMATCHED /x} is shown as {@code GET /x (no route matched)}. */
    static String endpointTitle(String ep) {
        if (ep == null) {
            return "Tests (no endpoint)";
        }
        int i = ep.indexOf(" UNMATCHED ");
        return i < 0 ? ep : ep.substring(0, i) + " " + ep.substring(i + " UNMATCHED ".length()) + " (no route matched)";
    }

    // ------------------------------------------------------------------ page

    /** F10: set while a Python project's report renders; its findings get no Java (MockMvc) lock-in snippet. */
    private static final ThreadLocal<Boolean> PYTHON = ThreadLocal.withInitial(() -> false);

    static String render(Map<String, Object> root) {
        PYTHON.set(LockIn.python(root));
        try {
            return renderPage(root);
        } finally {
            PYTHON.remove();
        }
    }

    private static String renderPage(Map<String, Object> root) {
        StringBuilder h = new StringBuilder(64 * 1024);
        h.append("<!DOCTYPE html>\n<html lang=\"en\">\n<head>\n<meta charset=\"utf-8\">\n")
                .append("<meta http-equiv=\"Content-Security-Policy\" content=\"").append(CSP).append("\">\n")
                .append("<meta name=\"referrer\" content=\"no-referrer\">\n")
                .append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">\n")
                .append("<title>Seismo report</title>\n<style>").append(CSS).append("</style>\n</head>\n<body>\n<main>\n");

        List<Map<String, Object>> findings = list(root.get("findings"));
        List<Map<String, Object>> active = new ArrayList<>();
        List<Map<String, Object>> accepted = new ArrayList<>();
        List<Map<String, Object>> ignored = new ArrayList<>();
        for (Map<String, Object> f : findings) {
            Map<String, Object> p = Json.object(f.get("policy"));
            String action = p == null ? null : Json.str(p, "action");
            if (action == null) {
                active.add(f);
            } else if ("accepted".equals(action)) {
                accepted.add(f);
            } else {
                ignored.add(f);
            }
        }
        Map<String, Object> noise = Json.object(root.get("noise"));
        boolean repeat = noise != null && Boolean.TRUE.equals(noise.get("repeatRun"));
        Map<String, Object> env = Json.object(root.get("environment"));
        Map<String, String> kinds = kindIds(active);

        // verdict
        h.append("<h1>Seismo report</h1>\n");
        if (root.get("headline") != null) { // F1a; absent in older findings.json
            h.append("<p class=\"headline\">").append(esc(root.get("headline"))).append("</p>\n");
        }
        h.append("<p class=\"verdict\">").append(esc(root.get("verdict"))).append("</p>\n");
        Map<String, Object> covg = Json.object(root.get("coverage"));
        if (covg != null && covg.get("percent") != null) { // F1b; absent in older findings.json
            h.append("<p>Coverage: ").append(esc(covg.get("percent"))).append("% of registered endpoints called (")
                    .append(esc(covg.get("exercisedEndpointsCandidate"))).append(" of ")
                    .append(esc(covg.get("registeredEndpoints"))).append(')');
            String trend = Uncovered.trend(covg);
            if (trend != null) {
                h.append(", ").append(esc(trend));
            }
            if (covg.get("minimum") != null) {
                h.append("; required ").append(esc(covg.get("minimum"))).append("%: ")
                        .append(Boolean.TRUE.equals(covg.get("passed")) ? "reached" : "<strong>not reached</strong>");
            }
            h.append(".</p>\n");
        }
        String cachedLine = Baseline.line(root);
        if (cachedLine != null) {
            h.append("<p class=\"muted\">").append(esc(cachedLine)).append(".</p>\n");
        }
        String knownLine = KnownChanges.line(root);
        if (knownLine != null) {
            h.append("<p>").append(esc(knownLine)).append(". They are still counted.</p>\n");
        }
        h.append("<p class=\"muted\">Exit code <strong>").append(esc(root.get("exitCode"))).append("</strong> (")
                .append(esc(exitMeaning(root.get("exitCode")))).append("). ").append(esc(root.get("tool")))
                .append(".</p>\n");
        Map<String, Object> inc = Json.object(root.get("inconclusive"));
        if (inc != null) {
            h.append("<div class=\"box bad\"><strong>Inconclusive</strong>: ").append(esc(inc.get("message")))
                    .append(".<br><span class=\"mono\">code ").append(esc(inc.get("code"))).append(" · side ")
                    .append(esc(or(inc.get("side"), "—"))).append(" · file ").append(esc(or(inc.get("file"), "—")))
                    .append(" · line ").append(esc(or(inc.get("line"), "—"))).append("</span></div>\n");
        } else if (root.get("inconclusiveReason") != null) {
            h.append("<div class=\"box bad\"><strong>Inconclusive</strong>: ")
                    .append(esc(root.get("inconclusiveReason"))).append(".</div>\n");
        }
        whatChanged(h, env, active, kinds);
        config(h, Json.object(root.get("config")));

        // summary
        h.append("<h2>Summary</h2>\n");
        Map<String, Long> activeCounts = new LinkedHashMap<>();
        for (String l : LABELS) {
            activeCounts.put(l, active.stream().filter(f -> l.equals(Json.str(f, "label"))).count());
        }
        h.append("<div class=\"scroll\"><table><tr><th>Findings to review</th>");
        for (String l : LABELS) {
            h.append("<th>").append(esc(TITLES.get(l))).append("</th>");
        }
        h.append("<th>Accepted by config</th><th>Ignored by config</th></tr>\n<tr><td class=\"num\">")
                .append(active.size()).append("</td>");
        for (String l : LABELS) {
            h.append("<td class=\"num\">").append(activeCounts.get(l)).append("</td>");
        }
        h.append("<td class=\"num\">").append(accepted.size()).append("</td><td class=\"num\">").append(ignored.size())
                .append("</td></tr></table></div>\n");
        legend(h);
        if (noise != null) {
            Map<String, Object> counts = Json.object(root.get("counts"));
            if (repeat) {
                h.append("<p>Noise: the baseline ran twice (A, A′); ").append(esc(noise.get("exchangesDiffering")))
                        .append(" of ").append(esc(noise.get("exchangesCompared")))
                        .append(" exchanges differed between them. ")
                        .append(esc(counts == null ? "?" : counts.get("noise")))
                        .append(" candidate differences at those places were treated as noise.</p>\n");
            } else {
                h.append("<p>Noise: no baseline repeat (A′); nondeterministic values may show up as findings.</p>\n");
            }
        }
        Map<String, Object> cov = Json.object(root.get("coverage"));
        if (cov != null) {
            h.append("<p>Endpoints: ").append(esc(cov.get("registeredEndpoints"))).append(" registered on B; ")
                    .append(esc(cov.get("exercisedEndpointsBaseline"))).append(" exercised on A, ")
                    .append(esc(cov.get("exercisedEndpointsCandidate"))).append(" on B.</p>\n");
        }
        environment(h, env, repeat);

        // findings
        h.append("<h2 id=\"findings-title\">Findings to review</h2>\n<section id=\"findings\">\n");
        if (active.isEmpty()) {
            h.append("<p>None.</p>\n");
        } else {
            h.append("<p class=\"muted\">Grouped by endpoint; the most severe first. Findings that are identical "
                    + "after masking are one entry. Each finding's raw records: run the <code>seismo show</code> "
                    + "command in the folder that holds <code>findings.json</code>.</p>\n<div class=\"filters\">");
            for (String l : LABELS) {
                if (activeCounts.get(l) > 0) {
                    h.append("<label><input type=\"checkbox\" checked data-filter=\"").append(l).append("\"> ")
                            .append(esc(TITLES.get(l))).append(" (").append(activeCounts.get(l)).append(")</label>");
                }
            }
            h.append("<label><input type=\"radio\" name=\"kind\" checked data-kindfilter=\"all\"> All kinds of change"
                    + "</label></div>\n");
            for (List<Map<String, Object>> e : byEndpoint(active).values()) {
                endpointSection(h, e, repeat, kinds);
            }
        }
        h.append("</section>\n");

        policySections(h, Json.object(root.get("config")), accepted, ignored, repeat);

        // uncovered, dependencies
        Object unc = root.get("uncovered");
        h.append("<h2>Endpoints no test exercised (not compared)</h2>\n");
        if (!(unc instanceof List<?> ul)) {
            h.append("<p class=\"muted\">Not recorded in this findings.json.</p>\n");
        } else if (ul.isEmpty()) {
            h.append("<p>None.</p>\n");
        } else {
            Map<String, Object> covU = Json.object(root.get("coverage"));
            if (covU != null && covU.get("registeredEndpoints") instanceof Json.Num rn) {
                long reg = Long.parseLong(rn.text());
                // the same numbers as the check and the comment: coverage, not the list's length
                long ex = covU.get("exercisedEndpointsCandidate") instanceof Json.Num en ? Long.parseLong(en.text())
                        : reg - ul.size();
                String line = Uncovered.neverCalled(reg, ex);
                if (line != null) {
                    h.append("<p><strong>").append(esc(line)).append("</strong>, so a \"no change\" says nothing ")
                            .append(line.startsWith("1 of ") ? "about it.</p>\n" : "about them.</p>\n");
                }
            }
            Map<String, List<String>> groups = Uncovered.read(root);
            if (groups.isEmpty()) { // findings.json from before F3
                h.append("<details class=\"fold\"><summary>").append(ul.size()).append(" endpoint(s)</summary><ul>");
                for (Object u : ul) {
                    h.append("<li><code>").append(esc(u)).append("</code></li>");
                }
                h.append("</ul></details>\n");
            } else {
                for (Map.Entry<String, List<String>> g : groups.entrySet()) {
                    h.append("<details class=\"fold\"><summary><code>").append(esc(g.getKey())).append("</code>: ")
                            .append(g.getValue().size()).append(" endpoint(s)</summary><ul>");
                    for (String u : g.getValue()) {
                        h.append("<li><code>").append(esc(u)).append("</code></li>");
                    }
                    h.append("</ul></details>\n");
                }
            }
        }
        Object deps = root.get("dependencyChanges");
        h.append("<h2>Dependency changes</h2>\n");
        if (!(deps instanceof List<?> dl)) {
            h.append("<p class=\"muted\">Not recorded in this findings.json.</p>\n");
        } else if (dl.isEmpty()) {
            h.append("<p>None.</p>\n");
        } else {
            Map<String, Object> sum = Json.object(root.get("dependencySummary"));
            Object transitive = sum == null ? null : sum.get("transitive");
            h.append("<p>").append(dl.size()).append(dl.size() == 1 ? " dependency changed" : " dependencies changed")
                    .append(transitive == null ? "" : " (" + esc(transitive) + " transitive)");
            if (root.get("upgrades") instanceof List<?> ups && !ups.isEmpty()) {
                List<String> names = new java.util.ArrayList<>();
                for (Object u : ups) {
                    Map<String, Object> m = Json.object(u);
                    if (m != null) {
                        names.add(m.get("name") + " " + m.get("from") + " → " + m.get("to"));
                    }
                }
                h.append(". Upgrades: ").append(esc(String.join(", ", names)));
            }
            h.append(". A transitive change can cause a finding as much as a direct one.</p>\n");
            h.append("<details class=\"fold\"><summary>").append(dl.size()).append(" changed</summary>")
                    .append("<div class=\"scroll\"><table><tr><th>Artifact</th><th>Change</th><th>Declared</th></tr>");
            for (Object d : dl) {
                Map<String, Object> m = Json.object(d);
                Object dir = m == null ? null : m.get("direct");
                h.append("<tr><td class=\"mono\">").append(esc(m == null ? d : m.get("artifact")))
                        .append("</td><td class=\"mono\">").append(esc(m == null ? "" : m.get("change")))
                        .append("</td><td>").append(dir == null ? "—" : Boolean.TRUE.equals(dir) ? "direct" : "transitive")
                        .append("</td></tr>");
            }
            h.append("</table></div></details>\n");
        }
        h.append("<footer>Seismo compares only the behavior your existing tests exercise. \"No differences\" never "
                + "means \"safe to merge\". Values are redacted before this page is written.</footer>\n");
        h.append("</main>\n<script>").append(JS).append("</script>\n</body>\n</html>\n");
        return h.toString();
    }

    private static String exitMeaning(Object exit) {
        return switch (String.valueOf(exit)) {
            case "0" -> "no blocking findings";
            case "1" -> "blocking findings";
            case "2" -> "inconclusive";
            default -> "error";
        };
    }

    private static Object or(Object v, Object dflt) {
        return v == null ? dflt : v;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> list(Object o) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (o instanceof List<?> l) {
            for (Object e : l) {
                if (e instanceof Map<?, ?> m) {
                    out.add((Map<String, Object>) m);
                }
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ what changed, legend

    /** The kind of change a finding is: label, category, kind and the header name or generic JSON path. */
    static String kindKey(Map<String, Object> f) {
        return labelClass(f.get("label")) + "|" + Json.str(f, "category") + "|" + Json.str(f, "kind") + "|"
                + kindName(f);
    }

    private static String kindName(Map<String, Object> f) {
        String path = Json.str(f, "path");
        if (path == null) {
            return "";
        }
        return "body".equals(Json.str(f, "category")) && path.startsWith("$") ? JsonDiff.generic(path) : path;
    }

    private static String kindTitle(Map<String, Object> f) {
        String name = kindName(f);
        return esc(f.get("category")) + " " + esc(f.get("kind")) + (name.isEmpty() ? "" : " <code>" + esc(name)
                + "</code>");
    }

    /** Kind key → {@code k0, k1, ...}: ordered by severity, then by number of findings, then by key. */
    static Map<String, String> kindIds(List<Map<String, Object>> active) {
        Map<String, List<Map<String, Object>>> by = byKind(active);
        Map<String, String> ids = new LinkedHashMap<>();
        int i = 0;
        for (String k : by.keySet()) {
            ids.put(k, "k" + i++);
        }
        return ids;
    }

    private static Map<String, List<Map<String, Object>>> byKind(List<Map<String, Object>> active) {
        Map<String, List<Map<String, Object>>> by = new TreeMap<>();
        for (Map<String, Object> f : active) {
            by.computeIfAbsent(kindKey(f), k -> new ArrayList<>()).add(f);
        }
        List<Map.Entry<String, List<Map<String, Object>>>> entries = new ArrayList<>(by.entrySet());
        entries.sort((x, y) -> {
            int c = Integer.compare(severity(x.getValue()), severity(y.getValue()));
            if (c != 0) {
                return c;
            }
            c = Integer.compare(y.getValue().size(), x.getValue().size());
            return c != 0 ? c : x.getKey().compareTo(y.getKey());
        });
        Map<String, List<Map<String, Object>>> out = new LinkedHashMap<>();
        for (Map.Entry<String, List<Map<String, Object>>> e : entries) {
            out.put(e.getKey(), e.getValue());
        }
        return out;
    }

    private static void whatChanged(StringBuilder h, Map<String, Object> env, List<Map<String, Object>> active,
            Map<String, String> kinds) {
        Map<String, Object> a = env == null ? null : Json.object(env.get("A"));
        Map<String, Object> b = env == null ? null : Json.object(env.get("B"));
        h.append("<div class=\"box what\"><strong>What changed</strong>");
        if (a != null && b != null) {
            Object ba = a.get("springBoot");
            Object bb = b.get("springBoot");
            h.append("<p>Spring Boot ").append(Objects.equals(ba, bb) ? esc(or(ba, "?")) + " on both sides"
                    : esc(or(ba, "?")) + " → " + esc(or(bb, "?"))).append('.');
            if (!Objects.equals(a.get("java"), b.get("java"))) {
                h.append(" Java: ").append(esc(or(a.get("java"), "?"))).append(" → ").append(esc(or(b.get("java"), "?")))
                        .append('.');
            }
            h.append("</p>\n");
        }
        if (active.isEmpty()) {
            h.append("<p>No findings to review.</p></div>\n");
            return;
        }
        Map<String, List<Map<String, Object>>> by = byKind(active);
        h.append("<p>").append(by.size()).append(" kind(s) of change in the findings to review, most severe and most "
                + "frequent first. Choose one to show only its findings.</p>\n");
        h.append("<div class=\"scroll kinds\"><table><tr><th>Label</th><th>Change</th><th>Findings</th><th>Endpoints"
                + "</th><th>Show only</th></tr>\n");
        int n = 0;
        for (Map.Entry<String, List<Map<String, Object>>> e : by.entrySet()) {
            if (n++ == TOP_KINDS) {
                h.append("</table></div>\n<details class=\"fold\"><summary>").append(by.size() - TOP_KINDS)
                        .append(" more kind(s)</summary><div class=\"scroll kinds\"><table>\n");
            }
            Map<String, Object> f = e.getValue().get(0);
            String label = labelClass(f.get("label"));
            long endpoints = e.getValue().stream().map(x -> Json.str(x, "endpoint")).filter(Objects::nonNull)
                    .distinct().count();
            h.append("<tr><td><span class=\"badge ").append(label).append("\">").append(esc(Finding.Label.term(Json.str(f, "label"))))
                    .append("</span></td><td>").append(kindTitle(f)).append("</td><td class=\"num\">")
                    .append(e.getValue().size()).append("</td><td class=\"num\">").append(endpoints)
                    .append("</td><td><label><input type=\"radio\" name=\"kind\" data-kindfilter=\"")
                    .append(kinds.get(e.getKey())).append("\"> show</label></td></tr>\n");
        }
        h.append("</table></div>");
        if (by.size() > TOP_KINDS) {
            h.append("</details>");
        }
        h.append("</div>\n");
    }

    private static void legend(StringBuilder h) {
        h.append("<ul class=\"legend\">"
                + "<li><strong>regression</strong>: a test that passed on the baseline fails on the candidate, a test "
                + "class fails as a whole, or a call's status goes from below 400 to 400 or above.</li>"
                + "<li><strong>potentially breaking</strong> (<code>breaking</code> in findings.json and --fail-on): a change "
                + "likely to break clients: a field "
                + "removed, a value's type or format changed, a different media type, or another status change.</li>"
                + "<li><strong>changed</strong>: a difference that is not noise and was not classified as a "
                + "regression or potentially breaking, such as a changed value, a field or header added, removed or changed, or a "
                + "call added or removed.</li>"
                + "<li><strong>inconclusive</strong>: a difference Seismo cannot judge: the same place differed "
                + "between A and A′, the test was flaky, or its test class failed or the test did not succeed.</li>"
                + "<li><strong>A′</strong>: the baseline run a second time; what differs between A and A′ is treated "
                + "as noise. <mark class=\"del\">Removed</mark> and <mark class=\"add\">added</mark> text is marked "
                + "against the other side (A′ against A: <mark class=\"alt\">marked</mark>); "
                + "<span class=\"masked\">dimmed text</span> is a generated part (timestamp, UUID, JWT, long number) "
                + "that is masked when comparing.</li>"
                + "<li><strong>(no route matched)</strong>: the request matched no registered endpoint; its path is "
                + "shown.</li></ul>\n");
    }

    // ------------------------------------------------------------------ config

    private static void config(StringBuilder h, Map<String, Object> c) {
        if (c == null) {
            return;
        }
        String status = Json.str(c, "status");
        Map<String, Object> src = Json.object(c.get("source"));
        if ("base".equals(status) || "flag".equals(status)) {
            h.append("<p class=\"muted\">Config: <code>").append(esc(src == null ? ".seismo.yml" : src.get("file")))
                    .append("</code>");
            Object commit = src == null ? null : src.get("commit");
            if (commit != null) {
                String s = commit.toString();
                h.append(" from base commit <code>").append(esc(s.substring(0, Math.min(10, s.length()))))
                        .append("</code>");
            } else {
                h.append(" (given with --config)");
            }
            h.append(".</p>\n");
            if (Boolean.TRUE.equals(c.get("headDiffers"))) {
                h.append("<div class=\"box warn\"><code>.seismo.yml</code> differs on the head. The base version is "
                        + "applied; changes take effect after merge.</div>\n");
            }
            for (Map<String, Object> r : list(c.get("expiringSoon"))) {
                h.append("<div class=\"box warn\">Acceptance <code>").append(esc(r.get("rule"))).append("</code> (line ")
                        .append(esc(r.get("line"))).append(") expires on ").append(esc(r.get("expires")))
                        .append(", within 14 days.</div>\n");
            }
        } else if ("head-only".equals(status)) {
            h.append("<div class=\"box warn\">Config: none applied. ").append(esc(c.get("message"))).append(".</div>\n");
        } else {
            h.append("<p class=\"muted\">Config: no <code>.seismo.yml</code> applied.</p>\n");
        }
    }

    private static void policySections(StringBuilder h, Map<String, Object> c, List<Map<String, Object>> accepted,
            List<Map<String, Object>> ignored, boolean repeat) {
        if (c == null) {
            return;
        }
        String status = Json.str(c, "status");
        if (!"base".equals(status) && !"flag".equals(status)) {
            return;
        }
        h.append("<h2>Config results</h2>\n");
        if (accepted.isEmpty()) {
            h.append("<p>Accepted by config: none.</p>\n");
        } else {
            h.append("<details class=\"section\"><summary>Accepted by config: ").append(accepted.size())
                    .append(" finding(s), not counted</summary>\n");
            byRule(h, accepted, repeat);
            h.append("</details>\n");
        }
        if (ignored.isEmpty()) {
            h.append("<p>Ignored by config: none.</p>\n");
        } else {
            Map<String, List<Map<String, Object>>> rules = groupByRule(ignored);
            h.append("<p>Ignored by config: ").append(ignored.size()).append(" finding(s), not counted.</p>\n")
                    .append("<div class=\"scroll\"><table><tr><th>Rule</th><th>Line</th><th>Reason</th><th>Findings</th>"
                            + "</tr>");
            for (List<Map<String, Object>> g : rules.values()) {
                Map<String, Object> p = Json.object(g.get(0).get("policy"));
                Map<String, Object> s = Json.object(p.get("source"));
                h.append("<tr><td><code>").append(esc(p.get("rule"))).append("</code></td><td class=\"num\">")
                        .append(esc(s == null ? "" : s.get("line"))).append("</td><td>").append(esc(p.get("reason")))
                        .append("</td><td class=\"num\">").append(g.size()).append("</td></tr>");
            }
            h.append("</table></div>\n<details class=\"section\"><summary>Show the ignored findings</summary>\n");
            byRule(h, ignored, repeat);
            h.append("</details>\n");
        }
        List<Map<String, Object>> expired = list(c.get("expired"));
        if (!expired.isEmpty()) {
            h.append("<h3 class=\"sub\">Expired acceptances</h3><ul>");
            for (Map<String, Object> r : expired) {
                h.append("<li><code>").append(esc(r.get("rule"))).append("</code> (line ").append(esc(r.get("line")))
                        .append(") expired on ").append(esc(r.get("expires"))).append("; the ")
                        .append(esc(r.get("matched"))).append(" finding(s) it matches count again.</li>");
            }
            h.append("</ul>\n");
        }
        List<Map<String, Object>> unused = list(c.get("unusedRules"));
        h.append("<h3 class=\"sub\">Unused rules</h3>\n");
        if (unused.isEmpty()) {
            h.append("<p>None: every rule matched something.</p>\n");
        } else {
            h.append("<p>These <code>.seismo.yml</code> rules matched nothing in this comparison.</p><ul>");
            for (Map<String, Object> r : unused) {
                h.append("<li><code>").append(esc(r.get("rule"))).append("</code> (line ").append(esc(r.get("line")))
                        .append(")</li>");
            }
            h.append("</ul>\n");
        }
    }

    private static Map<String, List<Map<String, Object>>> groupByRule(List<Map<String, Object>> fs) {
        Map<String, List<Map<String, Object>>> out = new LinkedHashMap<>();
        for (Map<String, Object> f : fs) {
            out.computeIfAbsent(Json.str(Json.object(f.get("policy")), "rule"), k -> new ArrayList<>()).add(f);
        }
        return out;
    }

    private static void byRule(StringBuilder h, List<Map<String, Object>> fs, boolean repeat) {
        for (List<Map<String, Object>> g : groupByRule(fs).values()) {
            Map<String, Object> p = Json.object(g.get(0).get("policy"));
            Map<String, Object> s = Json.object(p.get("source"));
            h.append("<p><code>").append(esc(p.get("rule"))).append("</code> (line ")
                    .append(esc(s == null ? "?" : s.get("line"))).append(')');
            if (p.get("reason") != null) {
                h.append(": ").append(esc(p.get("reason")));
            }
            if (p.get("expires") != null) {
                h.append(" (until ").append(esc(p.get("expires"))).append(')');
            }
            h.append(", ").append(g.size()).append(" finding(s).</p>\n");
            for (List<Map<String, Object>> e : byEndpoint(g).values()) {
                endpointSection(h, e, repeat, null);
            }
        }
    }

    // ------------------------------------------------------------------ environment

    private static final String[][] ENV_ROWS = {
        {"commit", "Commit"}, {"springBoot", "Spring Boot"}, {"java", "Java"}, {"maven", "Maven"}, {"gradle", "Gradle"},
        {"python", "Python"}, {"framework", "Framework"}, {"os", "OS"},
        {"runnerImage", "Runner image"}, {"containerImages", "Container images"}, {"build", "Build"},
        {"tests", "Tests (passed / total)"}, {"testClassesFailed", "Test classes that failed as a whole"},
        {"exchanges", "HTTP exchanges captured"}, {"endpointsExercised", "Endpoints exercised / registered"},
        {"durationSeconds", "Test run"},
    };

    private static void environment(StringBuilder h, Map<String, Object> env, boolean repeat) {
        h.append("<h2>Environment</h2>\n");
        if (env == null) {
            h.append("<p class=\"muted\">Not recorded in this findings.json.</p>\n");
            return;
        }
        List<String> sides = new ArrayList<>(List.of("A"));
        if (repeat && env.get("A2") != null) {
            sides.add("A2");
        }
        sides.add("B");
        h.append("<div class=\"scroll\"><table><tr><th></th>");
        for (String s : sides) {
            h.append("<th>").append(s.equals("A") ? "Baseline (A)" : s.equals("A2") ? "Baseline repeat (A′)"
                    : "Candidate (B)").append("</th>");
        }
        h.append("</tr>\n");
        for (String[] row : ENV_ROWS) {
            boolean optional = row[0].equals("gradle") || row[0].equals("python") || row[0].equals("framework");
            if (optional && sides.stream().allMatch(s -> Json.object(env.get(s)) == null
                    || Json.object(env.get(s)).get(row[0]) == null)) {
                continue; // F8, F10: rows only for Gradle builds and Python projects
            }
            boolean python = sides.stream().anyMatch(s -> Json.object(env.get(s)) != null
                    && Json.object(env.get(s)).get("python") != null);
            if (python && (row[0].equals("java") || row[0].equals("maven") || row[0].equals("springBoot"))) {
                continue; // F10: Java rows mean nothing for a Python project
            }
            h.append("<tr><th>").append(esc(row[1])).append("</th>");
            for (String s : sides) {
                h.append("<td class=\"mono\">").append(esc(envCell(Json.object(env.get(s)), row[0]))).append("</td>");
            }
            h.append("</tr>\n");
        }
        h.append("</table></div>\n");
        Map<String, Object> a = Json.object(env.get("A"));
        Map<String, Object> b = Json.object(env.get("B"));
        if (a != null && b != null && !Objects.equals(a.get("containerImages"), b.get("containerImages"))) {
            h.append("<div class=\"box warn\">Environment finding: the sides used different container images."
                    + "</div>\n");
        }
        for (String s : sides) {
            Map<String, Object> e = Json.object(env.get(s));
            if (e != null && "0".equals(Json.str(e, "exchanges")) && !"0".equals(Json.str(e, "endpointsRegistered"))
                    && !"failed".equals(Json.str(e, "build")) && e.get("endpointsRegistered") != null) {
                h.append("<div class=\"box warn\">Not observed on ").append(esc(s)).append(": ")
                        .append(esc(e.get("endpointsRegistered"))).append(" endpoints were registered but no HTTP "
                                + "exchange was captured, so HTTP behavior was not compared there.</div>\n");
            }
        }
    }

    private static String envCell(Map<String, Object> e, String field) {
        if (e == null) {
            return "—";
        }
        Object v = e.get(field);
        return switch (field) {
            case "commit" -> v == null ? "—" : v.toString().substring(0, Math.min(10, v.toString().length()));
            case "tests" -> or(e.get("testsPassed"), "?") + " / " + or(v, "?");
            case "endpointsExercised" -> or(v, "?") + " / " + or(e.get("endpointsRegistered"), "?");
            case "durationSeconds" -> v == null ? "—" : v + " s";
            case "containerImages" -> v instanceof List<?> l ? (l.isEmpty() ? "none" : String.join(", ",
                    l.stream().map(String::valueOf).toList())) : "—";
            default -> v == null ? "—" : v.toString();
        };
    }

    // ------------------------------------------------------------------ findings

    /** Endpoint → findings, the endpoints with the most severe finding first, then by name; tests last. */
    static Map<String, List<Map<String, Object>>> byEndpoint(List<Map<String, Object>> fs) {
        Map<String, List<Map<String, Object>>> groups = new TreeMap<>();
        for (Map<String, Object> f : fs) {
            String ep = Json.str(f, "endpoint");
            groups.computeIfAbsent(ep == null ? "" : ep, k -> new ArrayList<>()).add(f);
        }
        List<Map.Entry<String, List<Map<String, Object>>>> entries = new ArrayList<>(groups.entrySet());
        entries.sort((x, y) -> {
            if (x.getKey().isEmpty() != y.getKey().isEmpty()) {
                return x.getKey().isEmpty() ? 1 : -1;
            }
            int c = Integer.compare(severity(x.getValue()), severity(y.getValue()));
            return c != 0 ? c : x.getKey().compareTo(y.getKey());
        });
        Map<String, List<Map<String, Object>>> out = new LinkedHashMap<>();
        for (Map.Entry<String, List<Map<String, Object>>> e : entries) {
            out.put(e.getKey(), e.getValue());
        }
        return out;
    }

    private static int severity(List<Map<String, Object>> fs) {
        int best = LABELS.size();
        for (Map<String, Object> f : fs) {
            int i = LABELS.indexOf(Json.str(f, "label"));
            if (i >= 0 && i < best) {
                best = i;
            }
        }
        return best;
    }

    /**
     * Findings of one endpoint that fold into one entry: same label, category, kind, path, note and policy, and
     * values equal after masking ({@link TextDiff#masked}). Order of first appearance.
     */
    static List<List<Map<String, Object>>> folds(List<Map<String, Object>> fs) {
        Map<String, List<Map<String, Object>>> out = new LinkedHashMap<>();
        for (Map<String, Object> f : fs) {
            Map<String, Object> p = Json.object(f.get("policy"));
            String key = String.join("\u0001", String.valueOf(f.get("label")), String.valueOf(f.get("category")),
                    String.valueOf(f.get("kind")), String.valueOf(f.get("path")), String.valueOf(f.get("note")),
                    p == null ? "" : Json.str(p, "action") + "/" + Json.str(p, "rule"),
                    String.valueOf(TextDiff.masked(Json.str(f, "before"))),
                    String.valueOf(TextDiff.masked(Json.str(f, "repeat"))),
                    String.valueOf(TextDiff.masked(Json.str(f, "after"))));
            out.computeIfAbsent(key, k -> new ArrayList<>()).add(f);
        }
        return new ArrayList<>(out.values());
    }

    private static void endpointSection(StringBuilder h, List<Map<String, Object>> fs, boolean repeat,
            Map<String, String> kinds) {
        String ep = Json.str(fs.get(0), "endpoint");
        List<List<Map<String, Object>>> entries = folds(fs);
        h.append("<section class=\"endpoint\"><header><h3>").append(esc(endpointTitle(ep)))
                .append("</h3><span class=\"muted\">").append(fs.size()).append(" finding(s)");
        if (entries.size() < fs.size()) {
            h.append(" in ").append(entries.size()).append(" entr").append(entries.size() == 1 ? "y" : "ies");
        }
        h.append("</span></header>\n");
        for (List<Map<String, Object>> e : entries) {
            entry(h, e, repeat, kinds);
        }
        h.append("</section>\n");
    }

    private static void entry(StringBuilder h, List<Map<String, Object>> g, boolean repeat, Map<String, String> kinds) {
        Map<String, Object> f = g.get(0);
        String label = labelClass(f.get("label"));
        h.append("<article class=\"finding\" data-label=\"").append(label).append('"');
        if (kinds != null && kinds.containsKey(kindKey(f))) {
            h.append(" data-kind=\"").append(kinds.get(kindKey(f))).append('"');
        }
        h.append(" data-n=\"").append(g.size()).append("\">\n<div class=\"head\">")
                .append("<span class=\"badge ").append(label).append("\">").append(esc(Finding.Label.term(Json.str(f, "label")))).append("</span> ")
                .append("<strong>").append(esc(f.get("category"))).append(' ').append(esc(f.get("kind")))
                .append("</strong>");
        if (f.get("path") != null) {
            h.append(" <code>").append(esc(f.get("path"))).append("</code>");
        }
        if (f.get("note") != null) {
            h.append(" <span class=\"muted\">(").append(esc(f.get("note"))).append(")</span>");
        }
        h.append("</div>\n");
        boolean folded = g.size() > 1;
        if (!folded) {
            test(h, f);
        } else {
            boolean rawDiffer = g.stream().anyMatch(x -> !Objects.equals(x.get("before"), f.get("before"))
                    || !Objects.equals(x.get("repeat"), f.get("repeat")) || !Objects.equals(x.get("after"), f.get("after")));
            h.append("<p>Seen in <strong>").append(g.size()).append(" tests</strong>")
                    .append(rawDiffer ? "; " + MASKED_NOTE + ". Example from the first test:" : "; identical values.")
                    .append("</p>\n");
        }
        if (f.get("key") != null && f.get("key").toString().endsWith(" | error")) {
            h.append("<p class=\"muted\">Error page (Boot ERROR dispatch).</p>\n");
        }
        values(h, f, repeat, true);
        if (!folded) {
            showLine(h, f);
        } else {
            h.append("<details class=\"fold\"><summary>All ").append(g.size())
                    .append(" tests: their values, ids and show commands</summary>\n");
            for (Map<String, Object> x : g) {
                h.append("<div class=\"occ\">");
                test(h, x);
                values(h, x, repeat, false);
                showLine(h, x);
                h.append("</div>\n");
            }
            h.append("</details>\n");
        }
        Map<String, Object> known = Json.object(f.get("known"));
        KnownChanges.Entry kc = known == null ? null : KnownChanges.byId(Json.str(known, "id"));
        if (kc != null) { // F7: text from the bundled catalog, never from findings.json
            h.append("<div class=\"box\"><strong>Known upgrade change</strong>: ").append(esc(kc.title()))
                    .append(". ").append(esc(kc.why())).append(" <a href=\"").append(esc(kc.source()))
                    .append("\" rel=\"noopener noreferrer\">Source</a>. Still counted; accept it or lock it in.</div>\n");
        }
        Map<String, Object> p = Json.object(f.get("policy"));
        if (p == null) {
            lockIn(h, f, folded);
        }
        if (p != null) {
            h.append("<p class=\"muted\">").append(esc(p.get("action"))).append(" by rule <code>")
                    .append(esc(p.get("rule"))).append("</code>");
            if (p.get("reason") != null) {
                h.append(": ").append(esc(p.get("reason")));
            }
            if (p.get("expires") != null) {
                h.append(" (until ").append(esc(p.get("expires"))).append(')');
            }
            h.append("</p>\n");
        }
        h.append("</article>\n");
    }

    /** F2: the assertion that pins the baseline (add it to the test) and the rule that accepts the change. */
    private static void lockIn(StringBuilder h, Map<String, Object> f, boolean folded) {
        LockIn.Assertion a = PYTHON.get() ? null : LockIn.of(f);
        PyLockIn.Assertion py = PYTHON.get() ? PyLockIn.of(f) : null;
        if (a == null && py == null && f.get("id") == null) {
            return;
        }
        h.append("<details class=\"fold lockin\"><summary>Lock it in or accept it</summary>\n");
        if (py != null) { // F10
            h.append("<p>Keep the baseline: add this to ").append(folded ? "each pytest test above" : "the pytest test above")
                    .append(", after the call, where <code>response</code> is what the test client returned. It passes ")
                    .append("on the base and fails on the head.</p>\n<pre><code>");
            if (py.needsRe()) {
                h.append("import re\n\n");
            }
            h.append(esc(py.code())).append("</code></pre>\n");
        }
        if (a != null) {
            h.append("<p>Keep the baseline: add this to ").append(folded ? "each test above" : "the test above")
                    .append(", after <code>mockMvc.perform(...)</code>. It passes on the base and fails on the head.")
                    .append("</p>\n<pre><code>");
            for (String i : a.imports()) {
                if (!i.equals(LockIn.JSON_HELPER) && !i.equals(LockIn.ASSERT_EQUALS)) {
                    h.append(esc("import " + i + ";")).append('\n');
                }
            }
            h.append('\n').append(esc(a.code())).append("</code></pre>\n");
            if (a.server() != null) {
                h.append("<p>In a test that calls a real server, where <code>status</code> and <code>body</code> are ")
                        .append("the response's status code and body text:</p>\n<pre><code>");
                for (String i : a.imports()) {
                    if (!i.equals(LockIn.RESULT_MATCHERS)) {
                        h.append(esc("import " + i + ";")).append('\n');
                    }
                }
                h.append('\n').append(esc(a.server())).append("</code></pre>\n");
                if (a.server().contains("new ")) {
                    h.append("<p class=\"muted\">In a Kotlin test, write it without <code>new</code>.</p>\n");
                }
            }
        }
        if (f.get("id") != null) {
            h.append("<p>Or accept the change, in its own pull request first (the config is read from the base):</p>\n")
                    .append("<pre><code>").append(esc(LockIn.acceptSnippet(f, null))).append("</code></pre>\n");
        }
        h.append("</details>\n");
    }

    private static void test(StringBuilder h, Map<String, Object> f) {
        if (f.get("testId") != null) {
            h.append("<p class=\"muted\">Test: <span class=\"mono\">").append(esc(Report.shortTest(Json.str(f, "testId"))))
                    .append("</span></p>\n");
        }
    }

    private static void showLine(StringBuilder h, Map<String, Object> f) {
        Object id = f.get("id");
        if (id != null) {
            h.append("<p class=\"muted\">Id <code>").append(esc(id)).append("</code> · raw records: <code class=\"cmd\">")
                    .append("seismo show --out . --id ").append(esc(id)).append("</code></p>\n");
        }
    }

    /**
     * What a side shows: the rendered value, or null when the field, header, call or test does not exist on that side
     * (rendered {@code null} for an {@code added} finding on the baseline, a {@code removed} one on the candidate).
     */
    static String shown(Map<String, Object> f, String field) {
        String v = Json.str(f, field);
        if (v == null || !"null".equals(v)) {
            return v;
        }
        String kind = Json.str(f, "kind");
        boolean beforeSide = !"after".equals(field);
        if ("added".equals(kind) && beforeSide || "removed".equals(kind) && !beforeSide) {
            return null;
        }
        if ("test-class".equals(Json.str(f, "category"))
                && ("failed".equals(kind) && beforeSide || "recovered".equals(kind) && !beforeSide)) {
            return null;
        }
        return v;
    }

    private static void values(StringBuilder h, Map<String, Object> f, boolean repeat, boolean marked) {
        String a = shown(f, "before");
        String r = repeat && f.containsKey("repeat") ? shown(f, "repeat") : null;
        String b = shown(f, "after");
        h.append("<div class=\"scroll\"><table class=\"vals\">");
        if (marked) {
            TextDiff.Result ab = TextDiff.diff(a == null ? "" : a, b == null ? "" : b);
            cell(h, "Baseline (A)", a, ab.left(), "del");
            if (repeat && f.containsKey("repeat")) {
                cell(h, "Repeat (A′)", r, TextDiff.diff(a == null ? "" : a, r == null ? "" : r).right(), "alt");
            }
            cell(h, "Candidate (B)", b, ab.right(), "add");
        } else {
            cell(h, "Baseline (A)", a, null, null);
            if (repeat && f.containsKey("repeat")) {
                cell(h, "Repeat (A′)", r, null, null);
            }
            cell(h, "Candidate (B)", b, null, null);
        }
        h.append("</table></div>\n");
    }

    /** One value cell: "(absent)", or the value (marked when segments are given), folded when long. */
    private static void cell(StringBuilder h, String side, String v, List<TextDiff.Segment> segs, String markClass) {
        h.append("<tr><th>").append(side).append("</th><td>");
        if (v == null) {
            h.append("<span class=\"absent\">(absent)</span>");
        } else if (v.length() <= FOLD_AT) {
            h.append("<pre>").append(segs == null ? esc(v) : segments(segs, markClass)).append("</pre>");
        } else {
            h.append("<details class=\"fold\"><summary><span class=\"preview mono\">");
            if (segs == null) {
                int end = Character.isHighSurrogate(v.charAt(FOLD_AT - 1)) ? FOLD_AT - 1 : FOLD_AT;
                h.append(esc(v.substring(0, end))).append('…');
            } else {
                TextDiff.Window w = TextDiff.window(segs, PREVIEW_LEAD, FOLD_AT);
                h.append(w.cutBefore() ? "…" : "").append(segments(w.segments(), markClass))
                        .append(w.cutAfter() ? "…" : "");
            }
            h.append("</span> (").append(v.length()).append(" characters; show all)</summary><pre>")
                    .append(segs == null ? esc(v) : segments(segs, markClass)).append("</pre></details>");
        }
        h.append("</td></tr>\n");
    }

    private static String segments(List<TextDiff.Segment> segs, String markClass) {
        StringBuilder sb = new StringBuilder();
        for (TextDiff.Segment s : segs) {
            switch (s.type()) {
                case SAME -> sb.append(esc(s.text()));
                case MASKED -> sb.append("<span class=\"masked\">").append(esc(s.text())).append("</span>");
                case CHANGED -> sb.append("<mark class=\"").append(markClass).append("\">").append(esc(s.text()))
                        .append("</mark>");
            }
        }
        return sb.toString();
    }
}
