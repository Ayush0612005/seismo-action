package dev.seismo.cli;

import dev.seismo.cli.Finding.Label;
import dev.seismo.cli.Observations.Exchange;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

/**
 * Baseline (A), optional baseline repeat (A′) and candidate (B) → findings. A vs A′ first learns what is
 * nondeterministic (noise); A vs B differences at those places are noise or inconclusive, never regressions.
 */
final class Compare {

    /** Headers that differ between runs by nature, or follow the body (D24 defaults). */
    static final Set<String> IGNORED_HEADERS = Set.of("date", "set-cookie", "x-request-id", "x-trace-id",
            "x-correlation-id", "traceparent", "tracestate", "content-length", "connection", "keep-alive",
            "transfer-encoding", "expires", "last-modified", "etag", "content-type");

    record NoiseStats(int compared, int differing) {
        double ratio() {
            return compared == 0 ? 0 : (double) differing / compared;
        }
    }

    /** @param inconclusive why the comparison is inconclusive, or null */
    record Result(List<Finding> findings, int noiseSuppressed, NoiseStats noise, boolean repeatAvailable,
            Inconclusive inconclusive) {

        /** The human-readable reason, or null. */
        String inconclusiveReason() {
            return inconclusive == null ? null : inconclusive.message();
        }

        /** Nothing compared: one side's data could not be read. */
        static Result unreadable(Inconclusive why, boolean repeatAvailable) {
            return new Result(List.of(), 0, new NoiseStats(0, 0), repeatAvailable, why);
        }
    }

    /** What A vs A′ showed to be nondeterministic. */
    static final class Noise {
        final Set<String> keys = new HashSet<>();
        final Set<String> status = new HashSet<>();
        final Set<String> places = new HashSet<>(); // endpoint|place
        /** Places where A and A′ differed in more than the value: a field or header present in one run only. */
        final Set<String> structural = new HashSet<>(); // endpoint|place
        final Set<String> flakyTests = new HashSet<>();

        boolean at(String endpoint, String place) {
            return places.contains(endpoint + "|" + place);
        }

        /** Noisy at this place, but only in its value: the field or header was there in both A and A′. */
        boolean valueOnlyAt(String endpoint, String place) {
            return at(endpoint, place) && !structural.contains(endpoint + "|" + place);
        }
    }

    private Compare() {
    }

    static Result compare(Observations a, Observations a2, Observations b) {
        return compare(a, a2, b, Policy.none());
    }

    /** @param policy {@code .seismo.yml}: its {@code unordered} rules change how arrays are compared */
    static Result compare(Observations a, Observations a2, Observations b, Policy policy) {
        Inconclusive inconclusive = null;
        if (a.buildFailed()) {
            inconclusive = new Inconclusive(Inconclusive.CODE_BUILD_FAILED, "A", "manifest.json", 0,
                    "the baseline build failed");
        } else if (b.buildFailed()) {
            inconclusive = new Inconclusive(Inconclusive.CODE_BUILD_FAILED, "B", "manifest.json", 0,
                    "the candidate build failed (compilation or setup, not test failures)");
        } else if (a2 != null && a2.buildFailed()) {
            inconclusive = new Inconclusive(Inconclusive.CODE_BUILD_FAILED, "A2", "manifest.json", 0,
                    "the baseline repeat (A′) build failed");
        } else if (a.parallelConfigured() || b.parallelConfigured()) {
            inconclusive = new Inconclusive(Inconclusive.CODE_PARALLEL_TESTS, a.parallelConfigured() ? "A" : "B",
                    null, 0, "parallel test execution is configured, so exchanges cannot be tied to tests");
        }

        Noise noise = new Noise();
        NoiseStats stats = new NoiseStats(0, 0);
        if (a2 != null) {
            stats = learnNoise(a, a2, noise, policy);
        }

        List<Finding> raw = new ArrayList<>();
        compareTests(a, a2, b, noise, raw);
        compareExchanges(a, b, raw, policy);

        List<Finding> findings = new ArrayList<>();
        int suppressed = 0;
        for (Finding f : raw) {
            Finding g = classify(f, noise, a, a2, b);
            if (g.label() == Label.NOISE) {
                suppressed++;
            } else {
                findings.add(g);
            }
        }
        findings.sort((x, y) -> x.label() != y.label() ? x.label().compareTo(y.label())
                : x.groupKey().compareTo(y.groupKey()));
        return new Result(findings, suppressed, stats, a2 != null, inconclusive);
    }

    // ------------------------------------------------------------------ noise (A vs A′)

    static NoiseStats learnNoise(Observations a, Observations a2, Noise noise) {
        return learnNoise(a, a2, noise, Policy.none());
    }

    static NoiseStats learnNoise(Observations a, Observations a2, Noise noise, Policy policy) {
        for (Map.Entry<String, String> e : a.outcomes().entrySet()) {
            String other = a2.outcomes().get(e.getKey());
            if (other != null && !other.equals(e.getValue())) {
                noise.flakyTests.add(e.getKey());
            }
        }
        Set<String> keys = new LinkedHashSet<>(a.exchanges().keySet());
        keys.addAll(a2.exchanges().keySet());
        int compared = 0;
        int differing = 0;
        for (String k : keys) {
            Exchange x = a.exchanges().get(k);
            Exchange y = a2.exchanges().get(k);
            if (x == null || y == null) {
                noise.keys.add(k);
                continue;
            }
            compared++;
            List<Finding> d = new ArrayList<>();
            diffExchange(x, y, d, policy);
            if (!d.isEmpty()) {
                differing++;
            }
            for (Finding f : d) {
                String place = switch (f.category()) {
                    case "header", "content-type" -> x.endpoint() + "|header:" + f.path();
                    case "body" -> x.endpoint() + "|" + (f.path() == null ? "$body" : JsonDiff.generic(f.path()));
                    default -> null;
                };
                if ("status".equals(f.category())) {
                    noise.status.add(x.endpoint());
                }
                if (place != null) {
                    noise.places.add(place);
                    if (!VALUE_KINDS.contains(f.kind())) {
                        noise.structural.add(place);
                    }
                }
            }
        }
        return new NoiseStats(compared, differing);
    }

    // ------------------------------------------------------------------ A vs B

    private static void compareTests(Observations a, Observations a2, Observations b, Noise noise,
            List<Finding> out) {
        for (Map.Entry<String, String> e : a.outcomes().entrySet()) {
            String id = e.getKey();
            String before = e.getValue();
            String after = b.outcomes().get(id);
            if (after == null) {
                out.add(new Finding(Label.CHANGED, "test", null, id, id, null, "removed", before, null,
                        "test no longer runs on the candidate; its behavior is not compared"));
            } else if (!after.equals(before)) {
                boolean passedBefore = "SUCCESSFUL".equals(before)
                        && (a2 == null || !"FAILED".equals(a2.outcomes().get(id)));
                Label l = passedBefore && ("FAILED".equals(after) || "ABORTED".equals(after)) ? Label.REGRESSION
                        : Label.CHANGED;
                out.add(new Finding(l, "test", null, id, id, null, "changed", before, after, null));
            }
        }
        // Test classes that failed as a whole (no test method ran), e.g. the Spring context did not start.
        for (Map.Entry<String, String> e : b.failedContainers().entrySet()) {
            String id = e.getKey();
            boolean failedBefore = a.failedContainers().containsKey(id)
                    || (a2 != null && a2.failedContainers().containsKey(id));
            if (!failedBefore) {
                out.add(new Finding(Label.REGRESSION, "test-class", null, id, id, null, "failed", null,
                        e.getValue(), "test class failed as a whole on the candidate; none of its tests ran"));
            }
        }
        for (Map.Entry<String, String> e : a.failedContainers().entrySet()) {
            if (!b.failedContainers().containsKey(e.getKey())) {
                out.add(new Finding(Label.CHANGED, "test-class", null, e.getKey(), e.getKey(), null, "recovered",
                        e.getValue(), null, "test class failed as a whole on the baseline and runs on the candidate"));
            }
        }
    }

    private static void compareExchanges(Observations a, Observations b, List<Finding> out, Policy policy) {
        for (Exchange x : a.exchanges().values()) {
            Exchange y = b.exchanges().get(x.key());
            if (y == null) {
                out.add(new Finding(Label.CHANGED, "call", x.endpoint(), x.testId(), x.key(), null, "removed",
                        x.status(), null, "call not made on the candidate"));
            } else {
                diffExchange(x, y, out, policy);
            }
        }
        for (Exchange y : b.exchanges().values()) {
            if (!a.exchanges().containsKey(y.key())) {
                out.add(new Finding(Label.CHANGED, "call", y.endpoint(), y.testId(), y.key(), null, "added", null,
                        y.status(), "new call on the candidate"));
            }
        }
    }

    /** Raw differences of one exchange; labels are provisional until {@link #classify}. */
    static void diffExchange(Exchange x, Exchange y, List<Finding> out) {
        diffExchange(x, y, out, Policy.none());
    }

    static void diffExchange(Exchange x, Exchange y, List<Finding> out, Policy policy) {
        if (x.status() != y.status()) {
            Label l = x.status() < 400 && y.status() >= 400 ? Label.REGRESSION : Label.BREAKING;
            out.add(new Finding(l, "status", x.endpoint(), x.testId(), x.key(), null, "changed", x.status(),
                    y.status(), null));
        }
        String ctA = mediaType(x.contentType());
        String ctB = mediaType(y.contentType());
        if (!Objects.equals(ctA, ctB)) {
            out.add(new Finding(Label.BREAKING, "content-type", x.endpoint(), x.testId(), x.key(), "content-type",
                    "changed", x.contentType(), y.contentType(), null));
        } else if (!Objects.equals(norm(x.contentType()), norm(y.contentType()))) {
            out.add(new Finding(Label.CHANGED, "content-type", x.endpoint(), x.testId(), x.key(), "content-type",
                    "format", x.contentType(), y.contentType(), "media type parameters changed"));
        }
        TreeMap<String, Boolean> names = new TreeMap<>();
        x.headers().keySet().forEach(n -> names.put(n, true));
        y.headers().keySet().forEach(n -> names.put(n, true));
        for (String n : names.keySet()) {
            if (IGNORED_HEADERS.contains(n)) {
                continue;
            }
            List<String> hx = x.headers().get(n);
            List<String> hy = y.headers().get(n);
            if (!Objects.equals(headerShape(n, hx), headerShape(n, hy))) {
                String kind = hx == null ? "added" : hy == null ? "removed" : "value";
                out.add(new Finding(Label.CHANGED, "header", x.endpoint(), x.testId(), x.key(), n, kind,
                        hx == null ? null : String.join(", ", hx), hy == null ? null : String.join(", ", hy), null));
            }
        }
        if (x.json() != Observations.NO_JSON && y.json() != Observations.NO_JSON) {
            for (JsonDiff.Change c : perElementOnce(
                    JsonDiff.diff(x.json(), y.json(), policy.unorderedAt(x.endpoint())))) {
                Label l = switch (c.kind()) {
                    case REMOVED, TYPE, REPLACED -> Label.BREAKING;
                    case FORMAT -> c.before() instanceof String ? Label.BREAKING : Label.CHANGED;
                    case ADDED, VALUE -> Label.CHANGED;
                };
                out.add(new Finding(l, "body", x.endpoint(), x.testId(), x.key(), c.path(),
                        c.kind().name().toLowerCase(Locale.ROOT), c.before(), c.after(), c.detail()));
            }
        } else if (!Objects.equals(x.bodySha(), y.bodySha())) {
            out.add(new Finding(Label.CHANGED, "body", x.endpoint(), x.testId(), x.key(), null, "changed",
                    "sha256:" + prefix(x.bodySha()), "sha256:" + prefix(y.bodySha()),
                    x.truncated() || y.truncated() ? "body larger than maxBodyBytes; compared by hash"
                            : "non-JSON body; compared by hash"));
        }
    }

    /**
     * One change per kind and generic path in one response: the same change in every element of a list is one finding
     * (the first element's), with the number of elements in its detail. E2E 5 Dec 2026 (repomind): one renamed field
     * in lists of 50 was 301 findings.
     */
    static List<JsonDiff.Change> perElementOnce(List<JsonDiff.Change> changes) {
        Map<String, Integer> count = new java.util.HashMap<>();
        for (JsonDiff.Change c : changes) {
            count.merge(c.kind() + "|" + c.genericPath(), 1, Integer::sum);
        }
        List<JsonDiff.Change> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (JsonDiff.Change c : changes) {
            String k = c.kind() + "|" + c.genericPath();
            int n = count.get(k);
            if (n == 1) {
                out.add(c);
            } else if (seen.add(k)) {
                String d = "the same change in " + n + " elements of this response (" + c.genericPath() + ")";
                out.add(new JsonDiff.Change(c.path(), c.kind(), c.before(), c.after(),
                        c.detail() == null ? d : c.detail() + "; " + d));
            }
        }
        return out;
    }

    private static Finding classify(Finding f, Noise noise, Observations a, Observations a2, Observations b) {
        Finding g = classifyExchangeOrTest(f, noise, a, a2, b);
        // E2E 5 Dec 2026 (repomind, Spring AI 2.0.3): after McpServerIT failed on the candidate, its later calls went
        // to another client (x-ratelimit-limit 1000 vs 100000). The test's regression is its own finding; what its
        // calls returned once it passed on the baseline and failed on the candidate cannot be judged. Noise stays noise.
        if (g.label() == Label.NOISE || g.label() == Label.INCONCLUSIVE || g.testId() == null
                || "test".equals(g.category()) || "test-class".equals(g.category())) {
            return g;
        }
        String aOutcome = a.outcomes().get(g.testId());
        String bOutcome = b.outcomes().get(g.testId());
        if ("SUCCESSFUL".equals(aOutcome) && bOutcome != null && !"SUCCESSFUL".equals(bOutcome)) {
            return g.withLabel(Label.INCONCLUSIVE,
                    "the test passed on the baseline and did not succeed on the candidate (its own finding)");
        }
        return g;
    }

    private static Finding classifyExchangeOrTest(Finding f, Noise noise, Observations a, Observations a2,
            Observations b) {
        if (f.testId() != null && noise.flakyTests.contains(f.testId())) {
            return f.withLabel(Label.INCONCLUSIVE, "test outcome differed between A and A′ (flaky)");
        }
        if (!"test-class".equals(f.category())) {
            if (a.failedContainerOf(f.testId()) != null || (a2 != null && a2.failedContainerOf(f.testId()) != null)) {
                return f.withLabel(Label.INCONCLUSIVE, "its test class failed as a whole on the baseline");
            }
            if (b.failedContainerOf(f.testId()) != null) {
                return f.withLabel(Label.INCONCLUSIVE, "its test class failed as a whole on the candidate");
            }
        }
        if ("test-class".equals(f.category())) {
            return f;
        }
        if ("test".equals(f.category())) {
            return f;
        }
        String bOutcome = f.testId() == null ? null : b.outcomes().get(f.testId());
        if ("call".equals(f.category()) && bOutcome != null && !"SUCCESSFUL".equals(bOutcome)) {
            return f.withLabel(Label.INCONCLUSIVE, "the test did not succeed on the candidate");
        }
        if (noise.keys.contains(f.key())) {
            return f.withLabel(Label.INCONCLUSIVE, "this call was not made consistently in A and A′");
        }
        switch (f.category()) {
            case "status" -> {
                if (noise.status.contains(f.endpoint())) {
                    return f.withLabel(Label.INCONCLUSIVE, "status differed between A and A′");
                }
            }
            case "header", "content-type" -> {
                if (noise.at(f.endpoint(), "header:" + f.path())) {
                    if (!VALUE_KINDS.contains(f.kind()) && noise.valueOnlyAt(f.endpoint(), "header:" + f.path())) {
                        return f.withLabel(f.label(), PRESENT_IN_BOTH);
                    }
                    return f.withLabel(Label.NOISE, "header differed between A and A′");
                }
            }
            case "body" -> {
                String place = f.path() == null ? "$body" : JsonDiff.generic(f.path());
                if (noise.at(f.endpoint(), place)) {
                    // Noise masks values only: a type change at a noisy place is still worth a look.
                    if ("value".equals(f.kind()) || "changed".equals(f.kind())) {
                        return f.withLabel(Label.NOISE, "value differed between A and A′");
                    }
                    // E2E 5 Dec 2026 (clubhub): a field whose value varies between runs (a random slug in
                    // $.instance) and that the candidate removes is a real change, not an unknown one.
                    if (STRUCTURAL_KINDS.contains(f.kind()) && f.path() != null && noise.valueOnlyAt(f.endpoint(), place)) {
                        return f.withLabel(f.label(), PRESENT_IN_BOTH);
                    }
                    return f.withLabel(Label.INCONCLUSIVE, "this field differed between A and A′");
                }
                if ("value".equals(f.kind()) && isDuration(f.path(), f.before(), f.after())) {
                    return f.withLabel(Label.NOISE, "a duration (by its field name), which depends on timing");
                }
                if ("value".equals(f.kind()) && sameItemsReordered(f.before(), f.after())) {
                    return f.withLabel(Label.NOISE, "the same list items in a different order inside a text");
                }
            }
            default -> {
            }
        }
        return f;
    }

    /**
     * Field names that hold how long something took. E2E 5 Dec 2026 (repomind): $.latencyMs 2011 vs 2010 and
     * $.latestJob.elapsedSeconds 0 vs 1, where A and A′ agreed by chance. Limits and timeouts (timeoutMs, ttlSeconds)
     * are not matched: a change there is a change.
     */
    private static final java.util.regex.Pattern DURATION_FIELD = java.util.regex.Pattern.compile(
            "(?i).*(latency|elapsed|duration|uptime|took|timetaken|processingtime|responsetime|executiontime).*");

    /** A number that changed in a field named like a duration ({@link #DURATION_FIELD}). */
    static boolean isDuration(String path, Object before, Object after) {
        if (path == null || !(before instanceof Json.Num) || !(after instanceof Json.Num)) {
            return false;
        }
        String name = path.replaceAll("\\[[^\\]]*]$", "");
        int dot = name.lastIndexOf('.');
        name = dot < 0 ? name : name.substring(dot + 1);
        return DURATION_FIELD.matcher(name).matches();
    }

    /** A and A′ differences that leave the field or header in place. */
    static final Set<String> VALUE_KINDS = Set.of("value", "format", "changed");
    /** Candidate changes that are judged even where the value is noisy, if A and A′ both had the field. */
    static final Set<String> STRUCTURAL_KINDS = Set.of("removed", "added", "type");
    private static final String PRESENT_IN_BOTH =
            "its value varies between runs, but A and A′ both had it";

    /**
     * True when two texts differ only in the order of a comma-separated list inside them, e.g. {@code "types: a, b,
     * c"} vs {@code "types: b, a, c"} (E2E 5 Dec 2026, clubhub: a message built from a HashSet; A and A′ happened to
     * agree, B did not). The differing middle must contain a comma and hold the same items; nothing else may differ.
     */
    static boolean sameItemsReordered(Object before, Object after) {
        if (!(before instanceof String a) || !(after instanceof String b) || a.equals(b) || a.length() != b.length()) {
            return false;
        }
        int p = 0;
        while (p < a.length() && a.charAt(p) == b.charAt(p)) {
            p++;
        }
        while (p > 0 && !isListBoundary(a.charAt(p - 1))) {
            p--;
        }
        int s = 0;
        while (s < a.length() - p && a.charAt(a.length() - 1 - s) == b.charAt(b.length() - 1 - s)) {
            s++;
        }
        while (s > 0 && !isListBoundary(a.charAt(a.length() - s))) {
            s--;
        }
        String ma = a.substring(p, a.length() - s);
        String mb = b.substring(p, b.length() - s);
        if (!ma.contains(",") || !mb.contains(",")) {
            return false;
        }
        List<String> ia = new ArrayList<>();
        List<String> ib = new ArrayList<>();
        for (String t : ma.split(",", -1)) {
            ia.add(t.strip());
        }
        for (String t : mb.split(",", -1)) {
            ib.add(t.strip());
        }
        if (ia.size() < 2 || ia.contains("") || ib.contains("")) {
            return false;
        }
        java.util.Collections.sort(ia);
        java.util.Collections.sort(ib);
        return ia.equals(ib);
    }

    private static boolean isListBoundary(char c) {
        return c == ',' || Character.isWhitespace(c);
    }

    /** Headers whose value is a set: "GET, POST" and "POST, GET" mean the same. */
    static final Set<String> SET_HEADERS = Set.of("allow", "vary", "access-control-allow-methods",
            "access-control-allow-headers", "access-control-expose-headers");

    /**
     * Rate-limit counters: how many calls are left and when the window resets depend on test order and timing, not on
     * the code (E2E 5 Dec 2026, clubhub: x-ratelimit-remaining 2998 vs 2996 on a dependency bump). Their numbers are
     * masked; the header appearing or disappearing is still a finding. Limits ({@code x-ratelimit-limit}) are kept.
     */
    static final Set<String> RATE_LIMIT_COUNTERS = Set.of("x-ratelimit-remaining", "x-ratelimit-reset",
            "x-ratelimit-used", "x-rate-limit-remaining", "x-rate-limit-reset", "x-rate-limit-retry-after-seconds",
            "x-rate-limit-retry-after-milliseconds", "ratelimit-remaining", "ratelimit-reset", "retry-after");
    /** The IETF draft's combined field ({@code ratelimit: "default";r=50;t=30}): remaining and reset masked. */
    private static final java.util.regex.Pattern RATELIMIT_FIELD = java.util.regex.Pattern.compile(
            "(?i)\\b(r|t|remaining|reset)=\\d+");

    /** Header values as compared: generated parts masked, set-like headers sorted, rate-limit counters masked. */
    static List<String> headerShape(String name, List<String> values) {
        if (values == null) {
            return null;
        }
        if (RATE_LIMIT_COUNTERS.contains(name) || name.equals("ratelimit")) {
            List<String> out = new ArrayList<>();
            for (String v : values) {
                out.add(name.equals("ratelimit") ? RATELIMIT_FIELD.matcher(v).replaceAll("$1=<n>")
                        : v.replaceAll("\\d+", "<n>"));
            }
            return out;
        }
        if (SET_HEADERS.contains(name)) {
            java.util.TreeSet<String> tokens = new java.util.TreeSet<>();
            for (String v : values) {
                for (String t : v.split(",")) {
                    if (!t.isBlank()) {
                        tokens.add(t.strip().toLowerCase(Locale.ROOT));
                    }
                }
            }
            return new ArrayList<>(tokens);
        }
        List<String> out = new ArrayList<>();
        for (String v : values) {
            out.add(Normalizer.maskEmbedded(v));
        }
        return out;
    }

    static String mediaType(String contentType) {
        if (contentType == null) {
            return null;
        }
        int semi = contentType.indexOf(';');
        return (semi < 0 ? contentType : contentType.substring(0, semi)).strip().toLowerCase(Locale.ROOT);
    }

    private static String norm(String contentType) {
        return contentType == null ? null : contentType.replace(" ", "").toLowerCase(Locale.ROOT);
    }

    private static String prefix(String sha) {
        return sha == null ? "none" : sha.substring(0, Math.min(12, sha.length()));
    }
}
