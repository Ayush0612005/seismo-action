package dev.seismo.cli;

import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * One side's {@code observations.jsonl} (+ {@code manifest.json}), indexed for comparison. {@code exchangeRefs}
 * (by key) and {@code outcomeRefs} (by test id) point back to the raw records, and {@code runHash} identifies the
 * exact manifest: the evidence a finding cites (D35).
 */
record Observations(Map<String, Object> manifest, Map<String, Exchange> exchanges, int unkeyedExchanges,
        Map<String, String> outcomes, TreeSet<String> endpoints, Map<String, String> dependencies,
        String bootVersion, boolean parallelConfigured, Map<String, String> failedContainers, String runHash,
        Map<String, Ref> exchangeRefs, Map<String, Ref> outcomeRefs, Map<String, Boolean> dependencyDirect,
        Map<String, String> controllers) {

    /** The simple class name of the controller that handles {@code endpoint} (F3), or null when not recorded. */
    String controller(String endpoint) {
        return controllers.get(endpoint);
    }


    /**
     * Whether the project declares {@code artifact} itself (true), gets it transitively (false), or null when the
     * record does not say (observations written before 6 Dec 2026, F1a).
     */
    Boolean direct(String artifact) {
        return dependencyDirect.get(artifact);
    }

    /**
     * A raw record: its 1-based physical line number in {@code observations.jsonl}, its {@code seq}, and the sha256
     * of the line content (without the terminator). {@code seq} alone is not unique within a side: every test JVM and
     * the dependency records start at 1.
     */
    record Ref(long line, long seq, String record) {
    }

    /** Marks a body that was not captured as text (non-JSON, truncated, or invalid JSON). */
    static final Object NO_JSON = new Object();

    record Exchange(String key, String testId, String endpoint, String dispatch, int status,
            Map<String, List<String>> headers, String contentType, String bodySha, Object json, boolean truncated,
            long bodySize) {
    }

    /** A side whose data could not be read: nothing observed. */
    static Observations empty() {
        return new Observations(Map.of(), Map.of(), 0, Map.of(), new TreeSet<>(), Map.of(), null, false, Map.of(),
                null, Map.of(), Map.of(), Map.of(), Map.of());
    }

    static final String OBSERVATION_V1 = "seismo.observation/v1";
    private static final Pattern OBSERVATION_VERSION = Pattern.compile("seismo\\.observation/v([1-9][0-9]{0,5})");

    /**
     * Checks a {@code schema} (record) or {@code protocol} (manifest) value against the version this seismo reads:
     * a newer version is {@code protocol-newer}; anything else that is not v1 is {@code record-corrupt}.
     */
    private static void checkVersion(Object value, String file, long line) {
        if (OBSERVATION_V1.equals(value)) {
            return;
        }
        Matcher m = value instanceof String s ? OBSERVATION_VERSION.matcher(s) : null;
        if (m != null && m.matches() && Integer.parseInt(m.group(1)) > 1) {
            throw new Inconclusive.DataException(Inconclusive.CODE_PROTOCOL_NEWER, file, line,
                    "written by protocol " + value + ", but this seismo (" + Main.VERSION + ") reads only "
                            + OBSERVATION_V1 + "; upgrade seismo to read it");
        }
        throw new Inconclusive.DataException(Inconclusive.CODE_RECORD_CORRUPT, file, line,
                "unknown protocol version " + (value == null ? "(missing)" : Json.write(value)));
    }

    private static Inconclusive.DataException corrupt(long line, String why) {
        return new Inconclusive.DataException(Inconclusive.CODE_RECORD_CORRUPT, "observations.jsonl", line, why);
    }

    /**
     * Loads one side. Unknown kinds and unknown fields are skipped. Data that cannot be read as protocol v1 throws
     * {@link Inconclusive.DataException} (protocol-newer, record-corrupt, record-truncated) instead of crashing.
     */
    @SuppressWarnings("unchecked")
    static Observations load(Path side) throws IOException {
        Path file = side.resolve("observations.jsonl");
        Path man = side.resolve("manifest.json");
        Map<String, Object> manifest = Map.of();
        if (Files.exists(man)) {
            try {
                manifest = Json.object(Json.parse(Files.readString(man, StandardCharsets.UTF_8)));
            } catch (RuntimeException | CharacterCodingException e) {
                manifest = null;
            }
            if (manifest == null) {
                throw new Inconclusive.DataException(Inconclusive.CODE_RECORD_CORRUPT, "manifest.json", 0,
                        "not a JSON object");
            }
            if (manifest.containsKey("protocol")) {
                checkVersion(manifest.get("protocol"), "manifest.json", 0);
            }
        }
        String runHash = Files.exists(man) ? "sha256:" + Evidence.sha256(Files.readAllBytes(man)) : null;
        Map<String, Ref> exchangeRefs = new LinkedHashMap<>();
        Map<String, Ref> outcomeRefs = new LinkedHashMap<>();
        Map<String, Exchange> exchanges = new LinkedHashMap<>();
        Map<String, String> outcomes = new TreeMap<>();
        Map<String, String> failed = new TreeMap<>();
        Map<String, String> deps = new TreeMap<>();
        Map<String, Boolean> depDirect = new TreeMap<>();
        Map<String, String> controllers = new TreeMap<>();
        TreeSet<String> endpoints = new TreeSet<>();
        int unkeyed = 0;
        String boot = null;
        boolean parallel = false;
        Map<String, String> unmatchedKeys = new java.util.HashMap<>();
        Map<String, Integer> unmatchedCalls = new java.util.HashMap<>();
        if (Files.exists(file)) {
            String text;
            try {
                text = Files.readString(file, StandardCharsets.UTF_8);
            } catch (CharacterCodingException e) {
                throw corrupt(0, "not valid UTF-8");
            }
            // String.lines() splits like Files.readAllLines (\n, \r\n, \r), so line numbers match the evidence
            List<String> all = text.lines().toList();
            boolean endsWithNewline = text.endsWith("\n") || text.endsWith("\r");
            for (int n = 0; n < all.size(); n++) {
                String line = all.get(n);
                if (line.isBlank()) {
                    continue;
                }
                Map<String, Object> o;
                try {
                    o = Json.object(Json.parse(line));
                } catch (RuntimeException e) {
                    if (n == all.size() - 1 && !endsWithNewline) {
                        throw new Inconclusive.DataException(Inconclusive.CODE_RECORD_TRUNCATED, "observations.jsonl",
                                n + 1, "the last record is cut off (no line end, not valid JSON), e.g. a test JVM was "
                                        + "killed while writing");
                    }
                    throw corrupt(n + 1, "not valid JSON: " + e.getMessage());
                }
                if (o == null) {
                    throw corrupt(n + 1, "not a JSON object");
                }
                checkVersion(o.get("schema"), "observations.jsonl", n + 1);
                if (!(o.get("kind") instanceof String kind)) {
                    throw corrupt(n + 1, "no kind");
                }
                if (!(o.get("value") instanceof Map<?, ?>)) {
                    throw corrupt(n + 1, "value is not a JSON object");
                }
                Map<String, Object> v = Json.object(o.get("value"));
                String key = Json.str(o, "key");
                String testId = Json.str(o, "testId");
                Ref ref = new Ref(n + 1, Json.integer(o, "seq", -1), Evidence.lineHash(line));
                try {
                    switch (kind) {
                        case "test.outcome" -> {
                            if (testId == null) {
                                continue; // valid v1, but not tied to a test: nothing to compare
                            }
                            outcomeRefs.put(testId, ref);
                            if (Boolean.TRUE.equals(v.get("container"))) {
                                failed.put(testId, Json.str(v, "status"));
                            } else {
                                outcomes.put(testId, Json.str(v, "status"));
                            }
                            parallel |= Boolean.TRUE.equals(v.get("parallelConfigured"));
                        }
                        case "http.mappings" -> {
                            for (Object e : (List<Object>) v.get("endpoints")) {
                                endpoints.add(e.toString());
                            }
                            if (v.get("bootVersion") != null) {
                                boot = v.get("bootVersion").toString();
                            }
                            // F3: endpoint -> controller, the way capture names endpoints (method + " " + pattern)
                            if (v.get("mappings") instanceof List<?> ms) {
                                for (Object mo : ms) {
                                    if (mo instanceof Map<?, ?> mm && mm.get("handler") instanceof String h
                                            && mm.get("methods") instanceof List<?> methods
                                            && mm.get("patterns") instanceof List<?> patterns) {
                                        String type = h.contains("#") ? h.substring(0, h.indexOf('#')) : h;
                                        String simple = type.substring(type.lastIndexOf('.') + 1);
                                        for (Object m : methods) {
                                            for (Object pt : patterns) {
                                                controllers.putIfAbsent(m + " " + pt, simple);
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        case "dep.resolved" -> {
                            if (key != null) { // valid v1 with a null key, but nothing to name it by
                                deps.put(key, Json.str(v, "version") + " (" + Json.str(v, "scope") + ")");
                                if (v.get("direct") instanceof Boolean d) {
                                    depDirect.put(key, d);
                                }
                            }
                        }
                        case "http.exchange" -> {
                            if (key == null) {
                                unkeyed++;
                                continue;
                            }
                            parallel |= Boolean.TRUE.equals(v.get("parallelConfigured"));
                            Exchange x = exchange(key, testId, v);
                            if (key.contains(" UNMATCHED ")) {
                                key = unmatchedKey(key, unmatchedKeys, unmatchedCalls);
                                x = new Exchange(key, x.testId(), maskUnmatched(x.endpoint()), x.dispatch(),
                                        x.status(), x.headers(), x.contentType(), x.bodySha(), x.json(),
                                        x.truncated(), x.bodySize());
                            }
                            exchanges.put(key, x);
                            exchangeRefs.put(key, ref);
                        }
                        default -> {
                            // unknown kinds are ignored: newer capture, older CLI
                        }
                    }
                } catch (RuntimeException e) {
                    // a known kind whose fields do not have their v1 types (ClassCastException, NPE, ...)
                    throw corrupt(n + 1, kind + " fields do not have their protocol v1 types ("
                            + e.getClass().getSimpleName() + ")");
                }
            }
        }
        return new Observations(manifest, exchanges, unkeyed, outcomes, endpoints, deps, boot, parallel, failed,
                runHash, exchangeRefs, outcomeRefs, depDirect, controllers);
    }

    /** The failed test class (or engine) that contains {@code testId}, or null. */
    String failedContainerOf(String testId) {
        if (testId == null) {
            return null;
        }
        for (String c : failedContainers.keySet()) {
            if (testId.equals(c) || testId.startsWith(c + "/")) {
                return c;
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static Exchange exchange(String key, String testId, Map<String, Object> v) {
        Map<String, List<String>> headers = new TreeMap<>();
        Map<String, Object> h = Json.object(v.get("responseHeaders"));
        if (h != null) {
            h.forEach((name, values) -> {
                List<String> list = new ArrayList<>();
                for (Object x : (List<Object>) values) {
                    list.add(String.valueOf(x));
                }
                headers.merge(name.toLowerCase(Locale.ROOT), list, (a, b) -> {
                    a.addAll(b);
                    return a;
                });
            });
        }
        Map<String, Object> body = Json.object(v.get("responseBody"));
        String text = Json.str(body, "text");
        Object json = NO_JSON;
        if (text != null && Boolean.TRUE.equals(body.get("json"))) {
            Object parsed;
            try {
                parsed = Json.parse(text);
            } catch (RuntimeException e) {
                parsed = NO_JSON;
            }
            json = parsed;
        }
        return new Exchange(key, testId, Json.str(v, "endpoint"), Json.str(v, "dispatch"),
                Json.integer(v, "status", 0), headers, Json.str(body, "contentType"), Json.str(body, "sha256"), json,
                body != null && Boolean.TRUE.equals(body.get("truncated")),
                body == null ? -1 : Json.integer(body, "size", -1));
    }

    /**
     * {@code PATCH UNMATCHED /api/tenants/<uuid>/plan}: generated ids in the raw path of a request that matched no
     * route (for example, rejected by a security filter before routing) are masked as in values (D24), so the same
     * call with a fresh random id on each side keeps one name (E2E 5 Dec 2026, clubhub: it was "call added" plus
     * "call removed").
     */
    static String maskUnmatched(String endpoint) {
        if (endpoint == null) {
            return null;
        }
        int i = endpoint.indexOf(" UNMATCHED ");
        if (i < 0) {
            return endpoint;
        }
        int p = i + " UNMATCHED ".length();
        return endpoint.substring(0, p) + Normalizer.maskEmbedded(endpoint.substring(p));
    }

    /**
     * The exchange key ({@code testId | endpoint | call index}) with the unmatched path masked. The call index is
     * counted again per masked endpoint and test, in record order, so two calls that differ only in their ids stay
     * two exchanges. An error-page key follows its original exchange.
     */
    static String unmatchedKey(String raw, Map<String, String> done, Map<String, Integer> calls) {
        if (raw.endsWith(" | error")) {
            String base = raw.substring(0, raw.length() - " | error".length());
            String b = done.get(base);
            return (b != null ? b : maskUnmatched(base)) + " | error";
        }
        int last = raw.lastIndexOf(" | ");
        int mid = last < 0 ? -1 : raw.lastIndexOf(" | ", last - 1);
        if (mid < 0) {
            return raw;
        }
        String testId = raw.substring(0, mid);
        String endpoint = raw.substring(mid + 3, last);
        String masked = maskUnmatched(endpoint);
        if (masked.equals(endpoint)) {
            done.put(raw, raw);
            return raw;
        }
        int n = calls.merge(testId + " | " + masked, 1, Integer::sum) - 1;
        String key = testId + " | " + masked + " | " + n;
        done.put(raw, key);
        return key;
    }

    /** Registered endpoints that some exchange on this side exercised. */
    TreeSet<String> exercised() {
        TreeSet<String> called = new TreeSet<>();
        for (Exchange e : exchanges.values()) {
            if (e.endpoint() != null && !e.endpoint().contains("UNMATCHED")) {
                called.add(e.endpoint());
            }
        }
        TreeSet<String> out = new TreeSet<>();
        for (String r : endpoints) {
            String[] mp = r.split(" ", 2);
            for (String c : called) {
                String[] cp = c.split(" ", 2);
                if (cp.length == 2 && cp[1].equals(mp[1]) && (mp[0].equals("*") || mp[0].equals(cp[0]))) {
                    out.add(r);
                }
            }
        }
        return out;
    }

    boolean buildFailed() {
        return "failed".equals(manifest.get("build"));
    }
}
