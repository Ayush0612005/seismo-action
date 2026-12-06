package dev.seismo.cli;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Coverage as value (F3, D40): the registered endpoints no test calls, grouped by the controller that handles them, so
 * a "no change" verdict says how much it covers and where the blind spots are.
 */
final class Uncovered {

    /** Group name for endpoints whose mapping record names no handler (artifacts written before F3 have none). */
    static final String UNKNOWN = "(controller not recorded)";

    private Uncovered() {
    }

    /** Uncovered endpoints of the candidate by controller: the largest group first, then by name. */
    static Map<String, List<String>> byController(Observations b) {
        Map<String, List<String>> groups = new TreeMap<>();
        for (String e : Report.uncovered(b)) {
            String c = b.controller(e);
            groups.computeIfAbsent(c == null ? UNKNOWN : c, k -> new ArrayList<>()).add(e);
        }
        List<Map.Entry<String, List<String>>> sorted = new ArrayList<>(groups.entrySet());
        sorted.sort(Comparator.<Map.Entry<String, List<String>>>comparingInt(x -> -x.getValue().size())
                .thenComparing(Map.Entry::getKey));
        Map<String, List<String>> out = new LinkedHashMap<>();
        sorted.forEach(x -> out.put(x.getKey(), x.getValue()));
        return out;
    }

    /** findings.json {@code uncoveredByController}: [{controller, endpoints}]. */
    static List<Object> json(Observations b) {
        List<Object> list = new ArrayList<>();
        for (Map.Entry<String, List<String>> e : byController(b).entrySet()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("controller", e.getKey());
            m.put("endpoints", new ArrayList<Object>(e.getValue()));
            list.add(m);
        }
        return list;
    }

    /** "15 of 93 endpoints are never called by your tests", or null when nothing is registered. */
    static String neverCalled(long registered, long exercised) {
        if (registered <= 0 || exercised < 0 || exercised > registered) {
            return null;
        }
        long n = registered - exercised;
        return n + " of " + registered + (n == 1 ? " endpoints is" : " endpoints are") + " never called by your tests";
    }

    /**
     * The coverage trend against the base (F3): "↑ +3 vs the base" or "↓ −2 vs the base" from the endpoints the tests
     * called on each side; null when equal or not recorded.
     */
    static String trend(Map<String, Object> coverage) {
        if (coverage == null || !(coverage.get("exercisedEndpointsBaseline") instanceof Json.Num a)
                || !(coverage.get("exercisedEndpointsCandidate") instanceof Json.Num b)) {
            return null;
        }
        long d;
        try {
            d = Long.parseLong(b.text()) - Long.parseLong(a.text());
        } catch (NumberFormatException e) {
            return null;
        }
        return d == 0 ? null : d > 0 ? "↑ +" + d + " vs the base" : "↓ −" + (-d) + " vs the base";
    }

    /** The groups as read back from findings.json (empty when absent). */
    static Map<String, List<String>> read(Map<String, Object> root) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        if (root != null && root.get("uncoveredByController") instanceof List<?> l) {
            for (Object o : l) {
                Map<String, Object> m = Json.object(o);
                if (m != null && m.get("controller") instanceof String c && m.get("endpoints") instanceof List<?> es) {
                    List<String> list = new ArrayList<>();
                    es.forEach(x -> list.add(String.valueOf(x)));
                    out.put(c, list);
                }
            }
        }
        return out;
    }

    /** "most in OwnerController (6), VetController (3)" for the largest groups, or null; names passed to {@code name}. */
    static String top(Map<String, List<String>> groups, int n, java.util.function.UnaryOperator<String> name) {
        List<String> parts = new ArrayList<>();
        for (Map.Entry<String, List<String>> e : groups.entrySet()) {
            if (parts.size() == n || e.getKey().equals(UNKNOWN)) {
                continue;
            }
            parts.add(name.apply(e.getKey()) + " (" + e.getValue().size() + ")");
        }
        return parts.isEmpty() ? null : "most in " + String.join(", ", parts);
    }
}
