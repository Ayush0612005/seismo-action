package dev.seismo.cli;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * {@code seismo doctor} (step 2f): a preflight before the full A/A′/B run. One test pass of the repository's
 * commit with capture on, through the same code as side A of {@code seismo run}, so its exchange and coverage
 * numbers are side A's. Reports the HTTP exchanges observed, registered vs exercised endpoints, and the capture path
 * (servlet filter or MockMvc result handler), and warns when test sources use {@code standaloneSetup} (uncovered,
 * D30) or {@code addFilters = false} (handler path; security filters not observed).
 *
 * <pre>
 * seismo doctor --repo &lt;path&gt; [--rev HEAD] [--out seismo-doctor] (+ run options)
 * seismo doctor --side &lt;dir&gt; [--repo &lt;path&gt;]   (an existing side, e.g. a saved A; no build)
 * </pre>
 *
 * Exit 0 when HTTP behavior was observed, 2 when the build failed or no exchange was captured (nothing to compare).
 * Writes {@code doctor.md} next to the side. Warnings do not change the exit code.
 */
final class DoctorCommand {

    // POSIX ERE for git grep -E (no PCRE needed on the runner)
    static final String STANDALONE = "standaloneSetup[[:space:]]*\\(";
    static final String NO_FILTERS = "addFilters[[:space:]]*=[[:space:]]*false";
    static final int MAX_LISTED = 20;

    private DoctorCommand() {
    }

    /** A source line that matched a warning pattern. */
    record Hit(String path, int line) {
    }

    static int run(Args a) throws Exception {
        Path side;
        Path repo = a.get("repo", null) == null ? null : Path.of(a.get("repo", null)).toAbsolutePath().normalize();
        String rev;
        if (a.get("side", null) != null) {
            side = Path.of(a.get("side", null)).toAbsolutePath().normalize();
            if (!Files.isRegularFile(side.resolve("observations.jsonl"))) {
                throw new Args.UsageException("--side: no observations.jsonl in " + side);
            }
            rev = null;
        } else {
            if (repo == null) {
                throw new Args.UsageException("--repo or --side is required");
            }
            rev = a.get("rev", "HEAD");
            Path out = Path.of(a.get("out", "seismo-doctor")).toAbsolutePath().normalize();
            RunCommand.run(RunCommand.options(a, repo, rev, "A", out, a.get("java-home", null)));
            side = out.resolve("A");
        }
        Observations obs = Observations.load(side);
        if (rev == null) {
            rev = obs.manifest().get("commit") instanceof String c ? c : "HEAD";
        }
        List<Hit> standalone = List.of();
        List<Hit> noFilters = List.of();
        if (repo != null) {
            standalone = scan(repo, rev, STANDALONE);
            noFilters = scan(repo, rev, NO_FILTERS);
        }
        Map<String, Integer> paths = capturePaths(side.resolve("observations.jsonl"));
        String md = markdown(obs, paths, standalone, noFilters, repo != null);
        Files.writeString(side.resolveSibling("doctor.md"), md, StandardCharsets.UTF_8);
        System.out.print(md);
        return observed(obs) ? 0 : 2;
    }

    static boolean observed(Observations obs) {
        return !obs.buildFailed() && !obs.exchanges().isEmpty();
    }

    /** HTTP exchange records by capture path ({@code filter}, {@code mockmvc}; {@code ?} when not recorded). */
    static Map<String, Integer> capturePaths(Path observations) throws IOException {
        Map<String, Integer> out = new TreeMap<>();
        for (String line : Files.readAllLines(observations, StandardCharsets.UTF_8)) {
            if (!line.contains("\"http.exchange\"")) {
                continue;
            }
            Map<String, Object> rec = Json.object(Json.tryParse(line));
            if (rec == null || !"http.exchange".equals(rec.get("kind"))) {
                continue;
            }
            String capture = Json.str(Json.object(rec.get("value")), "capture");
            out.merge(capture == null ? "?" : capture, 1, Integer::sum);
        }
        return out;
    }

    /** Lines of test-side sources (Java, Kotlin, Groovy) at {@code rev} that match {@code regex}. */
    static List<Hit> scan(Path repo, String rev, String regex) throws IOException {
        ProcessBuilder pb = new ProcessBuilder("git", "grep", "-n", "-I", "--full-name", "-E", regex, rev, "--",
                "*.java", "*.kt", "*.groovy").directory(repo.toFile())
                .redirectError(ProcessBuilder.Redirect.DISCARD);
        Process p = pb.start();
        String text = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        int exit;
        try {
            exit = p.waitFor();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted", e);
        }
        if (exit == 1) {
            return List.of(); // no match
        }
        if (exit != 0) {
            throw new IOException("git grep at " + rev + " failed (exit " + exit + ")");
        }
        List<Hit> hits = new ArrayList<>();
        String prefix = rev + ":";
        for (String l : text.split("\n")) {
            if (l.isBlank()) {
                continue;
            }
            String rest = l.startsWith(prefix) ? l.substring(prefix.length()) : l;
            String[] parts = rest.split(":", 3);
            if (parts.length < 3 || !parts[1].matches("\\d+")) {
                continue;
            }
            String path = parts[0].replace('\\', '/');
            if (isTestSource(path)) {
                hits.add(new Hit(path, Integer.parseInt(parts[1])));
            }
        }
        return hits;
    }

    static boolean isTestSource(String path) {
        return path.contains("src/test/") || path.contains("src/it/") || path.contains("src/integrationTest/");
    }

    static String markdown(Observations obs, Map<String, Integer> paths, List<Hit> standalone, List<Hit> noFilters,
            boolean scanned) {
        StringBuilder md = new StringBuilder("# Seismo doctor\n\n");
        Object commit = obs.manifest().get("commit");
        md.append("Commit `").append(commit == null ? "?" : commit).append("`, build ")
                .append(obs.manifest().getOrDefault("build", "?")).append(", ")
                .append(obs.outcomes().size()).append(" tests.\n\n");
        TreeSet<String> exercised = obs.exercised();
        md.append("| Measure | Value |\n| --- | --- |\n");
        md.append("| HTTP exchanges captured | ").append(obs.exchanges().size()).append(" |\n");
        md.append("| Endpoints exercised / registered | ").append(exercised.size()).append(" / ")
                .append(obs.endpoints().size()).append(" |\n");
        md.append("| Capture path (exchange records) | ").append(paths.isEmpty() ? "none" : pathText(paths))
                .append(" |\n\n");

        List<String> warnings = new ArrayList<>();
        if (obs.buildFailed()) {
            warnings.add("The build failed. A side whose build fails makes the comparison inconclusive; see "
                    + "`A/build.log`.");
        } else if (obs.exchanges().isEmpty()) {
            warnings.add("**Uncovered:** no HTTP exchange was captured, so Seismo has nothing to compare for this "
                    + "project. Its tests do not reach the app through the servlet filter chain or Boot-built "
                    + "MockMvc (for example, only `standaloneSetup` MockMvc, D30).");
        }
        if (!standalone.isEmpty()) {
            warnings.add("`standaloneSetup` in " + standalone.size() + " place(s): MockMvc built this way is "
                    + "**uncovered** (D30); those tests' HTTP calls are not observed. " + where(standalone));
        }
        if (!noFilters.isEmpty()) {
            warnings.add("`addFilters = false` in " + noFilters.size() + " place(s): these tests are observed through "
                    + "the MockMvc result handler; security filters are switched off, so their behavior is not "
                    + "observed. " + where(noFilters));
        }
        if (!scanned) {
            warnings.add("Test sources were not scanned (no `--repo`).");
        }
        if (obs.parallelConfigured()) {
            warnings.add("Parallel test execution is configured; a comparison would be marked inconclusive.");
        }
        md.append(warnings.isEmpty() ? "No warnings.\n" : "## Warnings\n\n");
        for (String w : warnings) {
            md.append("- ").append(w).append('\n');
        }
        TreeSet<String> missing = new TreeSet<>(obs.endpoints());
        missing.removeAll(exercised);
        if (!missing.isEmpty()) {
            md.append("\n## Registered endpoints no test exercised (").append(missing.size()).append(")\n\n");
            int n = 0;
            for (String e : missing) {
                if (n++ == MAX_LISTED) {
                    md.append("- … and ").append(missing.size() - MAX_LISTED).append(" more\n");
                    break;
                }
                // registered route templates (method + pattern), never request values
                md.append("- `").append(e).append("`\n");
            }
        }
        md.append("\nVerdict: ").append(observed(obs)
                ? "HTTP behavior is observed; `seismo diff` (or the Action) can compare it."
                : "nothing observable; a comparison would be inconclusive.").append('\n');
        return md.toString();
    }

    private static String pathText(Map<String, Integer> paths) {
        List<String> parts = new ArrayList<>();
        paths.forEach((k, v) -> parts.add(switch (k) {
            case "filter" -> "servlet filter " + v;
            case "mockmvc" -> "MockMvc result handler " + v;
            default -> k + " " + v;
        }));
        return String.join(", ", parts);
    }

    private static String where(List<Hit> hits) {
        List<String> s = new ArrayList<>();
        for (Hit h : hits.subList(0, Math.min(5, hits.size()))) {
            s.add("`" + h.path() + ":" + h.line() + "`");
        }
        return "First: " + String.join(", ", s) + (hits.size() > 5 ? ", …" : "") + ".";
    }
}
