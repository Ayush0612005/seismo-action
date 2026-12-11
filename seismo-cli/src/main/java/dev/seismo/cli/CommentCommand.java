package dev.seismo.cli;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * {@code seismo comment --out <dir> [--run-url <url>] [--max-chars <n>]}: the PR comment (step 2c), built in the
 * comment job from {@code <dir>/findings.json}.
 *
 * <p>That file comes from the job that ran the pull request's code, so it is untrusted input here: the comment uses
 * no text from it outside code spans (values, endpoints, paths, kinds and test names are all code), recomputes the
 * counts and the summary from the findings list instead of trusting {@code verdict} or {@code counts}, and is cut
 * at {@code --max-chars}. Inside a code span, markdown, links, HTML and {@code @mentions} do nothing.
 *
 * <p>Exit 0: {@code <dir>/comment.md} written (an inconclusive comparison always gets one). Exit 4: no active
 * finding in a judged comparison, nothing to post (an older
 * {@code comment.md} is removed, so the job deletes its comment). Exit 3: unreadable input.
 */
final class CommentCommand {

    /** Marker that identifies Seismo's one comment on a pull request. */
    static final String MARKER = "<!-- seismo -->";
    static final int NOTHING_TO_POST = 4;
    static final int DEFAULT_MAX_CHARS = 60_000;
    /** findings.json larger than this is not read (the artifact is untrusted). */
    static final long MAX_INPUT_BYTES = 32L * 1024 * 1024;
    static final int MAX_ROWS = 20;
    private static final List<String> LABELS = List.of("regression", "breaking", "changed", "inconclusive");
    private static final Pattern RUN_URL = Pattern.compile("https://[A-Za-z0-9.-]+/[A-Za-z0-9._/-]+");

    private CommentCommand() {
    }

    static int run(Args a) throws Exception {
        Path out = Path.of(a.required("out"));
        String runUrl = a.get("run-url", null);
        if (runUrl != null && !RUN_URL.matcher(runUrl).matches()) {
            throw new Args.UsageException("--run-url must be an https URL");
        }
        int max;
        try {
            max = Integer.parseInt(a.get("max-chars", Integer.toString(DEFAULT_MAX_CHARS)));
        } catch (NumberFormatException e) {
            throw new Args.UsageException("--max-chars must be a number");
        }
        if (max < 2_000) {
            throw new Args.UsageException("--max-chars must be at least 2000");
        }
        Path file = out.resolve("findings.json");
        if (!Files.isRegularFile(file)) {
            throw new Args.UsageException(file + ": not found");
        }
        if (Files.size(file) > MAX_INPUT_BYTES) {
            throw new Args.UsageException(file + ": larger than " + MAX_INPUT_BYTES + " bytes");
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
        String md = render(root, runUrl, max);
        Path target = out.resolve("comment.md");
        if (md == null) {
            Files.deleteIfExists(target);
            System.out.println("comment: no finding to review; nothing to post");
            return NOTHING_TO_POST;
        }
        Files.writeString(target, md, StandardCharsets.UTF_8);
        System.out.println("comment: " + target);
        return 0;
    }

    /**
     * Why a comparison could not be judged, in Seismo's own words: the code comes from the untrusted findings.json and
     * selects fixed text; its free-text message is never posted.
     */
    static String inconclusiveText(Map<String, Object> inc) {
        String side = switch (String.valueOf(Json.str(inc, "side"))) {
            case "A" -> "the baseline";
            case "A2" -> "the baseline repeat";
            case "B" -> "the candidate (this pull request)";
            default -> "one side";
        };
        return switch (String.valueOf(Json.str(inc, "code"))) {
            case Inconclusive.CODE_BUILD_FAILED -> "the build of " + side
                    + " failed (compilation or setup, not test failures).";
            case Inconclusive.CODE_NO_EXCHANGES -> "no HTTP exchange was captured on " + side
                    + ", so there is no behavior to compare (for example, only `standaloneSetup` MockMvc tests).";
            case Inconclusive.CODE_PARALLEL_TESTS -> "parallel test execution is configured, so exchanges cannot be "
                    + "attributed to tests reliably.";
            case Inconclusive.CODE_PROTOCOL_NEWER, Inconclusive.CODE_RECORD_CORRUPT,
                    Inconclusive.CODE_RECORD_TRUNCATED -> "the observations of " + side + " could not be read.";
            default -> "the comparison could not be judged.";
        };
    }

    /** Notes about {@code .seismo.yml} (fixed text, selected by the recorded status). */
    static String configNote(Map<String, Object> root) {
        Map<String, Object> c = Json.object(root.get("config"));
        if (c == null) {
            return "";
        }
        if ("head-only".equals(Json.str(c, "status"))) {
            return "> `.seismo.yml` was found on this pull request's head only and was **not applied**. A config is "
                    + "read from the base commit; merge it first to apply.\n\n";
        }
        if (Boolean.TRUE.equals(c.get("headDiffers"))) {
            return "> `.seismo.yml` differs on this pull request's head; the base version was applied. The changes "
                    + "take effect after merge.\n\n";
        }
        return "";
    }

    private static String footer(String runUrl, boolean python) {
        StringBuilder foot = new StringBuilder("\n");
        foot.append("Values are redacted. The full report (`report.html`), `report.md` and `findings.json` are ");
        if (runUrl != null) {
            foot.append("in the `seismo-report` artifact of [this run](").append(runUrl).append(')');
        } else {
            // a local run (tester flow, 5 Dec 2026): there is no artifact, the files are next to comment.md
            foot.append("in the output folder, next to this file");
        }
        foot.append(". Labels are rule-based; nothing is accepted automatically.");
        if (python) { // F10: the report's lock-in boxes hold pytest asserts
            foot.append(" To keep a baseline behavior, the report's \"Lock it in\" boxes give the pytest assert, ")
                    .append("and the config rule that accepts the change instead.\n");
        } else {
            foot.append(" To keep a baseline behavior, the report's \"Lock it in\" boxes give the test assertion, ")
                    .append("and the config rule that accepts the change instead.\n");
        }
        return foot.toString();
    }

    /**
     * The comment, or null when there is nothing to post (no active finding and the comparison was judged). An
     * inconclusive comparison always gets a comment that says so, and lists no findings: they cannot be judged.
     */
    static String render(Map<String, Object> root, String runUrl, int max) {
        Map<String, Object> inc = Json.object(root.get("inconclusive"));
        if (inc != null) {
            long n = root.get("findings") instanceof List<?> l ? l.size() : 0;
            return MARKER + "\n### Seismo: inconclusive\n\n" + configNote(root) + "This comparison could not be "
                    + "judged: " + inconclusiveText(inc) + "\n\n"
                    + (n > 0 ? n + " difference(s) recorded in this run are not listed here, because they cannot be "
                            + "judged while the comparison is inconclusive. They are in the report.\n" : "")
                    + footer(runUrl, LockIn.python(root));
        }
        List<Map<String, Object>> active = new ArrayList<>();
        Object list = root.get("findings");
        if (list instanceof List<?> l) {
            for (Object o : l) {
                Map<String, Object> f = Json.object(o);
                if (f != null && f.get("policy") == null && LABELS.contains(Json.str(f, "label"))) {
                    active.add(f);
                }
            }
        }
        if (active.isEmpty()) {
            return null;
        }
        long[] counts = new long[LABELS.size()];
        for (Map<String, Object> f : active) {
            counts[LABELS.indexOf(Json.str(f, "label"))]++;
        }
        // rows: findings with the same label, category, kind and generic path, most severe first. Not per endpoint:
        // one upstream change seen on 36 endpoints is one row (E2E 5 Dec 2026, clubhub Boot 4.2: 43 rows before).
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

        StringBuilder head = new StringBuilder(MARKER).append('\n');
        head.append("### Seismo: ");
        if (counts[0] > 0) {
            head.append(counts[0]).append(" regression(s)");
        } else if (counts[1] > 0) {
            head.append(counts[1]).append(" potentially breaking change(s)");
        } else if (counts[2] == 0) {
            // only inconclusive findings (E2E 5 Dec 2026, clubhub: a polling test needed one call in A, two in A′)
            head.append(counts[3]).append(" difference(s) that could not be judged");
        } else {
            head.append("behavior differences to review");
        }
        head.append("\n\n");
        if (counts[0] == 0 && responseChanged(active)) {
            head.append(testsLine(root));
        }
        if (counts[0] + counts[1] + counts[2] == 0) {
            head.append("No change was found that could be judged. The rows below could not be judged, for example "
                    + "because the baseline did not behave the same on both of its runs. Their reasons are in "
                    + "`report.html`.\n\n");
        }
        List<String> parts = new ArrayList<>();
        for (int i = 0; i < LABELS.size(); i++) {
            parts.add(counts[i] + " " + Finding.Label.term(LABELS.get(i)));
        }
        head.append("Findings to review: ").append(String.join(", ", parts)).append(".\n\n");
        head.append(configNote(root));
        String known = KnownChanges.line(root); // F7: titles from the bundled catalog, by id
        if (known != null) {
            head.append(known).append(". They are still counted; why and sources are in `report.html`.\n\n");
        }
        head.append("| Label | Where | What | Baseline | Candidate | Seen |\n| --- | --- | --- | --- | --- | ---: |\n");

        String foot = meanings(rows) + coverageLine(root) + footer(runUrl, LockIn.python(root));

        StringBuilder body = new StringBuilder();
        int shown = 0;
        int total = rows.size();
        for (List<Map<String, Object>> g : rows.values()) {
            String row = row(g);
            String more = moreLine(total - shown - 1);
            if (shown >= MAX_ROWS || head.length() + body.length() + row.length() + more.length() + foot.length()
                    > max) {
                break;
            }
            body.append(row);
            shown++;
        }
        if (shown < total) {
            body.append(moreLine(total - shown));
        }
        return head.toString() + body + foot;
    }

    /**
     * "All 132 tests pass on both sides, yet ...": the point of Seismo in one line. Only numbers are taken from the
     * (untrusted) findings.json; the text is fixed. Empty when the counts are missing or not every test passed.
     */
    static String testsLine(Map<String, Object> root) {
        Map<String, Object> t = Json.object(root.get("tests"));
        if (t == null) {
            return "";
        }
        long[] base = testCounts(Json.object(t.get("baseline")));
        long[] cand = testCounts(Json.object(t.get("candidate")));
        if (base == null || cand == null || base[0] == 0 || cand[0] == 0 || base[1] != base[0]
                || cand[1] != cand[0]) {
            return "";
        }
        String n = base[0] == cand[0] ? "All " + cand[0] + " tests pass on the base and on this pull request"
                : "All tests pass on the base (" + base[0] + ") and on this pull request (" + cand[0] + ")";
        return "**" + n + "**, yet the HTTP responses they received changed. "
                + "No test failed on these differences.\n\n";
    }

    /**
     * Whether a judged finding is about a response that both sides received (body, status, header, content type).
     * A call only one side made is a new or removed test, not a changed response: on a feature pull request
     * "yet the responses changed" would be wrong (tester-flow check on the demo app, 5 Dec 2026).
     */
    private static boolean responseChanged(List<Map<String, Object>> active) {
        for (Map<String, Object> f : active) {
            if (!"inconclusive".equals(Json.str(f, "label"))
                    && Set.of("body", "status", "header", "content-type").contains(Json.str(f, "category"))) {
                return true;
            }
        }
        return false;
    }

    /** {total, successful}, or null when absent or not plausible non-negative integers. */
    private static long[] testCounts(Map<String, Object> m) {
        if (m == null || !(m.get("total") instanceof Json.Num t) || !(m.get("successful") instanceof Json.Num ok)) {
            return null;
        }
        try {
            long total = Long.parseLong(t.text());
            long successful = Long.parseLong(ok.text());
            return total < 0 || successful < 0 || successful > total || total > 10_000_000 ? null
                    : new long[] {total, successful};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** "12 of 14 registered endpoints were called by the tests" (numbers only from findings.json). */
    static String coverageLine(Map<String, Object> root) {
        Map<String, Object> c = Json.object(root.get("coverage"));
        if (c == null || !(c.get("registeredEndpoints") instanceof Json.Num r)
                || !(c.get("exercisedEndpointsCandidate") instanceof Json.Num e)) {
            return "";
        }
        try {
            long reg = Long.parseLong(r.text());
            long ex = Long.parseLong(e.text());
            if (reg <= 0 || ex < 0 || ex > reg) {
                return "";
            }
            // controller names come from the pull request's code: identifier characters only, in code spans
            String top = Uncovered.top(Uncovered.read(root), 3,
                    n -> "`" + n.replaceAll("[^A-Za-z0-9_$]", "") + "`");
            String trend = Uncovered.trend(c);
            return "\n" + ex + " of " + reg + " registered endpoints were called by the tests"
                    + (trend == null ? "" : " (" + trend + ")") + "; Seismo sees only those."
                    + (ex == reg - 1 ? " The other one is listed as uncovered in the report"
                            : ex < reg ? " The other " + (reg - ex) + " are listed as uncovered in the report" : "")
                    + (ex < reg ? (top == null ? "." : " (" + top + ").") : "")
                    + "\n";
        } catch (NumberFormatException x) {
            return "";
        }
    }

    /** What a kind of row means for clients, in fixed text, for the kinds in this comment (in first-seen order). */
    static String meanings(Map<String, List<Map<String, Object>>> rows) {
        java.util.LinkedHashSet<String> lines = new java.util.LinkedHashSet<>();
        for (List<Map<String, Object>> g : rows.values()) {
            Map<String, Object> f = g.get(0);
            String m = meaning(String.valueOf(Json.str(f, "label")), String.valueOf(Json.str(f, "category")),
                    String.valueOf(Json.str(f, "kind")));
            if (m != null) {
                lines.add("- " + m + "\n");
            }
        }
        return lines.isEmpty() ? "" : "\n**What these mean**\n\n" + String.join("", lines);
    }

    /** Fixed text selected by the label, category and kind codes; null for codes Seismo does not know. */
    static String meaning(String label, String category, String kind) {
        if ("inconclusive".equals(label)) {
            return "*inconclusive*: could not be judged, for example because the base did not behave the same on "
                    + "both of its runs or the test failed; the reason is in the report.";
        }
        return switch (category + " " + kind) {
            case "test changed" -> "*test changed*: a test that passes on the base fails on this pull request.";
            case "test-class failed" -> "*test-class failed*: a test class that ran on the base failed as a whole "
                    + "(for example, the application context did not start).";
            case "body removed" -> "*body removed*: a field the base returned is gone; clients that read it now get "
                    + "nothing.";
            case "body added" -> "*body added*: a new field; often compatible, but strict clients that reject "
                    + "unknown fields can fail.";
            case "body type" -> "*body type*: the JSON type changed (for example number to string); clients that "
                    + "parse the old type can fail.";
            case "body replaced" -> "*body replaced*: an object came back with none of its earlier fields.";
            case "body format" -> "*body format*: same value, different representation (for example a date "
                    + "format); parsers that expect the old form can fail.";
            case "body value" -> "*body value*: a value changed; check that it is intended.";
            case "body changed" -> "*body changed*: a non-JSON body changed (compared by hash).";
            case "status changed" -> "*status changed*: a different HTTP status code; clients branch on it.";
            case "header added", "header removed", "header value" -> "*header*: a response header changed; "
                    + "caching, security and content negotiation can depend on it.";
            case "content-type changed", "content-type format" -> "*content-type*: the response media type changed.";
            case "call added", "call removed" -> "*call added / removed*: a test made this call on one side only.";
            default -> null;
        };
    }

    private static String moreLine(int n) {
        return n <= 0 ? "" : "\n" + n + " more row(s) in the report artifact.\n";
    }

    private static String row(List<Map<String, Object>> g) {
        Map<String, Object> f = g.get(0);
        String label = Json.str(f, "label");
        String endpoint = Json.str(f, "endpoint");
        String testId = Json.str(f, "testId");
        // a test row names its test (as report.md does), still inside a code span
        String where = endpoint != null ? code(endpoint)
                : testId != null && g.size() == 1 ? "test " + code(Report.shortTest(testId)) : "test";
        String key = Json.str(f, "key");
        if (key != null && key.endsWith(" | error")) {
            where += " (error page)"; // as in report.md: Boot's ERROR dispatch of that endpoint
        }
        long more = g.stream().map(x -> Json.str(x, "endpoint")).filter(java.util.Objects::nonNull).distinct()
                .count() - (endpoint == null ? 0 : 1);
        if (more > 0) {
            where += " +" + more + " more endpoint" + (more > 1 ? "s" : ""); // as in report.md
        }
        String path = Json.str(f, "path");
        String what = code(String.valueOf(Json.str(f, "category")) + " " + Json.str(f, "kind")
                + (path == null ? "" : " " + (g.size() > 1 ? JsonDiff.generic(path) : path)));
        String[] ex = Report.excerpts(Json.str(f, "before"), Json.str(f, "after"));
        // a removed field has no candidate value and an added one no baseline value: say so, not "null"
        String kind = Json.str(f, "kind");
        String before = "added".equals(kind) ? null : ex[0];
        String after = "removed".equals(kind) ? null : ex[1];
        return "| " + Finding.Label.term(label) + " | " + where + " | " + what + " | " + value(before) + " | "
                + value(after) + " | " + g.size() + " |\n";
    }

    private static String value(String v) {
        return v == null ? "(absent)" : code(v);
    }

    /**
     * {@code s} as an inline code span that is safe in a GitHub table cell: control characters as {@code \\uXXXX},
     * {@code |} escaped (GitHub splits cells on it even inside code), fenced by more backticks than any run inside.
     */
    static String code(String s) {
        StringBuilder t = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 0x20 || c == 0x7f || c == ' ' || c == ' ') {
                t.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
            } else if (c == '|') {
                t.append("\\|");
            } else {
                t.append(c);
            }
        }
        String v = t.toString();
        int longest = 0;
        int run = 0;
        for (int i = 0; i < v.length(); i++) {
            run = v.charAt(i) == '`' ? run + 1 : 0;
            longest = Math.max(longest, run);
        }
        String fence = "`".repeat(longest + 1);
        String pad = v.startsWith("`") || v.endsWith("`") || v.isEmpty() ? " " : "";
        return fence + pad + v + pad + fence;
    }
}
