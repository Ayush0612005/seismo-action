package dev.seismo.cli;

import java.util.ArrayList;
import java.util.List;

/**
 * JSON path patterns in {@code .seismo.yml} (docs/architecture.md, "Policy: .seismo.yml"). The syntax is the one
 * Seismo writes in findings, plus two wildcards:
 *
 * <pre>
 * $            the whole body
 * .name        a member whose name is an identifier ([A-Za-z_$][A-Za-z0-9_$]*)
 * ['any name'] a member with any other name (\' for a quote, \\ for a backslash)
 * [3]          the element at index 3
 * .*           any member
 * [*]          any element
 * </pre>
 *
 * For example {@code $.items[*].id} matches {@code $.items[0].id} and {@code $.items[17].id}. A pattern matches a
 * finding at its path or below it ({@link #matchesAtOrBelow}); {@code unordered} needs the exact array path
 * ({@link #matchesExactly}).
 */
final class PathPattern {

    /** One step: a member (name null = any) or an element (index -1 = any). */
    record Segment(boolean element, String name, int index) {
        boolean matches(Segment concrete) {
            if (element != concrete.element) {
                return false;
            }
            return element ? index < 0 || index == concrete.index : name == null || name.equals(concrete.name);
        }
    }

    private final String text;
    private final List<Segment> segments;

    private PathPattern(String text, List<Segment> segments) {
        this.text = text;
        this.segments = segments;
    }

    String text() {
        return text;
    }

    boolean isRoot() {
        return segments.isEmpty();
    }

    /**
     * Parses a pattern.
     *
     * @throws IllegalArgumentException with a message naming the problem
     */
    static PathPattern parse(String text) {
        return new PathPattern(text, parse(text, true));
    }

    /** The segments of a concrete path as Seismo writes it, or null if it is not one. */
    static List<Segment> concrete(String path) {
        try {
            return path == null ? null : parse(path, false);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    boolean matchesAtOrBelow(String path) {
        List<Segment> c = concrete(path);
        if (c == null || c.size() < segments.size()) {
            return false;
        }
        for (int i = 0; i < segments.size(); i++) {
            if (!segments.get(i).matches(c.get(i))) {
                return false;
            }
        }
        return true;
    }

    boolean matchesExactly(String path) {
        List<Segment> c = concrete(path);
        return c != null && c.size() == segments.size() && matchesAtOrBelow(path);
    }

    private static List<Segment> parse(String s, boolean wildcards) {
        if (s == null || !s.startsWith("$")) {
            throw new IllegalArgumentException("a JSON path starts with $");
        }
        List<Segment> out = new ArrayList<>();
        int i = 1;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c == '.') {
                int j = i + 1;
                if (wildcards && j < s.length() && s.charAt(j) == '*') {
                    out.add(new Segment(false, null, -1));
                    i = j + 1;
                    continue;
                }
                if (j >= s.length() || !identStart(s.charAt(j))) {
                    throw new IllegalArgumentException("expected a member name after '.' at position " + (j + 1)
                            + (wildcards ? " (use ['name'] for other names, .* for any member)" : ""));
                }
                while (j < s.length() && identPart(s.charAt(j))) {
                    j++;
                }
                out.add(new Segment(false, s.substring(i + 1, j), -1));
                i = j;
            } else if (c == '[') {
                int close;
                if (i + 1 < s.length() && s.charAt(i + 1) == '\'') {
                    StringBuilder name = new StringBuilder();
                    int j = i + 2;
                    while (j < s.length() && s.charAt(j) != '\'') {
                        if (s.charAt(j) == '\\' && j + 1 < s.length()) {
                            j++;
                        }
                        name.append(s.charAt(j));
                        j++;
                    }
                    if (j + 1 >= s.length() || s.charAt(j + 1) != ']') {
                        throw new IllegalArgumentException("unterminated ['name'] at position " + (i + 1));
                    }
                    out.add(new Segment(false, name.toString(), -1));
                    i = j + 2;
                    continue;
                }
                close = s.indexOf(']', i);
                String inner = close < 0 ? "" : s.substring(i + 1, close);
                if (wildcards && inner.equals("*")) {
                    out.add(new Segment(true, null, -1));
                } else if (inner.matches("0|[1-9][0-9]{0,8}")) {
                    out.add(new Segment(true, null, Integer.parseInt(inner)));
                } else {
                    throw new IllegalArgumentException("expected [n]" + (wildcards ? ", [*]" : "")
                            + " or ['name'] at position " + (i + 1));
                }
                i = close + 1;
            } else {
                throw new IllegalArgumentException("unexpected '" + c + "' at position " + (i + 1)
                        + " (a path is $ followed by .name, ['name'], [n]" + (wildcards ? ", .* or [*])" : ")"));
            }
        }
        return out;
    }

    private static boolean identStart(char c) {
        return Character.isLetter(c) && c < 128 || c == '_' || c == '$';
    }

    private static boolean identPart(char c) {
        return identStart(c) || c >= '0' && c <= '9';
    }

    @Override
    public String toString() {
        return text;
    }
}
