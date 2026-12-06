package dev.seismo.cli;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * {@code seismo tests --out <dir> --snapshot} (B, D40): ordinary JUnit snapshot tests generated from the baseline's
 * raw observations, so a team can keep the behavior Seismo saw without keeping Seismo. One class per original test
 * class, one method per original test, replaying that test's calls in their order through MockMvc and asserting the
 * status, the content type and the JSON body. Values that differed between the two baseline runs (A and A′) and
 * generated values (timestamps, UUIDs) are asserted by pattern or existence instead of by value. Calls whose
 * credentials were redacted at capture are written but {@code @Disabled} with the reason. No Seismo dependency.
 */
final class Snapshots {

    /** Larger expected bodies are not inlined (a Java string literal of that size is unreadable). */
    static final int MAX_BODY_CHARS = 16_000;
    private static final Pattern CLASS = Pattern.compile("\\[(?:class|nested-class):([^\\]]+)]");
    private static final Pattern METHOD = Pattern.compile("\\[(?:method|test-template):([A-Za-z_$][\\w$]*)\\(");
    private static final Pattern INVOCATION = Pattern.compile("\\[test-template-invocation:#(\\d+)]");
    private static final Set<String> KEEP_HEADERS = Set.of("accept", "content-type", "accept-language");

    private Snapshots() {
    }

    /** One recorded call of a test, in the order the test made it. */
    record Call(String key, String method, String uri, String query, Map<String, List<String>> params,
            Map<String, List<String>> headers, Map<String, Object> requestBody, int status,
            Map<String, Object> responseBody, String responseType, boolean errorPage, long line) {
    }

    /** Class name → Java source. Empty when the side has no attributable exchange. */
    static Map<String, String> sources(Path side, Path repeat, String pkgOverride, int bootMajor) throws IOException {
        Map<String, Map<String, List<Call>>> byClass = calls(side);
        Map<String, Object> repeatBodies = repeat == null ? Map.of() : bodies(repeat);
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, Map<String, List<Call>>> c : byClass.entrySet()) {
            String fqcn = c.getKey();
            String pkg = pkgOverride != null ? pkgOverride
                    : fqcn.contains(".") ? fqcn.substring(0, fqcn.lastIndexOf('.')) : "";
            String simple = fqcn.substring(fqcn.lastIndexOf('.') + 1).replaceAll("[^A-Za-z0-9_$]", "_");
            String cls = simple + "SnapshotTest";
            out.putIfAbsent(cls, source(pkg, cls, fqcn, c.getValue(), repeatBodies, bootMajor));
        }
        return out;
    }

    // ------------------------------------------------------------------ reading

    private static List<Map<String, Object>> records(Path side) throws IOException {
        Path file = side.resolve("observations.jsonl");
        List<Map<String, Object>> out = new ArrayList<>();
        if (!Files.isRegularFile(file)) {
            return out;
        }
        long n = 0;
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            n++;
            if (line.isBlank()) {
                continue;
            }
            Map<String, Object> r = Json.object(Json.tryParse(line));
            if (r != null && "http.exchange".equals(r.get("kind"))) {
                r.put("\u0000line", n);
                out.add(r);
            }
        }
        return out;
    }

    /** Test class → test (method name, with the invocation of a parameterized test) → its calls in order. */
    static Map<String, Map<String, List<Call>>> calls(Path side) throws IOException {
        List<Map<String, Object>> recs = records(side);
        Set<String> errorKeys = new HashSet<>();
        for (Map<String, Object> r : recs) {
            Map<String, Object> v = Json.object(r.get("value"));
            if (v != null && "ERROR".equals(v.get("dispatch")) && r.get("key") instanceof String k
                    && k.endsWith(" | error")) {
                errorKeys.add(k.substring(0, k.length() - " | error".length()));
            }
        }
        Map<String, Map<String, List<Call>>> out = new java.util.TreeMap<>();
        for (Map<String, Object> r : recs) {
            Map<String, Object> v = Json.object(r.get("value"));
            if (v == null || !"REQUEST".equals(v.get("dispatch")) || !(r.get("testId") instanceof String testId)
                    || !(r.get("key") instanceof String key) || !"TEST".equals(v.get("attribution"))) {
                continue;
            }
            String cls = testClass(testId);
            String test = testName(testId);
            if (cls == null || test == null) {
                continue;
            }
            Map<String, Object> resBody = Json.object(v.get("responseBody"));
            out.computeIfAbsent(cls, k -> new LinkedHashMap<>()).computeIfAbsent(test, k -> new ArrayList<>())
                    .add(new Call(key, String.valueOf(v.get("method")), String.valueOf(v.get("uri")),
                            Json.str(v, "query"), stringLists(v.get("requestParams")),
                            stringLists(v.get("requestHeaders")), Json.object(v.get("requestBody")),
                            v.get("status") instanceof Json.Num s ? Integer.parseInt(s.text()) : 0, resBody,
                            resBody == null ? null : Json.str(resBody, "contentType"), errorKeys.contains(key),
                            (Long) r.get("\u0000line")));
        }
        return out;
    }

    /** Key → parsed JSON response body of a side (for the A′ comparison). */
    private static Map<String, Object> bodies(Path side) throws IOException {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map<String, Object> r : records(side)) {
            Map<String, Object> v = Json.object(r.get("value"));
            if (v != null && r.get("key") instanceof String k) {
                Object b = json(Json.object(v.get("responseBody")));
                if (b != null) {
                    out.put(k, b);
                }
            }
        }
        return out;
    }

    static String testClass(String testId) {
        Matcher m = CLASS.matcher(testId);
        String last = null;
        StringBuilder chain = new StringBuilder();
        while (m.find()) {
            last = m.group(1);
            if (chain.length() > 0) {
                chain.append('_');
            }
            chain.append(last.substring(last.lastIndexOf('.') + 1));
        }
        if (last == null) {
            return null;
        }
        Matcher first = CLASS.matcher(testId);
        first.find();
        String outer = first.group(1);
        String pkg = outer.contains(".") ? outer.substring(0, outer.lastIndexOf('.') + 1) : "";
        return pkg + chain; // a nested class becomes Outer_Inner in the outer class's package
    }

    static String testName(String testId) {
        Matcher m = METHOD.matcher(testId);
        String name = null;
        while (m.find()) {
            name = m.group(1);
        }
        if (name == null) {
            return null;
        }
        Matcher inv = INVOCATION.matcher(testId);
        return inv.find() ? name + "_" + inv.group(1) : name;
    }

    private static Map<String, List<String>> stringLists(Object o) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        Map<String, Object> m = Json.object(o);
        if (m != null) {
            for (Map.Entry<String, Object> e : m.entrySet()) {
                List<String> vs = new ArrayList<>();
                if (e.getValue() instanceof List<?> l) {
                    l.forEach(x -> vs.add(String.valueOf(x)));
                }
                out.put(e.getKey(), vs);
            }
        }
        return out;
    }

    private static Object json(Map<String, Object> body) {
        if (body == null || Boolean.TRUE.equals(body.get("truncated")) || !(body.get("text") instanceof String t)) {
            return null;
        }
        return Json.tryParse(t);
    }

    // ------------------------------------------------------------------ writing

    private static String source(String pkg, String cls, String original, Map<String, List<Call>> tests,
            Map<String, Object> repeatBodies, int bootMajor) {
        Set<String> imports = new TreeSet<>(List.of(
                "java.net.URI",
                "org.junit.jupiter.api.Test",
                "org.springframework.beans.factory.annotation.Autowired",
                bootMajor >= 4 ? "org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc"
                        : "org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc",
                "org.springframework.boot.test.context.SpringBootTest",
                "org.springframework.http.HttpMethod",
                "org.springframework.test.web.servlet.MockMvc"));
        Set<String> statics = new TreeSet<>(List.of(
                "org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request",
                "org.springframework.test.web.servlet.result.MockMvcResultMatchers.*"));
        imports.add("org.junit.jupiter.api.MethodOrderer");
        imports.add("org.junit.jupiter.api.Order");
        imports.add("org.junit.jupiter.api.TestMethodOrder");
        StringBuilder body = new StringBuilder();
        Set<String> names = new HashSet<>();
        int order = 0;
        for (Map.Entry<String, List<Call>> t : tests.entrySet()) { // in the order the original tests ran
            String name = t.getKey();
            while (!names.add(name)) {
                name = name + "_";
            }
            List<String> disabled = new ArrayList<>();
            StringBuilder calls = new StringBuilder();
            for (Call c : t.getValue()) {
                calls.append(call(c, repeatBodies.get(c.key()), statics, disabled));
            }
            body.append('\n');
            if (!disabled.isEmpty()) {
                imports.add("org.junit.jupiter.api.Disabled");
                body.append("    @Disabled(").append(LockIn.lit(String.join("; ", new LinkedHashSet<>(disabled))))
                        .append(")\n");
            }
            body.append("    @Test\n    @Order(").append(++order).append(")\n    void ").append(name)
                    .append("() throws Exception {\n").append(calls)
                    .append("    }\n");
        }
        StringBuilder s = new StringBuilder();
        if (!pkg.isBlank()) {
            s.append("package ").append(pkg).append(";\n\n");
        }
        for (String i : statics) {
            s.append("import static ").append(i).append(";\n");
        }
        s.append('\n');
        for (String i : imports) {
            s.append("import ").append(i).append(";\n");
        }
        s.append("\n/**\n * Snapshot of what the tests in {@code ").append(original.replace("*/", "* /"))
                .append("} received, generated by\n * {@code seismo tests --snapshot} from the baseline run. ")
                .append("Each method replays one test's HTTP calls in order and\n")
                .append(" * asserts the status, the content type and the JSON body; values that differ from run ")
                .append("to run are asserted by\n * pattern or existence. It runs with {@code @SpringBootTest} ")
                .append("defaults: if the original class used a profile,\n * mock beans, test containers or ")
                .append("authentication, copy those annotations here. The property gives this class its own ")
                .append("application\n * context, so it starts from the same data as the original class did; ")
                .append("the tests run in the original order.\n * Review the values before committing: they are ")
                .append("the test data of the baseline run, not redacted.\n */\n")
                .append("@SpringBootTest(properties = \"seismo.snapshot=").append(cls).append("\")\n")
                .append("@AutoConfigureMockMvc\n@TestMethodOrder(MethodOrderer.OrderAnnotation.class)\nclass ")
                .append(cls).append(" {\n\n")
                .append("    @Autowired\n    MockMvc mvc;\n").append(body).append("}\n");
        return s.toString();
    }

    private static String call(Call c, Object repeatBody, Set<String> statics, List<String> disabled) {
        StringBuilder s = new StringBuilder();
        boolean hasParams = !c.params().isEmpty();
        String uri = c.uri() + (!hasParams && c.query() != null && !c.query().isEmpty() ? "?" + c.query() : "");
        s.append("        mvc.perform(request(HttpMethod.valueOf(").append(LockIn.lit(c.method()))
                .append("), URI.create(").append(LockIn.lit(uri)).append("))");
        for (Map.Entry<String, List<String>> p : c.params().entrySet()) {
            for (String v : p.getValue()) {
                if (SeismoRedacted.is(v)) {
                    disabled.add("parameter '" + p.getKey() + "' was redacted at capture: set it and remove @Disabled");
                }
                s.append("\n                .param(").append(LockIn.lit(p.getKey())).append(", ").append(LockIn.lit(v))
                        .append(')');
            }
        }
        for (Map.Entry<String, List<String>> h : c.headers().entrySet()) {
            String name = h.getKey().toLowerCase(java.util.Locale.ROOT);
            if (h.getValue().stream().anyMatch(SeismoRedacted::is)) {
                disabled.add("the call sent " + h.getKey() + ", redacted at capture: add the authentication of the "
                        + "original test (for example .with(user(...)) or a token) and remove @Disabled");
                continue;
            }
            if (KEEP_HEADERS.contains(name)) {
                for (String v : h.getValue()) {
                    s.append("\n                .header(").append(LockIn.lit(h.getKey())).append(", ")
                            .append(LockIn.lit(v)).append(')');
                }
            }
        }
        Map<String, Object> rb = c.requestBody();
        if (rb != null && rb.get("size") instanceof Json.Num size && !"0".equals(size.text())) {
            if (rb.get("text") instanceof String t && !Boolean.TRUE.equals(rb.get("truncated"))) {
                s.append("\n                .content(").append(LockIn.lit(t)).append(')');
            } else if (!hasParams) {
                disabled.add("a " + c.method() + " request body was not recorded (only JSON bodies are): add it "
                        + "and remove @Disabled");
            }
        }
        s.append(")\n                .andExpect(status().is(").append(c.status()).append("))");
        if (c.errorPage()) {
            s.append(";\n        // the error page body came from the servlet container's error dispatch, which "
                    + "MockMvc does not run\n");
            return s.toString();
        }
        String type = c.responseType() == null ? null : c.responseType().split(";")[0].strip();
        if (type != null && type.matches("[\\w.+-]+/[\\w.+-]+")) {
            s.append("\n                .andExpect(content().contentTypeCompatibleWith(").append(LockIn.lit(type))
                    .append("))");
        }
        Object expected = json(c.responseBody());
        if (expected == null) {
            Map<String, Object> b = c.responseBody();
            if (b != null && b.get("size") instanceof Json.Num n && !"0".equals(n.text())) {
                s.append(";\n        // body not compared: ").append(Boolean.TRUE.equals(b.get("truncated"))
                        ? "larger than the capture limit" : "not JSON").append(" (").append(n.text())
                        .append(" bytes)\n");
                return s.toString();
            }
            return s.append(";\n").toString();
        }
        List<String> checks = new ArrayList<>();
        // without an A′ record of this call, the body is compared with itself: only the value shapes are masked
        Object kept = mask(expected, repeatBody == null ? expected : repeatBody, "$", checks, statics);
        if (kept != null) {
            String text = Json.write(kept);
            if (text.length() <= MAX_BODY_CHARS) {
                s.append("\n                .andExpect(content().json(").append(LockIn.lit(text)).append("))");
            } else {
                checks.add(0, "// JSON body of " + text.length() + " characters not inlined; its fields are not "
                        + "asserted");
            }
        }
        for (String ch : checks) {
            s.append(ch.startsWith("//") ? "\n                " + ch : "\n                .andExpect(" + ch + ")");
        }
        return s.append(";\n").toString();
    }

    /**
     * The expected body with the volatile values taken out, and the checks that replace them: a pattern for a
     * timestamp or UUID, existence for a value that differed between A and A′, the length for an array holding one.
     * Null when nothing of the body can be compared by value.
     */
    static Object mask(Object v, Object repeat, String path, List<String> checks, Set<String> statics) {
        if (v instanceof Map<?, ?> m) {
            Map<String, Object> out = new LinkedHashMap<>();
            Map<?, ?> rm = repeat instanceof Map<?, ?> x ? x : null;
            for (Map.Entry<?, ?> e : m.entrySet()) {
                String k = String.valueOf(e.getKey());
                String p = path + (k.matches("[A-Za-z_$][\\w$]*") ? "." + k : "['" + k.replace("'", "\\'") + "']");
                Object r = rm == null ? e.getValue() : rm.containsKey(k) ? rm.get(k) : Missing.VALUE;
                Object kept = mask(e.getValue(), r, p, checks, statics);
                if (kept != null || e.getValue() == null) {
                    out.put(k, kept);
                }
            }
            return out;
        }
        if (v instanceof List<?> l) {
            if (repeat instanceof List<?> x && x.size() != l.size() || repeat == Missing.VALUE) {
                checks.add("jsonPath(" + LockIn.lit(path) + ").isArray()");
                return null; // A and A′ returned different numbers of elements
            }
            List<Object> out = new ArrayList<>();
            List<?> rl = repeat instanceof List<?> x ? x : null;
            for (int i = 0; i < l.size(); i++) {
                List<String> inner = new ArrayList<>();
                Object kept = mask(l.get(i), rl == null ? l.get(i) : rl.get(i), path + "[" + i + "]", inner,
                        statics);
                if (kept == null && l.get(i) != null || (!(l.get(i) instanceof Map) && !inner.isEmpty())) {
                    // a volatile value directly in the array: compare the array's length only
                    checks.add("jsonPath(" + LockIn.lit(path) + ").value(org.hamcrest.Matchers.hasSize(" + l.size()
                            + "))");
                    return null;
                }
                checks.addAll(inner);
                out.add(kept);
            }
            return out;
        }
        boolean differs = repeat == Missing.VALUE || !java.util.Objects.equals(text(v), text(repeat));
        String shape = v instanceof String str ? LockIn.shape(str) : null;
        if (shape != null) {
            statics.add("org.hamcrest.Matchers.matchesPattern");
            checks.add("jsonPath(" + LockIn.lit(path) + ").value(matchesPattern(" + LockIn.lit(shape) + "))");
            return null;
        }
        if (differs) {
            checks.add("jsonPath(" + LockIn.lit(path) + ").exists()");
            return null;
        }
        return v;
    }

    private static String text(Object o) {
        return o instanceof Json.Num n ? n.text() : o == null ? null : Json.write(o);
    }

    /** A field present on A and absent on A′. */
    private enum Missing {
        VALUE
    }

    /** The capture's placeholder for a value it never writes down. */
    static final class SeismoRedacted {
        static final String TEXT = "<redacted>";

        static boolean is(String s) {
            return TEXT.equals(s);
        }

        private SeismoRedacted() {
        }
    }
}
