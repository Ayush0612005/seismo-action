package dev.seismo.cli;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.snakeyaml.engine.v2.api.LoadSettings;
import org.snakeyaml.engine.v2.api.lowlevel.Compose;
import org.snakeyaml.engine.v2.exceptions.Mark;
import org.snakeyaml.engine.v2.exceptions.MarkedYamlEngineException;
import org.snakeyaml.engine.v2.exceptions.YamlEngineException;
import org.snakeyaml.engine.v2.nodes.MappingNode;
import org.snakeyaml.engine.v2.nodes.Node;
import org.snakeyaml.engine.v2.nodes.NodeTuple;
import org.snakeyaml.engine.v2.nodes.ScalarNode;
import org.snakeyaml.engine.v2.nodes.SequenceNode;

/**
 * {@code .seismo.yml} version 1 (step 2a; docs/architecture.md "Policy: .seismo.yml"). Parsed with snakeyaml-engine's
 * composer only: YAML nodes with positions, never Java objects, so loading cannot run code. Anchors, aliases,
 * duplicate keys, unknown keys and more than one document are errors. Every error names file:line:column.
 */
final class SeismoConfig {

    static final String FILE = ".seismo.yml";
    static final int MAX_BYTES = 64 * 1024;
    /** An acceptance may not expire later than this many days after the base commit date. */
    static final int MAX_ACCEPT_DAYS = 180;

    private static final Pattern FINDING_ID = Pattern.compile("f-[0-9a-f]{16}(-[1-9][0-9]{0,5})?");
    private static final Pattern HEADER_NAME = Pattern.compile("[A-Za-z0-9!#$%&'*+.^_`|~-]+");
    private static final Pattern FIELD_GLOB = Pattern.compile("[A-Za-z0-9_$.*-]+");
    private static final Pattern DATE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");

    /** A rule of the config: its list, its index in that list and the line it starts on. */
    interface Rule {
        String list();

        int index();

        int line();

        default String name() {
            return list() + "[" + index() + "]";
        }
    }

    /** Findings that match are reported as "ignored by config": listed, never counted for --fail-on. */
    record Ignore(int index, int line, EndpointPattern endpoint, String header, PathPattern path, String reason)
            implements Rule {
        public String list() {
            return "ignore";
        }
    }

    /** A finding accepted until {@code expires} (inclusive) with a reason; by id, or by endpoint and body path. */
    record Accept(int index, int line, String id, EndpointPattern endpoint, PathPattern path, String reason,
            LocalDate expires) implements Rule {
        public String list() {
            return "accept";
        }
    }

    /** Values never shown: a field name pattern (bodies and header names), or a body path. */
    record Redact(int index, int line, String field, Pattern fieldPattern, PathPattern path) implements Rule {
        public String list() {
            return "redact";
        }

        boolean matchesName(String name) {
            return fieldPattern != null && name != null && fieldPattern.matcher(name).matches();
        }
    }

    /** Arrays at this body path (optionally on matching endpoints only) are compared as multisets. */
    record Unordered(int index, int line, EndpointPattern endpoint, PathPattern path) implements Rule {
        public String list() {
            return "unordered";
        }
    }

    /** An invalid config: the message is {@code file:line:column: problem}. Exit code 3. */
    static final class ConfigException extends RuntimeException {
        ConfigException(String file, int line, int column, String problem) {
            super(file + ":" + line + ":" + column + ": " + problem);
        }

        private ConfigException(String message) {
            super(message);
        }

        /** The same error with where the file came from appended, e.g. the base commit. */
        ConfigException from(String where) {
            return new ConfigException(getMessage() + " (" + where + ")");
        }
    }

    final String text;
    final List<Ignore> ignore;
    final List<Accept> accept;
    final List<Redact> redact;
    final List<Unordered> unordered;

    private SeismoConfig(String text, List<Ignore> ignore, List<Accept> accept, List<Redact> redact,
            List<Unordered> unordered) {
        this.text = text;
        this.ignore = ignore;
        this.accept = accept;
        this.redact = redact;
        this.unordered = unordered;
    }

    List<Rule> rules() {
        List<Rule> all = new ArrayList<>();
        all.addAll(ignore);
        all.addAll(accept);
        all.addAll(redact);
        all.addAll(unordered);
        return all;
    }

    String sha256() {
        return "sha256:" + Evidence.sha256(text.getBytes(StandardCharsets.UTF_8));
    }

    // ------------------------------------------------------------------ loading

    /**
     * @param file     the name used in error messages
     * @param baseDate the base commit's date: acceptances may not expire more than {@link #MAX_ACCEPT_DAYS} later
     */
    static SeismoConfig load(String text, String file, LocalDate baseDate) {
        return new Loader(file, baseDate).load(text);
    }

    private static final class Loader {
        final String file;
        final LocalDate baseDate;

        Loader(String file, LocalDate baseDate) {
            this.file = file;
            this.baseDate = baseDate;
        }

        SeismoConfig load(String text) {
            if (text.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
                throw new ConfigException(file, 1, 1, "larger than " + MAX_BYTES / 1024 + " KiB");
            }
            LoadSettings settings = LoadSettings.builder().setLabel(file).setAllowDuplicateKeys(false)
                    .setAllowRecursiveKeys(false).setMaxAliasesForCollections(50).setCodePointLimit(MAX_BYTES)
                    .setUseMarks(true).build();
            Optional<Node> doc;
            try {
                doc = new Compose(settings).composeString(text);
            } catch (MarkedYamlEngineException e) {
                Mark m = e.getProblemMark().or(e::getContextMark).orElse(null);
                throw new ConfigException(file, m == null ? 1 : m.getLine() + 1, m == null ? 1 : m.getColumn() + 1,
                        "not valid YAML: " + (e.getProblem() == null ? e.getMessage() : e.getProblem()));
            } catch (YamlEngineException e) {
                throw new ConfigException(file, 1, 1, "not valid YAML: " + e.getMessage());
            }
            if (doc.isEmpty()) {
                throw new ConfigException(file, 1, 1, "empty; a config needs at least \"version: 1\"");
            }
            Map<String, Node> top = mapping(doc.get(), "the config", Set.of("version", "ignore", "accept", "redact",
                    "unordered"));
            Node version = top.get("version");
            if (version == null) {
                throw error(doc.get(), "missing \"version: 1\"");
            }
            String v = scalar(version, "version");
            if (!v.equals("1")) {
                throw error(version, "version " + v + " is not supported; this seismo reads version 1"
                        + (v.matches("[2-9]|[1-9][0-9]+") ? " (upgrade seismo)" : ""));
            }
            List<Ignore> ignore = new ArrayList<>();
            List<Accept> accept = new ArrayList<>();
            List<Redact> redact = new ArrayList<>();
            List<Unordered> unordered = new ArrayList<>();
            List<Node> items = sequence(top.get("ignore"), "ignore");
            for (int i = 0; i < items.size(); i++) {
                ignore.add(ignore(i, items.get(i)));
            }
            items = sequence(top.get("accept"), "accept");
            for (int i = 0; i < items.size(); i++) {
                accept.add(accept(i, items.get(i)));
            }
            items = sequence(top.get("redact"), "redact");
            for (int i = 0; i < items.size(); i++) {
                redact.add(redact(i, items.get(i)));
            }
            items = sequence(top.get("unordered"), "unordered");
            for (int i = 0; i < items.size(); i++) {
                unordered.add(unordered(i, items.get(i)));
            }
            return new SeismoConfig(text, List.copyOf(ignore), List.copyOf(accept), List.copyOf(redact),
                    List.copyOf(unordered));
        }

        Ignore ignore(int i, Node n) {
            Map<String, Node> m = mapping(n, "ignore[" + i + "]", Set.of("endpoint", "header", "path", "reason"));
            if (m.get("header") != null && m.get("path") != null) {
                throw error(m.get("path"), "ignore[" + i + "]: use either header or path, not both");
            }
            if (m.get("endpoint") == null && m.get("header") == null && m.get("path") == null) {
                throw error(n, "ignore[" + i + "] needs at least one of endpoint, header, path");
            }
            return new Ignore(i, line(n), endpoint(m.get("endpoint")), header(m.get("header")), path(m.get("path")),
                    optionalText(m.get("reason"), "reason"));
        }

        Accept accept(int i, Node n) {
            String what = "accept[" + i + "]";
            Map<String, Node> m = mapping(n, what, Set.of("id", "endpoint", "path", "reason", "expires"));
            Node id = m.get("id");
            if (id != null && (m.get("endpoint") != null || m.get("path") != null)) {
                throw error(n, what + ": use either id, or endpoint and path, not both");
            }
            if (id == null && (m.get("endpoint") == null || m.get("path") == null)) {
                throw error(n, what + " needs an id, or an endpoint and a path");
            }
            String idText = null;
            if (id != null) {
                idText = scalar(id, "id");
                if (!FINDING_ID.matcher(idText).matches()) {
                    throw error(id, "'" + idText + "' is not a finding id (f- and 16 hex digits, e.g. f-303fb8f7134eb831)");
                }
            }
            if (m.get("reason") == null) {
                throw error(n, what + " needs a reason");
            }
            String reason = optionalText(m.get("reason"), "reason");
            Node exp = m.get("expires");
            if (exp == null) {
                throw error(n, what + " needs an expiry date (expires: YYYY-MM-DD)");
            }
            String e = scalar(exp, "expires");
            LocalDate expires;
            try {
                if (!DATE.matcher(e).matches()) {
                    throw new DateTimeParseException("", e, 0);
                }
                expires = LocalDate.parse(e);
            } catch (DateTimeParseException x) {
                throw error(exp, "'" + e + "' is not a date (YYYY-MM-DD)");
            }
            LocalDate latest = baseDate.plusDays(MAX_ACCEPT_DAYS);
            if (expires.isAfter(latest)) {
                throw error(exp, "expires " + expires + " is more than " + MAX_ACCEPT_DAYS
                        + " days after the base commit date (" + baseDate + "); the latest allowed is " + latest);
            }
            return new Accept(i, line(n), idText, endpoint(m.get("endpoint")), path(m.get("path")), reason, expires);
        }

        Redact redact(int i, Node n) {
            Map<String, Node> m = mapping(n, "redact[" + i + "]", Set.of("field", "path"));
            if ((m.get("field") == null) == (m.get("path") == null)) {
                throw error(n, "redact[" + i + "] needs exactly one of field, path");
            }
            String field = null;
            Pattern fp = null;
            if (m.get("field") != null) {
                field = scalar(m.get("field"), "field");
                if (!FIELD_GLOB.matcher(field).matches()) {
                    throw error(m.get("field"), "a field pattern is a name with optional * wildcards, e.g. \"*ssn*\"");
                }
                StringBuilder rx = new StringBuilder("(?i)");
                for (String part : field.split("\\*", -1)) {
                    rx.append(Pattern.quote(part)).append(".*");
                }
                fp = Pattern.compile(rx.substring(0, rx.length() - 2));
            }
            return new Redact(i, line(n), field, fp, path(m.get("path")));
        }

        Unordered unordered(int i, Node n) {
            Map<String, Node> m = mapping(n, "unordered[" + i + "]", Set.of("endpoint", "path"));
            if (m.get("path") == null) {
                throw error(n, "unordered[" + i + "] needs a path (the array, e.g. $.items or $)");
            }
            return new Unordered(i, line(n), endpoint(m.get("endpoint")), path(m.get("path")));
        }

        // -------------------------------------------------------------- node helpers

        Map<String, Node> mapping(Node n, String what, Set<String> allowed) {
            check(n);
            if (!(n instanceof MappingNode mn)) {
                throw error(n, what + " must be a mapping (key: value)");
            }
            Map<String, Node> out = new HashMap<>();
            for (NodeTuple t : mn.getValue()) {
                check(t.getKeyNode());
                check(t.getValueNode());
                if (!(t.getKeyNode() instanceof ScalarNode k)) {
                    throw error(t.getKeyNode(), "keys must be plain names");
                }
                String key = k.getValue();
                if (!allowed.contains(key)) {
                    throw error(k, "unknown key '" + key + "' in " + what + " (allowed: "
                            + String.join(", ", new LinkedHashSet<>(sorted(allowed))) + ")");
                }
                if (out.put(key, t.getValueNode()) != null) {
                    throw error(k, "duplicate key '" + key + "'");
                }
            }
            return out;
        }

        List<Node> sequence(Node n, String what) {
            if (n == null) {
                return List.of();
            }
            check(n);
            if (n instanceof ScalarNode s && s.getValue().isEmpty()) {
                return List.of(); // "ignore:" with nothing after it
            }
            if (!(n instanceof SequenceNode sn)) {
                throw error(n, what + " must be a list (- ...)");
            }
            return sn.getValue();
        }

        String scalar(Node n, String what) {
            check(n);
            if (!(n instanceof ScalarNode s)) {
                throw error(n, what + " must be a single value");
            }
            return s.getValue().strip();
        }

        String optionalText(Node n, String what) {
            if (n == null) {
                return null;
            }
            String s = scalar(n, what);
            if (s.isEmpty()) {
                throw error(n, what + " must not be empty");
            }
            return s;
        }

        EndpointPattern endpoint(Node n) {
            if (n == null) {
                return null;
            }
            try {
                return EndpointPattern.parse(scalar(n, "endpoint"));
            } catch (IllegalArgumentException e) {
                throw error(n, "endpoint: " + e.getMessage());
            }
        }

        PathPattern path(Node n) {
            if (n == null) {
                return null;
            }
            try {
                return PathPattern.parse(scalar(n, "path"));
            } catch (IllegalArgumentException e) {
                throw error(n, "path: " + e.getMessage());
            }
        }

        String header(Node n) {
            if (n == null) {
                return null;
            }
            String h = scalar(n, "header");
            if (!HEADER_NAME.matcher(h).matches()) {
                throw error(n, "'" + h + "' is not a header name");
            }
            return h.toLowerCase(Locale.ROOT);
        }

        /** Anchors (and so aliases, which repeat an anchored node) and explicit custom tags are not allowed. */
        void check(Node n) {
            if (n.getAnchor().isPresent()) {
                throw error(n, "anchors and aliases are not allowed");
            }
        }

        ConfigException error(Node n, String problem) {
            Mark m = n.getStartMark().orElse(null);
            return new ConfigException(file, m == null ? 1 : m.getLine() + 1, m == null ? 1 : m.getColumn() + 1,
                    problem);
        }

        static int line(Node n) {
            return n.getStartMark().map(m -> m.getLine() + 1).orElse(0);
        }

        static List<String> sorted(Set<String> s) {
            List<String> l = new ArrayList<>(s);
            l.sort(null);
            return l;
        }
    }
}
