package dev.seismo.cli;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * "Lock it in" (F2a, D40, P3/P8): for a finding, the assertion that pins the BASELINE behavior, to add to the test
 * that made the call. Built from findings.json alone (its values are already redacted):
 * <ul>
 * <li>status: {@code status().is(404)}</li>
 * <li>header: {@code header().string(...)}, {@code exists}, {@code doesNotExist}</li>
 * <li>body field: {@code jsonPath(...).exists()}, {@code doesNotExist()}, {@code value(...)} or a type check</li>
 * </ul>
 * Two forms: a MockMvc {@code .andExpect(...)} line, and for tests that call a real server (TestRestTemplate,
 * RestClient, the JDK client) a plain statement on the response's {@code status} and {@code body}, with Spring's
 * {@code JsonPathExpectationsHelper}. Redacted values never appear. Generated values (timestamps, UUIDs, long ids,
 * JWTs) give a shape ({@code matchesPattern}), never the literal; a timestamp's shape is its exact format, so a format
 * change is caught. An assertion is offered only if it holds on the base value and fails on the head value as
 * findings.json shows them; otherwise there is none (for example a redacted value that changed).
 */
final class LockIn {

    /** One assertion: the MockMvc line, the real-server statement (or null), and the imports they need. */
    record Assertion(String code, String server, Set<String> imports) {
    }

    static final String MATCHES_PATTERN = "static org.hamcrest.Matchers.matchesPattern";
    static final String NULL_VALUE = "static org.hamcrest.Matchers.nullValue";
    static final String RESULT_MATCHERS = "static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*";
    static final String JSON_HELPER = "org.springframework.test.util.JsonPathExpectationsHelper";
    static final String ASSERT_EQUALS = "static org.junit.jupiter.api.Assertions.assertEquals";

    private static final Pattern DATETIME = Pattern.compile(
            "\\d{4}-\\d{2}-\\d{2}[T ]\\d{2}:\\d{2}(:\\d{2}(\\.\\d+)?)?(Z|[+-]\\d{2}:?\\d{2})?");
    private static final Pattern DATE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");
    private static final Pattern UUID = Pattern.compile(
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

    private LockIn() {
    }

    /**
     * The assertion for a finding of findings.json, or null when there is none to write (test outcomes, calls only
     * one side made, bodies compared by hash, or no assertion that tells the two values apart).
     */
    static Assertion of(Map<String, Object> f) {
        String category = Json.str(f, "category");
        String kind = String.valueOf(Json.str(f, "kind"));
        String path = Json.str(f, "path");
        Object before = parsed(Json.str(f, "before"));
        Object after = parsed(Json.str(f, "after"));
        Set<String> imports = new LinkedHashSet<>(List.of(RESULT_MATCHERS));
        String code;
        String server = null;
        switch (String.valueOf(category)) {
            case "status" -> {
                if (!(before instanceof Json.Num n) || !n.text().matches("\\d{3}")) {
                    return null;
                }
                code = "status().is(" + n.text() + ")";
                server = "assertEquals(" + n.text() + ", status);";
            }
            case "content-type" -> {
                if (!(before instanceof String s) || redacted(s) || !s.matches("[\\w.+-]+/[\\w.+-]+.*")) {
                    return null;
                }
                String type = s.split(";")[0].strip();
                if (after instanceof String a && a.split(";")[0].strip().equalsIgnoreCase(type)) {
                    return null; // only a parameter such as the charset changed
                }
                code = "content().contentTypeCompatibleWith(" + lit(type) + ")";
            }
            case "header" -> {
                if (path == null) {
                    return null;
                }
                if ("added".equals(kind)) {
                    code = "header().doesNotExist(" + lit(path) + ")";
                } else if ("removed".equals(kind)) {
                    code = "header().exists(" + lit(path) + ")";
                } else if (before instanceof String s && !redacted(s)) {
                    String shape = shape(s);
                    if (shape == null) {
                        code = "header().string(" + lit(path) + ", " + lit(s) + ")";
                    } else if (after instanceof String a && a.matches(shape)) {
                        return null;
                    } else {
                        imports.add(MATCHES_PATTERN);
                        code = "header().string(" + lit(path) + ", matchesPattern(" + lit(shape) + "))";
                    }
                } else {
                    return null; // a redacted value that changed: existence holds on both sides
                }
            }
            case "body" -> {
                if (path == null || !path.startsWith("$")) {
                    return null;
                }
                String check;
                if ("added".equals(kind)) {
                    check = ".doesNotExist()";
                } else if ("removed".equals(kind)) {
                    check = ".exists()";
                } else if ("type".equals(kind)) {
                    check = typeCheck(before);
                    if (check.equals(typeCheck(after))) {
                        return null;
                    }
                } else {
                    check = valueCheck(before, after, imports);
                    if (check == null) {
                        return null;
                    }
                }
                code = "jsonPath(" + lit(path) + ")" + check;
                server = "new JsonPathExpectationsHelper(" + lit(path) + ")" + serverCheck(check) + ";";
                imports.add(JSON_HELPER);
            }
            default -> {
                return null;
            }
        }
        if (server != null && server.startsWith("assertEquals")) {
            imports.add(ASSERT_EQUALS);
        }
        return new Assertion(".andExpect(" + code + ")", server, imports);
    }

    /** The JsonPathExpectationsHelper call for a MockMvc jsonPath check, on the response text {@code body}. */
    private static String serverCheck(String check) {
        return switch (check) {
            case ".exists()" -> ".exists(body)";
            case ".doesNotExist()" -> ".doesNotExist(body)";
            case ".isString()" -> ".assertValueIsString(body)";
            case ".isNumber()" -> ".assertValueIsNumber(body)";
            case ".isBoolean()" -> ".assertValueIsBoolean(body)";
            case ".isArray()" -> ".assertValueIsArray(body)";
            case ".isMap()" -> ".assertValueIsMap(body)";
            default -> ".assertValue(body, " + check.substring(".value(".length(), check.length() - 1) + ")";
        };
    }

    private static Object parsed(String rendered) {
        if (rendered == null) {
            return null;
        }
        try {
            return Json.parse(rendered);
        } catch (RuntimeException e) {
            return rendered; // a non-JSON rendering such as "(absent)" or a hash
        }
    }

    static boolean redacted(String s) {
        return s.contains(Redactor.REDACTED);
    }

    /**
     * The regex (for {@code matchesPattern}) for a generated kind of value, or null for an ordinary value. A date or
     * timestamp gives its exact format (digits become {@code \d{n}}, the rest is kept), so that "+00:00" and "Z" differ.
     */
    static String shape(String s) {
        if (DATETIME.matcher(s).matches() || DATE.matcher(s).matches()) {
            return format(s);
        }
        if (UUID.matcher(s).matches()) {
            return "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}";
        }
        if (Normalizer.EMBEDDED_JWT.matcher(s).find() || Normalizer.EMBEDDED_UUID.matcher(s).find()
                || Normalizer.EMBEDDED_DATETIME.matcher(s).find() || Normalizer.EMBEDDED_LONG_NUMBER.matcher(s).find()) {
            return ".+"; // a text with a generated part inside: pin that it is a non-empty text
        }
        return null;
    }

    private static String format(String s) {
        StringBuilder r = new StringBuilder();
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (Character.isDigit(c)) {
                int j = i;
                while (j < s.length() && Character.isDigit(s.charAt(j))) {
                    j++;
                }
                r.append("\\d{").append(j - i).append('}');
                i = j;
                continue;
            }
            if (c == '+' || (c == '-' && i > 10)) {
                r.append("[+-]"); // the zone offset's sign
            } else if (c == '.') {
                r.append("\\.");
            } else {
                r.append(c); // date separators, 'T', ':', ' ', 'Z': literal in a regex
            }
            i++;
        }
        return r.toString();
    }

    private static String typeCheck(Object v) {
        if (v instanceof String) {
            return ".isString()";
        }
        if (v instanceof Json.Num) {
            return ".isNumber()";
        }
        if (v instanceof Boolean) {
            return ".isBoolean()";
        }
        if (v instanceof List<?>) {
            return ".isArray()";
        }
        if (v instanceof Map<?, ?>) {
            return ".isMap()";
        }
        return ".exists()";
    }

    /** The value check for a changed field, or null when none fails on the head value. */
    private static String valueCheck(Object v, Object after, Set<String> imports) {
        if (v == null) {
            if (after == null) {
                return null;
            }
            imports.add(NULL_VALUE);
            return ".value(nullValue())";
        }
        if (v instanceof String s) {
            if (redacted(s)) {
                return after instanceof String ? null : ".isString()";
            }
            String shape = shape(s);
            if (shape != null) {
                if (after instanceof String a && a.matches(shape)) {
                    return null;
                }
                imports.add(MATCHES_PATTERN);
                return ".value(matchesPattern(" + lit(shape) + "))";
            }
            return ".value(" + lit(s) + ")";
        }
        if (v instanceof Json.Num n) {
            String t = n.text();
            if (t.matches("-?\\d{1,9}")) {
                return ".value(" + t + ")";
            }
            if (t.matches("-?\\d{1,18}")) {
                return ".value(" + t + "L)";
            }
            return ".value(" + t + "d)";
        }
        if (v instanceof Boolean b) {
            return ".value(" + b + ")";
        }
        String type = typeCheck(v); // objects and arrays: their shape, not their content
        return type.equals(typeCheck(after)) ? null : type;
    }

    /** A Java string literal. */
    static String lit(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            switch (c) {
                case '"' -> b.append("\\\"");
                case '\\' -> b.append("\\\\");
                case '\n' -> b.append("\\n");
                case '\r' -> b.append("\\r");
                case '\t' -> b.append("\\t");
                default -> {
                    if (c < 0x20) {
                        b.append(String.format("\\u%04x", (int) c));
                    } else {
                        b.append(c);
                    }
                }
            }
        }
        return b.append('"').toString();
    }

    /** The .seismo.yml acceptance for a finding (P3 "accept it"): rule by id, a reason to write, 90 days. */
    static String acceptSnippet(Map<String, Object> f, java.time.LocalDate today) {
        String expires = today == null ? "<YYYY-MM-DD, at most 180 days out>" : today.plusDays(90).toString();
        return "# .seismo.yml (version: 1), merged before the pull request it should apply to\naccept:\n  - id: "
                + Json.str(f, "id") + "\n    reason: \"<why this change is expected>\"\n    expires: " + expires + "\n";
    }

    /**
     * F10: whether the findings come from a Python project (either side's environment names Python). Lock-in
     * assertions are then pytest asserts ({@link PyLockIn}); the test skeletons and snapshot tests stay Java only.
     */
    static boolean python(Map<String, Object> root) {
        Map<String, Object> env = root == null ? null : Json.object(root.get("environment"));
        if (env == null) {
            return false;
        }
        for (String side : List.of("A", "B")) {
            Map<String, Object> s = Json.object(env.get(side));
            if (s != null && s.get("python") != null) {
                return true;
            }
        }
        return false;
    }

    /** The "Lock it in" section of report.md: empty when no finding can be pinned. */
    static String section(Map<String, Object> root) {
        if (root == null) {
            return "";
        }
        boolean py = python(root); // F10: pytest asserts instead of MockMvc lines
        String md = py ? PyLockIn.markdown(root, List.of()) : markdown(root, List.of());
        if (!md.contains(py ? "```python" : "```java")) {
            return "";
        }
        return "\n" + md.replace("\n## `", "\n### `").replaceFirst("^# ", "## ");
    }

    /** All lock-in snippets of a findings.json, grouped by the test that made the call (markdown). */
    static String markdown(Map<String, Object> root, List<String> ids) {
        Map<String, List<Assertion>> byTest = new LinkedHashMap<>();
        Map<String, List<String>> idsByTest = new LinkedHashMap<>();
        List<String> skipped = new ArrayList<>();
        if (root.get("findings") instanceof List<?> l) {
            for (Object o : l) {
                Map<String, Object> f = Json.object(o);
                if (f == null || f.get("policy") != null || (!ids.isEmpty() && !ids.contains(Json.str(f, "id")))) {
                    continue;
                }
                Assertion a = of(f);
                if (a == null) {
                    skipped.add(Json.str(f, "id"));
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
                .append("Add each block to the named test. They hold on the base and fail on the head, as the ")
                .append("findings show them. Values that were redacted or generated are checked by existence or ")
                .append("shape only. The MockMvc lines go after `mockMvc.perform(...)`; in a test that calls a real ")
                .append("server, use the second block, where `status` and `body` are the response's status code and ")
                .append("body text.\n");
        for (Map.Entry<String, List<Assertion>> e : byTest.entrySet()) {
            List<Assertion> as = e.getValue();
            List<String> fids = idsByTest.get(e.getKey());
            Set<String> imports = new LinkedHashSet<>();
            as.forEach(a -> imports.addAll(a.imports()));
            md.append("\n## `").append(e.getKey()).append("`\n\nMockMvc:\n\n```java\n");
            imports.stream().filter(i -> !i.equals(JSON_HELPER) && !i.equals(ASSERT_EQUALS))
                    .forEach(i -> md.append("import ").append(i).append(";\n"));
            md.append('\n');
            for (int i = 0; i < as.size(); i++) {
                md.append("    ").append(as.get(i).code()).append(idComment(fids.get(i))).append('\n');
            }
            md.append("```\n");
            if (as.stream().anyMatch(a -> a.server() != null)) {
                md.append("\nReal server:\n\n```java\n");
                imports.stream().filter(i -> !i.equals(RESULT_MATCHERS))
                        .forEach(i -> md.append("import ").append(i).append(";\n"));
                md.append('\n');
                for (int i = 0; i < as.size(); i++) {
                    if (as.get(i).server() != null) {
                        md.append(as.get(i).server()).append(idComment(fids.get(i))).append('\n');
                    }
                }
                md.append("```\n");
            }
        }
        if (!skipped.isEmpty()) {
            md.append("\nNo assertion for ").append(skipped.size()).append(" finding(s): test outcomes, calls made ")
                    .append("on one side only, bodies compared by hash, or values (such as redacted ones) that no ")
                    .append("assertion tells apart.\n");
        }
        return md.toString();
    }

    private static String idComment(String id) {
        return id == null ? "" : " // " + id;
    }
}
