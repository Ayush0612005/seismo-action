package dev.seismo.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.jar.JarFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The packaged {@code seismo.jar} (maven-failsafe, after package): only seismo's own classes and snakeyaml-engine
 * relocated under {@code dev.seismo.shaded}, its license text, and the jar reads {@code .seismo.yml} through the
 * relocated classes (an invalid config exits 3 with file:line:column).
 */
class ShadedJarIT {

    static final Path JAR = Path.of("target", "seismo.jar");

    @TempDir
    Path tmp;

    @Test
    void theJarHoldsOnlySeismoClassesAndTheRelocatedYamlParser() throws Exception {
        List<String> foreign = new ArrayList<>();
        boolean compose = false;
        boolean license = false;
        boolean thirdParty = false;
        try (JarFile jar = new JarFile(JAR.toFile())) {
            for (var e : java.util.Collections.list(jar.entries())) {
                String n = e.getName();
                if (n.endsWith(".class") && !n.startsWith("dev/seismo/")) {
                    foreign.add(n);
                }
                compose |= n.equals("dev/seismo/shaded/snakeyaml/engine/v2/api/lowlevel/Compose.class");
                license |= n.equals("META-INF/LICENSE");
                thirdParty |= n.equals("META-INF/THIRD-PARTY.txt");
            }
        }
        assertEquals(List.of(), foreign, "classes outside dev/seismo");
        assertTrue(compose, "snakeyaml-engine relocated under dev/seismo/shaded");
        assertTrue(license && thirdParty, "license text and third-party notice");
    }

    @Test
    void theJarAppliesAConfigAndRejectsAnInvalidOneWithExit3() throws Exception {
        Path ok = tmp.resolve("ok.yml");
        Files.writeString(ok, "version: 1\nignore:\n  - path: \"$.amount\"\n    reason: format change\n"
                + "  - path: \"$[*].amount\"\n");
        Run good = seismo("compare", "--config", ok.toString(), "--out", tmp.resolve("o1").toString());
        assertEquals(0, good.exit, good.output);
        assertTrue(good.output.contains("No findings left to review; 5 finding(s) ignored or accepted by config."),
                good.output);

        Path bad = tmp.resolve("bad.yml");
        Files.writeString(bad, "version: 1\nignore:\n  - hedaer: vary\n");
        Run r = seismo("compare", "--config", bad.toString(), "--out", tmp.resolve("o2").toString());
        assertEquals(3, r.exit, r.output);
        assertTrue(r.output.contains("seismo: invalid config: bad.yml:3:5: unknown key 'hedaer' in ignore[0]"),
                r.output);
    }

    record Run(int exit, String output) {
    }

    static Run seismo(String... args) throws Exception {
        Path golden = GoldenV1Test.V1;
        List<String> cmd = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-jar", JAR.toString()));
        cmd.addAll(List.of(args));
        cmd.addAll(List.of("--base", golden.resolve("A").toString(), "--base-repeat", golden.resolve("A2").toString(),
                "--candidate", golden.resolve("B").toString()));
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        return new Run(p.waitFor(), out);
    }
}
