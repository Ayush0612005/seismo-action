package dev.seismo.cli;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@code seismo show --out <dir> --id <finding-id>}: prints a finding and the raw records it cites, and checks that
 * each record and each side's manifest still hash to what {@code findings.json} recorded (D35). Output is redacted
 * like the reports. Exit codes: 0 every reference matches, 1 a record or manifest is missing or changed, 3 usage
 * error or unknown id.
 */
final class ShowCommand {

    private static final int MAX_RECORD_CHARS = 4000;

    private ShowCommand() {
    }

    static int run(Args a) throws Exception {
        Path out = Path.of(a.required("out")).toAbsolutePath().normalize();
        String id = a.required("id");
        Map<String, Path> sides = new LinkedHashMap<>();
        sides.put("A", Path.of(a.get("base", out.resolve("A").toString())));
        sides.put("A2", Path.of(a.get("base-repeat", out.resolve("A2").toString())));
        sides.put("B", Path.of(a.get("candidate", out.resolve("B").toString())));

        Path file = out.resolve("findings.json");
        if (!Files.exists(file)) {
            throw new Args.UsageException("no findings.json in " + out);
        }
        Map<String, Object> root;
        try {
            root = Json.object(Json.parse(Files.readString(file, StandardCharsets.UTF_8)));
        } catch (RuntimeException e) {
            root = null;
        }
        if (root == null) {
            throw new Args.UsageException(file + " is not a JSON object");
        }
        checkFindingsVersion(root.get("schema"), file);
        // the .seismo.yml redact rules the comparison used (fail closed: unreadable rules print nothing)
        Redactor rd;
        try {
            Map<String, Object> config = Json.object(root.get("config"));
            rd = Redactor.fromJson(config == null ? null : config.get("redact"));
        } catch (IllegalArgumentException e) {
            throw new Args.UsageException(file + ": cannot read the recorded redact rules (" + e.getMessage()
                    + "); refusing to print records");
        }
        Map<String, Object> finding = null;
        List<Object> all = list(root.get("findings"));
        for (Object o : all == null ? List.of() : all) {
            Map<String, Object> f = Json.object(o);
            if (f != null && id.equals(f.get("id"))) {
                finding = f;
                break;
            }
        }
        if (finding == null) {
            throw new Args.UsageException("no finding with id " + id + " in " + file);
        }

        StringBuilder sb = new StringBuilder();
        sb.append(id).append("  ").append(finding.get("label")).append(' ').append(finding.get("category"))
                .append(' ').append(finding.get("kind"));
        if (finding.get("endpoint") != null) {
            sb.append("  ").append(finding.get("endpoint"));
        }
        if (finding.get("path") != null) {
            sb.append("  ").append(finding.get("path"));
        }
        sb.append("\n  before: ").append(finding.get("before")).append("\n  after:  ").append(finding.get("after"))
                .append('\n');

        boolean ok = true;
        List<Object> evidence = list(finding.get("evidence"));
        if (evidence == null || evidence.isEmpty()) {
            sb.append("no evidence recorded for this finding\n");
            ok = false;
        } else {
            for (Object e : evidence) {
                ok &= check(Json.object(e), sides, sb, rd);
            }
        }
        sb.append(ok ? "all references match\n" : "MISMATCH: at least one reference does not match\n");
        System.out.print(sb);
        return ok ? 0 : 1;
    }

    static final String FINDINGS_V1 = "seismo.findings/v1";
    private static final java.util.regex.Pattern FINDINGS_VERSION =
            java.util.regex.Pattern.compile("seismo\\.findings/v([1-9][0-9]{0,5})");

    /** findings.json of a newer protocol version: refuse with an upgrade hint (exit 3), never guess. */
    private static void checkFindingsVersion(Object schema, Path file) {
        if (schema == null || FINDINGS_V1.equals(schema)) {
            return; // early artifacts without the field are read as v1
        }
        var m = schema instanceof String s ? FINDINGS_VERSION.matcher(s) : null;
        if (m != null && m.matches() && Integer.parseInt(m.group(1)) > 1) {
            throw new Args.UsageException(file + " was written by protocol " + schema + ", but this seismo ("
                    + Main.VERSION + ") reads only " + FINDINGS_V1 + "; upgrade seismo to read it");
        }
        throw new Args.UsageException(file + " is not a seismo findings file (schema " + Json.write(schema) + ")");
    }

    private static Map<String, Object> parseOrNull(String line) {
        try {
            return Json.object(Json.parse(line));
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static boolean check(Map<String, Object> e, Map<String, Path> sides, StringBuilder sb, Redactor rd)
            throws Exception {
        if (e == null) {
            sb.append("\n[?]\n  MISMATCH: evidence entry is not a JSON object\n");
            return false;
        }
        String side = Json.str(e, "side");
        long seq = Json.integer(e, "seq", -1);
        long lineNo = Json.integer(e, "line", -1);
        sb.append("\n[").append(side).append(lineNo > 0 ? " line " + lineNo : "").append(" seq ").append(seq)
                .append("]\n");
        Path dir = sides.get(side);
        if (dir == null) {
            sb.append("  MISMATCH: unknown side\n");
            return false;
        }
        boolean ok = true;
        Path man = dir.resolve("manifest.json");
        String run = Files.exists(man) ? "sha256:" + Evidence.sha256(Files.readAllBytes(man)) : null;
        if (run == null || !run.equals(e.get("run"))) {
            sb.append("  run: MISMATCH (manifest ").append(run == null ? "missing" : "changed").append(")\n");
            ok = false;
        } else {
            sb.append("  run: match\n");
        }
        Path obs = dir.resolve("observations.jsonl");
        String expected = Json.str(e, "record");
        String line = null;
        if (Files.exists(obs)) {
            List<String> all;
            try {
                all = Files.readString(obs, StandardCharsets.UTF_8).lines().toList();
            } catch (java.nio.charset.CharacterCodingException x) {
                sb.append("  record: MISMATCH (observations.jsonl is not valid UTF-8)\n");
                return false;
            }
            if (lineNo > 0) {
                // the cited physical line; its seq must agree too
                String l = lineNo <= all.size() ? all.get((int) lineNo - 1) : null;
                if (l != null && !l.isBlank() && Json.integer(parseOrNull(l), "seq", -2) == seq) {
                    line = l;
                }
            } else {
                // evidence without a line number: seq is not unique within a side (each test JVM and the
                // dependency records start at 1), so prefer the line with this seq whose hash matches
                for (String l : all) {
                    if (!l.isBlank() && Json.integer(parseOrNull(l), "seq", -2) == seq
                            && (line == null || Evidence.lineHash(l).equals(expected))) {
                        line = l;
                    }
                }
            }
        }
        if (line == null) {
            sb.append("  record: MISMATCH (no record with this line and seq)\n");
            return false;
        }
        if (!Evidence.lineHash(line).equals(expected)) {
            sb.append("  record: MISMATCH (changed since the comparison)\n");
            ok = false;
        } else {
            sb.append("  record: match\n");
        }
        String shown = Json.write(redactRecord(parseOrNull(line), rd));
        if (shown.length() > MAX_RECORD_CHARS) {
            shown = shown.substring(0, MAX_RECORD_CHARS) + " … (" + shown.length() + " chars)";
        }
        sb.append("  ").append(shown).append('\n');
        return ok;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> list(Object o) {
        return o instanceof List<?> l ? (List<Object>) l : null;
    }

    /** Field-name redaction as in the reports, also inside JSON bodies stored as text. */
    static Object redactRecord(Map<String, Object> record) {
        return redactRecord(record, Redactor.DEFAULT);
    }

    /**
     * Redaction as in the reports: field names (also header names) everywhere in the record, and body paths inside
     * JSON bodies stored as text. A body that is not valid JSON is shown only if no path rule exists.
     */
    @SuppressWarnings("unchecked")
    static Object redactRecord(Map<String, Object> record, Redactor rd) {
        Object r = rd.redact(record, null);
        Map<String, Object> top = (Map<String, Object>) r;
        if (top.get("key") instanceof String k) {
            top.put("key", rd.redactUnmatched(k));
        }
        Map<String, Object> value = Json.object(top.get("value"));
        if (value != null) {
            // the request path and query, also inside an unmatched endpoint name (step 2b″)
            if (value.get("endpoint") instanceof String ep) {
                value.put("endpoint", rd.redactUnmatched(ep));
            }
            if (value.get("uri") instanceof String uri) {
                value.put("uri", rd.redactPath(uri));
            }
            if (value.get("query") instanceof String q) {
                value.put("query", rd.redactQuery(q));
            }
            for (String b : List.of("requestBody", "responseBody")) {
                Map<String, Object> body = Json.object(value.get(b));
                if (body != null && Boolean.TRUE.equals(body.get("json")) && body.get("text") instanceof String t) {
                    try {
                        Object parsed = Json.parse(t);
                        body.put("text", rd.hides("$") ? Redactor.REDACTED : Json.write(rd.redact(parsed, "$")));
                    } catch (RuntimeException notJson) {
                        // not valid JSON after all (e.g. truncated): cannot apply paths, so hide it if any exist
                        if (rd.rules().stream().anyMatch(x -> x.path() != null)) {
                            body.put("text", Redactor.REDACTED);
                        }
                    }
                }
            }
        }
        return r;
    }
}
