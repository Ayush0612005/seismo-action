package dev.seismo.cli;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Applies {@code .seismo.yml} (step 2a). The config is read from the base commit, so a PR cannot silence its own
 * findings. Ignored and accepted findings keep their label, are still listed, carry a {@code policy} object in
 * findings.json, and do not count for {@code --fail-on} (D25: nothing is accepted automatically; a person wrote each
 * rule). Rules that match nothing are reported as unused.
 */
final class Policy {

    /** Where the config came from. */
    enum Status {
        /** {@code .seismo.yml} of the base commit (seismo diff). */
        BASE,
        /** {@code --config <file>} (seismo compare). */
        FLAG,
        /** No config. */
        NONE,
        /** Found on the head only: not applied. */
        HEAD_ONLY;

        String json() {
            return name().toLowerCase(Locale.ROOT).replace('_', '-');
        }
    }

    /** Why a finding does not count: action ignored or accepted. */
    record Decision(String action, SeismoConfig.Rule rule, String reason, LocalDate expires) {
    }

    static final String HEAD_ONLY_MESSAGE = "config found on head only; merge it first to apply";
    static final int EXPIRY_WARNING_DAYS = 14;

    final Status status;
    final SeismoConfig config; // null unless BASE or FLAG
    final String file;
    final String commit; // null when not known (--config)
    final boolean headDiffers;
    final Redactor redactor;

    private final Set<SeismoConfig.Rule> used = new HashSet<>();
    private final Map<SeismoConfig.Accept, Integer> expiredMatches = new LinkedHashMap<>();
    private LocalDate today;

    private Policy(Status status, SeismoConfig config, String file, String commit, boolean headDiffers) {
        this.status = status;
        this.config = config;
        this.file = file;
        this.commit = commit;
        this.headDiffers = headDiffers;
        this.redactor = config == null ? Redactor.DEFAULT : new Redactor(config.redact);
    }

    static Policy none() {
        return new Policy(Status.NONE, null, null, null, false);
    }

    static Policy headOnly() {
        return new Policy(Status.HEAD_ONLY, null, SeismoConfig.FILE, null, false);
    }

    static Policy fromBase(SeismoConfig config, String commit, boolean headDiffers) {
        return new Policy(Status.BASE, config, SeismoConfig.FILE, commit, headDiffers);
    }

    static Policy fromFlag(SeismoConfig config, String file) {
        return new Policy(Status.FLAG, config, file, null, false);
    }

    boolean applied() {
        return config != null;
    }

    // ------------------------------------------------------------------ unordered (used by Compare)

    /** The body paths of {@code endpoint} whose arrays are compared as multisets. */
    Predicate<String> unorderedAt(String endpoint) {
        if (config == null || config.unordered.isEmpty()) {
            return p -> false;
        }
        List<SeismoConfig.Unordered> here = new ArrayList<>();
        for (SeismoConfig.Unordered u : config.unordered) {
            if (u.endpoint() == null || u.endpoint().matches(endpoint)) {
                here.add(u);
            }
        }
        return path -> {
            for (SeismoConfig.Unordered u : here) {
                if (u.path().matchesExactly(path)) {
                    used.add(u);
                    return true;
                }
            }
            return false;
        };
    }

    // ------------------------------------------------------------------ ignore / accept

    /**
     * Marks the findings that rules match. Ids are those findings.json will carry; "today" is the day the candidate
     * ran (its manifest's startedAt), so re-reading saved artifacts gives the same result.
     */
    Compare.Result apply(Compare.Result r, Observations a, Observations a2, Observations b) {
        today = runDate(b);
        if (config == null) {
            return r;
        }
        markRedactRulesUsed(a, a2, b);
        List<String> ids = Evidence.ids(r.findings());
        List<Finding> out = new ArrayList<>();
        for (int i = 0; i < r.findings().size(); i++) {
            out.add(decide(r.findings().get(i), ids.get(i)));
        }
        return new Compare.Result(out, r.noiseSuppressed(), r.noise(), r.repeatAvailable(), r.inconclusive());
    }

    private Finding decide(Finding f, String id) {
        for (SeismoConfig.Ignore g : config.ignore) {
            if (matches(g, f)) {
                used.add(g);
                return f.withPolicy(new Decision("ignored", g, g.reason(), null));
            }
        }
        Finding result = f;
        for (SeismoConfig.Accept c : config.accept) {
            if (c.id() != null ? c.id().equals(id) : c.endpoint().matches(f.endpoint()) && bodyPath(c.path(), f)) {
                if (today.isAfter(c.expires())) {
                    expiredMatches.merge(c, 1, Integer::sum);
                } else if (result == f) {
                    used.add(c);
                    result = f.withPolicy(new Decision("accepted", c, c.reason(), c.expires()));
                }
            }
        }
        return result;
    }

    static boolean matches(SeismoConfig.Ignore g, Finding f) {
        if (g.endpoint() != null && !g.endpoint().matches(f.endpoint())) {
            return false;
        }
        if (g.header() != null) {
            return ("header".equals(f.category()) || "content-type".equals(f.category()))
                    && g.header().equalsIgnoreCase(f.path());
        }
        return g.path() == null || bodyPath(g.path(), f);
    }

    /** A body finding at or below the pattern; a body compared as a whole (no path) only matches {@code $}. */
    static boolean bodyPath(PathPattern p, Finding f) {
        if (!"body".equals(f.category())) {
            return false;
        }
        return f.path() == null ? p.isRoot() : p.matchesAtOrBelow(f.path());
    }

    /** A redact rule is used when it matches a field (or header name, or path) in any captured record. */
    private void markRedactRulesUsed(Observations a, Observations a2, Observations b) {
        for (SeismoConfig.Redact r : config.redact) {
            for (Observations o : new Observations[] {a, a2, b}) {
                if (o != null && !used.contains(r) && o.exchanges().values().stream().anyMatch(x -> redactHits(r, x))) {
                    used.add(r);
                }
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static boolean redactHits(SeismoConfig.Redact r, Observations.Exchange x) {
        if (r.field() != null && x.headers().keySet().stream().anyMatch(r::matchesName)) {
            return true;
        }
        Object json = x.json();
        if (json == Observations.NO_JSON) {
            return false;
        }
        List<Object[]> stack = new ArrayList<>();
        stack.add(new Object[] {"$", json});
        while (!stack.isEmpty()) {
            Object[] e = stack.remove(stack.size() - 1);
            String path = (String) e[0];
            if (r.path() != null && r.path().matchesExactly(path)) {
                return true;
            }
            if (e[1] instanceof Map<?, ?> m) {
                for (Map.Entry<String, Object> c : ((Map<String, Object>) m).entrySet()) {
                    if (r.matchesName(c.getKey())) {
                        return true;
                    }
                    String k = c.getKey();
                    stack.add(new Object[] {path + (k.matches("[A-Za-z_$][A-Za-z0-9_$]*") ? "." + k
                            : "['" + k.replace("'", "\\'") + "']"), c.getValue()});
                }
            } else if (e[1] instanceof List<?> l) {
                for (int i = 0; i < l.size(); i++) {
                    stack.add(new Object[] {path + "[" + i + "]", l.get(i)});
                }
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ what the report says about the rules

    List<SeismoConfig.Rule> unusedRules() {
        List<SeismoConfig.Rule> out = new ArrayList<>();
        if (config != null) {
            for (SeismoConfig.Rule r : config.rules()) {
                if (!used.contains(r) && !(r instanceof SeismoConfig.Accept c && expired(c))) {
                    out.add(r);
                }
            }
        }
        return out;
    }

    /** Acceptances past their date (the findings they match count again), with how many findings they match. */
    Map<SeismoConfig.Accept, Integer> expiredRules() {
        Map<SeismoConfig.Accept, Integer> out = new LinkedHashMap<>();
        if (config != null) {
            for (SeismoConfig.Accept c : config.accept) {
                if (expired(c)) {
                    out.put(c, expiredMatches.getOrDefault(c, 0));
                }
            }
        }
        return out;
    }

    /** Acceptances still valid that expire within {@link #EXPIRY_WARNING_DAYS} days. */
    List<SeismoConfig.Accept> expiringSoon() {
        List<SeismoConfig.Accept> out = new ArrayList<>();
        if (config != null) {
            for (SeismoConfig.Accept c : config.accept) {
                if (!expired(c) && !c.expires().isAfter(today().plusDays(EXPIRY_WARNING_DAYS))) {
                    out.add(c);
                }
            }
        }
        return out;
    }

    private boolean expired(SeismoConfig.Accept c) {
        return today().isAfter(c.expires());
    }

    LocalDate today() {
        return today == null ? LocalDate.now(ZoneOffset.UTC) : today;
    }

    static LocalDate runDate(Observations b) {
        Object started = b == null ? null : b.manifest().get("startedAt");
        if (started instanceof String s) {
            try {
                return Instant.parse(s).atZone(ZoneOffset.UTC).toLocalDate();
            } catch (RuntimeException ignored) {
                // fall through
            }
        }
        return LocalDate.now(ZoneOffset.UTC);
    }

    // ------------------------------------------------------------------ findings.json

    Map<String, Object> sourceJson(SeismoConfig.Rule rule) {
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("file", file);
        s.put("commit", commit);
        s.put("line", new Json.Num(Integer.toString(rule.line())));
        return s;
    }

    Map<String, Object> decisionJson(Decision d) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("action", d.action());
        m.put("rule", d.rule().name());
        m.put("reason", d.reason());
        m.put("expires", d.expires() == null ? null : d.expires().toString());
        m.put("source", sourceJson(d.rule()));
        return m;
    }

    Map<String, Object> configJson(List<Finding> findings) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("status", status.json());
        if (file != null) {
            Map<String, Object> s = new LinkedHashMap<>();
            s.put("file", file);
            s.put("commit", commit);
            m.put("source", s);
        } else {
            m.put("source", null);
        }
        m.put("sha256", config == null ? null : config.sha256());
        m.put("headDiffers", headDiffers);
        m.put("message", status == Status.HEAD_ONLY ? HEAD_ONLY_MESSAGE : null);
        m.put("redact", redactor.toJson());
        m.put("ignored", new Json.Num(Long.toString(findings.stream()
                .filter(f -> f.policy() != null && "ignored".equals(f.policy().action())).count())));
        m.put("accepted", new Json.Num(Long.toString(findings.stream()
                .filter(f -> f.policy() != null && "accepted".equals(f.policy().action())).count())));
        List<Object> unused = new ArrayList<>();
        for (SeismoConfig.Rule r : unusedRules()) {
            unused.add(ruleRef(r, null));
        }
        m.put("unusedRules", unused);
        List<Object> soon = new ArrayList<>();
        for (SeismoConfig.Accept c : expiringSoon()) {
            soon.add(ruleRef(c, c.expires()));
        }
        m.put("expiringSoon", soon);
        List<Object> expired = new ArrayList<>();
        for (Map.Entry<SeismoConfig.Accept, Integer> e : expiredRules().entrySet()) {
            Map<String, Object> ref = ruleRef(e.getKey(), e.getKey().expires());
            ref.put("matched", new Json.Num(Integer.toString(e.getValue())));
            expired.add(ref);
        }
        m.put("expired", expired);
        return m;
    }

    private static Map<String, Object> ruleRef(SeismoConfig.Rule r, LocalDate expires) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("rule", r.name());
        m.put("line", new Json.Num(Integer.toString(r.line())));
        if (expires != null) {
            m.put("expires", expires.toString());
        }
        return m;
    }
}
