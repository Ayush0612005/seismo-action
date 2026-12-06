package dev.seismo.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.seismo.cli.ProtocolSchemas.Doc;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Step 1c: the frozen v1 golden artifacts (src/test/resources/protocol/golden, see its README) must stay readable by
 * every future build: through the published schemas and through {@code compare} and {@code show}.
 */
class GoldenV1Test {

    static final Path GOLDEN = Path.of("src", "test", "resources", "protocol", "golden");
    static final Path V1 = GOLDEN.resolve("v1");
    static final Path EARLY = GOLDEN.resolve("v1-early");

    @TempDir
    Path tmp;

    @Test
    void goldenFilesAreByteForByteUnchanged() throws Exception {
        for (Path set : List.of(V1, EARLY)) {
            Map<String, String> listed = new TreeMap<>();
            for (String l : Files.readAllLines(set.resolve("SHA256SUMS"), StandardCharsets.UTF_8)) {
                if (!l.isBlank()) {
                    listed.put(l.substring(66), l.substring(0, 64));
                }
            }
            Map<String, String> present = new TreeMap<>();
            try (Stream<Path> s = Files.walk(set)) {
                for (Path p : s.filter(Files::isRegularFile).toList()) {
                    String rel = set.relativize(p).toString().replace('\\', '/');
                    if (!rel.equals("SHA256SUMS")) {
                        present.put(rel, Evidence.sha256(Files.readAllBytes(p)));
                    }
                }
            }
            assertEquals(listed, present, set + ": golden files must never change; add a new set instead");
        }
    }

    @Test
    void goldenArtifactsSatisfyThePublishedSchemas() throws Exception {
        int records = 0;
        for (Path set : List.of(V1, EARLY)) {
            for (String side : List.of("A", "A2", "B")) {
                for (String line : Files.readAllLines(set.resolve(side).resolve("observations.jsonl"))) {
                    records++;
                    assertEquals(List.of(), ProtocolSchemas.errors(ProtocolSchemas.lenient(Doc.OBSERVATION), line),
                            set + "/" + side + ": " + line);
                }
                String man = Files.readString(set.resolve(side).resolve("manifest.json"));
                assertEquals(List.of(), ProtocolSchemas.errors(ProtocolSchemas.lenient(Doc.MANIFEST), man), set + side);
            }
            String findings = Files.readString(set.resolve("findings.json"));
            assertEquals(List.of(), ProtocolSchemas.errors(ProtocolSchemas.lenient(Doc.FINDINGS), findings), set + "");
        }
        assertEquals(2 * 3 * 83, records);
    }

    @Test
    void compareReadsGoldenV1AndFindsEveryFrozenFindingAgain() throws Exception {
        Map<String, Object> frozen = json(V1.resolve("findings.json"));
        Path out = tmp.resolve("v1");
        int exit = Main.compare(V1.resolve("A"), V1.resolve("A2"), V1.resolve("B"), out, "regression");
        assertEquals(Json.integer(frozen, "exitCode", -1), exit);
        Set<String> now = new TreeSet<>();
        for (Map<String, Object> f : findings(json(out.resolve("findings.json")))) {
            now.add((String) f.get("id"));
        }
        List<Map<String, Object>> was = findings(frozen);
        assertEquals(5, was.size());
        for (Map<String, Object> f : was) {
            assertTrue(now.contains((String) f.get("id")), f.get("id") + " no longer found; now " + now);
        }
    }

    @Test
    void showVerifiesEveryFrozenFindingAgainstTheGoldenSides() throws Exception {
        for (Map<String, Object> f : findings(json(V1.resolve("findings.json")))) {
            Shown s = show("--out", V1.toString(), "--id", (String) f.get("id"));
            assertEquals(0, s.exit(), s.text());
            assertTrue(s.text().contains("all references match"), s.text());
            assertFalse(s.text().contains("MISMATCH"), s.text());
        }
    }

    @Test
    void compareReadsV1EarlyArtifactsWithoutTheLaterFields() throws Exception {
        Path out = tmp.resolve("early");
        int exit = Main.compare(EARLY.resolve("A"), EARLY.resolve("A2"), EARLY.resolve("B"), out, "regression");
        assertEquals(Json.integer(json(EARLY.resolve("findings.json")), "exitCode", -1), exit);
        assertEquals(identities(json(EARLY.resolve("findings.json"))), identities(json(out.resolve("findings.json"))));
    }

    @Test
    void showOnV1EarlyFindingsWithoutIdsIsAClearUsageError() {
        Args.UsageException e = assertThrows(Args.UsageException.class,
                () -> show("--out", EARLY.toString(), "--id", "f-303fb8f7134eb831"));
        assertTrue(e.getMessage().contains("no finding with id"), e.getMessage());
    }

    // ------------------------------------------------------------------ helpers

    record Shown(int exit, String text) {
    }

    static Shown show(String... args) throws Exception {
        PrintStream old = System.out;
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        System.setOut(new PrintStream(buf, true, StandardCharsets.UTF_8));
        try {
            String[] argv = new String[args.length + 1];
            argv[0] = "show";
            System.arraycopy(args, 0, argv, 1, args.length);
            int code = ShowCommand.run(new Args(argv, 1));
            return new Shown(code, buf.toString(StandardCharsets.UTF_8));
        } finally {
            System.setOut(old);
        }
    }

    static Map<String, Object> json(Path p) throws Exception {
        return Json.object(Json.parse(Files.readString(p, StandardCharsets.UTF_8)));
    }

    static List<Map<String, Object>> findings(Map<String, Object> root) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object o : (List<?>) root.get("findings")) {
            out.add(Json.object(o));
        }
        return out;
    }

    /** What a finding is, without id and evidence: comparable across v1-early and current output. */
    static List<String> identities(Map<String, Object> root) {
        List<String> out = new ArrayList<>();
        for (Map<String, Object> f : findings(root)) {
            out.add(String.join("|", String.valueOf(f.get("label")), String.valueOf(f.get("category")),
                    String.valueOf(f.get("key")), String.valueOf(f.get("path")), String.valueOf(f.get("kind")),
                    String.valueOf(f.get("before")), String.valueOf(f.get("after"))));
        }
        out.sort(null);
        return out;
    }
}
