package dev.seismo.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** {@code seismo doctor} (step 2f). */
class DoctorCommandTest {

    static final Path GOLDEN_A = Path.of("src/test/resources/protocol/golden/v1/A");

    @TempDir
    Path tmp;

    private Path copySide(boolean withExchanges) throws Exception {
        Path side = tmp.resolve("run").resolve("A");
        Files.createDirectories(side);
        Files.copy(GOLDEN_A.resolve("manifest.json"), side.resolve("manifest.json"));
        List<String> lines = Files.readAllLines(GOLDEN_A.resolve("observations.jsonl"), StandardCharsets.UTF_8);
        if (!withExchanges) {
            lines = lines.stream().filter(l -> !l.contains("\"http.exchange\"")).collect(Collectors.toList());
        }
        FileUtil.writeLines(side.resolve("observations.jsonl"), lines);
        return side;
    }

    @Test
    void itsNumbersAreThoseOfTheSideAndItNamesTheCapturePath() throws Exception {
        Path side = copySide(true);
        int code = DoctorCommand.run(new Args(new String[] {"doctor", "--side", side.toString()}, 1));
        assertEquals(0, code);
        Observations a = Observations.load(side);
        String md = Files.readString(side.resolveSibling("doctor.md"), StandardCharsets.UTF_8);
        assertTrue(md.contains("| HTTP exchanges captured | " + a.exchanges().size() + " |"), md);
        assertTrue(md.contains("| Endpoints exercised / registered | " + a.exercised().size() + " / "
                + a.endpoints().size() + " |"), md);
        assertTrue(md.contains("| Capture path (exchange records) | servlet filter 7, MockMvc result handler 4 |"), md);
        assertEquals(Map.of("filter", 7, "mockmvc", 4),
                DoctorCommand.capturePaths(side.resolve("observations.jsonl")));
        assertTrue(md.contains("Test sources were not scanned"), md);
        assertTrue(md.contains("HTTP behavior is observed"), md);
    }

    @Test
    void noExchangesIsReportedAsUncoveredWithExit2() throws Exception {
        Path side = copySide(false);
        int code = DoctorCommand.run(new Args(new String[] {"doctor", "--side", side.toString()}, 1));
        assertEquals(2, code);
        String md = Files.readString(side.resolveSibling("doctor.md"), StandardCharsets.UTF_8);
        assertTrue(md.contains("**Uncovered:**"), md);
        assertTrue(md.contains("| Capture path (exchange records) | none |"), md);
        assertTrue(md.contains("nothing observable"), md);
    }

    @Test
    void theScanFindsBothTestStylesInTestSourcesOnly() throws Exception {
        Path repo = tmp.resolve("repo");
        Files.createDirectories(repo.resolve("src/test/java/x"));
        Files.createDirectories(repo.resolve("src/main/java/x"));
        Files.writeString(repo.resolve("src/test/java/x/StandaloneTest.java"),
                "class StandaloneTest {\n  MockMvc m = MockMvcBuilders.standaloneSetup (new C()).build();\n}\n");
        Files.writeString(repo.resolve("src/test/java/x/NoFiltersTest.java"),
                "@AutoConfigureMockMvc(addFilters=false)\nclass NoFiltersTest {}\n");
        Files.writeString(repo.resolve("src/main/java/x/Main.java"), "// standaloneSetup( in main code\n");
        git(repo, "init", "-q");
        git(repo, "add", "-A");
        git(repo, "-c", "user.name=seismo-test", "-c", "user.email=seismo-test@example.invalid", "-c",
                "commit.gpgsign=false", "commit", "-q", "-m", "x");
        assertEquals(List.of(new DoctorCommand.Hit("src/test/java/x/StandaloneTest.java", 2)),
                DoctorCommand.scan(repo, "HEAD", DoctorCommand.STANDALONE));
        assertEquals(List.of(new DoctorCommand.Hit("src/test/java/x/NoFiltersTest.java", 1)),
                DoctorCommand.scan(repo, "HEAD", DoctorCommand.NO_FILTERS));
        assertEquals(List.of(), DoctorCommand.scan(repo, "HEAD", "noSuchThing[[:space:]]*\\("));
    }

    @Test
    void itWarnsOnTheSampleAppsThatUseStandaloneSetupAndAddFiltersFalse() throws Exception {
        // the step 2f acceptance on our own samples (spikes/e1), read from this repository's committed tree
        Path root = Path.of("..").toAbsolutePath().normalize();
        // the samples stay in the private repository; the public export has no spikes/ (D38)
        org.junit.jupiter.api.Assumptions.assumeTrue(Files.isDirectory(root.resolve("spikes/e1"))
                && Files.exists(root.resolve(".git")), "spikes/e1 samples not in this tree");
        List<String> standalone = new ArrayList<>();
        DoctorCommand.scan(root, "HEAD", DoctorCommand.STANDALONE).forEach(h -> standalone.add(h.path()));
        List<String> noFilters = new ArrayList<>();
        DoctorCommand.scan(root, "HEAD", DoctorCommand.NO_FILTERS).forEach(h -> noFilters.add(h.path()));
        for (String sample : List.of("sample-boot35", "sample-boot4")) {
            String dir = "spikes/e1/" + sample + "/src/test/java/dev/seismo/sample/";
            assertTrue(standalone.contains(dir + "OrderStandaloneTest.java"), standalone.toString());
            assertTrue(noFilters.contains(dir + "OrderNoFiltersTest.java"), noFilters.toString());
        }
        String md = DoctorCommand.markdown(Observations.load(GOLDEN_A), Map.of("filter", 7),
                DoctorCommand.scan(root, "HEAD", DoctorCommand.STANDALONE),
                DoctorCommand.scan(root, "HEAD", DoctorCommand.NO_FILTERS), true);
        assertTrue(md.contains("`standaloneSetup` in ") && md.contains("**uncovered** (D30)"), md);
        assertTrue(md.contains("`addFilters = false` in ") && md.contains("security filters are switched off"), md);
    }

    private static void git(Path dir, String... args) throws Exception {
        List<String> cmd = new ArrayList<>(List.of("git"));
        cmd.addAll(List.of(args));
        Process p = new ProcessBuilder(cmd).directory(dir.toFile()).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes());
        assertEquals(0, p.waitFor(), out);
    }
}
