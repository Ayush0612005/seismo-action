package dev.seismo.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.seismo.cli.ProtocolSchemas.Doc;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Step 1c, the compatibility policy (docs/architecture.md, docs/protocol/CHANGELOG.md):
 * <ul>
 * <li>Breaking change (field removed or renamed, field made required, type, const, pattern or ref changed, known
 * enum value removed or renamed) needs a new version: the published v1 schema may differ from its frozen copy only
 * additively.</li>
 * <li>Additive change (new optional field, new kind, new known enum value) stays v1 but needs a CHANGELOG line
 * naming it in backticks.</li>
 * <li>Every published version has a CHANGELOG section, and every version string the code writes has a published
 * schema.</li>
 * <li>The strict test-only variants list exactly the published known values.</li>
 * </ul>
 */
class ProtocolVersioningTest {

    static final Path FROZEN = Path.of("src", "test", "resources", "protocol", "frozen");
    static final Path CHANGELOG = ProtocolSchemas.PUBLISHED.resolve("CHANGELOG.md");
    static final Path STRICT = Path.of("src", "test", "resources", "protocol", "strict");

    /** The changelog with LF line endings: a Windows checkout (core.autocrlf) has CRLF, found 5 Dec 2026. */
    static String changelog() throws java.io.IOException {
        return Files.readString(CHANGELOG, StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    /** Keywords that constrain values: any change to them on an existing node is breaking. */
    private static final Set<String> CONSTRAINTS = Set.of("type", "const", "pattern", "minimum", "maximum",
            "minLength", "maxLength", "minItems", "maxItems", "$ref", "additionalProperties", "unevaluatedProperties",
            "format", "dependentRequired", "$id", "$schema", "enum", "prefixItems");

    /** Result of comparing a published schema with its frozen copy. */
    record Diff(List<String> breaking, Set<String> additions) {
    }

    // ------------------------------------------------------------------ the rules, applied to the real files

    @Test
    void publishedV1SchemasDifferFromTheirFrozenCopiesOnlyAdditivelyAndEveryAdditionIsInTheChangelog()
            throws Exception {
        String changelog = changelog();
        for (Doc d : Doc.values()) {
            Map<String, Object> frozen = read(FROZEN.resolve("v1").resolve(d.name + "-v1.schema.json"));
            Map<String, Object> published = read(ProtocolSchemas.PUBLISHED.resolve(d.name + "-v1.schema.json"));
            Diff diff = diff(frozen, published);
            assertEquals(List.of(), diff.breaking(), d.name + " v1: breaking change; add " + d.name
                    + "-v2.schema.json, bump the version string and add a CHANGELOG section instead");
            assertEquals(List.of(), missingFromChangelog(changelog, d.name, 1, diff.additions()),
                    d.name + " v1: additive change not named in docs/protocol/CHANGELOG.md");
        }
    }

    @Test
    void everyPublishedVersionHasAChangelogSectionAndEveryFrozenVersionIsStillPublished() throws Exception {
        String changelog = changelog();
        Pattern file = Pattern.compile("([a-z]+)-v(\\d+)\\.schema\\.json");
        int published = 0;
        try (Stream<Path> s = Files.list(ProtocolSchemas.PUBLISHED)) {
            for (Path p : s.toList()) {
                Matcher m = file.matcher(p.getFileName().toString());
                if (m.matches()) {
                    published++;
                    assertTrue(changelog.contains("\n## " + m.group(1) + " v" + m.group(2) + "\n"),
                            "CHANGELOG.md has no section '## " + m.group(1) + " v" + m.group(2) + "'");
                    assertEquals("urn:seismo:protocol:" + m.group(1) + ":v" + m.group(2), read(p).get("$id"));
                }
            }
        }
        assertTrue(published >= 3);
        try (Stream<Path> s = Files.walk(FROZEN)) {
            for (Path p : s.filter(Files::isRegularFile).toList()) {
                assertTrue(Files.exists(ProtocolSchemas.PUBLISHED.resolve(p.getFileName())),
                        "frozen " + p + " is no longer published: old versions stay readable and published");
            }
        }
    }

    @Test
    void everyVersionStringTheCodeWritesHasAPublishedSchemaAndAChangelogSection() throws Exception {
        String changelog = changelog();
        Pattern version = Pattern.compile("seismo\\.(observation|findings)/v(\\d+)");
        Set<String> found = new TreeSet<>();
        for (Path root : List.of(Path.of("src", "main", "java"), Path.of("..", "seismo-capture", "src", "main"))) {
            try (Stream<Path> s = Files.walk(root)) {
                for (Path p : s.filter(x -> x.toString().endsWith(".java")).toList()) {
                    Matcher m = version.matcher(Files.readString(p, StandardCharsets.UTF_8));
                    while (m.find()) {
                        found.add(m.group(1) + " v" + m.group(2));
                    }
                }
            }
        }
        assertTrue(found.containsAll(List.of("observation v1", "findings v1")), found.toString());
        for (String v : found) {
            String[] nv = v.split(" v");
            assertTrue(Files.exists(ProtocolSchemas.PUBLISHED.resolve(nv[0] + "-v" + nv[1] + ".schema.json")),
                    "the code writes " + v + " but docs/protocol has no schema for it");
            assertTrue(changelog.contains("\n## " + v + "\n"), "CHANGELOG.md has no section '## " + v + "'");
        }
    }

    @Test
    void strictVariantsListExactlyThePublishedKnownValues() throws Exception {
        for (Doc d : Doc.values()) {
            Map<String, Set<String>> published = new TreeMap<>();
            knownValues(read(ProtocolSchemas.PUBLISHED.resolve(d.name + "-v1.schema.json")), "", published, false);
            Map<String, Set<String>> strict = new TreeMap<>();
            knownValues(read(STRICT.resolve(d.name + "-v1.strict.schema.json")), "", strict, true);
            assertFalse(published.isEmpty(), d.name + ": no known values found; the walker is broken");
            assertEquals(published, strict, d.name + ": strict enums and published known values differ");
        }
    }

    // ------------------------------------------------------------------ the rules catch what they must

    @Test
    void removingOrRenamingAFieldIsBreaking() throws Exception {
        Map<String, Object> frozen = read(FROZEN.resolve("v1/findings-v1.schema.json"));
        Map<String, Object> changed = copy(frozen);
        Map<String, Object> props = props(changed, "$defs", "finding");
        props.put("comment", props.remove("note"));
        assertTrue(diff(frozen, changed).breaking().stream().anyMatch(b -> b.contains("note") && b.contains("removed")),
                diff(frozen, changed).toString());
    }

    @Test
    void makingAFieldRequiredOrChangingItsTypeIsBreaking() throws Exception {
        Map<String, Object> frozen = read(FROZEN.resolve("v1/manifest-v1.schema.json"));
        Map<String, Object> required = copy(frozen);
        ((List<Object>) required.get("required")).add("testSeconds");
        assertTrue(diff(frozen, required).breaking().stream().anyMatch(b -> b.contains("testSeconds")));
        Map<String, Object> typed = copy(frozen);
        props(typed).put("tests", Map.of("type", "string"));
        assertTrue(diff(frozen, typed).breaking().stream().anyMatch(b -> b.contains("tests")));
    }

    @Test
    void removingOrRenamingAKnownEnumValueIsBreakingButAddingOneIsAdditive() throws Exception {
        Map<String, Object> frozen = read(FROZEN.resolve("v1/findings-v1.schema.json"));
        Map<String, Object> renamed = copy(frozen);
        List<Object> labels = knownList(props(renamed, "$defs", "finding").get("label"));
        labels.set(labels.indexOf("breaking"), "incompatible");
        Diff r = diff(frozen, renamed);
        assertTrue(r.breaking().stream().anyMatch(b -> b.contains("breaking")), r.toString());

        Map<String, Object> widened = copy(frozen);
        knownList(props(widened, "$defs", "finding").get("label")).add("explained");
        Diff w = diff(frozen, widened);
        assertEquals(List.of(), w.breaking());
        assertEquals(Set.of("explained"), w.additions());
        // additive, but only with a CHANGELOG line naming it
        assertEquals(List.of("explained"), missingFromChangelog("## findings v1\n- nothing yet\n", "findings", 1,
                w.additions()));
        assertEquals(List.of(), missingFromChangelog("## findings v1\n- label `explained`\n", "findings", 1,
                w.additions()));
        // ... and the line must be in that document's section
        assertEquals(List.of("explained"), missingFromChangelog(
                "## findings v1\n- x\n\n## observation v1\n- label `explained`\n", "findings", 1, w.additions()));
    }

    @Test
    void addingAnOptionalFieldIsAdditive() throws Exception {
        Map<String, Object> frozen = read(FROZEN.resolve("v1/observation-v1.schema.json"));
        Map<String, Object> added = copy(frozen);
        props(added, "$defs", "httpExchange").put("timingMillis", Map.of("type", "integer"));
        Diff d = diff(frozen, added);
        assertEquals(List.of(), d.breaking());
        assertEquals(Set.of("timingMillis"), d.additions());
    }

    // ------------------------------------------------------------------ schema comparison

    static Diff diff(Map<String, Object> frozen, Map<String, Object> current) {
        Diff d = new Diff(new ArrayList<>(), new LinkedHashSet<>());
        compare(frozen, current, "#", d);
        return d;
    }

    @SuppressWarnings("unchecked")
    private static void compare(Object f, Object c, String path, Diff d) {
        if (!(f instanceof Map<?, ?>)) {
            if (!String.valueOf(f).equals(String.valueOf(c))) {
                d.breaking().add(path + ": changed from " + Json.write(f) + " to " + Json.write(c));
            }
            return;
        }
        Map<String, Object> fm = (Map<String, Object>) f;
        Map<String, Object> cm = Json.object(c);
        if (cm == null) {
            d.breaking().add(path + ": removed");
            return;
        }
        List<Object> fKnown = known(fm);
        if (fKnown != null) {
            List<Object> cKnown = known(cm);
            if (cKnown == null) {
                d.breaking().add(path + ": no longer an open enum");
                return;
            }
            for (Object v : fKnown) {
                if (!cKnown.contains(v)) {
                    d.breaking().add(path + ": known value " + Json.write(v) + " removed or renamed");
                }
            }
            for (Object v : cKnown) {
                if (!fKnown.contains(v)) {
                    d.additions().add(String.valueOf(v));
                }
            }
            compare(((List<Object>) fm.get("anyOf")).get(1), ((List<Object>) cm.get("anyOf")).get(1),
                    path + "/anyOf/1", d);
            return;
        }
        for (String k : CONSTRAINTS) {
            if (fm.containsKey(k) || cm.containsKey(k)) {
                Object fv = fm.get(k);
                Object cv = cm.get(k);
                if (!Json.write(normalizeType(k, fv)).equals(Json.write(normalizeType(k, cv)))) {
                    d.breaking().add(path + ": " + k + " changed from " + Json.write(fv) + " to " + Json.write(cv));
                }
            }
        }
        if (fm.containsKey("required") || cm.containsKey("required")) {
            List<Object> fr = fm.get("required") == null ? List.of() : (List<Object>) fm.get("required");
            List<Object> cr = cm.get("required") == null ? List.of() : (List<Object>) cm.get("required");
            for (Object r : cr) {
                if (!fr.contains(r)) {
                    d.breaking().add(path + ": " + r + " made required");
                }
            }
        }
        for (String group : List.of("properties", "$defs")) {
            Map<String, Object> fp = Json.object(fm.get(group));
            Map<String, Object> cp = Json.object(cm.get(group));
            if (fp != null) {
                for (Map.Entry<String, Object> e : fp.entrySet()) {
                    if (cp == null || !cp.containsKey(e.getKey())) {
                        d.breaking().add(path + "/" + group + "/" + e.getKey() + ": removed or renamed");
                    } else {
                        compare(e.getValue(), cp.get(e.getKey()), path + "/" + group + "/" + e.getKey(), d);
                    }
                }
            }
            if (cp != null && group.equals("properties")) {
                for (String k : cp.keySet()) {
                    if (fp == null || !fp.containsKey(k)) {
                        d.additions().add(k);
                    }
                }
            }
        }
        for (String one : List.of("items", "if", "then", "else", "not")) {
            if (fm.containsKey(one)) {
                compare(fm.get(one), cm.get(one), path + "/" + one, d);
            }
        }
        for (String many : List.of("allOf", "anyOf", "oneOf")) {
            List<Object> fl = (List<Object>) fm.get(many);
            List<Object> cl = (List<Object>) cm.get(many);
            if (fl == null) {
                if (cl != null && !many.equals("allOf")) {
                    d.breaking().add(path + ": " + many + " added");
                }
                continue;
            }
            if (cl == null || cl.size() < fl.size() || !many.equals("allOf") && cl.size() != fl.size()) {
                d.breaking().add(path + ": " + many + " entries removed or changed");
                continue;
            }
            for (int i = 0; i < fl.size(); i++) {
                compare(fl.get(i), cl.get(i), path + "/" + many + "/" + i, d);
            }
            for (int i = fl.size(); i < cl.size(); i++) {
                // a new allOf branch, e.g. the value schema of a new kind: name it by its kind
                Object kind = dig(cl.get(i), "if", "properties", "kind", "const");
                d.additions().add(kind == null ? path + "/allOf/" + i : kind.toString());
            }
        }
    }

    private static Object normalizeType(String keyword, Object v) {
        if (keyword.equals("type") && v instanceof String s) {
            return List.of(s);
        }
        if (keyword.equals("type") && v instanceof List<?> l) {
            return new TreeSet<>(l.stream().map(String::valueOf).toList());
        }
        return v;
    }

    /** The known values of an open enum ({@code anyOf: [{enum: [...]}, {type: ...}]}), else null. */
    @SuppressWarnings("unchecked")
    static List<Object> known(Map<String, Object> node) {
        if (node.get("anyOf") instanceof List<?> any && any.size() == 2 && Json.object(any.get(0)) != null
                && Json.object(any.get(0)).get("enum") instanceof List<?> e && Json.object(any.get(1)) != null
                && Json.object(any.get(1)).containsKey("type") && Json.object(any.get(0)).size() == 1) {
            return (List<Object>) e;
        }
        return null;
    }

    /** Path → known values: open enums in a published schema, or closed enums in a strict one (null dropped). */
    @SuppressWarnings("unchecked")
    private static void knownValues(Object node, String path, Map<String, Set<String>> out, boolean strict) {
        if (node instanceof List<?> l) {
            for (Object x : l) {
                knownValues(x, path, out, strict); // anyOf/oneOf/allOf branches do not change the path
            }
            return;
        }
        Map<String, Object> m = Json.object(node);
        if (m == null) {
            return;
        }
        List<Object> values = strict ? (m.get("enum") instanceof List<?> e ? (List<Object>) e : null) : known(m);
        if (values != null) {
            Set<String> s = new TreeSet<>();
            values.stream().filter(v -> v != null).forEach(v -> s.add(String.valueOf(v)));
            out.put(path, s);
            if (!strict) {
                return;
            }
        }
        for (Map.Entry<String, Object> e : m.entrySet()) {
            String k = e.getKey();
            if (k.equals("properties") || k.equals("$defs")) {
                for (Map.Entry<String, Object> p : Json.object(e.getValue()).entrySet()) {
                    knownValues(p.getValue(), path + "/" + p.getKey(), out, strict);
                }
            } else if (k.equals("items") || k.equals("anyOf") || k.equals("oneOf") || k.equals("allOf")
                    || k.equals("then") || k.equals("prefixItems")) {
                if (!(k.equals("then") && strict)) { // strict then-branches pin consts per kind, not enums
                    knownValues(e.getValue(), path, out, strict);
                }
            }
        }
    }

    /** Additions not named in backticks in the {@code ## <name> v<version>} section of the changelog. */
    static List<String> missingFromChangelog(String changelog, String name, int version, Set<String> additions) {
        String heading = "## " + name + " v" + version + "\n";
        int start = changelog.indexOf(heading);
        String section = "";
        if (start >= 0) {
            int end = changelog.indexOf("\n## ", start + heading.length());
            section = changelog.substring(start, end < 0 ? changelog.length() : end);
        }
        List<String> missing = new ArrayList<>();
        for (String a : additions) {
            if (!section.contains("`" + a + "`")) {
                missing.add(a);
            }
        }
        return missing;
    }

    // ------------------------------------------------------------------ helpers

    static Map<String, Object> read(Path p) throws Exception {
        return Json.object(Json.parse(Files.readString(p, StandardCharsets.UTF_8).replace("\r\n", "\n")));
    }

    static Map<String, Object> copy(Map<String, Object> m) {
        return Json.object(Json.parse(Json.write(m)));
    }

    private static Map<String, Object> props(Map<String, Object> schema, String... defPath) {
        Map<String, Object> m = schema;
        for (String k : defPath) {
            m = Json.object(m.get(k));
        }
        return Json.object(m.get("properties"));
    }

    @SuppressWarnings("unchecked")
    private static List<Object> knownList(Object node) {
        return (List<Object>) Json.object(((List<Object>) Json.object(node).get("anyOf")).get(0)).get("enum");
    }

    private static Object dig(Object node, String... keys) {
        Object o = node;
        for (String k : keys) {
            Map<String, Object> m = Json.object(o);
            if (m == null) {
                return null;
            }
            o = m.get(k);
        }
        return o;
    }
}
