package dev.seismo.cli;

import dev.seismo.cli.Finding.Label;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * Seismo CLI.
 *
 * <pre>
 * seismo run     --repo &lt;path&gt; --rev &lt;sha&gt; --label A|A2|B --out &lt;dir&gt; [--goal test] [--maven-args "..."]
 *                [--java-home &lt;dir&gt;] [--mvn mvn] [--keep-checkout]
 * seismo run     ... --label N --no-capture   (same build without capture, only to measure capture overhead)
 * seismo compare --base &lt;dir&gt;/A [--base-repeat &lt;dir&gt;/A2] --candidate &lt;dir&gt;/B --out &lt;dir&gt;
 *                [--fail-on regression|breaking|none] [--config &lt;.seismo.yml&gt;]
 * seismo diff    --repo &lt;path&gt; --base &lt;ref&gt; --head &lt;ref&gt; --out &lt;dir&gt; [--no-repeat]
 *                [--base-java-home &lt;dir&gt;] [--head-java-home &lt;dir&gt;] (+ run options)
 * seismo show    --out &lt;dir&gt; --id &lt;finding-id&gt; [--base &lt;dir&gt;] [--base-repeat &lt;dir&gt;] [--candidate &lt;dir&gt;]
 *                (prints a finding with the raw records it cites and checks their hashes)
 * seismo report  --out &lt;dir&gt;   (rebuilds report.html from &lt;dir&gt;/findings.json)
 * seismo comment --out &lt;dir&gt; [--run-url &lt;url&gt;] [--max-chars 60000]
 *                (writes &lt;dir&gt;/comment.md for the PR comment; exit 4 when there is nothing to post)
 * seismo check   --out &lt;dir&gt; --file &lt;check.json&gt; [--gate true|false] [--run-conclusion &lt;c&gt;]
 *                [--head-sha &lt;sha&gt;] [--run-url &lt;url&gt;]   (the "Seismo verdict" check run, F1c; always writes one)
 * seismo audit   --out &lt;dir&gt;   (leak audit of the reports in &lt;dir&gt;; exit 1 on a hit)
 * seismo doctor  --repo &lt;path&gt; [--rev HEAD] [--out seismo-doctor] (+ run options) | --side &lt;dir&gt; [--repo &lt;path&gt;]
 *                (preflight: one capture run; exchanges, coverage, capture path, uncovered test styles)
 * </pre>
 *
 * Exit codes: 0 no blocking findings, 1 blocking findings (per --fail-on) or coverage below --min-coverage (F1b),
 * 2 inconclusive, 3 usage error, invalid
 * .seismo.yml or internal error.
 *
 * <p>{@code seismo diff} reads {@code .seismo.yml} from the base (merge-base) commit, never from the head, so a PR
 * cannot silence its own findings (step 2a).
 */
public final class Main {

    public static final String VERSION = "0.1.0-SNAPSHOT";

    static final String HELP = "Seismo " + VERSION + """
            : runs a project's own tests on a pull request's base and head and reports the
            HTTP behavior that changed, even when every test passes.

            Commands:
              diff     --repo <path> --base <ref> --head <ref> --out <dir> [--no-repeat | --quick]
                       [--fail-on regression] [--min-coverage <percent>] [--baseline-dir <dir>]
                       [--base-java-home <dir>] [--head-java-home <dir>] [--goal test] [--build-args "..."]
                       [--mvn mvn] [--gradle gradle]
                       Runs the base twice (A, A') and the head once (B) and compares them. The usual command.
                       Maven with a root pom.xml, else Gradle (Groovy or Kotlin DSL; the project's gradlew when it
                       has one). --build-args (alias --maven-args) go to either.
                       --quick: the base runs once; findings are marked lower confidence (local use, not CI).
                       --baseline-dir: reuse the base runs stored there for the same merge-base and settings,
                       or store them (cached baseline).
              warm     --repo <path> --rev <ref> --out <dir> --baseline-dir <dir> [--no-repeat] [--java-home <dir>]
                       Runs and stores only the baseline of <ref> (for a cache warm-up on pushes to main).
              doctor   --repo <path> [--rev HEAD] [--out seismo-doctor] [--goal test]
                       Preflight: one test run with capture; shows what Seismo can observe in this project.
              compare  --base <dir>/A [--base-repeat <dir>/A2] --candidate <dir>/B --out <dir>
                       [--fail-on regression|breaking|none] [--config .seismo.yml] [--min-coverage <percent>]
                       Compares sides that were already run.
              run      --repo <path> --rev <ref> --label A|A2|B --out <dir> [--goal test] [--java-home <dir>]
                       Runs one side.
              show     --out <dir> --id <finding-id>
                       One finding with the raw records it cites.
              explain  --out <dir> --id <finding-id>
                       One finding in plain language: what changed, why it might matter, the likely cause, how
                       sure Seismo is, and three ways out (fix, lock it in, accept). Rules, not AI.
              report   --out <dir>      Rebuilds report.html from <dir>/findings.json.
              comment  --out <dir> [--run-url <url>]
                       Writes <dir>/comment.md for a pull request comment (exit 4: nothing to post).
              check    --out <dir> --file <check.json> [--gate true|false] [--run-conclusion <c>]
                       [--head-sha <sha>] [--run-url <url>]
                       Writes the "Seismo verdict" check run (conclusion, title, summary) as JSON.
              tests    --out <dir> [--id <finding-id>,...]
                       Writes <dir>/lock-in.md: assertions that pin the baseline, per test (lock it in).
              tests    --out <dir> --uncovered [--package <java.package>] [--dest <dir>]
                       Writes skeleton MockMvc tests for endpoints no test calls, one class per controller
                       (default <dir>/uncovered-tests). Never overwrites a file.
              tests    --out <dir> --snapshot [--package <java.package>] [--dest <dir>]
                       Writes plain JUnit snapshot tests from the baseline's raw observations (<dir>/A):
                       one class per test class, replaying each test's calls and asserting status, content
                       type and JSON body (default <dir>/snapshot-tests). No Seismo dependency.
              audit-report --out <dir> [--client <name>] [--date <yyyy-mm-dd>]
                       Writes <dir>/audit-report.md: the written summary of an upgrade audit (what was
                       compared, each change with its likely cause and ways out, what was not checked).
              audit    --out <dir>      Leak audit of the reports in <dir> (exit 1 on a hit).
              help, version

            Exit codes: 0 nothing blocking, 1 blocking findings (per --fail-on) or coverage below
            --min-coverage, 2 inconclusive,
            3 usage error, invalid .seismo.yml or internal error.

            Docs: README.md, docs/install.md (GitHub Action), docs/support-matrix.md (what is supported).
            """;

    private Main() {
    }

    public static void main(String[] argv) {
        int code;
        try {
            code = run(argv);
        } catch (SeismoConfig.ConfigException e) {
            System.err.println("seismo: invalid config: " + e.getMessage());
            code = 3;
        } catch (Args.UsageException e) {
            System.err.println("seismo: " + e.getMessage());
            System.err.println("Run 'seismo help' for the commands and their options.");
            code = 3;
        } catch (Exception e) {
            System.err.println("seismo: internal error: " + e);
            System.err.println("This is a bug in Seismo. Please report it with the lines below.");
            e.printStackTrace();
            code = 3;
        }
        System.exit(code);
    }

    static int run(String[] argv) throws Exception {
        if (argv.length == 0) {
            throw new Args.UsageException("missing command");
        }
        Args a = new Args(argv, 1);
        return switch (argv[0]) {
            case "run" -> RunCommand.run(RunCommand.options(a));
            case "compare" -> compare(Path.of(a.required("base")),
                    a.get("base-repeat", null) == null ? null : Path.of(a.get("base-repeat", null)),
                    Path.of(a.required("candidate")), Path.of(a.required("out")), a.get("fail-on", "regression"),
                    a.get("config", null) == null ? null : Path.of(a.get("config", null)),
                    CoverageGate.parse(a.get("min-coverage", null)));
            case "diff" -> diff(a);
            case "warm" -> warm(a);
            case "show" -> ShowCommand.run(a);
            case "explain" -> ExplainCommand.run(a);
            case "audit-report" -> AuditReportCommand.run(a);
            case "report" -> ReportCommand.run(a);
            case "comment" -> CommentCommand.run(a);
            case "check" -> CheckCommand.run(a);
            case "tests" -> TestsCommand.run(a);
            case "audit" -> LeakAudit.run(a);
            case "doctor" -> DoctorCommand.run(a);
            case "help", "--help", "-h" -> {
                System.out.print(HELP);
                yield 0;
            }
            case "version", "--version" -> {
                System.out.println("seismo " + VERSION);
                yield 0;
            }
            default -> throw new Args.UsageException("unknown command: " + argv[0]);
        };
    }

    static int compare(Path base, Path repeat, Path candidate, Path out, String failOn) throws Exception {
        return compare(base, repeat, candidate, out, failOn, Policy.none());
    }

    /** {@code seismo compare --config <file>}: the config is applied as given (status "flag"). */
    static int compare(Path base, Path repeat, Path candidate, Path out, String failOn, Path config)
            throws Exception {
        return compare(base, repeat, candidate, out, failOn, config, null);
    }

    static int compare(Path base, Path repeat, Path candidate, Path out, String failOn, Path config,
            Integer minCoverage) throws Exception {
        if (config == null) {
            return compare(base, repeat, candidate, out, failOn, Policy.none(), minCoverage);
        }
        if (!Files.isRegularFile(config)) {
            throw new Args.UsageException("--config: no such file: " + config);
        }
        String text = readConfig(Files.readAllBytes(config), config.getFileName().toString());
        // The 180-day cap counts from the base commit date; compare knows only when the base ran.
        java.time.LocalDate baseDate;
        try {
            baseDate = Policy.runDate(Observations.load(base));
        } catch (Inconclusive.DataException e) {
            baseDate = java.time.LocalDate.now(java.time.ZoneOffset.UTC);
        }
        SeismoConfig c = SeismoConfig.load(text, config.getFileName().toString(), baseDate);
        return compare(base, repeat, candidate, out, failOn, Policy.fromFlag(c, config.getFileName().toString()),
                minCoverage);
    }

    static String readConfig(byte[] bytes, String file) {
        if (bytes.length > SeismoConfig.MAX_BYTES) {
            throw new SeismoConfig.ConfigException(file, 1, 1, "larger than " + SeismoConfig.MAX_BYTES / 1024 + " KiB");
        }
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString();
        } catch (java.nio.charset.CharacterCodingException e) {
            throw new SeismoConfig.ConfigException(file, 1, 1, "not valid UTF-8");
        }
    }

    static int compare(Path base, Path repeat, Path candidate, Path out, String failOn, Policy policy)
            throws Exception {
        return compare(base, repeat, candidate, out, failOn, policy, null);
    }

    /** {@code minCoverage}: the coverage gate in whole percent (F1b), null for none. */
    static int compare(Path base, Path repeat, Path candidate, Path out, String failOn, Policy policy,
            Integer minCoverage) throws Exception {
        Preflight.sideFolder(base, "--base");
        Preflight.sideFolder(repeat, "--base-repeat");
        Preflight.sideFolder(candidate, "--candidate");
        if (!failOn.equals("regression") && !failOn.equals("breaking") && !failOn.equals("none")) {
            throw new Args.UsageException("--fail-on must be regression, breaking or none");
        }
        // a side that cannot be read as protocol v1 makes the comparison inconclusive (exit 2), never a crash
        Observations a = Observations.empty();
        Observations a2 = repeat == null ? null : Observations.empty();
        Observations b = Observations.empty();
        Inconclusive unreadable = null;
        String side = "A";
        try {
            a = Observations.load(base);
            if (repeat != null) {
                side = "A2";
                a2 = Observations.load(repeat);
            }
            side = "B";
            b = Observations.load(candidate);
        } catch (Inconclusive.DataException e) {
            unreadable = e.on(side);
        }
        Compare.Result r = unreadable != null ? Compare.Result.unreadable(unreadable, repeat != null)
                : Compare.compare(a, a2, b, policy);
        if (r.inconclusive() == null && b.exchanges().isEmpty()) {
            r = new Compare.Result(r.findings(), r.noiseSuppressed(), r.noise(), r.repeatAvailable(),
                    new Inconclusive(Inconclusive.CODE_NO_EXCHANGES, "B", "observations.jsonl", 0,
                            "no HTTP exchanges were captured on the candidate (no test reached the app's servlet "
                                    + "filter chain, e.g. only standaloneSetup MockMvc)"));
        }

        r = policy.apply(r, a, a2, b);
        // ignored and accepted findings are listed but never count (step 2a)
        java.util.List<Finding> active = r.findings().stream().filter(Finding::active).toList();
        long regressions = active.stream().filter(f -> f.label() == Label.REGRESSION).count();
        long breaking = active.stream().filter(f -> f.label() == Label.BREAKING).count();
        int exit;
        String verdict;
        if (r.inconclusive() != null) {
            exit = 2;
            verdict = "Inconclusive: " + r.inconclusiveReason() + ".";
        } else {
            boolean blocking = failOn.equals("regression") ? regressions > 0
                    : failOn.equals("breaking") && regressions + breaking > 0;
            String coverageFailure = CoverageGate.of(b, minCoverage).failure();
            exit = blocking || coverageFailure != null ? 1 : 0;
            int notCounted = r.findings().size() - active.size();
            if (active.isEmpty()) {
                verdict = notCounted == 0 ? "No differences found in the covered behavior."
                        : "No findings left to review; " + notCounted + " finding(s) ignored or accepted by config.";
            } else {
                verdict = regressions + " regression(s), " + breaking + " potentially breaking change(s), "
                        + (active.size() - regressions - breaking) + " other finding(s) to review."
                        + (blocking ? " Blocking (fail-on " + failOn + ")." : "")
                        + (notCounted > 0 ? " " + notCounted + " more finding(s) ignored or accepted by config." : "");
            }
        }
        if (exit != 2 && CoverageGate.of(b, minCoverage).failure() != null) {
            verdict += " " + CoverageGate.of(b, minCoverage).failure();
        }
        Files.createDirectories(out);
        String findingsJson = Report.findingsJson(verdict, exit, r, a, a2, b, policy, minCoverage);
        Path used = out.resolve(Baseline.USED);
        Map<String, Object> rootOut = Json.object(Json.parse(findingsJson));
        boolean annotated = KnownChanges.annotate(rootOut) > 0; // F7: labels and exit code unchanged
        if (Files.isRegularFile(used)) { // F5: this comparison reused a cached baseline
            rootOut.put("baseline", Json.parse(Files.readString(used, StandardCharsets.UTF_8)));
        }
        boolean quick = repeat == null && Files.isRegularFile(out.resolve(QUICK));
        if (quick) { // F6: findings of a single base run carry lower confidence
            rootOut.put("quick", Boolean.TRUE);
            verdict = verdict + " " + QUICK_NOTE;
            rootOut.put("verdict", verdict);
        }
        if (annotated || quick || Files.isRegularFile(used)) {
            findingsJson = Json.pretty(rootOut);
        }
        Files.writeString(out.resolve("findings.json"), findingsJson, StandardCharsets.UTF_8);
        // report.html is built from findings.json alone, exactly as `seismo report` rebuilds it (step 2b)
        Files.writeString(out.resolve("report.html"), ReportCommand.html(findingsJson, "findings.json"),
                StandardCharsets.UTF_8);
        String baselineLine = Baseline.line(Json.object(Json.parse(findingsJson)));
        Files.writeString(out.resolve("report.md"), Report.markdown(verdict, r, a, a2, b, policy)
                + (baselineLine == null ? "" : "\n" + baselineLine + ".\n")
                + KnownChanges.markdown(Json.object(Json.parse(findingsJson)))
                + LockIn.section(Json.object(Json.parse(findingsJson))),
                StandardCharsets.UTF_8);
        System.out.println(verdict);
        System.out.println("report: " + out.resolve("report.md") + ", " + out.resolve("report.html"));
        return exit;
    }

    /** Marker that {@code diff --quick} leaves for {@link #compare} (F6). */
    static final String QUICK = "quick-mode.json";

    static final String QUICK_NOTE = "Quick mode: the base ran once (no A′), so noise cannot be told apart; "
            + "lower confidence, not for CI.";

    static int diff(Args a) throws Exception {
        Path repo = Path.of(a.required("repo")).toAbsolutePath().normalize();
        Path out = Path.of(a.required("out")).toAbsolutePath().normalize();
        String base = a.required("base");
        String head = a.required("head");
        Integer minCoverage = CoverageGate.parse(a.get("min-coverage", null)); // before any build (exit 3)
        Preflight.repo(repo);
        Preflight.commit(repo, base, "--base");
        String headSha = Preflight.commit(repo, head, "--head");
        // D23: compare against the point the branch left the base, not the base branch tip
        String mergeBase = Preflight.mergeBase(repo, base, head);
        Preflight.pom(repo, mergeBase);
        Preflight.pom(repo, headSha);
        System.err.println("[seismo] merge-base " + mergeBase + ", head " + headSha);
        // before any build: an invalid config on the base fails fast (exit 3)
        Policy policy = basePolicy(repo, mergeBase, headSha);
        String baseJava = a.get("base-java-home", a.get("java-home", null));
        String headJava = a.get("head-java-home", a.get("java-home", null));
        boolean quick = a.flag("quick"); // F6: local developer loop, never the CI default
        boolean repeat = !a.flag("no-repeat") && !quick;
        Files.createDirectories(out);
        Files.deleteIfExists(out.resolve(Baseline.USED));
        Files.deleteIfExists(out.resolve(QUICK));
        if (quick) {
            Files.writeString(out.resolve(QUICK), "{\"quick\": true}\n", StandardCharsets.UTF_8);
        }
        runBaseline(a, repo, mergeBase, out, baseJava, repeat);
        RunCommand.run(RunCommand.options(a, repo, headSha, "B", out, headJava));
        return compare(out.resolve("A"), repeat ? out.resolve("A2") : null, out.resolve("B"), out,
                a.get("fail-on", "regression"), policy, minCoverage);
    }

    /**
     * The base runs A (and A′), or with {@code --baseline-dir} a stored baseline of the same key (F5). A baseline is
     * stored only when every base run built (exit 0), so a failed build is retried next time.
     */
    static void runBaseline(Args a, Path repo, String mergeBase, Path out, String baseJava, boolean repeat)
            throws Exception {
        String dir = a.get("baseline-dir", null);
        RunCommand.Options oa = RunCommand.options(a, repo, mergeBase, "A", out, baseJava);
        String key = dir == null ? null : Baseline.key(mergeBase, baseJava, oa, repeat);
        if (dir != null && Baseline.restore(Path.of(dir), key, out, repeat)) {
            System.err.println("[seismo] baseline: cached from " + mergeBase.substring(0, Math.min(10,
                    mergeBase.length())) + " (" + dir + "); A" + (repeat ? " and A2" : "") + " not run");
            return;
        }
        int code = RunCommand.run(oa);
        if (repeat) {
            code = Math.max(code, RunCommand.run(RunCommand.options(a, repo, mergeBase, "A2", out, baseJava)));
        }
        if (dir != null && code == 0) {
            Baseline.store(Path.of(dir), key, mergeBase, out, repeat);
            System.err.println("[seismo] baseline stored in " + dir);
        }
    }

    /** {@code seismo warm}: runs and stores the baseline of {@code --rev} only (F5 warm-up on push to main). */
    static int warm(Args a) throws Exception {
        Path repo = Path.of(a.required("repo")).toAbsolutePath().normalize();
        Path out = Path.of(a.required("out")).toAbsolutePath().normalize();
        a.required("baseline-dir");
        Preflight.repo(repo);
        String rev = Preflight.commit(repo, a.required("rev"), "--rev");
        Preflight.pom(repo, rev);
        Files.createDirectories(out);
        runBaseline(a, repo, rev, out, a.get("base-java-home", a.get("java-home", null)), !a.flag("no-repeat"));
        return 0;
    }

    /**
     * {@code .seismo.yml} as committed on the base. A config present only on the head is not applied, and the
     * report says so; one that differs on the head is applied in its base version.
     */
    static Policy basePolicy(Path repo, String baseSha, String headSha) throws Exception {
        byte[] onBase = Git.file(repo, baseSha, SeismoConfig.FILE);
        byte[] onHead = Git.file(repo, headSha, SeismoConfig.FILE);
        if (onBase == null) {
            return onHead == null ? Policy.none() : Policy.headOnly();
        }
        try {
            String text = readConfig(onBase, SeismoConfig.FILE);
            SeismoConfig c = SeismoConfig.load(text, SeismoConfig.FILE, Git.commitDate(repo, baseSha));
            return Policy.fromBase(c, baseSha, onHead == null || !java.util.Arrays.equals(onBase, onHead));
        } catch (SeismoConfig.ConfigException e) {
            throw e.from("as committed on the base, " + baseSha.substring(0, Math.min(10, baseSha.length())));
        }
    }
}
