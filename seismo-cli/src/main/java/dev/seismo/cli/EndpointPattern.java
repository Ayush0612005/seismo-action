package dev.seismo.cli;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Endpoint patterns in {@code .seismo.yml}: {@code "<METHOD> <path>"}, where METHOD is an HTTP method or {@code *},
 * and the path may use {@code *} (any characters within one path segment) and {@code **} (any characters, across
 * segments). Paths are matched as Seismo writes endpoints: the mapping pattern when Spring matched one
 * ({@code GET /api/users/{id}}), else the request path. The {@code UNMATCHED} marker Seismo adds to unmatched
 * requests is ignored, so {@code GET /api/authenticate} also matches {@code GET UNMATCHED /api/authenticate}.
 */
final class EndpointPattern {

    private static final Pattern METHOD = Pattern.compile("\\*|[A-Za-z]+");

    private final String text;
    private final String method; // upper case, or null for any
    private final Pattern path;

    private EndpointPattern(String text, String method, Pattern path) {
        this.text = text;
        this.method = method;
        this.path = path;
    }

    /** @throws IllegalArgumentException with a message naming the problem */
    static EndpointPattern parse(String text) {
        String t = text.strip();
        int sp = t.indexOf(' ');
        if (sp < 0) {
            throw new IllegalArgumentException("an endpoint is \"<METHOD> <path>\", e.g. \"GET /api/users/*\"");
        }
        String m = t.substring(0, sp);
        String p = t.substring(sp + 1).strip();
        if (!METHOD.matcher(m).matches()) {
            throw new IllegalArgumentException("'" + m + "' is not an HTTP method or *");
        }
        if (!p.startsWith("/") || p.contains(" ")) {
            throw new IllegalArgumentException("the path must start with / and contain no spaces");
        }
        StringBuilder rx = new StringBuilder();
        for (int i = 0; i < p.length(); i++) {
            char c = p.charAt(i);
            if (c == '*' && i + 1 < p.length() && p.charAt(i + 1) == '*') {
                rx.append(".*");
                i++;
            } else if (c == '*') {
                rx.append("[^/]*");
            } else {
                rx.append(Pattern.quote(String.valueOf(c)));
            }
        }
        return new EndpointPattern(text, m.equals("*") ? null : m.toUpperCase(Locale.ROOT), Pattern.compile(rx.toString()));
    }

    boolean matches(String endpoint) {
        if (endpoint == null) {
            return false;
        }
        String e = endpoint.replaceFirst("^(\\S+) UNMATCHED ", "$1 ");
        int sp = e.indexOf(' ');
        if (sp < 0) {
            return false;
        }
        return (method == null || method.equalsIgnoreCase(e.substring(0, sp))) && path.matcher(e.substring(sp + 1)).matches();
    }

    @Override
    public String toString() {
        return text;
    }
}
