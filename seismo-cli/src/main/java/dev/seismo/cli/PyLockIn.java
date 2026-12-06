package dev.seismo.cli;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * "Lock it in" for Python projects (F10): the pytest {@code assert} that pins the BASELINE behavior of a finding, on
 * the {@code response} a test got from FastAPI/Starlette's {@code TestClient} (or HTTPX). Same rules as the Java form
 * ({@link LockIn}): built from findings.json alone, redacted values never appear, generated values (timestamps,
 * UUIDs, tokens) are checked by their shape with {@code re.fullmatch}, and an assertion is offered only if it holds on
 * the base value and fails on the head value as findings.json shows them.
 */
final class PyLockIn {

    /** One pytest statement, and whether it needs {@code import re}. */
    record Assertion(String code, boolean needsRe) {
    }

    private static final Pattern SEGMENT = Pattern.compile("\\.([A-Za-z_$][A-Za-z0-9_$]*)|\\[(\\d+)]|\\['((?:[^'\\\\]|\\\\.)*)']");

    private PyLockIn() {
    }

    /** The assertion for a finding, or null when there is none to write (as {@link LockIn#of}). */
    static Assertion of(Map<String, Object> f) {
        String category = Json.str(f, "category");
        String kind = String.valueOf(Json.str(f, "kind"));
        String path = Json.str(f, "path");
        Object before = parsed(Json.str(f, "before"));
        Object after = parsed(Json.str(f, "after"));
        switch (String.valueOf(category)) {
            case "status" -> {
                if (!(before instanceof Json.Num n) || !n.text().matches("\\d{3}")) {
                    return null;
                }
                return new Assertion("assert response.status_code == " + n.text(), false);
            }
            case "content-type" -> {
                if (!(before instanceof String s) || LockIn.redacted(s) || !s.matches("[\\w.+-]+/[\\w.+-]+.*")) {
                    return null;
                }
                String type = s.split(";")[0].strip();
                if (after instanceof String a && a.split(";")[0].strip().equalsIgnoreCase(type)) {
                    return null; // only a parameter such as the charset changed
                }
                return new Assertion("assert response.headers[\"content-type\"].split(\";\")[0].strip() == "
                        + LockIn.lit(type), false);
            }
            case "header" -> {
                if (path == null) {
                    return null;
                }
                String h = "response.headers[" + LockIn.lit(path.toLowerCase()) + "]";
                if ("added".equals(kind)) {
                    return new Assertion("assert " + LockIn.lit(path.toLowerCase()) + " not in response.headers", false);
                }
                if ("removed".equals(kind)) {
                    return new Assertion("assert " + LockIn.lit(path.toLowerCase()) + " in response.headers", false);
                }
                if (before instanceof String s && !LockIn.redacted(s)) {
                    String shape = LockIn.shape(s);
                    if (shape == null) {
                        return new Assertion("assert " + h + " == " + LockIn.lit(s), false);
                    }
                    if (after instanceof String a && a.matches(shape)) {
                        return null;
                    }
                    return new Assertion("assert re.fullmatch(" + regex(shape) + ", " + h + ")", true);
                }
                return null; // a redacted value that changed: existence holds on both sides
            }
            case "body" -> {
                List<String> seg = segments(path);
                if (seg == null) {
                    return null;
                }
                String body = "response.json()";
                if ("added".equals(kind) || "removed".equals(kind)) {
                    if (seg.isEmpty()) {
                        return null;
                    }
                    String last = seg.get(seg.size() - 1);
                    String parent = body + String.join("", seg.subList(0, seg.size() - 1));
                    boolean added = "added".equals(kind);
                    if (last.startsWith("[\"")) { // an object member
                        String key = last.substring(1, last.length() - 1);
                        return new Assertion("assert " + key + (added ? " not in " : " in ") + parent, false);
                    }
                    int i = Integer.parseInt(last.substring(1, last.length() - 1)); // an array element
                    return new Assertion("assert len(" + parent + ")" + (added ? " <= " + i : " > " + i), false);
                }
                String v = body + String.join("", seg);
                if ("type".equals(kind)) {
                    String check = typeCheck(before, v);
                    return check.equals(typeCheck(after, v)) ? null : new Assertion("assert " + check, false);
                }
                return valueCheck(before, after, v);
            }
            default -> {
                return null;
            }
        }
    }

    /** {@code $.a[0]['b c']} → {@code ["a"], [0], ["b c"]}, or null for a path this cannot express. */
    static List<String> segments(String path) {
        if (path == null || !path.startsWith("$")) {
            return null;
        }
        List<String> out = new ArrayList<>();
        Matcher m = SEGMENT.matcher(path);
        int at = 1;
        while (at < path.length()) {
            if (!m.find(at) || m.start() != at) {
                return null; // wildcards, filters or anything else
            }
            if (m.group(1) != null) {
                out.add("[" + LockIn.lit(m.group(1)) + "]");
            } else if (m.group(2) != null) {
                out.add("[" + m.group(2) + "]");
            } else {
                out.add("[" + LockIn.lit(m.group(3).replace("\\'", "'")) + "]");
            }
            at = m.end();
        }
        return out;
    }

    private static Assertion valueCheck(Object v, Object after, String x) {
        if (v == null) {
            return after == null ? null : new Assertion("assert " + x + " is None", false);
        }
        if (v instanceof String s) {
            if (LockIn.redacted(s)) {
                return after instanceof String ? null : new Assertion("assert isinstance(" + x + ", str)", false);
            }
            String shape = LockIn.shape(s);
            if (shape != null) {
                if (after instanceof String a && a.matches(shape)) {
                    return null;
                }
                return new Assertion("assert re.fullmatch(" + regex(shape) + ", " + x + ")", true);
            }
            return new Assertion("assert " + x + " == " + LockIn.lit(s), false);
        }
        if (v instanceof Json.Num n) {
            return new Assertion("assert " + x + " == " + n.text(), false);
        }
        if (v instanceof Boolean b) {
            return new Assertion("assert " + x + " is " + (b ? "True" : "False"), false);
        }
        String type = typeCheck(v, x); // objects and arrays: their shape, not their content
        return type.equals(typeCheck(after, x)) ? null : new Assertion("assert " + type, false);
    }

    private static String typeCheck(Object v, String x) {
        if (v instanceof String) {
            return "isinstance(" + x + ", str)";
        }
        if (v instanceof Json.Num) {
            return "type(" + x + ") in (int, float)"; // not isinstance: True is an int in Python
        }
        if (v instanceof Boolean) {
            return "type(" + x + ") is bool";
        }
        if (v instanceof List<?>) {
            return "isinstance(" + x + ", list)";
        }
        if (v instanceof Map<?, ?>) {
            return "isinstance(" + x + ", dict)";
        }
        return x + " is not None";
    }

    /** A Python raw string for a regex ({@code r"..."}); shapes never contain a double quote. */
    private static String regex(String shape) {
        return shape.contains("\"") || shape.endsWith("\\") ? LockIn.lit(shape) : "r\"" + shape + "\"";
    }

    private static Object parsed(String rendered) {
        if (rendered == null) {
            return null;
        }
        try {
            return Json.parse(rendered);
        } catch (RuntimeException e) {
            return rendered;
        }
    }

    /** All pytest lock-in snippets of a findings.json, grouped by the test that made the call (markdown). */
    static String markdown(Map<String, Object> root, List<String> ids) {
        Map<String, List<Assertion>> byTest = new java.util.LinkedHashMap<>();
        Map<String, List<String>> idsByTest = new java.util.LinkedHashMap<>();
        int skipped = 0;
        if (root.get("findings") instanceof List<?> l) {
            for (Object o : l) {
                Map<String, Object> f = Json.object(o);
                if (f == null || f.get("policy") != null || (!ids.isEmpty() && !ids.contains(Json.str(f, "id")))) {
                    continue;
                }
                Assertion a = of(f);
                if (a == null) {
                    skipped++;
                    continue;
                }
                String test = Report.shortTest(Json.str(f, "testId"));
                String where = (test == null ? "(no test)" : test) + " — " + Json.str(f, "endpoint");
                List<Assertion> list = byTest.computeIfAbsent(where, k -> new ArrayList<>());
                if (list.stream().noneMatch(x -> x.code().equals(a.code()))) {
                    list.add(a);
                    idsByTest.computeIfAbsent(where, k -> new ArrayList<>()).add(Json.str(f, "id"));
                }
            }
        }
        StringBuilder md = new StringBuilder("# Lock it in: assertions that pin the baseline\n\n")
                .append("Add each block to the named pytest test, after the call, where `response` is what the ")
                .append("test client returned. They hold on the base and fail on the head, as the findings show them. ")
                .append("Values that were redacted or generated are checked by existence or shape only.\n");
        for (Map.Entry<String, List<Assertion>> e : byTest.entrySet()) {
            List<Assertion> as = e.getValue();
            List<String> fids = idsByTest.get(e.getKey());
            md.append("\n## `").append(e.getKey()).append("`\n\n```python\n");
            if (as.stream().anyMatch(Assertion::needsRe)) {
                md.append("import re\n\n");
            }
            for (int i = 0; i < as.size(); i++) {
                md.append(as.get(i).code()).append(fids.get(i) == null ? "" : "  # " + fids.get(i)).append('\n');
            }
            md.append("```\n");
        }
        if (skipped > 0) {
            md.append("\nNo assertion for ").append(skipped).append(" finding(s): test outcomes, calls made ")
                    .append("on one side only, bodies compared by hash, or values (such as redacted ones) that no ")
                    .append("assertion tells apart.\n");
        }
        return md.toString();
    }
}
