package dev.seismo.cli;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Where two rendered values differ, for display only (step 2b readability fix). Values are split into tokens (words,
 * single punctuation characters, and whole generated parts: JWTs, UUIDs, date-times, 8+ digit numbers, the same
 * shapes {@link Normalizer#maskEmbedded} masks). Tokens are aligned on their masked form, so a generated part that
 * differs only in its value is {@link Type#MASKED}, not a change. Deterministic; bounded work: above
 * {@link #MAX_CELLS} alignment cells it marks the common prefix and suffix only.
 */
final class TextDiff {

    enum Type {
        /** The same on both sides. */
        SAME,
        /** Only on this side (added, or removed), or replaced. */
        CHANGED,
        /** A generated part (timestamp, id) whose value differs; masked when comparing. */
        MASKED
    }

    record Segment(String text, Type type) {
    }

    /** Both sides, segmented. */
    record Result(List<Segment> left, List<Segment> right) {
    }

    /** Alignment table size limit (tokens left × tokens right). */
    static final long MAX_CELLS = 4_000_000L;

    /** Cut step inside a token longer than an excerpt's width. */
    static final int LONG_STEP = 8;

    private static final Pattern[] MASKS = {Normalizer.EMBEDDED_JWT, Normalizer.EMBEDDED_UUID,
        Normalizer.EMBEDDED_DATETIME, Normalizer.EMBEDDED_LONG_NUMBER};
    private static final String[] MASK_KEYS = {"\u0000jwt", "\u0000uuid", "\u0000datetime", "\u0000n"};

    private TextDiff() {
    }

    /** A token: its raw text and the key it is aligned on. */
    record Token(String text, String key) {
    }

    static List<Token> tokens(String s) {
        int n = s.length();
        String[] maskAt = new String[n];
        int[] maskEnd = new int[n];
        boolean[] covered = new boolean[n];
        for (int p = 0; p < MASKS.length; p++) {
            Matcher m = MASKS[p].matcher(s);
            while (m.find()) {
                if (m.end() == m.start()) {
                    continue;
                }
                boolean free = true;
                for (int i = m.start(); i < m.end() && free; i++) {
                    free = !covered[i];
                }
                if (free) {
                    for (int i = m.start(); i < m.end(); i++) {
                        covered[i] = true;
                    }
                    maskAt[m.start()] = MASK_KEYS[p];
                    maskEnd[m.start()] = m.end();
                }
            }
        }
        List<Token> out = new ArrayList<>();
        int i = 0;
        while (i < n) {
            if (maskAt[i] != null) {
                out.add(new Token(s.substring(i, maskEnd[i]), maskAt[i]));
                i = maskEnd[i];
                continue;
            }
            int j = i;
            if (Character.isLetterOrDigit(s.codePointAt(i)) || s.charAt(i) == '_') {
                while (j < n && maskAt[j] == null && (Character.isLetterOrDigit(s.codePointAt(j)) || s.charAt(j) == '_')) {
                    j += Character.charCount(s.codePointAt(j));
                }
            } else {
                j += Character.charCount(s.codePointAt(i));
            }
            String t = s.substring(i, j);
            out.add(new Token(t, t));
            i = j;
        }
        return out;
    }

    /** The value with generated parts replaced by their kind: equal when two values differ only in masked parts. */
    static String masked(String s) {
        if (s == null) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (Token t : tokens(s)) {
            sb.append(t.key());
        }
        return sb.toString();
    }

    static Result diff(String a, String b) {
        List<Token> x = tokens(a == null ? "" : a);
        List<Token> y = tokens(b == null ? "" : b);
        int n = x.size();
        int m = y.size();
        // common prefix and suffix first (cheap, and all that is done when the table would be too large)
        int pre = 0;
        while (pre < n && pre < m && x.get(pre).key().equals(y.get(pre).key())) {
            pre++;
        }
        int suf = 0;
        while (suf < n - pre && suf < m - pre && x.get(n - 1 - suf).key().equals(y.get(m - 1 - suf).key())) {
            suf++;
        }
        List<Segment> left = new ArrayList<>();
        List<Segment> right = new ArrayList<>();
        for (int i = 0; i < pre; i++) {
            pair(x.get(i), y.get(i), left, right);
        }
        int xs = pre;
        int xe = n - suf;
        int ys = pre;
        int ye = m - suf;
        long cells = (long) (xe - xs) * (ye - ys);
        if (cells > MAX_CELLS) {
            for (int i = xs; i < xe; i++) {
                add(left, x.get(i).text(), Type.CHANGED);
            }
            for (int j = ys; j < ye; j++) {
                add(right, y.get(j).text(), Type.CHANGED);
            }
        } else {
            middle(x.subList(xs, xe), y.subList(ys, ye), left, right);
        }
        for (int k = 0; k < suf; k++) {
            pair(x.get(xe + k), y.get(ye + k), left, right);
        }
        return new Result(left, right);
    }

    /** Longest common subsequence on keys; ties prefer advancing the left side (deterministic). */
    private static void middle(List<Token> x, List<Token> y, List<Segment> left, List<Segment> right) {
        int n = x.size();
        int m = y.size();
        int[][] l = new int[n + 1][m + 1];
        for (int i = n - 1; i >= 0; i--) {
            for (int j = m - 1; j >= 0; j--) {
                l[i][j] = x.get(i).key().equals(y.get(j).key()) ? l[i + 1][j + 1] + 1
                        : Math.max(l[i + 1][j], l[i][j + 1]);
            }
        }
        int i = 0;
        int j = 0;
        while (i < n && j < m) {
            if (x.get(i).key().equals(y.get(j).key())) {
                pair(x.get(i), y.get(j), left, right);
                i++;
                j++;
            } else if (l[i + 1][j] >= l[i][j + 1]) {
                add(left, x.get(i++).text(), Type.CHANGED);
            } else {
                add(right, y.get(j++).text(), Type.CHANGED);
            }
        }
        while (i < n) {
            add(left, x.get(i++).text(), Type.CHANGED);
        }
        while (j < m) {
            add(right, y.get(j++).text(), Type.CHANGED);
        }
    }

    private static void pair(Token a, Token b, List<Segment> left, List<Segment> right) {
        Type t = a.text().equals(b.text()) ? Type.SAME : Type.MASKED;
        add(left, a.text(), t);
        add(right, b.text(), t);
    }

    /** Appends, merging with the previous segment of the same type. */
    private static void add(List<Segment> out, String text, Type type) {
        if (text.isEmpty()) {
            return;
        }
        int last = out.size() - 1;
        if (last >= 0 && out.get(last).type() == type) {
            out.set(last, new Segment(out.get(last).text() + text, type));
        } else {
            out.add(new Segment(text, type));
        }
    }

    /** Offset of the first {@link Type#CHANGED} segment, else of the first {@link Type#MASKED}, else 0. */
    static int firstDifference(List<Segment> segs) {
        int off = 0;
        int masked = -1;
        for (Segment s : segs) {
            if (s.type() == Type.CHANGED) {
                return off;
            }
            if (s.type() == Type.MASKED && masked < 0) {
                masked = off;
            }
            off += s.text().length();
        }
        return Math.max(masked, 0);
    }

    /**
     * The segments within about {@code width} characters around the first difference, cut at token boundaries (so
     * never inside a timestamp or id); plus whether text was left out before and after.
     */
    record Window(List<Segment> segments, boolean cutBefore, boolean cutAfter) {
    }

    static Window window(List<Segment> segs, int lead, int width) {
        return windowAt(segs, firstDifference(segs), lead, width, false);
    }

    /** Offset of the first {@link Type#CHANGED} segment, or -1. */
    static int firstChanged(List<Segment> segs) {
        int off = 0;
        for (Segment s : segs) {
            if (s.type() == Type.CHANGED) {
                return off;
            }
            off += s.text().length();
        }
        return -1;
    }

    /**
     * The offset in {@code to} that corresponds to {@code off} in {@code from}: the point after as much text common to
     * both sides ({@link Type#SAME}) as precedes {@code off} in {@code from}.
     */
    static int corresponding(List<Segment> from, int off, List<Segment> to) {
        int same = 0;
        int at = 0;
        for (Segment s : from) {
            if (at >= off) {
                break;
            }
            int n = Math.min(s.text().length(), off - at);
            if (s.type() == Type.SAME) {
                same += n;
            }
            at += s.text().length();
        }
        int pos = 0;
        for (Segment s : to) {
            if (same == 0) {
                return pos;
            }
            if (s.type() == Type.SAME) {
                int n = Math.min(same, s.text().length());
                same -= n;
                pos += n;
                if (same == 0) {
                    return pos;
                }
            } else {
                pos += s.text().length();
            }
        }
        return pos;
    }

    /**
     * Plain-text excerpts of two values for a {@code report.md} cell or a PR comment (step 2c): each at most about
     * {@code width} characters on token boundaries, starting {@code lead} characters before the first real
     * difference (a masked timestamp is not one). A side with no change of its own starts where the other side's
     * change sits. Cut ends are marked with "…". Values that fit are returned whole.
     */
    static String[] excerpt(String a, String b, int lead, int width) {
        if (a == null || b == null || a.length() <= width && b.length() <= width) {
            return new String[] {a, b};
        }
        Result r = diff(a, b);
        int fa = firstChanged(r.left());
        int fb = firstChanged(r.right());
        if (fa < 0 && fb < 0) {
            fa = firstDifference(r.left());
            fb = firstDifference(r.right());
        } else if (fa < 0) {
            fa = corresponding(r.right(), fb, r.left());
        } else if (fb < 0) {
            fb = corresponding(r.left(), fa, r.right());
        }
        return new String[] {text(windowAt(r.left(), fa, lead, width, true)),
            text(windowAt(r.right(), fb, lead, width, true))};
    }

    private static String text(Window w) {
        StringBuilder sb = new StringBuilder(w.cutBefore() ? "…" : "");
        for (Segment s : w.segments()) {
            sb.append(s.text());
        }
        return sb.append(w.cutAfter() ? "…" : "").toString();
    }

    /**
     * {@code splitLong}: a token longer than {@code width} (a long word or blob, never a timestamp) may be cut every
     * {@value #LONG_STEP} characters, for cells that must stay short; otherwise it is kept whole.
     */
    static Window windowAt(List<Segment> segs, int first, int lead, int width, boolean splitLong) {
        StringBuilder all = new StringBuilder();
        for (Segment s : segs) {
            all.append(s.text());
        }
        int total = all.length();
        // token boundaries of the whole value (the same tokens the alignment used), so the window never starts or
        // ends inside a token such as a timestamp; at most width characters unless the first token is longer
        List<Integer> bounds = new ArrayList<>();
        int at = 0;
        for (Token t : tokens(all.toString())) {
            int len = t.text().length();
            for (int k = 0; k < len; k += splitLong && len > width ? LONG_STEP : len) {
                bounds.add(at + k);
            }
            at += len;
        }
        bounds.add(total);
        // the first difference is itself a token boundary, so starting at the next boundary never skips it
        int from = ceiling(bounds, Math.max(0, Math.min(first - lead, total - width)));
        int to = floor(bounds, Math.min(total, from + width));
        if (to <= first && first < total) {
            to = ceilingAbove(bounds, first); // keep the first differing token, moving the start to stay in width
            from = Math.min(first, ceiling(bounds, Math.max(from, to - width)));
        }
        if (to <= from) {
            to = ceilingAbove(bounds, from);
        }
        List<Segment> out = new ArrayList<>();
        int off = 0;
        for (Segment s : segs) {
            int a = Math.max(from, off);
            int b = Math.min(to, off + s.text().length());
            if (a < b) {
                String t = s.text();
                int sa = a - off;
                int sb = b - off;
                if (sa > 0 && Character.isLowSurrogate(t.charAt(sa))) {
                    sa--;
                }
                if (sb < t.length() && sb > 0 && Character.isHighSurrogate(t.charAt(sb - 1))) {
                    sb--;
                }
                if (sa < sb) {
                    out.add(new Segment(t.substring(sa, sb), s.type()));
                }
            }
            off += s.text().length();
        }
        return new Window(out, from > 0, to < total);
    }

    /** The largest boundary at or below {@code x}. */
    private static int floor(List<Integer> bounds, int x) {
        int best = 0;
        for (int b : bounds) {
            if (b <= x) {
                best = b;
            }
        }
        return best;
    }

    /** The smallest boundary at or above {@code x}. */
    private static int ceiling(List<Integer> bounds, int x) {
        for (int b : bounds) {
            if (b >= x) {
                return b;
            }
        }
        return bounds.get(bounds.size() - 1);
    }

    /** The smallest boundary above {@code x}. */
    private static int ceilingAbove(List<Integer> bounds, int x) {
        for (int b : bounds) {
            if (b > x) {
                return b;
            }
        }
        return bounds.get(bounds.size() - 1);
    }
}
