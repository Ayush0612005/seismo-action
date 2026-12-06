package dev.seismo.cli;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Cached baseline (F5, D40): the base runs A and A′ depend only on the merge-base commit and how they are run, so they
 * are stored once and reused by every comparison against the same merge-base. {@code <dir>/baseline.json} holds the
 * key; a stored baseline is used only when its key equals the current one exactly, and a base build that failed is
 * never stored. The key covers what changes the observations: the merge-base, the Seismo version, the base JDK (its
 * home, which names the version on hosted runners), the Maven goal and arguments, and whether A′ is run. The Action
 * adds the runner image to its cache key.
 */
final class Baseline {

    static final String FILE = "baseline.json";
    /** Written into the output folder of a comparison that used a cached baseline (read by {@link Main#compare}). */
    static final String USED = "baseline-used.json";

    private Baseline() {
    }

    static String key(String mergeBase, String javaHome, RunCommand.Options o, boolean repeat) {
        String canonical = String.join("\n", "seismo.baseline/v1", mergeBase, Main.VERSION,
                javaHome == null ? "" : javaHome, o.goal(), String.join(" ", o.mavenArgs()), Boolean.toString(repeat));
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Copies a stored baseline with this key into {@code out} (A, and A2 when {@code repeat}) and records
     * {@link #USED}; false (nothing copied) when there is none, or it does not match or is incomplete.
     */
    static boolean restore(Path dir, String key, Path out, boolean repeat) throws IOException {
        Path meta = dir.resolve(FILE);
        if (!Files.isRegularFile(meta)) {
            return false;
        }
        Map<String, Object> m;
        try {
            m = Json.object(Json.parse(Files.readString(meta, StandardCharsets.UTF_8)));
        } catch (RuntimeException e) {
            return false;
        }
        if (m == null || !key.equals(m.get("key"))) {
            return false;
        }
        for (String side : repeat ? List.of("A", "A2") : List.of("A")) {
            if (!Files.isRegularFile(dir.resolve(side).resolve("observations.jsonl"))
                    || !Files.isRegularFile(dir.resolve(side).resolve("manifest.json"))) {
                return false;
            }
        }
        for (String side : repeat ? List.of("A", "A2") : List.of("A")) {
            FileUtil.deleteTree(out.resolve(side));
            copyTree(dir.resolve(side), out.resolve(side));
        }
        Map<String, Object> used = new LinkedHashMap<>();
        used.put("cached", true);
        used.put("mergeBase", m.get("mergeBase"));
        used.put("savedSeconds", m.get("savedSeconds"));
        Files.writeString(out.resolve(USED), Json.pretty(used), StandardCharsets.UTF_8);
        return true;
    }

    /** Stores A (and A2) of {@code out} under {@code dir} with this key, replacing what was there. */
    static void store(Path dir, String key, String mergeBase, Path out, boolean repeat) throws IOException {
        FileUtil.deleteTree(dir);
        Files.createDirectories(dir);
        long saved = 0;
        for (String side : repeat ? List.of("A", "A2") : List.of("A")) {
            copyTree(out.resolve(side), dir.resolve(side));
            saved += seconds(out.resolve(side));
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("schema", "seismo.baseline/v1");
        m.put("key", key);
        m.put("mergeBase", mergeBase);
        m.put("seismo", Main.VERSION);
        m.put("savedSeconds", new Json.Num(Long.toString(saved)));
        Files.writeString(dir.resolve(FILE), Json.pretty(m), StandardCharsets.UTF_8);
    }

    /** A side's run time from its manifest, 0 when not recorded. */
    static long seconds(Path side) {
        try {
            Map<String, Object> man = Json.object(Json.parse(Files.readString(side.resolve("manifest.json"),
                    StandardCharsets.UTF_8)));
            return man != null && man.get("durationSeconds") instanceof Json.Num n ? Long.parseLong(n.text()) : 0;
        } catch (IOException | RuntimeException e) {
            return 0;
        }
    }

    /** "Baseline: cached from 1a2b3c4d5e (saved 14 min)", from findings.json {@code baseline}, or null. */
    static String line(Map<String, Object> root) {
        Map<String, Object> b = Json.object(root.get("baseline"));
        if (b == null || !Boolean.TRUE.equals(b.get("cached"))) {
            return null;
        }
        String sha = Json.str(b, "mergeBase");
        String from = sha == null ? "" : " from " + sha.replaceAll("[^0-9a-f]", "").substring(0,
                Math.min(10, sha.replaceAll("[^0-9a-f]", "").length()));
        long s = b.get("savedSeconds") instanceof Json.Num n ? Long.parseLong(n.text()) : 0;
        String saved = s <= 0 ? "" : " (saved " + (s < 120 ? s + " s" : Math.round(s / 60.0) + " min") + ")";
        return "Baseline: cached" + from + saved;
    }

    private static void copyTree(Path from, Path to) throws IOException {
        try (Stream<Path> s = Files.walk(from)) {
            for (Path p : (Iterable<Path>) s::iterator) {
                Path t = to.resolve(from.relativize(p).toString());
                if (Files.isDirectory(p)) {
                    Files.createDirectories(t);
                } else {
                    Files.copy(p, t, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }
}
