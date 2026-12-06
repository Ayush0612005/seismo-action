package dev.seismo.cli;

import dev.seismo.cli.Finding.Label;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The one-line headline of a comparison (F1a, D40): what was upgraded, then what was observed, with coverage when
 * nothing changed (P2: never "safe to merge"). Examples:
 * <ul>
 * <li>"Spring Boot 4.1.1 → 4.2.0: error responses on 37 endpoints no longer contain `instance`"</li>
 * <li>"No response changes in 78 of 93 endpoints called (204 tests)"</li>
 * </ul>
 * Built from findings, not from free text: the largest group of active findings that share a category, kind and
 * field (counted by distinct endpoints) names the change.
 */
final class Headline {

    private static final Pattern LAST_FIELD = Pattern.compile("(?:\\.([A-Za-z_$][A-Za-z0-9_$]*)|\\['((?:[^'\\\\]|\\\\.)*)'])$");

    private Headline() {
    }

    static String of(Compare.Result r, Observations b, Upgrades.Summary deps) {
        String what;
        if (r.inconclusive() != null || r.inconclusiveReason() != null) {
            what = "inconclusive: " + r.inconclusiveReason();
        } else {
            List<Finding> active = r.findings().stream().filter(Finding::active).toList();
            what = active.isEmpty() ? noChange(b) : change(active, b);
        }
        String upgrade = deps.headline();
        return upgrade != null ? upgrade + ": " + what : Character.toUpperCase(what.charAt(0)) + what.substring(1);
    }

    static String noChange(Observations b) {
        return "no response changes in " + b.exercised().size() + " of " + b.endpoints().size() + " endpoints called ("
                + b.outcomes().size() + (b.outcomes().size() == 1 ? " test)" : " tests)");
    }

    private static String change(List<Finding> active, Observations b) {
        // inconclusive (flaky) findings name the change only when nothing else is left
        List<Finding> named = active.stream().filter(f -> f.label() != Label.INCONCLUSIVE).toList();
        if (named.isEmpty()) {
            named = active;
        }
        Map<String, List<Finding>> groups = new LinkedHashMap<>();
        for (Finding f : sorted(named)) {
            groups.computeIfAbsent(groupKey(f, b), k -> new ArrayList<>()).add(f);
        }
        List<Finding> top = null;
        for (List<Finding> g : groups.values()) {
            // the most severe label first (a regression outranks a larger group of other changes), then the largest
            if (top == null || severity(g) < severity(top) || severity(g) == severity(top) && where(g) > where(top)) {
                top = g;
            }
        }
        String text = describe(top, b);
        long all = active.stream().map(Finding::endpoint).filter(Objects::nonNull).distinct().count();
        long topEndpoints = top.stream().map(Finding::endpoint).filter(Objects::nonNull).distinct().count();
        if (all > topEndpoints) {
            text += " (" + endpoints(all) + " changed in total)";
        } else if (groups.size() > 1) {
            text += " (and " + (groups.size() - 1) + " more kind" + (groups.size() == 2 ? "" : "s") + " of change)";
        }
        return text;
    }

    /** Regressions first, then potentially breaking, then the rest; stable otherwise. */
    private static List<Finding> sorted(List<Finding> fs) {
        List<Finding> out = new ArrayList<>(fs);
        out.sort(java.util.Comparator.comparingInt(f -> f.label().ordinal()));
        return out;
    }

    private static int severity(List<Finding> g) {
        return g.stream().mapToInt(f -> f.label().ordinal()).min().orElse(Integer.MAX_VALUE);
    }

    private static String groupKey(Finding f, Observations b) {
        String field = "header".equals(f.category()) ? f.path()
                : f.path() == null ? null : JsonDiff.generic(f.path());
        return f.category() + "|" + f.kind() + "|" + field; // the same rows as the PR comment table
    }

    /** An error dispatch, or a 4xx/5xx response on the candidate. */
    private static boolean errorResponse(Finding f, Observations b) {
        if (f.key() == null) {
            return false;
        }
        Observations.Exchange x = b.exchanges().get(f.key());
        return f.key().endsWith(" | error") || x != null && x.status() >= 400;
    }

    /** Distinct endpoints a group touches (distinct tests for test findings). */
    private static long where(List<Finding> g) {
        return g.stream().map(f -> f.endpoint() != null ? f.endpoint() : "test:" + f.testId()).distinct().count();
    }

    private static String endpoints(long n) {
        return n + (n == 1 ? " endpoint" : " endpoints");
    }

    static String describe(List<Finding> g, Observations b) {
        Finding f = g.get(0);
        long n = where(g);
        String on = " on " + endpoints(n);
        String responses = g.stream().allMatch(x -> errorResponse(x, b)) ? "error responses" : "responses";
        return switch (f.category()) {
            case "test", "test-class" -> n + (n == 1 ? " test" : " tests") + " changed outcome";
            case "status" -> {
                boolean same = g.stream().allMatch(x -> Objects.equals(x.before(), f.before())
                        && Objects.equals(x.after(), f.after()));
                yield same && f.before() != null && f.after() != null
                        ? "status " + f.before() + " → " + f.after() + on
                        : "status changed" + on;
            }
            case "header" -> "header `" + f.path() + "` " + verb(f.kind()) + on;
            case "content-type" -> "content type changed" + on;
            case "body" -> {
                String field = f.path() == null ? null : field(f.path());
                if (field == null) {
                    yield "response body changed" + on;
                }
                yield switch (f.kind()) {
                    case "removed" -> responses + on + " no longer contain `" + field + "`";
                    case "added" -> responses + on + " now contain `" + field + "`";
                    default -> "`" + field + "` changed" + on;
                };
            }
            case "call" -> ("added".equals(f.kind()) ? "new calls" : "removed".equals(f.kind()) ? "calls no longer made"
                    : "calls changed") + on;
            default -> f.category() + " " + verb(f.kind()) + on;
        };
    }

    private static String verb(String kind) {
        return kind == null ? "changed" : kind;
    }

    /** The last field name of a JSON path: {@code $.errors[0].field} → {@code field}; null for the root. */
    static String field(String path) {
        String p = JsonDiff.generic(path).replaceAll("(\\[(\\*|\\d+)])+$", "");
        Matcher m = LAST_FIELD.matcher(p);
        if (!m.find()) {
            return null;
        }
        return m.group(1) != null ? m.group(1) : m.group(2);
    }
}
