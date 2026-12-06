package dev.seismo.cli;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * {@code seismo audit-report --out <dir> [--client <name>] [--date <yyyy-mm-dd>]} (F9): the written summary of an
 * upgrade audit, for the team that owns the code. Built only from {@code <dir>/findings.json} (values already
 * redacted), so it can be handed over with {@code report.html}: what was compared, the answer in one paragraph, each
 * group of findings with what it means, the likely cause and the ways out, what was not checked, and how sure the
 * result is. Rule-based text (D36), no AI. Writes {@code <dir>/audit-report.md}; exit 0, or 3 on a usage error.
 */
final class AuditReportCommand {

    static final String FILE = "audit-report.md";
    private static final List<String> LABELS = List.of("regression", "breaking", "changed", "inconclusive");
    private static final Pattern CLIENT = Pattern.compile("[\\p{L}\\p{N} .,&()'-]{1,80}");
    private static final Pattern DATE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");

    private AuditReportCommand() {
    }

    static int run(Args a) throws Exception {
        Path out = Path.of(a.required("out")).toAbsolutePath().normalize();
        String client = a.get("client", null);
        if (client != null && !CLIENT.matcher(client).matches()) {
            throw new Args.UsageException("--client: letters, digits, spaces and . , & ( ) ' - only, at most 80");
        }
        String date = a.get("date", LocalDate.now().toString());
        if (!DATE.matcher(date).matches()) {
            throw new Args.UsageException("--date must be yyyy-mm-dd");
        }
        Path file = out.resolve("findings.json");
        if (!Files.isRegularFile(file)) {
            throw new Args.UsageException("no findings.json in " + out);
        }
        Map<String, Object> root;
        try {
            root = Json.object(Json.parse(Files.readString(file, StandardCharsets.UTF_8)));
        } catch (RuntimeException e) {
            throw new Args.UsageException(file + ": not valid JSON");
        }
        if (root == null || !ReportCommand.FINDINGS_V1.equals(root.get("schema"))) {
            throw new Args.UsageException(file + ": not " + ReportCommand.FINDINGS_V1);
        }
        Path target = out.resolve(FILE);
        Files.writeString(target, render(root, client, date), StandardCharsets.UTF_8);
        System.out.println("audit report: " + target);
        return 0;
    }

    static String render(Map<String, Object> root, String client, String date) {
        StringBuilder sb = new StringBuilder();
        sb.append("# Upgrade audit").append(client == null ? "" : ": " + client).append("\n\n");
        sb.append("Date: ").append(date).append(". Tool: ").append(text(root.get("tool"))).append(".\n\n");

        Map<String, Object> inc = Json.object(root.get("inconclusive"));
        List<Map<String, Object>> active = new ArrayList<>();
        List<Map<String, Object>> settled = new ArrayList<>();
        if (root.get("findings") instanceof List<?> l) {
            for (Object o : l) {
                Map<String, Object> f = Json.object(o);
                if (f == null || !LABELS.contains(Json.str(f, "label"))) {
                    continue;
                }
                (f.get("policy") == null ? active : settled).add(f);
            }
        }
        long[] counts = new long[LABELS.size()];
        active.forEach(f -> counts[LABELS.indexOf(Json.str(f, "label"))]++);
        Map<String, List<Map<String, Object>>> groups = groups(active);

        // ---- 1. the answer
        sb.append("## 1. Summary\n\n");
        List<String> ups = upgrades(root);
        sb.append(ups.isEmpty() ? "This audit compares the base and the candidate commit"
                : "This audit compares the upgrade" + (ups.size() > 1 ? "s " : " ") + String.join(", ", ups));
        sb.append(" by running the project's own tests on both and comparing every HTTP response they received.\n\n");
        if (inc != null) {
            sb.append("**Result: inconclusive.** The comparison could not be judged: ")
                    .append(CommentCommand.inconclusiveText(inc))
                    .append(" No statement about behavior changes can be made from this run; fix the cause and run "
                            + "the audit again.\n\n");
        } else if (active.isEmpty()) {
            sb.append("**Result: no response changes found** in the endpoints the tests called. This says nothing "
                    + "about endpoints the tests never call (section 5).\n\n");
        } else {
            sb.append("**Result: ").append(groups.size()).append(" distinct change(s) to review** (")
                    .append(counts[0]).append(" test regression(s), ").append(counts[1])
                    .append(" potentially breaking, ").append(counts[2]).append(" other, ").append(counts[3])
                    .append(" could not be judged; ").append(active.size()).append(" finding(s) in all).\n\n");
        }
        Object headline = root.get("headline");
        if (headline instanceof String h && !h.isBlank() && inc == null) {
            sb.append("Headline: ").append(h).append("\n\n");
        }
        List<String> facts = new ArrayList<>();
        String tests = testsFact(root);
        if (tests != null) {
            facts.add(tests);
        }
        String cov = coverageFact(root);
        if (cov != null) {
            facts.add(cov);
        }
        Map<String, Object> ds = Json.object(root.get("dependencySummary"));
        if (ds != null && ds.get("changed") instanceof Json.Num n) {
            facts.add(n.text() + " dependencies changed"
                    + (ds.get("direct") instanceof Json.Num d && ds.get("transitive") instanceof Json.Num t
                            ? " (" + d.text() + " direct, " + t.text() + " transitive)" : "")
                    + ".");
        }
        String known = KnownChanges.line(root);
        if (known != null) {
            facts.add(known + "; they are documented upstream but still listed below.");
        }
        if (!settled.isEmpty()) {
            facts.add(settled.size() + " finding(s) are accepted or ignored by the project's `.seismo.yml` and are "
                    + "not listed.");
        }
        for (String f : facts) {
            sb.append("- ").append(f).append('\n');
        }
        if (!facts.isEmpty()) {
            sb.append('\n');
        }

        // ---- 2. what was compared
        sb.append("## 2. What was compared\n\n");
        sb.append(environment(root)).append('\n');

        // ---- 3. findings
        sb.append("## 3. Changes to review\n\n");
        if (inc != null) {
            sb.append("None listed: the comparison is inconclusive.\n\n");
        } else if (groups.isEmpty()) {
            sb.append("None.\n\n");
        } else {
            sb.append("Most severe first. Each item is one change, seen on one or more endpoints. Finding ids refer "
                    + "to `findings.json` and `report.html`; `seismo explain --id <id>` prints any one of them in "
                    + "full.\n\n");
            int i = 0;
            for (List<Map<String, Object>> g : groups.values()) {
                sb.append(group(++i, root, g));
            }
        }

        // ---- 4. decisions
        sb.append("## 4. Recommended next steps\n\n");
        sb.append(nextSteps(inc, counts, groups, root));

        // ---- 5. not checked
        sb.append("## 5. What this audit did not check\n\n");
        Map<String, List<String>> unc = Uncovered.read(root);
        long uncovered = unc.values().stream().mapToLong(List::size).sum();
        if (uncovered > 0) {
            sb.append("Endpoints registered in the application but never called by its tests (no statement is made "
                    + "about them):\n\n| Controller | Endpoints not called |\n| --- | ---: |\n");
            for (Map.Entry<String, List<String>> e : unc.entrySet()) {
                sb.append("| ").append(CommentCommand.code(e.getKey())).append(" | ").append(e.getValue().size())
                        .append(" |\n");
            }
            sb.append(LockIn.python(root) ? "\nThe full list is in `report.html`.\n\n"
                    : "\nThe full list is in `report.html`; `seismo tests --uncovered` prints test skeletons for "
                    + "them.\n\n");
        }
        sb.append("- Only HTTP responses the tests received are compared. Outbound HTTP calls, database queries and "
                + "messaging are not observed; request bodies are recorded but not compared.\n");
        sb.append(LockIn.python(root)
                ? "- Only calls made through Starlette's `TestClient` or HTTPX's `ASGITransport` are observed; tests "
                + "that call a running server over the network are not.\n"
                : "- `MockMvcBuilders.standaloneSetup(...)` tests are not observed.\n");
        sb.append("- Labels are rule-based. \"Potentially breaking\" means a client could notice; whether one does "
                + "depends on the clients.\n\n");

        // ---- 6. confidence
        sb.append("## 6. How sure\n\n");
        sb.append(confidence(root)).append("\n\n");
        sb.append("Method: the base commit ran twice (A and A′) and the candidate once (B), each in a clean build. A "
                + "difference counts only if A and A′ agree and B differs; values that differ between A and A′ are "
                + "treated as noise. Values of sensitive fields and headers (passwords, tokens, keys, e-mail "
                + "addresses, credentials, and any `redact` rule of `.seismo.yml`) never appear in this document or in "
                + "`report.html`; other values, such as test data ids, do.\n");
        return sb.toString();
    }

    /** Findings grouped like the PR comment's rows: label, category, kind and generic path, most severe first. */
    static Map<String, List<Map<String, Object>>> groups(List<Map<String, Object>> active) {
        Map<String, List<Map<String, Object>>> rows = new LinkedHashMap<>();
        for (String label : LABELS) {
            for (Map<String, Object> f : active) {
                if (label.equals(Json.str(f, "label"))) {
                    String path = Json.str(f, "path");
                    String key = String.join("\u001f", label, String.valueOf(Json.str(f, "category")),
                            String.valueOf(Json.str(f, "kind")), path == null ? "" : JsonDiff.generic(path));
                    rows.computeIfAbsent(key, k -> new ArrayList<>()).add(f);
                }
            }
        }
        return rows;
    }

    private static String group(int n, Map<String, Object> root, List<Map<String, Object>> g) {
        Map<String, Object> f = g.get(0);
        String label = Json.str(f, "label");
        String category = String.valueOf(Json.str(f, "category"));
        String kind = String.valueOf(Json.str(f, "kind"));
        String path = Json.str(f, "path");
        ExplainCommand.Rule r = ExplainCommand.rule(label, category, kind);
        StringBuilder sb = new StringBuilder();
        sb.append("### 3.").append(n).append(' ').append(capital(Finding.Label.term(label))).append(": ")
                .append(category).append(' ').append(kind);
        if (path != null) {
            sb.append(' ').append(CommentCommand.code(g.size() > 1 ? JsonDiff.generic(path) : path));
        }
        sb.append("\n\n");
        List<String> endpoints = g.stream().map(x -> Json.str(x, "endpoint")).filter(java.util.Objects::nonNull)
                .distinct().toList();
        if (!endpoints.isEmpty()) {
            sb.append("Where: ");
            List<String> shown = endpoints.subList(0, Math.min(5, endpoints.size()));
            sb.append(String.join(", ", shown.stream().map(CommentCommand::code).toList()));
            if (endpoints.size() > shown.size()) {
                sb.append(" and ").append(endpoints.size() - shown.size()).append(" more");
            }
            sb.append(" (").append(g.size()).append(" finding").append(g.size() == 1 ? "" : "s").append(").\n\n");
        } else if (Json.str(f, "testId") != null) {
            sb.append("Test: ").append(CommentCommand.code(Report.shortTest(Json.str(f, "testId")))).append(".\n\n");
        }
        sb.append("- **What changed:** ").append(r.what()).append('\n');
        String[] ex = Report.excerpts(Json.str(f, "before"), Json.str(f, "after"));
        if (f.get("before") != null || f.get("after") != null) {
            sb.append("  - base: ").append("added".equals(kind) || ex[0] == null ? "(absent)" : CommentCommand.code(ex[0]))
                    .append('\n');
            sb.append("  - candidate: ")
                    .append("removed".equals(kind) || ex[1] == null ? "(absent)" : CommentCommand.code(ex[1]))
                    .append('\n');
        }
        sb.append("- **Why it might matter:** ").append(r.matters()).append('\n');
        sb.append("- **").append("inconclusive".equals(label) ? "Why not judged" : "Likely cause").append(":** ")
                .append(cause(root, f)).append('\n');
        if ("inconclusive".equals(label)) {
            sb.append("- **Next:** ").append(r.fix().replaceFirst("^Read the note on the finding\\. ", ""))
                    .append('\n'); // the note is the line above
        } else {
            sb.append("- **Ways out:**\n  1. Fix it: ").append(r.fix()).append('\n');
            boolean lock = !LockIn.python(root) && LockIn.of(f) != null; // F10: no Java snippet for Python
            if (lock) {
                sb.append("  2. Keep the base behavior: add the test assertion `seismo tests` writes for it.\n");
            }
            sb.append("  ").append(lock ? 3 : 2)
                    .append(". Accept it on purpose: a rule in `.seismo.yml`, and tell the API's clients.\n");
        }
        List<String> ids = g.stream().map(x -> Json.str(x, "id")).filter(java.util.Objects::nonNull).toList();
        if (!ids.isEmpty()) {
            sb.append("- Findings: ").append(String.join(", ", ids.subList(0, Math.min(8, ids.size()))))
                    .append(ids.size() > 8 ? " and " + (ids.size() - 8) + " more" : "").append(".\n");
        }
        return sb.append('\n').toString();
    }

    /**
     * The cause in one sentence: the finding's own note when it was not judged, a catalog entry, else the upgrade
     * named once (section 1 lists them all), else the pull request's own code.
     */
    static String cause(Map<String, Object> root, Map<String, Object> f) {
        if ("inconclusive".equals(Json.str(f, "label"))) {
            String note = Json.str(f, "note");
            return note == null ? "see the finding in `report.html`." : note + ".";
        }
        Map<String, Object> known = Json.object(f.get("known"));
        KnownChanges.Entry e = known == null ? null : KnownChanges.byId(Json.str(known, "id"));
        if (e != null) {
            return "a documented upgrade change, " + e.title() + ". " + e.why() + " Source: " + e.source();
        }
        List<String> ups = upgrades(root);
        if (!ups.isEmpty()) {
            return "comes with the upgrade (" + ups.get(0) + (ups.size() > 1 ? " and " + (ups.size() - 1)
                    + " more, section 1" : "") + "). No catalog entry matches; the release notes and migration guide "
                    + "of " + ups.get(0).replaceFirst(" \\S+ → .*$", "") + " are the first place to look.";
        }
        return String.join(" ", ExplainCommand.causes(root, f));
    }

    private static String nextSteps(Map<String, Object> inc, long[] counts,
            Map<String, List<Map<String, Object>>> groups, Map<String, Object> root) {
        List<String> steps = new ArrayList<>();
        if (inc != null) {
            steps.add("Fix the cause of the inconclusive run (section 1) and run the audit again.");
        } else {
            if (counts[0] > 0) {
                steps.add("Fix the test regressions first: a test that passed on the base fails on the candidate.");
            }
            if (counts[1] > 0) {
                steps.add("For each potentially breaking change, decide with the owners of the API's clients: fix it "
                        + "before the upgrade ships, or accept it and tell the clients.");
            }
            if (counts[2] > 0) {
                steps.add("Check the other changes against what the upgrade is meant to change.");
            }
            if (counts[3] > 0) {
                steps.add("Look at the findings that could not be judged; most come from flaky tests or values that "
                        + "change on every run, which `.seismo.yml` can ignore.");
            }
            if (!groups.isEmpty() && !LockIn.python(root)) {
                steps.add("Lock in the behavior you want to keep: `seismo tests --out <dir>` writes the assertions, "
                        + "so the next upgrade is checked by the project's own tests.");
            }
        }
        Map<String, Object> c = Json.object(root.get("coverage"));
        if (c != null && c.get("registeredEndpoints") instanceof Json.Num r
                && c.get("exercisedEndpointsCandidate") instanceof Json.Num e && !r.text().equals(e.text())) {
            steps.add("Add tests for the endpoints that are never called (section 5), most-used first; until then "
                    + "the audit cannot see them.");
        }
        if (steps.isEmpty()) {
            steps.add("Nothing to do for the endpoints the tests call. Keep Seismo on dependency pull requests so the "
                    + "next upgrade is checked the same way.");
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < steps.size(); i++) {
            sb.append(i + 1).append(". ").append(steps.get(i)).append('\n');
        }
        return sb.append('\n').toString();
    }

    private static String environment(Map<String, Object> root) {
        Map<String, Object> env = Json.object(root.get("environment"));
        if (env == null) {
            return "Not recorded in this findings.json.\n";
        }
        Map<String, Object> a = Json.object(env.get("A"));
        Map<String, Object> b = Json.object(env.get("B"));
        boolean gradle = (a != null && a.get("gradle") != null) || (b != null && b.get("gradle") != null);
        boolean python = (a != null && a.get("python") != null) || (b != null && b.get("python") != null);
        String[][] head = python
                ? new String[][] {{"commit", "Commit"}, {"framework", "Framework"}, {"python", "Python"}}
                : new String[][] {{"commit", "Commit"}, {"springBoot", "Spring Boot"}, {"java", "Java"},
                    {gradle ? "gradle" : "maven", gradle ? "Gradle" : "Maven"}};
        String[][] tail = {
            {"tests", "Tests run"},
            {"testsPassed", "Tests passed"}, {"exchanges", "HTTP exchanges recorded"},
            {"endpointsExercised", "Endpoints called"}, {"endpointsRegistered", "Endpoints registered"},
            {"durationSeconds", "Test time (s)"}, {"runnerImage", "Runner image"},
        };
        List<String[]> rows = new ArrayList<>(List.of(head));
        rows.addAll(List.of(tail));
        StringBuilder sb = new StringBuilder("| | Base (A) | Candidate (B) |\n| --- | --- | --- |\n");
        for (String[] r : rows) {
            String x = cell(a, r[0]);
            String y = cell(b, r[0]);
            if (x.isEmpty() && y.isEmpty()) {
                continue;
            }
            sb.append("| ").append(r[1]).append(" | ").append(x).append(" | ").append(y).append(" |\n");
        }
        return sb.toString();
    }

    private static String cell(Map<String, Object> side, String key) {
        if (side == null || side.get(key) == null) {
            return "";
        }
        String v = text(side.get(key));
        if ("commit".equals(key) && v.matches("[0-9a-f]{40}")) {
            v = v.substring(0, 10);
        }
        if ("maven".equals(key)) {
            v = v.replaceFirst("\\s*\\(.*$", ""); // "Apache Maven 3.9.15 (98b2cd…)": the build hash says nothing here
        }
        return CommentCommand.code(v.length() > 60 ? v.substring(0, 60) + "…" : v);
    }

    private static List<String> upgrades(Map<String, Object> root) {
        List<String> ups = new ArrayList<>();
        if (root.get("upgrades") instanceof List<?> l) {
            for (Object o : l) {
                Map<String, Object> u = Json.object(o);
                if (u != null) {
                    ups.add(text(u.get("name")) + " " + text(u.get("from")) + " → " + text(u.get("to")));
                }
            }
        }
        return ups;
    }

    private static String testsFact(Map<String, Object> root) {
        Map<String, Object> t = Json.object(root.get("tests"));
        if (t == null) {
            return null;
        }
        String a = pass(Json.object(t.get("baseline")));
        String b = pass(Json.object(t.get("candidate")));
        return a == null || b == null ? null : "Tests passed: " + a + " on the base, " + b + " on the candidate.";
    }

    private static String pass(Map<String, Object> m) {
        return m != null && m.get("total") instanceof Json.Num t && m.get("successful") instanceof Json.Num s
                ? s.text() + " of " + t.text() : null;
    }

    private static String coverageFact(Map<String, Object> root) {
        Map<String, Object> c = Json.object(root.get("coverage"));
        if (c == null || !(c.get("registeredEndpoints") instanceof Json.Num r)
                || !(c.get("exercisedEndpointsCandidate") instanceof Json.Num e) || "0".equals(r.text())) {
            return null;
        }
        String trend = Uncovered.trend(c);
        return "Endpoints called by the tests: " + e.text() + " of " + r.text()
                + (c.get("percent") instanceof Json.Num p ? " (" + p.text() + "%)" : "")
                + (trend == null ? "" : ", " + trend) + ".";
    }

    private static String confidence(Map<String, Object> root) {
        if (Boolean.TRUE.equals(root.get("quick"))) {
            return "Lower: this run used quick mode (the base ran once), so noise cannot be told from change. Do not "
                    + "hand this report over; run it again without --quick.";
        }
        Map<String, Object> noise = Json.object(root.get("noise"));
        if (noise == null || !Boolean.TRUE.equals(noise.get("repeatRun"))) {
            return "Lower: the base ran once, so a value that changes on every run looks like a change.";
        }
        if (noise.get("exchangesCompared") instanceof Json.Num c && noise.get("exchangesDiffering") instanceof Json.Num d
                && !"0".equals(c.text())) {
            return "The base ran twice; " + d.text() + " of " + c.text() + " exchanges differed between those two "
                    + "runs and were treated as noise, field by field. The findings above are differences the two "
                    + "base runs agreed on.";
        }
        return "The base ran twice and the findings above are differences the two base runs agreed on.";
    }

    private static String text(Object o) {
        return o instanceof Json.Num n ? n.text() : String.valueOf(o);
    }

    private static String capital(String s) {
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }
}
