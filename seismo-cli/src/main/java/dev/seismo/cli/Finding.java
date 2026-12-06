package dev.seismo.cli;

/**
 * One difference between baseline and candidate, with a rule-based label (D25). Never auto-accepted.
 *
 * @param category test | status | header | content-type | body | call
 * @param path     JSON path for body findings, header name for header findings, otherwise null
 * @param kind     added | removed | replaced | type | value | format | changed. For a collapsed body change (a whole
 *                 object or array emptied, filled or replaced) {@code before}/{@code after} hold the complete
 *                 containers and {@code note} names every member.
 * @param policy   set when a {@code .seismo.yml} rule ignores or accepts the finding (step 2a), else null. The label
 *                 stays as classified; the finding is listed but does not count for {@code --fail-on}. Not part of
 *                 the id or the grouping.
 */
record Finding(Label label, String category, String endpoint, String testId, String key, String path, String kind,
        Object before, Object after, String note, Policy.Decision policy) {

    Finding(Label label, String category, String endpoint, String testId, String key, String path, String kind,
            Object before, Object after, String note) {
        this(label, category, endpoint, testId, key, path, kind, before, after, note, null);
    }

    /** Report order: most severe first. NOISE is counted, never listed as a finding. */
    enum Label {
        REGRESSION, BREAKING, CHANGED, INCONCLUSIVE, NOISE;

        /**
         * The user-facing term (step 2b′, D39): {@code breaking} is emitted in findings.json and taken by
         * {@code --fail-on}, and shown as "potentially breaking". Other labels are shown as emitted.
         */
        String term() {
            return term(name().toLowerCase(java.util.Locale.ROOT));
        }

        static String term(String emitted) {
            return "breaking".equals(emitted) ? "potentially breaking" : emitted;
        }

        String title() {
            return switch (this) {
                case REGRESSION -> "Regressions";
                case BREAKING -> "Potentially breaking changes";
                case CHANGED -> "Other changes";
                case INCONCLUSIVE -> "Inconclusive (flaky or noisy)";
                case NOISE -> "Noise";
            };
        }
    }

    Finding withLabel(Label l, String why) {
        return new Finding(l, category, endpoint, testId, key, path, kind, before, after,
                note == null ? why : note + "; " + why, policy);
    }

    Finding withPolicy(Policy.Decision d) {
        return new Finding(label, category, endpoint, testId, key, path, kind, before, after, note, d);
    }

    /** Counts for --fail-on and the verdict: not ignored or accepted by config. */
    boolean active() {
        return policy == null;
    }

    /**
     * Groups the same change seen in many tests and endpoints (e.g. a header dropped from every response): one
     * report line with counts and one example. Value changes group per endpoint, since their values differ.
     */
    String groupKey() {
        boolean valueLike = "value".equals(kind) || "added".equals(kind) || "removed".equals(kind)
                || "replaced".equals(kind);
        boolean perEndpoint = "body".equals(category) && valueLike || "call".equals(category);
        String p = path == null ? "" : JsonDiff.generic(path);
        return label + "|" + category + "|" + (perEndpoint ? endpoint : "") + "|" + p + "|" + kind
                + (valueLike && "body".equals(category) ? ""
                        : "|" + Report.render(before, path) + "|" + Report.render(after, path))
                + (collapsed() ? "|" + note : "");
    }

    /** A whole object or array emptied, filled or replaced: one finding standing for all its members. */
    boolean collapsed() {
        return "body".equals(category) && ("replaced".equals(kind) || "removed".equals(kind) && after != null
                || "added".equals(kind) && before != null);
    }
}
