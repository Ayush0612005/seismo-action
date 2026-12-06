package dev.seismo.cli;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/** Structural diff of two JSON values, path by path, after {@link Normalizer} masking. */
final class JsonDiff {

    enum Kind {
        /** Field or element only in the candidate. */
        ADDED,
        /** Field or element only in the baseline. */
        REMOVED,
        /** JSON type changed (number → string, object → null, …). */
        TYPE,
        /** Same type, different value. */
        VALUE,
        /** Same value or masked class, different representation (timestamp format, 12.50 → 12.5). */
        FORMAT,
        /** Object present on both sides with no member in common: its whole content was replaced. */
        REPLACED
    }

    /**
     * @param detail for a collapsed container change, which members or how many elements it covers; else null
     */
    record Change(String path, Kind kind, Object before, Object after, String detail) {
        Change(String path, Kind kind, Object before, Object after) {
            this(path, kind, before, after, null);
        }

        String genericPath() {
            return generic(path);
        }
    }

    private static final Pattern INDEX = Pattern.compile("\\[\\d+]");

    private JsonDiff() {
    }

    static String generic(String path) {
        return INDEX.matcher(path).replaceAll("[*]");
    }

    static List<Change> diff(Object a, Object b) {
        return diff(a, b, p -> false);
    }

    /**
     * @param unordered body paths whose arrays are compared as multisets ({@code .seismo.yml} {@code unordered})
     */
    static List<Change> diff(Object a, Object b, Predicate<String> unordered) {
        List<Change> out = new ArrayList<>();
        diff("$", a, b, out, unordered);
        return out;
    }

    @SuppressWarnings("unchecked")
    private static void diff(String path, Object a, Object b, List<Change> out, Predicate<String> unordered) {
        String ta = Json.typeOf(a);
        String tb = Json.typeOf(b);
        if (!ta.equals(tb)) {
            out.add(new Change(path, Kind.TYPE, a, b));
            return;
        }
        switch (ta) {
            case "object" -> {
                Map<String, Object> ma = (Map<String, Object>) a;
                Map<String, Object> mb = (Map<String, Object>) b;
                if (wholeObjectChanged(path, ma, mb, out)) {
                    return;
                }
                for (Map.Entry<String, Object> e : ma.entrySet()) {
                    String p = path + member(e.getKey());
                    if (!mb.containsKey(e.getKey())) {
                        out.add(new Change(p, Kind.REMOVED, e.getValue(), null));
                    } else {
                        diff(p, e.getValue(), mb.get(e.getKey()), out, unordered);
                    }
                }
                for (Map.Entry<String, Object> e : mb.entrySet()) {
                    if (!ma.containsKey(e.getKey())) {
                        out.add(new Change(path + member(e.getKey()), Kind.ADDED, null, e.getValue()));
                    }
                }
            }
            case "array" -> {
                List<Object> la = (List<Object>) a;
                List<Object> lb = (List<Object>) b;
                if (la.isEmpty() != lb.isEmpty() && la.size() + lb.size() >= 2) {
                    // Whole array emptied or filled: one change instead of one per element.
                    out.add(la.isEmpty()
                            ? new Change(path, Kind.ADDED, a, b, "array was empty; " + lb.size() + " elements added")
                            : new Change(path, Kind.REMOVED, a, b, "all " + la.size() + " elements removed; array now empty"));
                    return;
                }
                if (unordered.test(path)) {
                    multiset(path, la, lb, out, unordered);
                    return;
                }
                int n = Math.min(la.size(), lb.size());
                for (int i = 0; i < n; i++) {
                    diff(path + "[" + i + "]", la.get(i), lb.get(i), out, unordered);
                }
                for (int i = n; i < la.size(); i++) {
                    out.add(new Change(path + "[" + i + "]", Kind.REMOVED, la.get(i), null));
                }
                for (int i = n; i < lb.size(); i++) {
                    out.add(new Change(path + "[" + i + "]", Kind.ADDED, null, lb.get(i)));
                }
            }
            case "null" -> {
                // equal
            }
            default -> primitive(path, a, b, out);
        }
    }

    /**
     * An array compared as a multiset: each baseline element is paired with the first unpaired candidate element
     * that has no difference from it (after masking); what stays unpaired is removed (baseline index) or added
     * (candidate index). Order alone is never a change. A changed element shows as one removed and one added.
     */
    private static void multiset(String path, List<Object> la, List<Object> lb, List<Change> out,
            Predicate<String> unordered) {
        boolean[] paired = new boolean[lb.size()];
        List<Integer> removed = new ArrayList<>();
        for (int i = 0; i < la.size(); i++) {
            int match = -1;
            for (int j = 0; j < lb.size() && match < 0; j++) {
                if (!paired[j]) {
                    List<Change> d = new ArrayList<>();
                    diff(path + "[" + i + "]", la.get(i), lb.get(j), d, unordered);
                    if (d.isEmpty()) {
                        match = j;
                    }
                }
            }
            if (match >= 0) {
                paired[match] = true;
            } else {
                removed.add(i);
            }
        }
        for (int i : removed) {
            out.add(new Change(path + "[" + i + "]", Kind.REMOVED, la.get(i), null, "array compared without order"));
        }
        for (int j = 0; j < lb.size(); j++) {
            if (!paired[j]) {
                out.add(new Change(path + "[" + j + "]", Kind.ADDED, null, lb.get(j), "array compared without order"));
            }
        }
    }

    /**
     * Subtree collapsing. When an object exists on both sides but has no member in common (emptied, filled, or
     * entirely replaced), every member would otherwise be its own change. Report it once at the object's path, with
     * all member names in the detail, but only when that replaces two or more changes. Objects with any member in
     * common are diffed member by member as before, so a change to selected fields is never hidden.
     */
    private static boolean wholeObjectChanged(String path, Map<String, Object> ma, Map<String, Object> mb,
            List<Change> out) {
        if (ma.size() + mb.size() < 2) {
            return false;
        }
        for (String k : ma.keySet()) {
            if (mb.containsKey(k)) {
                return false;
            }
        }
        String removed = names(ma);
        String added = names(mb);
        if (mb.isEmpty()) {
            out.add(new Change(path, Kind.REMOVED, ma, mb,
                    "all " + ma.size() + " fields removed; object now empty: " + removed));
        } else if (ma.isEmpty()) {
            out.add(new Change(path, Kind.ADDED, ma, mb, "object was empty; " + mb.size() + " fields added: " + added));
        } else {
            out.add(new Change(path, Kind.REPLACED, ma, mb, "no field in common; removed " + ma.size() + ": " + removed
                    + "; added " + mb.size() + ": " + added));
        }
        return true;
    }

    /** Member names, sorted so the detail does not depend on serializer field order. */
    private static String names(Map<String, Object> m) {
        return String.join(", ", new java.util.TreeSet<>(m.keySet()));
    }

    private static void primitive(String path, Object a, Object b, List<Change> out) {
        String na = Normalizer.token(a);
        String nb = Normalizer.token(b);
        if (na != null || nb != null) {
            if (!Objects.equals(na, nb)) {
                // one side masked and the other not, or two different shapes: a representation change
                out.add(new Change(path, na != null && nb != null ? Kind.FORMAT : Kind.VALUE, a, b));
            }
            return;
        }
        if (a instanceof Json.Num x && b instanceof Json.Num y) {
            if (!x.text().equals(y.text())) {
                out.add(new Change(path, x.value().compareTo(y.value()) == 0 ? Kind.FORMAT : Kind.VALUE, a, b));
            }
            return;
        }
        if (a instanceof String x && b instanceof String y) {
            if (!Normalizer.maskEmbedded(x).equals(Normalizer.maskEmbedded(y))) {
                out.add(new Change(path, Kind.VALUE, a, b));
            }
            return;
        }
        if (!a.equals(b)) {
            out.add(new Change(path, Kind.VALUE, a, b));
        }
    }

    private static String member(String name) {
        return name.matches("[A-Za-z_$][A-Za-z0-9_$]*") ? "." + name : "['" + name.replace("'", "\\'") + "']";
    }
}
