package dev.seismo.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** F5: cached baseline. */
class BaselineTest {

    static final String MB = "0123456789abcdef0123456789abcdef01234567";

    @TempDir
    Path tmp;

    private static RunCommand.Options opts(String goal, List<String> args) {
        return new RunCommand.Options(Path.of("r"), MB, "A", Path.of("o"), "mvn", goal, args, null, false, true);
    }

    static void copy(Path from, Path to) throws Exception {
        try (Stream<Path> s = Files.walk(from)) {
            for (Path p : (Iterable<Path>) s::iterator) {
                Path t = to.resolve(from.relativize(p).toString());
                if (Files.isDirectory(p)) {
                    Files.createDirectories(t);
                } else {
                    Files.copy(p, t);
                }
            }
        }
    }

    private Path sides(String name) throws Exception {
        Path out = tmp.resolve(name);
        for (String s : List.of("A", "A2", "B")) {
            copy(GoldenV1Test.V1.resolve(s), out.resolve(s));
        }
        return out;
    }

    @Test
    void everyPartOfTheKeyMatters() {
        String k = Baseline.key(MB, "/jdk/21", opts("test", List.of()), true);
        assertEquals(k, Baseline.key(MB, "/jdk/21", opts("test", List.of()), true));
        assertNotEquals(k, Baseline.key(MB.replace('0', '1'), "/jdk/21", opts("test", List.of()), true));
        assertNotEquals(k, Baseline.key(MB, "/jdk/17", opts("test", List.of()), true));
        assertNotEquals(k, Baseline.key(MB, "/jdk/21", opts("verify", List.of()), true));
        assertNotEquals(k, Baseline.key(MB, "/jdk/21", opts("test", List.of("-Pci")), true));
        assertNotEquals(k, Baseline.key(MB, "/jdk/21", opts("test", List.of()), false));
    }

    @Test
    void aCachedBaselineGivesTheSameFindings() throws Exception {
        Path first = sides("first");
        int exit1 = Main.compare(first.resolve("A"), first.resolve("A2"), first.resolve("B"), first, "regression",
                Policy.none(), null);
        String key = Baseline.key(MB, null, opts("test", List.of()), true);
        Path cache = tmp.resolve("cache");
        Baseline.store(cache, key, MB, first, true);

        Path second = tmp.resolve("second");
        copy(GoldenV1Test.V1.resolve("B"), second.resolve("B"));
        assertTrue(Baseline.restore(cache, key, second, true));
        int exit2 = Main.compare(second.resolve("A"), second.resolve("A2"), second.resolve("B"), second,
                "regression", Policy.none(), null);
        assertEquals(exit1, exit2);

        Map<String, Object> f1 = Json.object(Json.parse(Files.readString(first.resolve("findings.json"))));
        Map<String, Object> f2 = Json.object(Json.parse(Files.readString(second.resolve("findings.json"))));
        Map<String, Object> b = Json.object(f2.remove("baseline"));
        assertEquals(Boolean.TRUE, b.get("cached"));
        assertEquals(MB, b.get("mergeBase"));
        assertEquals(Json.write(f1), Json.write(f2), "identical findings apart from the baseline note");
        assertFalse(f1.containsKey("baseline"));
        String md = Files.readString(second.resolve("report.md"), StandardCharsets.UTF_8);
        assertTrue(md.contains("Baseline: cached from 0123456789"), md);
        assertTrue(Files.readString(second.resolve("report.html")).contains("Baseline: cached from 0123456789"));
    }

    @Test
    void aDifferentKeyOrAnIncompleteBaselineIsNotUsed() throws Exception {
        Path first = sides("first");
        String key = Baseline.key(MB, null, opts("test", List.of()), true);
        Path cache = tmp.resolve("cache");
        Baseline.store(cache, key, MB, first, true);
        Path out = tmp.resolve("out");
        Files.createDirectories(out);
        assertFalse(Baseline.restore(cache, Baseline.key(MB, null, opts("verify", List.of()), true), out, true));
        assertFalse(Files.exists(out.resolve("A")), "nothing copied on a key mismatch");
        Files.delete(cache.resolve("A2").resolve("observations.jsonl"));
        assertFalse(Baseline.restore(cache, key, out, true), "A2 missing");
        assertFalse(Baseline.restore(tmp.resolve("none"), key, out, true));
    }

    @Test
    void checkSummaryCountsOnlyTheRunsThatRanAndShowsTheTrend() {
        Map<String, Object> root = new java.util.LinkedHashMap<>();
        root.put("environment", Map.of("A", Map.of("durationSeconds", new Json.Num("600")),
                "B", Map.of("durationSeconds", new Json.Num("90"))));
        root.put("baseline", Map.of("cached", true, "mergeBase", MB, "savedSeconds", new Json.Num("1200")));
        assertEquals("CI time: Seismo's test runs took about 2 min (B only). Baseline: cached from 0123456789 "
                + "(saved 20 min).", CheckCommand.cost(root));
        Map<String, Object> cov = Map.of("exercisedEndpointsBaseline", new Json.Num("4"),
                "exercisedEndpointsCandidate", new Json.Num("5"));
        assertEquals("↑ +1 vs the base", Uncovered.trend(cov));
        assertEquals("↓ −2 vs the base", Uncovered.trend(Map.of("exercisedEndpointsBaseline", new Json.Num("7"),
                "exercisedEndpointsCandidate", new Json.Num("5"))));
        assertEquals(null, Uncovered.trend(Map.of("exercisedEndpointsBaseline", new Json.Num("5"),
                "exercisedEndpointsCandidate", new Json.Num("5"))));
    }
}
