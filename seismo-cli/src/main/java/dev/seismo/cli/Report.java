package dev.seismo.cli;

import dev.seismo.cli.Finding.Label;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** {@code report.md} (for humans, redacted) and {@code findings.json} (structured, redacted). */
final class Report {

    static final String REDACTED = Redactor.REDACTED;
    private static final int MAX_VALUE = 120;
    private static final int MAX_GROUPS_PER_LABEL = 40;

    private Report() {
    }

    // ------------------------------------------------------------------ redaction + rendering

    /** Compact, redacted, truncated rendering of a value found at {@code path} (built-in redaction only). */
    static String render(Object v, String path) {
        return render(v, path, Redactor.DEFAULT);
    }

    /**
     * Compact, redacted, truncated rendering of a value found at {@code path}. Used only for report grouping keys
     * ({@link Finding#groupKey()}), whose order must stay stable; reports show {@link #full} or {@link #excerpts}.
     */
    static String render(Object v, String path, Redactor rd) {
        String s = full(v, path, rd);
        return s.length() > MAX_VALUE ? s.substring(0, MAX_VALUE) + "…" : s;
    }

    /** Compact, redacted rendering of a value found at {@code path}, never cut (step 2b). */
    static String full(Object v, String path, Redactor rd) {
        if (v != null && rd.hides(path)) {
            return REDACTED;
        }
        return v instanceof String str ? quote(str)
                : Json.write(rd.redact(v, path != null && path.startsWith("$") ? path : null));
    }

    /** Characters kept before the first difference in a {@code report.md} excerpt. */
    static final int EXCERPT_LEAD = 30;

    /**
     * Excerpts of two renderings for a {@code report.md} cell: at most about {@value #MAX_VALUE} characters each,
     * starting a little before the first real difference ({@link TextDiff#excerpt}; before step 2c, the first raw
     * character difference, which could be a masked timestamp). Cut ends are marked with "…".
     */
    static String[] excerpts(String x, String y) {
        if (x == null || y == null) {
            return new String[] {x == null ? null : cut(x, 0), y == null ? null : cut(y, 0)};
        }
        // step 2c: token-aligned, starting at the first real difference (a masked timestamp is not one)
        return TextDiff.excerpt(x, y, EXCERPT_LEAD, MAX_VALUE);
    }

    private static String cut(String s, int start) {
        int from = Math.min(start, Math.max(0, s.length() - MAX_VALUE));
        if (from > 0 && Character.isLowSurrogate(s.charAt(from))) {
            from--;
        }
        int to = Math.min(s.length(), from + MAX_VALUE);
        if (to < s.length() && Character.isHighSurrogate(s.charAt(to - 1))) {
            to--;
        }
        return (from > 0 ? "…" : "") + s.substring(from, to) + (to < s.length() ? "…" : "");
    }

    /** Built-in field-name redaction (no paths). */
    static Object redact(Object v) {
        return Redactor.DEFAULT.redact(v, null);
    }

    static String quoteJson(String s) {
        return quote(s);
    }

    private static String quote(String s) {
        StringBuilder sb = new StringBuilder();
        Json.string(sb, s);
        return sb.toString();
    }

    static String shortTest(String uniqueId) {
        if (uniqueId == null) {
            return null;
        }
        if (!uniqueId.contains("[class:") && uniqueId.contains("::")) {
            return uniqueId; // F10: a pytest node id (tests/test_notes.py::test_create) already reads well
        }
        String cls = uniqueId.replaceAll(".*\\[class:([^\\]]*)\\].*", "$1");
        cls = cls.substring(cls.lastIndexOf('.') + 1);
        String rest = uniqueId.replaceAll(".*\\[class:[^\\]]*\\]/?", "").replaceAll("\\[[a-z-]+:", "")
                .replace("]", "").replace("/", " ");
        return rest.isBlank() ? cls : cls + "#" + rest;
    }

    // ------------------------------------------------------------------ report-only grouping (findings unchanged)

    private static final String EMPTY_SHA256 = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";
    private static final Pattern SEGMENT = Pattern.compile("\\.([A-Za-z_$][A-Za-z0-9_$]*)|\\['((?:[^'\\\\]|\\\\.)*)']|\\[(\\d+)]");

    /**
     * A body field added or removed on its own (not a collapsed container): may share a report row with its sibling
     * fields. Value, type, format and replaced changes, and every non-body category, never do.
     */
    private static boolean siblingEligible(Finding f) {
        if (!"body".equals(f.category()) || f.path() == null || f.collapsed()
                || !("added".equals(f.kind()) || "removed".equals(f.kind())) || parentPath(f.path()) == null) {
            return false;
        }
        // object fields only: a path ending in an index is an array element ({@code [3]}), a quoted name is a field
        return !f.path().endsWith("]") || f.path().endsWith("']");
    }

    /** Same label, same exchange, same parent object (generic path), same kind, same note. */
    private static String exchangeSiblingKey(Finding f) {
        return f.label() + "|" + f.key() + "|" + JsonDiff.generic(parentPath(f.path())) + "|" + f.kind() + "|" + f.note();
    }

    /** For each exchange and parent object: the names of the fields added (or removed) there, sorted. */
    static Map<String, TreeSet<String>> siblingFieldSets(List<Finding> findings) {
        Map<String, TreeSet<String>> sets = new LinkedHashMap<>();
        for (Finding f : findings) {
            if (siblingEligible(f)) {
                sets.computeIfAbsent(exchangeSiblingKey(f), k -> new TreeSet<>()).add(fieldName(f.path()));
            }
        }
        return sets;
    }

    private static TreeSet<String> siblingFields(Finding f, Map<String, TreeSet<String>> sets) {
        return siblingEligible(f) ? sets.get(exchangeSiblingKey(f)) : null;
    }

    /**
     * Report row key for sibling fields: label, kind, parent path and the exact field set, but not the endpoint, so
     * an identical change on several endpoints (a shared contract change) is one row. Null when not eligible.
     */
    static String siblingGroupKey(Finding f, Map<String, TreeSet<String>> sets) {
        TreeSet<String> fields = siblingFields(f, sets);
        if (fields == null) {
            return null;
        }
        return "sibling|" + f.label() + "|" + JsonDiff.generic(parentPath(f.path())) + "|" + f.kind() + "|" + f.note()
                + "|" + String.join(",", fields);
    }

    /** {@code $.a.b[0].c} → {@code $.a.b[0]}; null for {@code $}. */
    static String parentPath(String path) {
        Matcher m = SEGMENT.matcher(path);
        int last = -1;
        while (m.find()) {
            last = m.start();
        }
        return last < 0 ? null : path.substring(0, last);
    }

    private static String fieldName(String path) {
        Matcher m = SEGMENT.matcher(path);
        String name = null;
        while (m.find()) {
            name = m.group(1) != null ? m.group(1) : m.group(2) != null ? m.group(2) : "[*]";
        }
        return name;
    }

    /** The JSON value at {@code path} in one side's exchange, or null. */
    @SuppressWarnings("unchecked")
    static Object at(Observations side, String key, String path) {
        Observations.Exchange x = side == null || key == null ? null : side.exchanges().get(key);
        if (x == null || x.json() == Observations.NO_JSON || path == null) {
            return null;
        }
        Object v = x.json();
        Matcher m = SEGMENT.matcher(path);
        while (m.find() && v != null) {
            if (m.group(3) != null) {
                int i = Integer.parseInt(m.group(3));
                v = v instanceof List<?> l && i < l.size() ? l.get(i) : null;
            } else {
                String name = m.group(1) != null ? m.group(1) : m.group(2).replace("\\'", "'");
                v = v instanceof Map<?, ?> mp ? ((Map<String, Object>) mp).get(name) : null;
            }
        }
        return v;
    }

    private static TreeSet<String> kept(Object before, Object after) {
        TreeSet<String> out = new TreeSet<>();
        if (before instanceof Map<?, ?> x && after instanceof Map<?, ?> y) {
            for (Object k : x.keySet()) {
                if (y.containsKey(k)) {
                    out.add(k.toString());
                }
            }
        }
        return out;
    }

    /** A body compared by hash where one side was empty: worth saying in words, not as two hashes. */
    private static boolean emptyBodyTransition(Finding f, Observations a, Observations b) {
        if (!"body".equals(f.category()) || !"changed".equals(f.kind()) || f.path() != null) {
            return false;
        }
        Observations.Exchange x = a.exchanges().get(f.key());
        Observations.Exchange y = b.exchanges().get(f.key());
        return x != null && y != null && (EMPTY_SHA256.equals(x.bodySha()) != EMPTY_SHA256.equals(y.bodySha()));
    }

    private static String describeBody(Observations.Exchange x, Object fallback, Redactor rd) {
        if (x == null) {
            return render(fallback, null, rd);
        }
        if (EMPTY_SHA256.equals(x.bodySha())) {
            return "(empty)";
        }
        String ct = x.contentType() == null ? "no content type" : Compare.mediaType(x.contentType());
        String sha = x.bodySha() == null ? "" : " (sha256:" + x.bodySha().substring(0, Math.min(12, x.bodySha().length())) + ")";
        return ct + (x.bodySize() >= 0 ? ", " + x.bodySize() + " bytes" : "") + sha;
    }

    // ------------------------------------------------------------------ findings.json

    private static Map<String, Object> testCounts(Observations o) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("total", new Json.Num(Integer.toString(o.outcomes().size())));
        m.put("successful", new Json.Num(Long.toString(
                o.outcomes().values().stream().filter("SUCCESSFUL"::equals).count())));
        return m;
    }

    static String findingsJson(String verdict, int exit, Compare.Result r, Observations a, Observations b) {
        return findingsJson(verdict, exit, r, a, null, b);
    }

    /** {@code findings.json}; each finding carries its stable {@code id} and its {@code evidence} (D35). */
    static String findingsJson(String verdict, int exit, Compare.Result r, Observations a, Observations a2,
            Observations b) {
        return findingsJson(verdict, exit, r, a, a2, b, Policy.none());
    }

    /**
     * With {@code .seismo.yml}: a root {@code config} object, and on each finding a {@code policy} object (null when
     * no rule ignores or accepts it). Values are redacted with the config's {@code redact} rules too.
     */
    static String findingsJson(String verdict, int exit, Compare.Result r, Observations a, Observations a2,
            Observations b, Policy policy) {
        return findingsJson(verdict, exit, r, a, a2, b, policy, null);
    }

    /** With the coverage gate of {@code --min-coverage} (F1b): {@code coverage.minimum} and {@code passed}. */
    static String findingsJson(String verdict, int exit, Compare.Result r, Observations a, Observations a2,
            Observations b, Policy policy, Integer minCoverage) {
        Redactor rd = policy.redactor;
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("schema", "seismo.findings/v1");
        root.put("tool", "seismo " + Main.VERSION);
        root.put("verdict", verdict);
        // F1a: the headline names the upgrade and the main observed change (or the coverage when none)
        Upgrades.Summary deps = Upgrades.of(a, b);
        root.put("headline", Headline.of(r, b, deps));
        root.put("exitCode", new Json.Num(Integer.toString(exit)));
        root.put("inconclusiveReason", r.inconclusiveReason());
        // machine-readable: code (protocol-newer, record-corrupt, ...), side, file, line, message; null if conclusive
        root.put("inconclusive", r.inconclusive() == null ? null : r.inconclusive().toJson());
        Map<String, Object> counts = new LinkedHashMap<>();
        for (Label l : Label.values()) {
            counts.put(l.name().toLowerCase(Locale.ROOT), new Json.Num(Long.toString(
                    l == Label.NOISE ? r.noiseSuppressed() : r.findings().stream().filter(f -> f.label() == l).count())));
        }
        root.put("counts", counts);
        Map<String, Object> noise = new LinkedHashMap<>();
        noise.put("repeatRun", r.repeatAvailable());
        noise.put("exchangesCompared", new Json.Num(Integer.toString(r.noise().compared())));
        noise.put("exchangesDiffering", new Json.Num(Integer.toString(r.noise().differing())));
        root.put("noise", noise);
        Map<String, Object> cov = new LinkedHashMap<>();
        cov.put("registeredEndpoints", new Json.Num(Integer.toString(b.endpoints().size())));
        cov.put("exercisedEndpointsBaseline", new Json.Num(Integer.toString(a.exercised().size())));
        cov.put("exercisedEndpointsCandidate", new Json.Num(Integer.toString(b.exercised().size())));
        CoverageGate gate = CoverageGate.of(b, minCoverage);
        cov.put("percent", new Json.Num(gate.percent().toPlainString()));
        cov.put("minimum", minCoverage == null ? null : new Json.Num(Integer.toString(minCoverage)));
        cov.put("passed", gate.passed());
        root.put("coverage", cov);
        // polish (5 Dec 2026): the comment says whether every test passed on both sides
        Map<String, Object> tests = new LinkedHashMap<>();
        tests.put("baseline", testCounts(a));
        tests.put("candidate", testCounts(b));
        root.put("tests", tests);
        // step 2b: everything report.html shows comes from findings.json
        Map<String, Object> env = new LinkedHashMap<>();
        env.put("A", environment(a));
        env.put("A2", a2 == null ? null : environment(a2));
        env.put("B", environment(b));
        root.put("environment", env);
        Map<String, Boolean> direct = new LinkedHashMap<>();
        deps.changes().forEach(c -> direct.put(c.artifact(), c.direct()));
        List<Object> depList = new ArrayList<>();
        for (Map.Entry<String, String> d : dependencyChanges(a, b).entrySet()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("artifact", d.getKey());
            m.put("change", d.getValue());
            m.put("direct", direct.get(d.getKey()));
            depList.add(m);
        }
        root.put("dependencyChanges", depList);
        Map<String, Object> depSummary = new LinkedHashMap<>();
        depSummary.put("changed", new Json.Num(Integer.toString(deps.changes().size())));
        depSummary.put("direct", deps.directKnown() ? new Json.Num(Long.toString(deps.direct())) : null);
        depSummary.put("transitive", deps.directKnown() ? new Json.Num(Long.toString(deps.transitive())) : null);
        root.put("dependencySummary", depSummary);
        List<Object> ups = new ArrayList<>();
        for (Upgrades.Upgrade u : deps.upgrades()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", u.name());
            m.put("from", u.from());
            m.put("to", u.to());
            m.put("artifacts", new Json.Num(Integer.toString(u.artifacts())));
            ups.add(m);
        }
        root.put("upgrades", ups);
        root.put("uncovered", new ArrayList<Object>(uncovered(b)));
        root.put("uncoveredByController", Uncovered.json(b)); // F3
        List<Object> list = new ArrayList<>();
        List<String> ids = Evidence.ids(r.findings());
        for (int i = 0; i < r.findings().size(); i++) {
            Finding f = r.findings().get(i);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", ids.get(i));
            m.put("label", f.label().name().toLowerCase(Locale.ROOT));
            m.put("category", f.category());
            m.put("endpoint", rd.redactUnmatched(f.endpoint()));
            m.put("testId", f.testId());
            m.put("key", rd.redactUnmatched(f.key()));
            m.put("path", f.path());
            m.put("kind", f.kind());
            m.put("before", full(f.before(), f.path(), rd));
            m.put("repeat", a2 == null ? null : full(repeatValue(f, a2), f.path(), rd));
            m.put("after", full(f.after(), f.path(), rd));
            m.put("note", f.note());
            m.put("evidence", Evidence.refs(f, a, a2, b));
            m.put("policy", f.policy() == null ? null : policy.decisionJson(f.policy()));
            list.add(m);
        }
        root.put("config", policy.configJson(r.findings()));
        root.put("findings", list);
        return Json.pretty(root);
    }

    /**
     * The finding's value on the baseline repeat (A′), taken like {@link Compare} takes A's: test outcome, status,
     * content type, header values, the JSON value at the path, or the body hash. Null when A′ has no such value.
     */
    static Object repeatValue(Finding f, Observations a2) {
        switch (f.category()) {
            case "test" -> {
                return a2.outcomes().get(f.testId());
            }
            case "test-class" -> {
                return a2.failedContainers().get(f.key());
            }
            default -> {
            }
        }
        Observations.Exchange x = f.key() == null ? null : a2.exchanges().get(f.key());
        if (x == null) {
            return null;
        }
        return switch (f.category()) {
            case "call", "status" -> new Json.Num(Integer.toString(x.status()));
            case "content-type" -> x.contentType();
            case "header" -> {
                List<String> h = x.headers().get(f.path());
                yield h == null ? null : String.join(", ", h);
            }
            case "body" -> f.path() != null ? at(a2, f.key(), f.path())
                    : "sha256:" + (x.bodySha() == null ? "none" : x.bodySha().substring(0, Math.min(12, x.bodySha().length())));
            default -> null;
        };
    }

    /** One side's run environment and totals, from its manifest (no timestamps). */
    static Map<String, Object> environment(Observations o) {
        Map<String, Object> m = new LinkedHashMap<>();
        Map<String, Object> mf = o.manifest();
        m.put("commit", mf.get("commit"));
        m.put("build", mf.get("build"));
        m.put("springBoot", o.bootVersion());
        m.put("java", mf.get("java"));
        m.put("maven", mf.get("maven"));
        if (mf.get("gradle") != null) { // F8
            m.put("gradle", mf.get("gradle"));
        }
        if (mf.get("python") != null) { // F10: the interpreter and the web framework, from the installed packages
            m.put("python", mf.get("python"));
            for (String[] fw : new String[][] {{"fastapi", "FastAPI"}, {"starlette", "Starlette"},
                    {"flask", "Flask"}, {"django", "Django"}}) {
                String v = o.dependencies().get(Upgrades.PYPI + ":" + fw[0] + ":whl");
                if (v != null) {
                    m.put("framework", fw[1] + " " + Upgrades.version(v));
                    break;
                }
            }
        }
        m.put("os", mf.get("os"));
        m.put("runnerImage", mf.get("image"));
        Object images = mf.get("containerImages");
        m.put("containerImages", images instanceof List<?> l ? new ArrayList<Object>(l) : new ArrayList<Object>());
        m.put("testsPassed", new Json.Num(Long.toString(
                o.outcomes().values().stream().filter("SUCCESSFUL"::equals).count())));
        m.put("tests", new Json.Num(Integer.toString(o.outcomes().size())));
        m.put("testClassesFailed", new Json.Num(Integer.toString(o.failedContainers().size())));
        m.put("exchanges", new Json.Num(Integer.toString(o.exchanges().size())));
        m.put("endpointsRegistered", new Json.Num(Integer.toString(o.endpoints().size())));
        m.put("endpointsExercised", new Json.Num(Integer.toString(o.exercised().size())));
        Object d = mf.get("durationSeconds");
        m.put("durationSeconds", d instanceof Json.Num ? d : null);
        return m;
    }

    /** Registered endpoints on the candidate that no exchange exercised. */
    static TreeSet<String> uncovered(Observations b) {
        TreeSet<String> u = new TreeSet<>(b.endpoints());
        u.removeAll(b.exercised());
        return u;
    }

    // ------------------------------------------------------------------ report.md

    static String markdown(String verdict, Compare.Result r, Observations a, Observations a2, Observations b) {
        return markdown(verdict, r, a, a2, b, Policy.none());
    }

    static String markdown(String verdict, Compare.Result r, Observations a, Observations a2, Observations b,
            Policy policy) {
        Redactor rd = policy.redactor;
        StringBuilder md = new StringBuilder("# Seismo report\n\n");
        Map<Label, Long> counts = new EnumMap<>(Label.class);
        r.findings().stream().filter(Finding::active).forEach(f -> counts.merge(f.label(), 1L, Long::sum));
        Upgrades.Summary deps = Upgrades.of(a, b);
        md.append("## ").append(Headline.of(r, b, deps)).append("\n\n");
        md.append("**").append(verdict).append("**\n\n");
        configLines(md, policy, r.findings());

        md.append("| | Baseline (A) | Candidate (B) |\n| --- | --- | --- |\n");
        row(md, "Commit", shortSha(a.manifest().get("commit")), shortSha(b.manifest().get("commit")));
        boolean python = a.manifest().get("python") != null || b.manifest().get("python") != null;
        if (python) { // F10
            row(md, "Framework", environment(a).get("framework"), environment(b).get("framework"));
        } else {
            row(md, "Spring Boot", a.bootVersion(), b.bootVersion());
        }
        row(md, "Build", a.manifest().get("build"), b.manifest().get("build"));
        row(md, "Tests (passed / total)", passed(a), passed(b));
        if (!a.failedContainers().isEmpty() || !b.failedContainers().isEmpty()) {
            row(md, "Test classes that failed as a whole", a.failedContainers().size(), b.failedContainers().size());
        }
        row(md, "HTTP exchanges captured", a.exchanges().size(), b.exchanges().size());
        row(md, "Endpoints exercised / registered", a.exercised().size() + " / " + a.endpoints().size(),
                b.exercised().size() + " / " + b.endpoints().size());
        row(md, "Test run", a.manifest().get("durationSeconds") + " s", b.manifest().get("durationSeconds") + " s");
        if (python) {
            row(md, "Python", a.manifest().get("python"), b.manifest().get("python"));
        } else {
            row(md, "Java", a.manifest().get("java"), b.manifest().get("java"));
        }
        Object imgA = a.manifest().get("containerImages");
        Object imgB = b.manifest().get("containerImages");
        row(md, "Container images", imgA, imgB);
        md.append('\n');
        if (!java.util.Objects.equals(imgA, imgB)) {
            md.append("> Environment finding: the sides used different container images.\n\n");
        }
        if (!a.failedContainers().isEmpty()) {
            md.append("> Baseline problem: ").append(a.failedContainers().size())
                    .append(" test class(es) failed as a whole on the baseline (for example, the Spring context did "
                            + "not start), so their tests never ran there. Findings from those classes are "
                            + "inconclusive.\n\n");
        }
        for (Observations side : List.of(a, b)) {
            if (side.exchanges().isEmpty() && !side.endpoints().isEmpty() && !side.buildFailed()) {
                md.append("> Not observed: ").append(side == a ? "the baseline" : "the candidate")
                        .append(" registered ").append(side.endpoints().size())
                        .append(" endpoints but no HTTP exchange was captured. The tests' HTTP calls were not ")
                        .append(side.manifest().get("python") != null
                                ? "observed (Seismo sees calls made through Starlette's `TestClient` or HTTPX's "
                                + "`ASGITransport`; a test calling a running server over the network is not seen)"
                                : "observed (for example MockMvc built with `standaloneSetup`, or "
                                + "`@AutoConfigureMockMvc(addFilters = false)`)")
                        .append(", so HTTP behavior was not compared.\n\n");
            }
        }

        if (r.repeatAvailable()) {
            md.append(String.format(Locale.ROOT,
                    "Noise: baseline run twice (A, A′); %d of %d exchanges differed between them (%.1f%%). "
                            + "%d candidate differences at those places were treated as noise.\n\n",
                    r.noise().differing(), r.noise().compared(), 100 * r.noise().ratio(), r.noiseSuppressed()));
        } else {
            md.append("Noise: no baseline repeat (A′); nondeterministic values may show up as findings.\n\n");
        }

        md.append("Findings: ");
        List<String> parts = new ArrayList<>();
        for (Label l : Label.values()) {
            if (l != Label.NOISE) {
                parts.add(counts.getOrDefault(l, 0L) + " " + l.term());
            }
        }
        md.append(String.join(", ", parts));
        long accepted = r.findings().stream().filter(f -> f.policy() != null && "accepted".equals(f.policy().action()))
                .count();
        long ignored = r.findings().stream().filter(f -> f.policy() != null && "ignored".equals(f.policy().action()))
                .count();
        if (policy.applied()) {
            md.append("; ").append(accepted).append(" accepted and ").append(ignored)
                    .append(" ignored by config (listed below, not counted)");
        }
        md.append(".\n");

        Map<String, TreeSet<String>> fieldSets = siblingFieldSets(r.findings());
        Map<Label, Map<String, List<Finding>>> groups = new EnumMap<>(Label.class);
        for (Finding f : r.findings()) {
            if (!f.active()) {
                continue;
            }
            String sibling = siblingGroupKey(f, fieldSets);
            groups.computeIfAbsent(f.label(), k -> new LinkedHashMap<>())
                    .computeIfAbsent(sibling != null ? sibling : f.groupKey(), k -> new ArrayList<>()).add(f);
        }
        if (!groups.isEmpty()) {
            md.append("\n\"Seen in\" counts distinct calls (distinct tests for test rows); each row's findings are "
                    + "listed one by one in findings.json.\n");
        }
        for (Map.Entry<Label, Map<String, List<Finding>>> e : groups.entrySet()) {
            md.append("\n## ").append(e.getKey().title()).append("\n\n");
            List<List<Finding>> rows = new ArrayList<>(e.getValue().values());
            List<List<Finding>> shown = rows.subList(0, Math.min(rows.size(), MAX_GROUPS_PER_LABEL));
            List<List<Finding>> more = rows.subList(shown.size(), rows.size());
            md.append(TABLE_HEADER);
            for (List<Finding> g : shown) {
                md.append(row(g, fieldSets, a, b, rd));
            }
            if (!more.isEmpty()) {
                // Never truncate silently: the rest is in the report, folded, with its size stated.
                long hidden = more.stream().mapToLong(List::size).sum();
                String size = more.size() + " more row" + (more.size() == 1 ? "" : "s") + " (" + hidden + " finding"
                        + (hidden == 1 ? "" : "s") + ")";
                md.append("\n> ").append(size).append(" in this section are folded below to keep the report short. "
                        + "Every finding is also listed in findings.json.\n\n<details>\n<summary>Show ").append(size)
                        .append("</summary>\n\n").append(TABLE_HEADER);
                for (List<Finding> g : more) {
                    md.append(row(g, fieldSets, a, b, rd));
                }
                md.append("\n</details>\n");
            }
        }
        policySections(md, policy, r.findings(), fieldSets, a, b);

        Map<String, String> depChanges = dependencyChanges(a, b);
        if (!depChanges.isEmpty()) {
            Map<String, Boolean> direct = new LinkedHashMap<>();
            deps.changes().forEach(c -> direct.put(c.artifact(), c.direct()));
            md.append("\n## Dependency changes\n\n").append(deps.line()).append('.');
            if (!deps.upgrades().isEmpty()) {
                md.append(" Upgrades: ").append(String.join(", ",
                        deps.upgrades().stream().map(Upgrades.Upgrade::text).toList())).append('.');
            }
            md.append(" A transitive change can cause a finding as much as a direct one.\n\n");
            int n = 0;
            for (Map.Entry<String, String> d : depChanges.entrySet()) {
                if (n++ == 30) {
                    md.append("- … (all ").append(depChanges.size()).append(" in report.html and findings.json)\n");
                    break;
                }
                Boolean dir = direct.get(d.getKey());
                md.append("- `").append(d.getKey()).append("`: ").append(d.getValue())
                        .append(dir == null ? "" : dir ? " (direct)" : " (transitive)").append('\n');
            }
        }

        Set<String> uncovered = uncovered(b);
        if (!uncovered.isEmpty()) {
            md.append("\n## Endpoints no test exercised (not compared)\n\n")
                    .append(Uncovered.neverCalled(b.endpoints().size(), b.endpoints().size() - uncovered.size()))
                    .append(", so a \"no change\" says nothing about ").append(uncovered.size() == 1 ? "it" : "them")
                    .append(".\n");
            for (Map.Entry<String, List<String>> g : Uncovered.byController(b).entrySet()) {
                md.append("\n**").append(g.getKey()).append("** (").append(g.getValue().size()).append(")\n\n");
                g.getValue().forEach(u -> md.append("- `").append(u).append("`\n"));
            }
        }
        md.append("\n---\nSeismo compares only the behavior your existing tests exercise. ")
                .append("\"No differences\" never means \"safe to merge\".\n");
        return md.toString();
    }

    // ------------------------------------------------------------------ .seismo.yml in report.md

    private static void configLines(StringBuilder md, Policy p, List<Finding> findings) {
        switch (p.status) {
            case NONE -> md.append("Config: no `.seismo.yml` applied.\n\n");
            case HEAD_ONLY -> md.append("Config: none applied.\n\n> ").append(Policy.HEAD_ONLY_MESSAGE).append(".\n\n");
            case BASE, FLAG -> {
                md.append("Config: `").append(p.file).append('`');
                md.append(p.commit != null ? " from base commit `" + p.commit.substring(0, Math.min(10, p.commit.length()))
                        + "`" : " (given with --config)");
                md.append(", ").append(p.config.rules().size()).append(" rule(s).\n\n");
                if (p.headDiffers) {
                    md.append("> `.seismo.yml` differs on the head. The base version is applied; changes take "
                            + "effect after merge.\n\n");
                }
                for (SeismoConfig.Accept c : p.expiringSoon()) {
                    md.append("> Acceptance `").append(c.name()).append("` (line ").append(c.line())
                            .append(") expires on ").append(c.expires()).append(", within ")
                            .append(Policy.EXPIRY_WARNING_DAYS).append(" days.\n\n");
                }
            }
        }
    }

    private static void policySections(StringBuilder md, Policy p, List<Finding> findings,
            Map<String, TreeSet<String>> fieldSets, Observations a, Observations b) {
        if (!p.applied()) {
            return;
        }
        for (String action : List.of("accepted", "ignored")) {
            Map<SeismoConfig.Rule, List<Finding>> byRule = new LinkedHashMap<>();
            for (Finding f : findings) {
                if (f.policy() != null && action.equals(f.policy().action())) {
                    byRule.computeIfAbsent(f.policy().rule(), k -> new ArrayList<>()).add(f);
                }
            }
            if (byRule.isEmpty()) {
                continue;
            }
            md.append("\n## ").append(action.equals("accepted") ? "Accepted by config" : "Ignored by config")
                    .append(" (not counted)\n");
            for (Map.Entry<SeismoConfig.Rule, List<Finding>> e : byRule.entrySet()) {
                SeismoConfig.Rule rule = e.getKey();
                Policy.Decision d = e.getValue().get(0).policy();
                md.append("\n`").append(rule.name()).append("` (line ").append(rule.line()).append(')');
                if (d.reason() != null) {
                    md.append(": ").append(cell(d.reason()));
                }
                if (d.expires() != null) {
                    md.append(" (until ").append(d.expires()).append(')');
                }
                md.append(", ").append(e.getValue().size()).append(" finding(s).\n\n").append(TABLE_HEADER);
                Map<String, List<Finding>> rows = new LinkedHashMap<>();
                for (Finding f : e.getValue()) {
                    String sibling = siblingGroupKey(f, fieldSets);
                    rows.computeIfAbsent(sibling != null ? sibling : f.groupKey(), k -> new ArrayList<>()).add(f);
                }
                for (List<Finding> g : rows.values()) {
                    md.append(row(g, fieldSets, a, b, p.redactor));
                }
            }
        }
        Map<SeismoConfig.Accept, Integer> expired = p.expiredRules();
        if (!expired.isEmpty()) {
            md.append("\n## Expired acceptances\n\n");
            for (Map.Entry<SeismoConfig.Accept, Integer> e : expired.entrySet()) {
                md.append("- `").append(e.getKey().name()).append("` (line ").append(e.getKey().line())
                        .append(") expired on ").append(e.getKey().expires()).append("; the ").append(e.getValue())
                        .append(" finding(s) it matches count again.\n");
            }
        }
        List<SeismoConfig.Rule> unused = p.unusedRules();
        if (!unused.isEmpty()) {
            md.append("\n## Unused rules\n\nThese `.seismo.yml` rules matched nothing in this comparison.\n\n");
            for (SeismoConfig.Rule r : unused) {
                md.append("- `").append(r.name()).append("` (line ").append(r.line()).append(")\n");
            }
        }
    }

    private static final String TABLE_HEADER = "| Where | What | Baseline | Candidate | Seen in | Example test |\n"
            + "| --- | --- | --- | --- | ---: | --- |\n";

    /** One report row for a group of findings. */
    private static String row(List<Finding> g, Map<String, TreeSet<String>> fieldSets, Observations a, Observations b,
            Redactor rd) {
        Finding f = g.get(0);
        String where = f.endpoint() != null ? "`" + rd.redactUnmatched(f.endpoint()) + "`" : "test";
        long endpoints = g.stream().map(Finding::endpoint).filter(java.util.Objects::nonNull).distinct().count();
        if (endpoints > 1) {
            where += " +" + (endpoints - 1) + " more endpoint" + (endpoints > 2 ? "s" : "");
        }
        if (f.key() != null && f.key().endsWith(" | error")) {
            where += " (error page)";
        }
        String what = f.category() + " " + f.kind() + (f.path() != null ? " `" + f.path() + "`" : "")
                + (f.note() != null ? " (" + f.note() + ")" : "");
        String[] ex = excerpts(full(f.before(), f.path(), rd), full(f.after(), f.path(), rd));
        String before = ex[0];
        String after = ex[1];
        TreeSet<String> fields = siblingFields(f, fieldSets);
        if (fields != null && fields.size() > 1) {
            // Report-only grouping of sibling fields; findings.json keeps one finding per field.
            String parent = JsonDiff.generic(parentPath(f.path()));
            Object pa = at(a, f.key(), parentPath(f.path()));
            Object pb = at(b, f.key(), parentPath(f.path()));
            TreeSet<String> kept = kept(pa, pb);
            what = f.category() + " " + f.kind() + " " + fields.size() + " fields in `" + parent + "`: "
                    + String.join(", ", fields) + (kept.isEmpty() ? "" : " (kept: " + String.join(", ", kept) + ")")
                    + (f.note() != null ? " (" + f.note() + ")" : "");
            before = pa == null ? "" : "example: " + render(pa, parentPath(f.path()), rd);
            after = pb == null ? "" : "example: " + render(pb, parentPath(f.path()), rd);
        } else if (emptyBodyTransition(f, a, b)) {
            before = describeBody(a.exchanges().get(f.key()), f.before(), rd);
            after = describeBody(b.exchanges().get(f.key()), f.after(), rd);
        }
        return "| " + where + " | " + cell(what) + " | " + cell(before) + " | " + cell(after) + " | " + calls(g)
                + " | `" + cell(shortTest(f.testId())) + "` |\n";
    }

    /**
     * "Seen in": distinct calls (exchange keys) the row stands for, the same for grouped and ordinary rows, so
     * several findings from one call count once. Test-level findings count distinct tests.
     */
    static long calls(List<Finding> g) {
        return g.stream().map(f -> f.key() != null ? f.key() : String.valueOf(f.testId())).distinct().count();
    }

    static Map<String, String> dependencyChanges(Observations a, Observations b) {
        Map<String, String> out = new TreeMap<>();
        for (Map.Entry<String, String> e : a.dependencies().entrySet()) {
            String after = b.dependencies().get(e.getKey());
            if (after == null) {
                out.put(e.getKey(), e.getValue() + " → removed");
            } else if (!after.equals(e.getValue())) {
                out.put(e.getKey(), e.getValue() + " → " + after);
            }
        }
        for (Map.Entry<String, String> e : b.dependencies().entrySet()) {
            if (!a.dependencies().containsKey(e.getKey())) {
                out.put(e.getKey(), "added " + e.getValue());
            }
        }
        return out;
    }

    private static String passed(Observations o) {
        long ok = o.outcomes().values().stream().filter("SUCCESSFUL"::equals).count();
        return ok + " / " + o.outcomes().size();
    }

    private static String shortSha(Object sha) {
        return sha == null ? "?" : "`" + sha.toString().substring(0, Math.min(10, sha.toString().length())) + "`";
    }

    private static void row(StringBuilder md, String name, Object a, Object b) {
        md.append("| ").append(name).append(" | ").append(cell(String.valueOf(a))).append(" | ")
                .append(cell(String.valueOf(b))).append(" |\n");
    }

    private static String cell(String s) {
        return s == null ? "" : s.replace("|", "\\|").replace("\n", " ");
    }
}
