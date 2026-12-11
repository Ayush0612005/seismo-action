package dev.seismo.cli;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * {@code seismo explain --out <dir> --id <finding-id>} (F6): one finding in plain language, from a fixed rules table
 * per category and kind, never AI (D36/D40): what changed, why it might matter, the likely cause (a known upgrade
 * change, the upgrades of this pull request, or its own code), how sure Seismo is (the repeat run), and three ways
 * out (fix, lock it in, accept). Reads only {@code findings.json}, which is redacted. Exit 0, or 3 on a usage error or
 * unknown id.
 */
final class ExplainCommand {

    /** What a kind of change is, why it can matter, and where to look first. */
    record Rule(String what, String matters, String fix) {
    }

    private ExplainCommand() {
    }

    static Rule rule(String label, String category, String kind) {
        if ("inconclusive".equals(label)) {
            return new Rule("Seismo could not judge this difference.",
                    "Nothing is claimed either way: the base behaved differently on its two runs, the test failed, "
                            + "or the build could not be compared.",
                    "Read the note on the finding. A flaky test or a value that changes on every run (an id, a "
                            + "clock) is the usual reason; `.seismo.yml` `ignore` can exclude such a field.");
        }
        return switch (category + " " + kind) {
            case "test changed" -> new Rule("A test that passes on the base fails (or is skipped) on the head.",
                    "This is a regression in the project's own test suite, whatever the responses show.",
                    "Run the test on the head and read its failure.");
            case "test removed", "test added" -> new Rule("A test ran on one side only.",
                    "Its calls can be compared on neither side; the behavior it covered is not checked here.",
                    "Expected when the pull request adds, renames or deletes tests.");
            case "test-class failed" -> new Rule("A test class that ran on the base failed as a whole on the head.",
                    "Usually the application context did not start, so every test in the class is lost.",
                    "Run the class on the head; the first exception in its log is the cause.");
            case "status changed" -> new Rule("The HTTP status code of the same call changed.",
                    "Clients branch on the status; a 2xx that becomes 4xx or 5xx breaks the happy path.",
                    "Find which handler, filter or exception mapping now answers the request.");
            case "body removed" -> new Rule("A field the base returned is missing on the head.",
                    "Clients that read it get nothing (or fail on a required field).",
                    "Check the DTO and the serializer settings (for example a null-inclusion default).");
            case "body added" -> new Rule("The head returns a field the base did not.",
                    "Often compatible; strict clients that reject unknown fields can fail.",
                    "Intended if the pull request adds it; otherwise check the DTO and serializer settings.");
            case "body type" -> new Rule("The JSON type of a field changed (for example number to string).",
                    "Clients that parse the old type fail.",
                    "Check the field's Java type and the serializer's feature settings.");
            case "body replaced" -> new Rule("An object came back with none of its earlier fields.",
                    "Clients see a different shape at this path.",
                    "Check what the handler returns at this path on both sides.");
            case "body format" -> new Rule("The same value is written in a different text format (for example a "
                    + "date with Z instead of +00:00).",
                    "Parsers that expect the old pattern, and clients that compare the text, can fail.",
                    "Check the date and number serialization settings, or the library that writes them.");
            case "body value" -> new Rule("A value at this path changed.",
                    "It may be the intended change of the pull request, or a different result for the same input.",
                    "Compare it with what the pull request means to change.");
            case "body changed" -> new Rule("A non-JSON body changed (compared by hash).",
                    "Clients that read this body (HTML, text, files) see different content.",
                    "Fetch it on both sides and compare.");
            case "header added", "header removed", "header value" -> new Rule("A response header changed.",
                    "Caching (Vary, Cache-Control), security (CORS, WWW-Authenticate) and content negotiation "
                            + "depend on headers.",
                    "Check filters, security configuration and the framework's defaults for this header.");
            case "content-type changed", "content-type format" -> new Rule("The response media type changed.",
                    "Clients choose a parser from it.",
                    "Check produces = ..., message converters and content negotiation.");
            case "call added", "call removed" -> new Rule("A test made this call on one side only.",
                    "Not a response change by itself; the test's flow differs between the sides.",
                    "Usually follows a changed test or a redirect; see the test's other findings.");
            default -> new Rule("A difference Seismo records as " + category + " " + kind + ".",
                    "See the report for its values.", "Compare the values on both sides.");
        };
    }

    static int run(Args a) throws Exception {
        Path out = Path.of(a.required("out")).toAbsolutePath().normalize();
        String id = a.required("id");
        Path file = out.resolve("findings.json");
        if (!Files.exists(file)) {
            throw new Args.UsageException("no findings.json in " + out);
        }
        Map<String, Object> root = Json.object(Json.tryParse(Files.readString(file, StandardCharsets.UTF_8)));
        if (root == null) {
            throw new Args.UsageException(file + " is not a JSON object");
        }
        Map<String, Object> finding = null;
        if (root.get("findings") instanceof List<?> l) {
            for (Object o : l) {
                Map<String, Object> f = Json.object(o);
                if (f != null && id.equals(f.get("id"))) {
                    finding = f;
                    break;
                }
            }
        }
        if (finding == null) {
            throw new Args.UsageException("no finding with id " + id + " in " + file);
        }
        // UTF-8 whatever the console code page (→, ′ and the finding's own values)
        java.io.PrintStream utf8 = new java.io.PrintStream(new java.io.FileOutputStream(java.io.FileDescriptor.out),
                true, StandardCharsets.UTF_8);
        utf8.print(explain(root, finding));
        utf8.flush();
        return 0;
    }

    static String explain(Map<String, Object> root, Map<String, Object> f) {
        String label = String.valueOf(f.get("label"));
        String category = String.valueOf(f.get("category"));
        String kind = String.valueOf(f.get("kind"));
        Rule r = rule(label, category, kind);
        StringBuilder sb = new StringBuilder();
        sb.append(f.get("id")).append(": ").append(Finding.Label.term(label)).append(" (").append(category)
                .append(' ').append(kind).append(')');
        if (f.get("endpoint") != null) {
            sb.append(" on ").append(f.get("endpoint"));
        }
        if (f.get("path") != null) {
            sb.append(", ").append("header".equals(category) ? "header " : "").append(f.get("path"));
        }
        sb.append("\n\nWhat changed\n  ").append(r.what()).append('\n');
        if (f.get("before") != null || f.get("after") != null) {
            sb.append("  base: ").append(clip(f.get("before"))).append("\n  head: ").append(clip(f.get("after")))
                    .append('\n');
        }
        if (f.get("note") != null) {
            sb.append("  note: ").append(f.get("note")).append('\n');
        }
        if (f.get("testId") != null) {
            sb.append("  test: ").append(Report.shortTest(String.valueOf(f.get("testId")))).append('\n');
        }
        sb.append("\nWhy it might matter\n  ").append(r.matters()).append('\n');
        sb.append("\nLikely cause\n");
        for (String c : causes(root, f)) {
            sb.append("  ").append(c).append('\n');
        }
        sb.append("\nHow sure\n  ").append(confidence(root, f)).append('\n');
        sb.append("\nWays out\n  1. Fix it: ").append(r.fix()).append('\n');
        LockIn.Assertion lock = "inconclusive".equals(label) || LockIn.python(root) ? null : LockIn.of(f);
        if (lock != null) {
            sb.append("  2. Lock the base behavior in: add to the test, after mockMvc.perform(...):\n       ")
                    .append(lock.code().replace("\n", "\n       ")).append('\n');
        } else if (LockIn.python(root)) { // F10: the pytest form
            PyLockIn.Assertion py = "inconclusive".equals(label) ? null : PyLockIn.of(f);
            if (py != null) {
                sb.append("  2. Lock the base behavior in: add to the pytest test, after the call (response is what ")
                        .append("the test client returned):\n       ")
                        .append(py.needsRe() ? "import re\n       " : "").append(py.code()).append('\n');
            } else {
                sb.append("  2. Lock it in: no assertion can be generated for this kind; `seismo tests` covers the "
                        + "body, status and header kinds.\n");
            }
        } else {
            sb.append("  2. Lock it in: no assertion can be generated for this kind; `seismo tests` covers the "
                    + "body, status and header kinds.\n");
        }
        if (f.get("id") != null && f.get("policy") == null) {
            sb.append("  3. Accept it (its own pull request first; the config is read from the base):\n       ")
                    .append(LockIn.acceptSnippet(f, null).strip().replace("\n", "\n       ")).append('\n');
        } else if (f.get("policy") != null) {
            sb.append("  3. Already ").append(Json.object(f.get("policy")).get("action")).append(" by .seismo.yml.\n");
        }
        sb.append("\nEvidence: seismo show --out <dir> --id ").append(f.get("id")).append('\n');
        return sb.toString();
    }

    /** The likely cause, most specific first: a known upgrade change, the upgrades, or the pull request's code. */
    static List<String> causes(Map<String, Object> root, Map<String, Object> f) {
        List<String> out = new ArrayList<>();
        Map<String, Object> known = Json.object(f.get("known"));
        KnownChanges.Entry e = known == null ? null : KnownChanges.byId(Json.str(known, "id"));
        if (e != null) {
            out.add("Known upgrade change: " + e.title() + ". " + e.why());
            out.add("Source: " + e.source());
        }
        List<String> ups = new ArrayList<>();
        if (root.get("upgrades") instanceof List<?> l) {
            for (Object o : l) {
                Map<String, Object> u = Json.object(o);
                if (u != null) {
                    ups.add(u.get("name") + " " + u.get("from") + " → " + u.get("to"));
                }
            }
        }
        Map<String, Object> deps = Json.object(root.get("dependencySummary"));
        Object changed = deps == null ? null : deps.get("changed");
        if (e == null && !ups.isEmpty()) {
            out.add("This pull request upgrades " + String.join(", ", ups) + " (" + changed
                    + " dependencies changed). No catalog entry matches this finding; the upgrade's release notes "
                    + "and migration guide are the first place to look.");
        } else if (e == null && changed instanceof Json.Num n && !"0".equals(n.text())) {
            out.add(n.text() + " dependencies changed (none of them a named upgrade); a transitive change can cause "
                    + "this as much as a direct one. The list is in report.html.");
        } else if (e == null) {
            out.add("No dependency changed: the change comes from the code or configuration in this pull request.");
        }
        return out;
    }

    static String confidence(Map<String, Object> root, Map<String, Object> f) {
        if (Boolean.TRUE.equals(root.get("quick"))) {
            return "Lower confidence (quick mode): the base ran once, so Seismo cannot tell this from noise. Run "
                    + "seismo diff without --quick before acting on it.";
        }
        Map<String, Object> noise = Json.object(root.get("noise"));
        if (noise == null || !Boolean.TRUE.equals(noise.get("repeatRun"))) {
            return "Lower confidence: the base ran once (no A′), so a value that changes on every run looks the "
                    + "same as a real change.";
        }
        if ("inconclusive".equals(f.get("label"))) {
            return "Not judged: see the note.";
        }
        return "The base ran twice (A and A′) and agreed on this value, so it is not run-to-run noise.";
    }

    private static String clip(Object v) {
        String s = String.valueOf(v);
        return s.length() > 300 ? s.substring(0, 300) + "…" : s;
    }
}
