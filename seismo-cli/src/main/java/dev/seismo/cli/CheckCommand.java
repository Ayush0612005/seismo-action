package dev.seismo.cli;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * {@code seismo check}: the "Seismo verdict" check run (F1c, D40), built by the comment job, which never runs pull
 * request code, from the report artifact of the job that did. It always produces a verdict, so a required check never
 * stays pending: a missing, oversized, invalid or mismatched artifact, or a run that failed, timed out or was
 * cancelled before it wrote a report, is a failure with the reason.
 *
 * <p>Gate on (the default for dependency pull requests): only "nothing counted and the coverage gate not failed" is
 * success; inconclusive, any finding (whatever {@code fail-on} was), and coverage below {@code --min-coverage} are
 * failure, because GitHub treats neutral as passing for required checks. Gate off (information only): exit 0 without
 * findings is success, exit 1 is failure, findings that did not block and inconclusive are neutral.
 *
 * <p>The artifact is untrusted: only numbers and fixed text are used, plus the headline and upgrade names, which are
 * reduced to a safe character set (no mentions, links or HTML).
 */
final class CheckCommand {

    static final String NAME = "Seismo verdict";
    static final int MAX_SUMMARY = 60_000;
    private static final List<String> LABELS = List.of("regression", "breaking", "changed", "inconclusive");
    private static final Pattern SHA = Pattern.compile("[0-9a-f]{40}");
    private static final Pattern RUN_URL = Pattern.compile("https://[A-Za-z0-9.-]+/[A-Za-z0-9._/-]+");

    record Verdict(String conclusion, String title, String summary) {

        String json() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("conclusion", conclusion);
            m.put("title", title);
            m.put("summary", summary);
            return Json.pretty(m);
        }
    }

    private CheckCommand() {
    }

    static int run(Args a) throws Exception {
        Path out = Path.of(a.required("out"));
        Path file = Path.of(a.required("file"));
        String gate = a.get("gate", "true");
        if (!gate.equals("true") && !gate.equals("false")) {
            throw new Args.UsageException("--gate must be true or false");
        }
        String runConclusion = a.get("run-conclusion", "");
        if (!runConclusion.matches("[a-z_]{0,20}")) {
            throw new Args.UsageException("--run-conclusion must be a GitHub conclusion such as success or timed_out");
        }
        String headSha = a.get("head-sha", null);
        if (headSha != null && !SHA.matcher(headSha).matches()) {
            throw new Args.UsageException("--head-sha must be a full commit sha");
        }
        String runUrl = a.get("run-url", null);
        if (runUrl != null && !RUN_URL.matcher(runUrl).matches()) {
            throw new Args.UsageException("--run-url must be an https URL");
        }
        Verdict v = verdict(out, gate.equals("true"), runConclusion, headSha, runUrl);
        Files.createDirectories(file.toAbsolutePath().getParent());
        Files.writeString(file, v.json(), StandardCharsets.UTF_8);
        System.out.println("check: " + v.conclusion() + ": " + v.title());
        return 0;
    }

    // ------------------------------------------------------------------ verdict

    static Verdict verdict(Path out, boolean gate, String runConclusion, String headSha, String runUrl) {
        Path findings = out.resolve("findings.json");
        Map<String, Object> root;
        try {
            if (!Files.isRegularFile(findings)) {
                return noReport(runConclusion, runUrl);
            }
            if (Files.size(findings) > CommentCommand.MAX_INPUT_BYTES) {
                return failure("Seismo's report is too large to read", "`findings.json` is larger than "
                        + CommentCommand.MAX_INPUT_BYTES / (1024 * 1024) + " MiB.", runUrl);
            }
            root = Json.object(Json.parse(Files.readString(findings, StandardCharsets.UTF_8)));
        } catch (Exception e) {
            return failure("Seismo's report could not be read", "`findings.json` is not valid JSON.", runUrl);
        }
        if (root == null || !ReportCommand.FINDINGS_V1.equals(root.get("schema"))) {
            return failure("Seismo's report could not be read", "`findings.json` is not "
                    + ReportCommand.FINDINGS_V1 + ".", runUrl);
        }
        if (headSha != null && !headSha.equals(prHeadSha(out))) {
            return failure("Seismo's report is for another commit", "The report artifact does not name this "
                    + "pull request's head commit, so it is not used.", runUrl);
        }
        int exit = root.get("exitCode") instanceof Json.Num n && n.text().matches("[0-2]") ? Integer.parseInt(n.text())
                : -1;
        if (exit < 0) {
            return failure("Seismo's report has no valid exit code", "`findings.json` has no exit code 0, 1 or 2.",
                    runUrl);
        }
        boolean inconclusive = exit == 2 || root.get("inconclusive") != null;
        long[] counts = activeCounts(root);
        long active = counts[0] + counts[1] + counts[2] + counts[3];
        Map<String, Object> cov = Json.object(root.get("coverage"));
        Boolean covPassed = cov != null && cov.get("passed") instanceof Boolean p ? p : null;

        String conclusion;
        String why;
        if (gate) {
            if (inconclusive) {
                conclusion = "failure";
                why = "The comparison was inconclusive, so nothing can be said about this pull request's behavior.";
            } else if (active > 0) {
                conclusion = "failure";
                why = active + " finding(s) to review. With the gate on, any counted finding fails this check.";
            } else if (Boolean.FALSE.equals(covPassed)) {
                conclusion = "failure";
                why = "No finding, but the tests called fewer endpoints than `min-coverage` requires.";
            } else if (exit != 0) {
                conclusion = "failure";
                why = "Seismo's run was blocking (exit " + exit + ").";
            } else {
                conclusion = "success";
                why = "No counted finding" + (Boolean.TRUE.equals(covPassed) ? " and the coverage gate was reached."
                        : ". No coverage gate is set (`min-coverage`).");
            }
        } else if (exit == 1) {
            conclusion = "failure";
            why = "Blocking findings (per `fail-on`) or coverage below `min-coverage`.";
        } else if (inconclusive) {
            conclusion = "neutral";
            why = "The comparison was inconclusive (information only: the gate is off).";
        } else if (active > 0) {
            conclusion = "neutral";
            why = active + " finding(s) to review that do not block (information only: the gate is off).";
        } else {
            conclusion = "success";
            why = "No counted finding.";
        }

        String title = safe(Json.str(root, "headline"), 200);
        if (title == null || title.isBlank()) {
            title = inconclusive ? "Inconclusive" : active > 0 ? active + " finding(s) to review" : "No counted finding";
        }
        StringBuilder s = new StringBuilder();
        s.append("**").append(title).append("**\n\n").append(why).append("\n\n");
        s.append(gate ? "Gate: on. Only no counted finding and a reached coverage gate pass.\n"
                : "Gate: off (information only).\n");
        line(s, coverage(root));
        line(s, tests(root));
        line(s, dependencies(root));
        // F7: titles from the bundled catalog, by id; with counted findings the comment below already says it
        String known = inconclusive || active > 0 ? null : KnownChanges.line(root);
        line(s, known == null ? null : known + " (accepted or ignored by config).");
        line(s, cost(root));
        if (inconclusive || active > 0) {
            String comment = CommentCommand.render(root, runUrl, MAX_SUMMARY - s.length() - 500);
            if (comment != null) {
                s.append("\n---\n\n").append(comment.replace(CommentCommand.MARKER + "\n", ""));
            }
        } else {
            s.append("\n").append(footer(runUrl));
        }
        return new Verdict(conclusion, title, s.toString());
    }

    private static void line(StringBuilder s, String l) {
        if (l != null) {
            s.append("- ").append(l).append('\n');
        }
    }

    private static Verdict noReport(String runConclusion, String runUrl) {
        String why = switch (runConclusion) {
            case "timed_out" -> "The Seismo run timed out before it wrote a report.";
            case "cancelled" -> "The Seismo run was cancelled before it wrote a report.";
            case "success" -> "The Seismo run ended without a report artifact.";
            default -> "The Seismo run failed before it wrote a report (for example, the build tool or a JDK could "
                    + "not start). The run log says why.";
        };
        return failure("Seismo did not finish", why + " A required check stays failed until Seismo runs again.",
                runUrl);
    }

    private static Verdict failure(String title, String why, String runUrl) {
        return new Verdict("failure", title, "**" + title + "**\n\n" + why + "\n\n" + footer(runUrl));
    }

    private static String footer(String runUrl) {
        return "Seismo compares only the HTTP behavior your existing tests exercise. "
                + (runUrl != null ? "Run and report: [this run](" + runUrl + ")." : "");
    }

    private static String prHeadSha(Path out) {
        try {
            Path pr = out.resolve("pr.json");
            if (!Files.isRegularFile(pr) || Files.size(pr) > 4096) {
                return null;
            }
            return Json.str(Json.object(Json.parse(Files.readString(pr, StandardCharsets.UTF_8))), "headSha");
        } catch (Exception e) {
            return null;
        }
    }

    /** Active findings (no policy) by label: regression, breaking, changed, inconclusive. */
    static long[] activeCounts(Map<String, Object> root) {
        long[] counts = new long[LABELS.size()];
        if (root.get("findings") instanceof List<?> l) {
            for (Object o : l) {
                Map<String, Object> f = Json.object(o);
                if (f != null && f.get("policy") == null && LABELS.contains(Json.str(f, "label"))) {
                    counts[LABELS.indexOf(Json.str(f, "label"))]++;
                }
            }
        }
        return counts;
    }

    // ------------------------------------------------------------------ summary lines (numbers and fixed text)

    private static Long num(Map<String, Object> m, String key) {
        if (m != null && m.get(key) instanceof Json.Num n && n.text().matches("\\d{1,12}")) {
            return Long.parseLong(n.text());
        }
        return null;
    }

    static String coverage(Map<String, Object> root) {
        Map<String, Object> c = Json.object(root.get("coverage"));
        Long reg = num(c, "registeredEndpoints");
        Long ex = num(c, "exercisedEndpointsCandidate");
        if (reg == null || ex == null || ex > reg) {
            return null;
        }
        String pct = reg == 0 ? "0" : BigDecimal.valueOf(ex * 100).divide(BigDecimal.valueOf(reg), 1,
                RoundingMode.DOWN).stripTrailingZeros().toPlainString();
        StringBuilder l = new StringBuilder("Coverage: ").append(ex).append(" of ").append(reg)
                .append(" registered endpoints called (").append(pct).append("%)");
        String trend = Uncovered.trend(c);
        if (trend != null) {
            l.append(", ").append(trend);
        }
        Long min = num(c, "minimum");
        if (min != null) {
            l.append("; required ").append(min).append("%: ")
                    .append(Boolean.TRUE.equals(c.get("passed")) ? "reached" : "**not reached**");
        }
        l.append('.');
        String never = Uncovered.neverCalled(reg, ex);
        if (never != null && ex < reg) { // F3
            String top = Uncovered.top(Uncovered.read(root), 3, n -> safe(n.replaceAll("[^A-Za-z0-9_$]", ""), 60));
            l.append(' ').append(Character.toUpperCase(never.charAt(0))).append(never.substring(1))
                    .append(top == null ? "" : "; " + top).append('.');
        }
        return l.toString();
    }

    static String tests(Map<String, Object> root) {
        Map<String, Object> t = Json.object(root.get("tests"));
        if (t == null) {
            return null;
        }
        Map<String, Object> a = Json.object(t.get("baseline"));
        Map<String, Object> b = Json.object(t.get("candidate"));
        Long at = num(a, "total");
        Long ap = num(a, "successful");
        Long bt = num(b, "total");
        Long bp = num(b, "successful");
        if (at == null || ap == null || bt == null || bp == null) {
            return null;
        }
        return "Tests: " + ap + " of " + at + " passed on the base, " + bp + " of " + bt + " on this pull request.";
    }

    static String dependencies(Map<String, Object> root) {
        Map<String, Object> d = Json.object(root.get("dependencySummary"));
        Long changed = num(d, "changed");
        if (changed == null || changed == 0) {
            return changed == null ? null : "Dependencies: none changed.";
        }
        Long transitive = num(d, "transitive");
        StringBuilder l = new StringBuilder("Dependencies: ").append(changed)
                .append(changed == 1 ? " dependency changed" : " dependencies changed");
        if (transitive != null) {
            l.append(" (").append(transitive).append(" transitive)");
        }
        List<String> ups = new ArrayList<>();
        if (root.get("upgrades") instanceof List<?> ul) {
            for (Object o : ul) {
                Map<String, Object> u = Json.object(o);
                String name = u == null ? null : safe(Json.str(u, "name"), 80);
                String from = u == null ? null : safe(Json.str(u, "from"), 40);
                String to = u == null ? null : safe(Json.str(u, "to"), 40);
                if (name != null && from != null && to != null && ups.size() < 5) {
                    ups.add(name + " " + from + " → " + to);
                }
            }
        }
        if (!ups.isEmpty()) {
            l.append(". Upgrades: ").append(String.join(", ", ups));
        }
        return l.append(". A transitive change can cause a finding as much as a direct one; the list is in "
                + "`report.html`.").toString();
    }

    /** P5: the CI time Seismo's test runs took, from each side's recorded duration. */
    static String cost(Map<String, Object> root) {
        Map<String, Object> env = Json.object(root.get("environment"));
        if (env == null) {
            return null;
        }
        List<String> parts = new ArrayList<>();
        long total = 0;
        String cached = Baseline.line(root);
        if (cached != null) { // F5: A and A′ were not run here; their time was spent once, when the baseline was stored
            Long sec = num(Json.object(env.get("B")), "durationSeconds");
            return sec == null ? cached + "." : "CI time: Seismo's test runs took about " + minutes(sec)
                    + " (B only). " + cached + ".";
        }
        for (String side : List.of("A", "A2", "B")) {
            Long sec = num(Json.object(env.get(side)), "durationSeconds");
            if (sec != null) {
                total += sec;
                parts.add((side.equals("A2") ? "A′" : side) + " " + minutes(sec));
            }
        }
        if (parts.isEmpty()) {
            return null;
        }
        return "CI time: Seismo's test runs took about " + minutes(total) + " (" + String.join(", ", parts) + ").";
    }

    static String minutes(long seconds) {
        return seconds < 90 ? seconds + " s" : Math.round(seconds / 60.0) + " min";
    }

    private static final Pattern UNSAFE = Pattern.compile("[^\\p{L}\\p{N} .,:;_+\\-→()\\[\\]{}*'`/$#=|]");

    /**
     * Untrusted text reduced to a safe character set: no {@code @} (mentions), {@code <>} (HTML), {@code !}, no
     * {@code ](} (links) and no URL scheme. Null stays null.
     */
    static String safe(String s, int max) {
        if (s == null) {
            return null;
        }
        String t = UNSAFE.matcher(s).replaceAll("").replace("](", "] (").replace("://", ": //").strip();
        return t.length() > max ? t.substring(0, max - 1) + "…" : t;
    }
}
