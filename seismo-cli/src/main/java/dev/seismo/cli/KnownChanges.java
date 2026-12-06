package dev.seismo.cli;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The known-changes catalog (F7): documented behavior changes of framework upgrades. A finding that matches an entry
 * whose upgrade this pull request contains gets a {@code known} reference (id, title, why, source). The label and
 * the gate are unchanged (D25: nothing is accepted automatically); the reference only says where the change comes
 * from, so a reviewer can accept it on purpose ({@code .seismo.yml}) or lock the old behavior in.
 *
 * <p>The comment job and the check never print a catalog text taken from findings.json (written by the job that ran
 * pull request code): they look the id up in their own copy of the catalog ({@link #byId}).
 */
final class KnownChanges {

    static final String RESOURCE = "known-changes.json";

    /**
     * @param strip when set, the finding matches only if removing every match of it from {@code after} gives
     *              {@code before} back exactly (trimmed): the change is that and nothing else
     */
    record Entry(String id, String title, String why, String source, String artifact, int crosses, String category,
            String kind, String path, Pattern before, Pattern after, Pattern strip) {

        Map<String, Object> ref() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", id);
            m.put("title", title);
            m.put("why", why);
            m.put("source", source);
            return m;
        }
    }

    private static volatile List<Entry> catalog;

    private KnownChanges() {
    }

    static List<Entry> catalog() {
        if (catalog == null) {
            try (InputStream in = KnownChanges.class.getResourceAsStream(RESOURCE)) {
                if (in == null) {
                    throw new IllegalStateException("known-changes catalog missing from the jar");
                }
                catalog = parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return catalog;
    }

    static List<Entry> parse(String json) {
        Map<String, Object> root = Json.object(Json.parse(json));
        List<Entry> out = new ArrayList<>();
        for (Object o : (List<?>) root.get("entries")) {
            Map<String, Object> e = Json.object(o);
            Map<String, Object> m = Json.object(e.get("match"));
            String before = Json.str(m, "before");
            String after = Json.str(m, "after");
            String strip = Json.str(m, "strip");
            out.add(new Entry(Json.str(e, "id"), Json.str(e, "title"), Json.str(e, "why"), Json.str(e, "source"),
                    Json.str(e, "artifact"), Integer.parseInt(String.valueOf(((Json.Num) e.get("crosses")).text())),
                    Json.str(m, "category"), Json.str(m, "kind"), Json.str(m, "path"),
                    before == null ? null : Pattern.compile(before), after == null ? null : Pattern.compile(after),
                    strip == null ? null : Pattern.compile(strip)));
        }
        return List.copyOf(out);
    }

    /** The bundled entry of this id, or null: what the comment and the check print. */
    static Entry byId(String id) {
        return id == null ? null : catalog().stream().filter(e -> e.id().equals(id)).findFirst().orElse(null);
    }

    private static final Pattern CHANGE = Pattern.compile("^(?:added (\\S+)|(\\S+).*? → (\\S+)).*$");

    /**
     * Whether {@code dependencyChanges} moves {@code artifact} across major version {@code crosses}: from below it
     * (or absent, as for a new group id such as {@code tools.jackson.core}) to it or above.
     */
    static boolean crosses(List<?> dependencyChanges, String artifact, int crosses) {
        for (Object o : dependencyChanges) {
            Map<String, Object> d = Json.object(o);
            String a = d == null ? null : Json.str(d, "artifact");
            String c = d == null ? null : Json.str(d, "change");
            if (a == null || c == null || !(a.equals(artifact) || a.startsWith(artifact + ":"))) {
                continue;
            }
            Matcher m = CHANGE.matcher(c);
            if (!m.matches()) {
                continue;
            }
            Integer from = m.group(1) != null ? null : major(m.group(2));
            Integer to = major(m.group(1) != null ? m.group(1) : m.group(3));
            if (to != null && to >= crosses && (m.group(1) != null || (from != null && from < crosses))) {
                return true;
            }
        }
        return false;
    }

    static Integer major(String version) {
        Matcher m = Pattern.compile("^(\\d{1,4})\\b").matcher(version == null ? "" : version);
        return m.find() ? Integer.valueOf(m.group(1)) : null;
    }

    static boolean matches(Entry e, Map<String, Object> f) {
        if (!e.category().equals(Json.str(f, "category")) || !e.kind().equals(Json.str(f, "kind"))
                || "noise".equals(Json.str(f, "label"))) {
            return false;
        }
        String path = Json.str(f, "path");
        if (e.path() != null && (path == null || !e.path().equals(path.toLowerCase(Locale.ROOT)))) {
            return false;
        }
        if (!found(e.before(), f.get("before")) || !found(e.after(), f.get("after"))) {
            return false;
        }
        return e.strip() == null || (f.get("before") != null && f.get("after") != null
                && e.strip().matcher(text(f.get("after"))).replaceAll("").trim().equals(text(f.get("before")).trim()));
    }

    /** A finding value as text: before/after hold JSON text ("\"Bearer\""), so a JSON string is unquoted. */
    static String text(Object value) {
        if (value instanceof String s) {
            if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"") && Json.tryParse(s) instanceof String u) {
                return u;
            }
            return s;
        }
        return Json.write(value);
    }

    private static boolean found(Pattern p, Object value) {
        return p == null || (value != null && p.matcher(text(value)).find());
    }

    /**
     * Adds {@code known} to each matching finding of {@code root} (a findings.json object) and a root
     * {@code knownChanges} list (entry and number of findings), in catalog order. Returns the number annotated.
     */
    static int annotate(Map<String, Object> root) {
        List<?> deps = root.get("dependencyChanges") instanceof List<?> l ? l : List.of();
        List<?> findings = root.get("findings") instanceof List<?> l ? l : List.of();
        List<Object> summary = new ArrayList<>();
        int total = 0;
        for (Entry e : catalog()) {
            if (!crosses(deps, e.artifact(), e.crosses())) {
                continue;
            }
            int n = 0;
            for (Object o : findings) {
                Map<String, Object> f = Json.object(o);
                if (f != null && f.get("known") == null && matches(e, f)) {
                    f.put("known", e.ref());
                    n++;
                }
            }
            if (n > 0) {
                Map<String, Object> s = e.ref();
                s.put("findings", new Json.Num(Integer.toString(n)));
                summary.add(s);
                total += n;
            }
        }
        if (!summary.isEmpty()) {
            root.put("knownChanges", summary);
        }
        return total;
    }

    /** The bundled entries that findings.json names in {@code knownChanges}, with their counts (ids only trusted). */
    static Map<Entry, Integer> read(Map<String, Object> root) {
        Map<Entry, Integer> out = new LinkedHashMap<>();
        if (root != null && root.get("knownChanges") instanceof List<?> l) {
            for (Object o : l) {
                Map<String, Object> m = Json.object(o);
                Entry e = m == null ? null : byId(Json.str(m, "id"));
                if (e != null && m.get("findings") instanceof Json.Num n && n.text().matches("\\d{1,7}")) {
                    out.put(e, Integer.parseInt(n.text()));
                }
            }
        }
        return out;
    }

    /** The report.md section: each matched entry, its count, why and source; "" when none. */
    static String markdown(Map<String, Object> root) {
        Map<Entry, Integer> k = read(root);
        if (k.isEmpty()) {
            return "";
        }
        StringBuilder md = new StringBuilder("\n## Known upgrade changes\n\nThese findings match documented changes of "
                + "an upgrade in this pull request. They are still counted: accept them in `.seismo.yml` if your "
                + "clients are fine with them, or lock the old behavior in.\n\n");
        k.forEach((e, c) -> md.append("- **").append(e.title()).append("** (").append(c)
                .append(c == 1 ? " finding" : " findings").append("). ").append(e.why()).append(" Source: ")
                .append(e.source()).append(" (`").append(e.id()).append("`)\n"));
        return md.toString();
    }

    /** "Known changes: 140 findings match 1 documented upgrade change: <title> (140)", or null. */
    static String line(Map<String, Object> root) {
        Map<Entry, Integer> k = read(root);
        if (k.isEmpty()) {
            return null;
        }
        int n = k.values().stream().mapToInt(Integer::intValue).sum();
        List<String> parts = new ArrayList<>();
        k.forEach((e, c) -> parts.add(e.title() + " (" + c + ")"));
        return "Known changes: " + n + (n == 1 ? " finding matches " : " findings match ") + k.size()
                + (k.size() == 1 ? " documented upgrade change: " : " documented upgrade changes: ")
                + String.join("; ", parts);
    }
}
