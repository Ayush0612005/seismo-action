package dev.seismo.cli;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Finding ids and evidence references (D35, docs/architecture.md "Evidence-reference architecture"). The id is a
 * hash of what the finding is (label, category, endpoint, key, path, kind), so the same finding keeps its id across
 * reruns. The evidence list points to the raw records on each side: run (manifest hash), line number, {@code seq}
 * and the hash of the JSONL line, so a reader can check that a finding rests on records that exist unchanged.
 */
final class Evidence {

    private Evidence() {
    }

    /** Stable id of a finding, without the de-duplication suffix (see {@link #ids}). */
    static String id(Finding f) {
        String identity = String.join("\u001f", f.label().name().toLowerCase(Locale.ROOT), str(f.category()),
                str(f.endpoint()), str(f.key()), str(f.path()), str(f.kind()));
        return "f-" + sha256(identity.getBytes(StandardCharsets.UTF_8)).substring(0, 16);
    }

    /**
     * Ids for findings in report order. Two findings with the same identity get "-2", "-3", ... in that order, so
     * ids stay unique and deterministic.
     */
    static List<String> ids(List<Finding> findings) {
        Map<String, Integer> seen = new HashMap<>();
        List<String> out = new ArrayList<>();
        for (Finding f : findings) {
            String id = id(f);
            int n = seen.merge(id, 1, Integer::sum);
            out.add(n == 1 ? id : id + "-" + n);
        }
        return out;
    }

    /** The raw records a finding rests on, for each side (A, A2, B) on which they exist. */
    static List<Object> refs(Finding f, Observations a, Observations a2, Observations b) {
        List<Object> out = new ArrayList<>();
        add(out, "A", a, f);
        add(out, "A2", a2, f);
        add(out, "B", b, f);
        return out;
    }

    private static void add(List<Object> out, String side, Observations o, Finding f) {
        if (o == null) {
            return;
        }
        boolean testLevel = "test".equals(f.category()) || "test-class".equals(f.category());
        Observations.Ref ref = testLevel ? o.outcomeRefs().get(f.testId()) : o.exchangeRefs().get(f.key());
        if (ref == null) {
            return;
        }
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("side", side);
        e.put("run", o.runHash());
        e.put("line", new Json.Num(Long.toString(ref.line())));
        e.put("seq", new Json.Num(Long.toString(ref.seq())));
        e.put("record", ref.record());
        out.add(e);
    }

    /** sha256 of one JSONL line's content (UTF-8, without the line terminator), prefixed "sha256:". */
    static String lineHash(String line) {
        return "sha256:" + sha256(line.getBytes(StandardCharsets.UTF_8));
    }

    static String sha256(byte[] bytes) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(bytes);
            StringBuilder sb = new StringBuilder(d.length * 2);
            for (byte x : d) {
                sb.append(Character.forDigit((x >> 4) & 0xF, 16)).append(Character.forDigit(x & 0xF, 16));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String str(String s) {
        return s == null ? "" : s;
    }
}
