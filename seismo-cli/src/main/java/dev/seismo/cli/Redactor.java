package dev.seismo.cli;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What never appears in an output (D26): the built-in sensitive field names, plus {@code redact} rules from
 * {@code .seismo.yml} (field name patterns, which also apply to header names, and body paths). Applied to every value
 * written to {@code findings.json}, {@code report.md} and by {@code seismo show}.
 */
final class Redactor {

    /** Field names whose values never appear in a report (D26 defaults). */
    static final Pattern SENSITIVE = Pattern.compile(
            "(?i).*(password|passwd|secret|token|authorization|apikey|api_key|email|ssn|creditcard|card_number).*");
    static final String REDACTED = "<redacted>";

    static final Redactor DEFAULT = new Redactor(List.of());

    private final List<SeismoConfig.Redact> rules;

    Redactor(List<SeismoConfig.Redact> rules) {
        this.rules = List.copyOf(rules);
    }

    List<SeismoConfig.Redact> rules() {
        return rules;
    }

    boolean sensitiveName(String name) {
        if (name == null) {
            return false;
        }
        if (SENSITIVE.matcher(name).matches()) {
            return true;
        }
        for (SeismoConfig.Redact r : rules) {
            if (r.matchesName(name)) {
                return true;
            }
        }
        return false;
    }

    /** A concrete body path at or below a {@code redact: path} rule. Header names are never paths. */
    boolean sensitivePath(String path) {
        if (path == null || !path.startsWith("$")) {
            return false;
        }
        for (SeismoConfig.Redact r : rules) {
            if (r.path() != null && r.path().matchesAtOrBelow(path)) {
                return true;
            }
        }
        return false;
    }

    /** Whether the value found at {@code path} (a body path or a header name) is hidden as a whole. */
    boolean hides(String path) {
        return path != null && (sensitiveName(lastSegment(path)) || sensitivePath(path));
    }

    /** An email address inside a path segment or query value. */
    static final Pattern EMAIL = Pattern.compile("[^\\s/@?&=]+@[^\\s/@?&=]+\\.[^\\s/@?&=]+");
    private static final Pattern UNMATCHED = Pattern.compile(" UNMATCHED (\\S+)");

    /**
     * The raw request path in an unmatched endpoint name ({@code GET UNMATCHED /x}) or an exchange key that contains
     * one, redacted with {@link #redactUri}. Everything else is returned as is (route patterns come from the code).
     */
    String redactUnmatched(String s) {
        if (s == null || !s.contains(" UNMATCHED ")) {
            return s;
        }
        Matcher m = UNMATCHED.matcher(s);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            m.appendReplacement(sb, Matcher.quoteReplacement(" UNMATCHED " + redactUri(m.group(1))));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    /**
     * A request path, with an optional {@code ?query}, as it may appear in an output (step 2b″). The field-name rules
     * extended to URLs: a path segment right after a segment with a sensitive name is hidden ({@code /token/abc}),
     * and a query parameter with a sensitive name keeps its name with the value hidden. Because a path has no field
     * names for most values, a segment or query value that contains a JWT or an email address is hidden whatever
     * comes before it. Names and shapes are checked on the percent-decoded text.
     */
    String redactUri(String uri) {
        if (uri == null) {
            return null;
        }
        int q = uri.indexOf('?');
        return q < 0 ? redactPath(uri) : redactPath(uri.substring(0, q)) + "?" + redactQuery(uri.substring(q + 1));
    }

    String redactPath(String path) {
        if (path == null) {
            return null;
        }
        String[] segs = path.split("/", -1);
        StringBuilder sb = new StringBuilder();
        boolean afterSensitive = false;
        for (int i = 0; i < segs.length; i++) {
            if (i > 0) {
                sb.append('/');
            }
            String raw = segs[i];
            String decoded = decode(raw);
            boolean hide = !raw.isEmpty() && (afterSensitive || shaped(decoded));
            sb.append(hide ? REDACTED : raw);
            afterSensitive = !raw.isEmpty() && !hide && sensitiveName(decoded);
        }
        return sb.toString();
    }

    String redactQuery(String query) {
        if (query == null) {
            return null;
        }
        String[] params = query.split("&", -1);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < params.length; i++) {
            if (i > 0) {
                sb.append('&');
            }
            String p = params[i];
            int eq = p.indexOf('=');
            String name = eq < 0 ? p : p.substring(0, eq);
            String value = eq < 0 ? null : p.substring(eq + 1);
            if (value == null) {
                sb.append(shaped(decode(name)) ? REDACTED : name);
            } else {
                boolean hide = sensitiveName(decode(name)) || shaped(decode(value));
                sb.append(shaped(decode(name)) ? REDACTED : name).append('=').append(hide ? REDACTED : value);
            }
        }
        return sb.toString();
    }

    private static boolean shaped(String s) {
        return Normalizer.EMBEDDED_JWT.matcher(s).find() || EMAIL.matcher(s).find();
    }

    private static String decode(String s) {
        try {
            return java.net.URLDecoder.decode(s, java.nio.charset.StandardCharsets.UTF_8);
        } catch (IllegalArgumentException malformed) {
            return s;
        }
    }

    /**
     * A copy of {@code v} with sensitive members replaced. {@code path} is where {@code v} sits in the body
     * ({@code $...}), or null when unknown (then only names count).
     */
    @SuppressWarnings("unchecked")
    Object redact(Object v, String path) {
        if (v instanceof Map<?, ?> m) {
            Map<String, Object> out = new LinkedHashMap<>();
            ((Map<String, Object>) m).forEach((k, x) -> {
                String child = path == null ? null : path + member(k);
                out.put(k, x != null && (sensitiveName(k) || sensitivePath(child)) ? REDACTED : redact(x, child));
            });
            return out;
        }
        if (v instanceof List<?> l) {
            List<Object> out = new ArrayList<>();
            for (int i = 0; i < l.size(); i++) {
                String child = path == null ? null : path + "[" + i + "]";
                Object x = l.get(i);
                out.add(x != null && sensitivePath(child) ? REDACTED : redact(x, child));
            }
            return out;
        }
        return v;
    }

    static String lastSegment(String path) {
        String p = path.replaceAll("\\[\\d+]$", "");
        int dot = Math.max(p.lastIndexOf('.'), p.lastIndexOf('['));
        String s = dot < 0 ? p : p.substring(dot + 1);
        return s.startsWith("'") && s.endsWith("']") ? s.substring(1, s.length() - 2) : s;
    }

    private static String member(String name) {
        return name.matches("[A-Za-z_$][A-Za-z0-9_$]*") ? "." + name : "['" + name.replace("'", "\\'") + "']";
    }

    /** The rules as recorded in findings.json, so {@code seismo show} redacts the same way later. */
    List<Object> toJson() {
        List<Object> out = new ArrayList<>();
        for (SeismoConfig.Redact r : rules) {
            Map<String, Object> m = new LinkedHashMap<>();
            if (r.field() != null) {
                m.put("field", r.field());
            } else {
                m.put("path", r.path().text());
            }
            out.add(m);
        }
        return out;
    }

    /**
     * Rebuilds the rules recorded in findings.json. Fails closed: rules that cannot be read are an error, never
     * silently dropped.
     *
     * @throws IllegalArgumentException if the recorded rules cannot be read
     */
    static Redactor fromJson(Object recorded) {
        if (recorded == null) {
            return DEFAULT;
        }
        if (!(recorded instanceof List<?> l)) {
            throw new IllegalArgumentException("config.redact is not a list");
        }
        if (l.isEmpty()) {
            return DEFAULT;
        }
        StringBuilder yaml = new StringBuilder("version: 1\nredact:\n");
        for (Object o : l) {
            Map<String, Object> m = Json.object(o);
            String key = m == null ? null : m.get("field") instanceof String ? "field"
                    : m.get("path") instanceof String ? "path" : null;
            if (key == null) {
                throw new IllegalArgumentException("config.redact entry " + Json.write(o) + " has no field or path");
            }
            StringBuilder q = new StringBuilder();
            Json.string(q, (String) m.get(key)); // a JSON string is a valid YAML double-quoted scalar
            yaml.append("  - ").append(key).append(": ").append(q).append('\n');
        }
        try {
            return new Redactor(SeismoConfig.load(yaml.toString(), "findings.json config.redact",
                    java.time.LocalDate.now()).redact);
        } catch (SeismoConfig.ConfigException e) {
            throw new IllegalArgumentException(e.getMessage());
        }
    }
}
