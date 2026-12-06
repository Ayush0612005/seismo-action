package dev.seismo.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.seismo.cli.TextDiff.Segment;
import dev.seismo.cli.TextDiff.Type;
import java.time.Duration;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class TextDiffTest {

    static final String A = "\"Bearer error=\\\"invalid_token\\\", error_description=\\\"Jwt expired at 2026-12-04T14:04:05Z\\\", "
            + "error_uri=\\\"https://tools.ietf.org/html/rfc6750#section-3.1\\\"\"";
    static final String B = "\"Bearer error=\\\"invalid_token\\\", error_description=\\\"Jwt expired at 2026-12-04T14:07:28Z\\\", "
            + "error_uri=\\\"https://tools.ietf.org/html/rfc6750#section-3.1\\\", "
            + "resource_metadata=\\\"http://localhost/.well-known/oauth-protected-resource\\\"\"";

    static String of(List<Segment> segs, Type type) {
        return segs.stream().filter(s -> s.type() == type).map(Segment::text).collect(Collectors.joining("|"));
    }

    static String all(List<Segment> segs) {
        return segs.stream().map(Segment::text).collect(Collectors.joining());
    }

    @Test
    void theAddedPartIsChangedAndTheTimestampOnlyMasked() {
        TextDiff.Result r = TextDiff.diff(A, B);
        assertEquals(A, all(r.left()), "segments rebuild the value exactly");
        assertEquals(B, all(r.right()));
        assertEquals("", of(r.left(), Type.CHANGED), "nothing removed from A");
        assertEquals(", resource_metadata=\\\"http://localhost/.well-known/oauth-protected-resource\\\"",
                of(r.right(), Type.CHANGED));
        assertEquals("2026-12-04T14:04:05Z", of(r.left(), Type.MASKED));
        assertEquals("2026-12-04T14:07:28Z", of(r.right(), Type.MASKED));
    }

    @Test
    void maskedFormIsEqualOnlyWhenTheRestIsEqual() {
        String a2 = A.replace("14:04:05", "14:05:40");
        assertEquals(TextDiff.masked(A), TextDiff.masked(a2), "differs only in a timestamp");
        assertNotEquals(TextDiff.masked(A), TextDiff.masked(B), "B adds text");
        assertNotEquals(TextDiff.masked("\"expired\""), TextDiff.masked("\"Expired\""), "a letter is not masked");
        assertEquals(TextDiff.masked("/api/labels/4823007530"), TextDiff.masked("/api/labels/5996523688"));
        assertEquals(TextDiff.masked("id 123e4567-e89b-12d3-a456-426614174000"),
                TextDiff.masked("id 9f0e4567-e89b-12d3-a456-426614174999"));
        assertNotEquals(TextDiff.masked("\"1234567\""), TextDiff.masked("\"1234568\""), "short numbers count");
    }

    @Test
    void removalsAndReplacementsAreChangedOnTheirSide() {
        TextDiff.Result r = TextDiff.diff("{\"a\":1,\"b\":2}", "{\"a\":1,\"c\":2}");
        assertEquals("b", of(r.left(), Type.CHANGED));
        assertEquals("c", of(r.right(), Type.CHANGED));
        TextDiff.Result same = TextDiff.diff("x", "x");
        assertEquals(List.of(new Segment("x", Type.SAME)), same.left());
    }

    @Test
    void theWindowStartsNearTheFirstRealDifferenceNotTheFirstMaskedOne() {
        TextDiff.Window w = TextDiff.window(TextDiff.diff(A, B).right(), 30, 120);
        String text = all(w.segments());
        assertTrue(text.contains("resource_metadata"), text);
        assertTrue(w.cutBefore());
        assertTrue(text.length() <= 120);
        TextDiff.Window start = TextDiff.window(TextDiff.diff("abc", "abc").right(), 30, 120);
        assertFalse(start.cutBefore() || start.cutAfter());
    }

    @Test
    void theWindowStartsAndEndsOnTokenBoundariesNeverInsideATimestamp() {
        for (int pad = 0; pad < 80; pad++) {
            String before = "p".repeat(pad) + " expired at 2026-12-04T14:04:05Z, error_uri=https://tools.ietf.org/rfc6750 "
                    + "and more text after it that runs on 2026-12-04T14:04:06Z for a while longer";
            String after = before.replace("error_uri", "resource_metadata=x, error_uri");
            List<Segment> right = TextDiff.diff(before, after).right();
            TextDiff.Window w = TextDiff.window(right, 50, 60);
            String text = all(w.segments());
            int from = after.indexOf(text);
            int to = from + text.length();
            List<Integer> bounds = new java.util.ArrayList<>();
            int at = 0;
            for (TextDiff.Token t : TextDiff.tokens(after)) {
                bounds.add(at);
                at += t.text().length();
            }
            bounds.add(at);
            assertTrue(bounds.contains(from) && bounds.contains(to), "pad " + pad + ": [" + text + "]");
            assertTrue(text.contains("resource_metadata"), "pad " + pad + ": the change is in the window");
            assertTrue(text.length() <= 60, "pad " + pad);
            assertFalse(text.matches("(?s)^\\d.*") && !text.matches("(?s)^\\d{4}-.*"), "pad " + pad + ": " + text);
        }
        String jwt = "eyJhbGciOiJIUzI1NiJ9." + "a".repeat(200) + ".sig";
        String jwt2 = jwt.replace(".sig", ".other");
        TextDiff.Window whole = TextDiff.window(TextDiff.diff(jwt + " x", jwt2 + " x").right(), 0, 60);
        assertEquals(jwt2, all(whole.segments()), "a first token longer than the width is kept whole");
        TextDiff.Window after = TextDiff.window(TextDiff.diff(jwt + " x", jwt + " y").right(), 0, 60);
        assertEquals(" y", all(after.segments()), "starts after a long token rather than inside it");
    }

    @Test
    void largeValuesUseThePrefixAndSuffixFallbackQuickly() {
        String big = "w ".repeat(32_000);
        String a = "[" + big + "x" + big + "]";
        String b = "[" + big + "y" + big + "z]";
        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> {
            TextDiff.Result r = TextDiff.diff(a, b);
            assertEquals(a, all(r.left()));
            assertEquals(b, all(r.right()));
            assertTrue(of(r.right(), Type.CHANGED).contains("y"));
        });
        String c = "a ".repeat(3000);
        String d = "b ".repeat(3000);
        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> {
            TextDiff.Result r = TextDiff.diff(c, d);
            assertEquals(c, all(r.left()), "over MAX_CELLS: whole middle marked, still exact");
        });
    }

    @Test
    void deterministic() {
        assertEquals(TextDiff.diff(A, B), TextDiff.diff(A, B));
    }
}
