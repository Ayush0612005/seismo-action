package dev.seismo.cli;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * {@code seismo tests --out <dir> [--id f-1,f-2]}: writes {@code <dir>/lock-in.md}, the MockMvc (or, F10, pytest) assertions that pin
 * the baseline behavior of each finding (or the given ones), grouped by the test that made the call (F2a, D40).
 */
final class TestsCommand {

    private TestsCommand() {
    }

    static int run(Args a) throws Exception {
        Path out = Path.of(a.required("out"));
        Path file = out.resolve("findings.json");
        if (!Files.isRegularFile(file)) {
            throw new Args.UsageException(file + ": not found (run seismo diff first)");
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
        boolean python = LockIn.python(root);
        if (python && (a.flag("snapshot") || a.flag("uncovered"))) { // F10: those write Java test classes
            throw new Args.UsageException("--snapshot and --uncovered write Java tests (JUnit and MockMvc); they do "
                    + "not support Python projects yet. Without them, seismo tests writes the pytest lock-in asserts.");
        }
        if (a.flag("snapshot")) { // B (D40): standalone JUnit snapshot tests from the baseline's raw observations
            String pkg = a.get("package", null);
            if (pkg != null && !pkg.matches("[a-zA-Z_][\\w]*(\\.[a-zA-Z_][\\w]*)*")) {
                throw new Args.UsageException("--package " + pkg + ": not a Java package name");
            }
            Path side = out.resolve("A");
            if (!Files.isRegularFile(side.resolve("observations.jsonl"))) {
                throw new Args.UsageException(side.resolve("observations.jsonl") + ": not found (the snapshot is "
                        + "built from the baseline's raw observations: a local seismo diff keeps them; on Actions "
                        + "use upload-raw: true and download the seismo-raw artifact)");
            }
            Path repeat = out.resolve("A2");
            Map<String, String> sources = Snapshots.sources(side,
                    Files.isRegularFile(repeat.resolve("observations.jsonl")) ? repeat : null, pkg, baseBootMajor(root));
            if (sources.isEmpty()) {
                System.out.println("snapshot tests: none to write (no HTTP call of a test was recorded)");
                return 0;
            }
            Path dest = Path.of(a.get("dest", out.resolve("snapshot-tests").toString()));
            Files.createDirectories(dest);
            for (String cls : sources.keySet()) {
                if (Files.exists(dest.resolve(cls + ".java"))) {
                    throw new Args.UsageException(dest.resolve(cls + ".java") + " exists; nothing was written");
                }
            }
            for (Map.Entry<String, String> e : sources.entrySet()) {
                Files.writeString(dest.resolve(e.getKey() + ".java"), e.getValue(), StandardCharsets.UTF_8);
            }
            System.out.println("snapshot tests: " + sources.size() + " class(es) in " + dest
                    + " (review the values before committing: they are the baseline's test data, not redacted)");
            return 0;
        }
        if (a.flag("uncovered")) { // F3: skeleton tests for endpoints no test calls
            String pkg = a.get("package", "");
            if (!pkg.isEmpty() && !pkg.matches("[a-zA-Z_][\\w]*(\\.[a-zA-Z_][\\w]*)*")) {
                throw new Args.UsageException("--package " + pkg + ": not a Java package name");
            }
            Path dest = Path.of(a.get("dest", out.resolve("uncovered-tests").toString()));
            Map<String, String> sources = Skeletons.sources(root, pkg);
            if (sources.isEmpty()) {
                System.out.println("uncovered tests: none to write (every registered endpoint is called, or this "
                        + "findings.json predates F3)");
                return 0;
            }
            Files.createDirectories(dest);
            for (Map.Entry<String, String> e : sources.entrySet()) {
                Path f = dest.resolve(e.getKey() + ".java");
                if (Files.exists(f)) {
                    throw new Args.UsageException(f + " exists; not overwritten");
                }
                Files.writeString(f, e.getValue(), StandardCharsets.UTF_8);
            }
            System.out.println("uncovered tests: " + sources.size() + " class(es) in " + dest);
            return 0;
        }
        String id = a.get("id", "");
        List<String> ids = id.isBlank() ? List.of() : Arrays.stream(id.split(",")).map(String::strip).toList();
        Path target = out.resolve("lock-in.md");
        Files.writeString(target, python ? PyLockIn.markdown(root, ids) : LockIn.markdown(root, ids),
                StandardCharsets.UTF_8);
        System.out.println("lock-in: " + target);
        return 0;
    }

    /** The baseline's Spring Boot major version (the snapshot pins the base), 3 when not recorded. */
    static int baseBootMajor(Map<String, Object> root) {
        Map<String, Object> env = Json.object(root.get("environment"));
        Map<String, Object> side = env == null ? null : Json.object(env.get("A"));
        String v = side == null ? null : Json.str(side, "springBoot");
        return v != null && v.matches("\\d+(\\..*)?") ? Integer.parseInt(v.split("\\.")[0]) : 3;
    }
}
