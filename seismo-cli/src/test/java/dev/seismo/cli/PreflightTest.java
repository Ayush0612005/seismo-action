package dev.seismo.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The mistakes a first-time user makes get one clear line, not "internal error" and a stack trace (polish before
 * outside testers, 5 Dec 2026). All are usage errors, exit 3, before any build starts.
 */
class PreflightTest {

    @TempDir
    Path tmp;

    private String usage(String... argv) {
        Args.UsageException e = assertThrows(Args.UsageException.class, () -> Main.run(argv));
        return e.getMessage();
    }

    private Path repo(boolean withPom) throws Exception {
        Path repo = Files.createDirectories(tmp.resolve(withPom ? "maven" : "gradle"));
        Files.writeString(repo.resolve(withPom ? "pom.xml" : "build.gradle"), "x");
        git(repo, "init", "-q");
        git(repo, "add", "-A");
        git(repo, "-c", "user.name=seismo-test", "-c", "user.email=seismo-test@example.invalid", "-c",
                "commit.gpgsign=false", "commit", "-q", "-m", "x");
        return repo;
    }

    @Test
    void aMissingOrNonGitRepoFolderIsNamed() throws Exception {
        String out = tmp.resolve("out").toString();
        String missing = usage("diff", "--repo", tmp.resolve("nope").toString(), "--base", "a", "--head", "b",
                "--out", out);
        assertTrue(missing.startsWith("--repo: no such folder: "), missing);
        Path plain = Files.createDirectories(tmp.resolve("plain"));
        String notGit = usage("diff", "--repo", plain.toString(), "--base", "a", "--head", "b", "--out", out);
        assertTrue(notGit.startsWith("--repo: not a git repository"), notGit);
    }

    @Test
    void aMisspelledRevisionNamesTheOptionAndTheShallowCloneCause() throws Exception {
        Path repo = repo(true);
        String m = usage("diff", "--repo", repo.toString(), "--base", "nosuchrev", "--head", "HEAD", "--out",
                tmp.resolve("out").toString());
        assertTrue(m.startsWith("--base: no commit named 'nosuchrev'"), m);
        assertTrue(m.contains("fetch-depth: 0"), m);
        String h = usage("diff", "--repo", repo.toString(), "--base", "HEAD", "--head", "nosuchrev", "--out",
                tmp.resolve("out").toString());
        assertTrue(h.startsWith("--head: no commit named 'nosuchrev'"), h);
    }

    @Test
    void aRepositoryWithoutABuildFileIsNamed() throws Exception {
        // F8 (6 Dec 2026): before, a build.gradle repository got "Maven projects only"; Gradle is now supported
        Path repo = Files.createDirectories(tmp.resolve("nobuild"));
        Files.writeString(repo.resolve("README.md"), "x");
        git(repo, "init", "-q");
        git(repo, "add", "-A");
        git(repo, "-c", "user.name=seismo-test", "-c", "user.email=seismo-test@example.invalid", "-c",
                "commit.gpgsign=false", "commit", "-q", "-m", "x");
        String m = usage("diff", "--repo", repo.toString(), "--base", "HEAD", "--head", "HEAD", "--out",
                tmp.resolve("out").toString());
        assertTrue(m.startsWith("no pom.xml, build.gradle(.kts), settings.gradle(.kts), pyproject.toml, "
                + "requirements.txt or setup.py at the repository root on "), m);
        assertFalse(Files.exists(tmp.resolve("out")), "nothing was built or written");
    }

    @Test
    void aGradleBuildWithoutWrapperOrGradleIsAUsageError() throws Exception {
        Path repo = repo(false); // build.gradle, no gradlew
        String m = usage("diff", "--repo", repo.toString(), "--base", "HEAD", "--head", "HEAD", "--out",
                tmp.resolve("out").toString(), "--gradle", tmp.resolve("no-such-gradle").toString());
        assertTrue(m.startsWith("Gradle not found: the project has no gradlew"), m);
    }

    @Test
    void aMavenThatCannotBeStartedIsNamedBeforeAnyBuild() throws Exception {
        Path repo = repo(true);
        String m = usage("run", "--repo", repo.toString(), "--rev", "HEAD", "--label", "A", "--out",
                tmp.resolve("out").toString(), "--mvn", "no-such-maven-xyz");
        assertTrue(m.startsWith("Maven not found: 'no-such-maven-xyz'"), m);
        String j = usage("run", "--repo", repo.toString(), "--rev", "HEAD", "--label", "A", "--out",
                tmp.resolve("out").toString(), "--java-home", tmp.resolve("nojdk").toString());
        assertTrue(j.startsWith("--java-home: no such folder: "), j);
    }

    @Test
    void compareNamesAMissingSideFolderInsteadOfBlamingTheTests() {
        String m = usage("compare", "--base", tmp.resolve("A").toString(), "--candidate",
                tmp.resolve("B").toString(), "--out", tmp.resolve("out").toString());
        assertTrue(m.startsWith("--base: no such folder: "), m);
    }

    @Test
    void aMissingCaptureJarSaysHowToInstallItInsteadOfBeingInconclusive() {
        String v = Main.VERSION;
        for (String log : List.of(
                "[ERROR] Failed to execute goal on project x: Could not resolve dependencies for project x: "
                        + "Could not find artifact dev.seismo:seismo-capture:jar:" + v + " in central",
                "[ERROR] ... dev.seismo:seismo-capture:jar:" + v + " was not found in https://repo.maven.apache.org/"
                        + "maven2 during a previous attempt.")) {
            Args.UsageException e = assertThrows(Args.UsageException.class, () -> RunCommand.missingCaptureJar(log));
            assertTrue(e.getMessage().contains("mvn install:install-file -Dfile=seismo-capture-" + v + ".jar"),
                    e.getMessage());
        }
        // any other build failure stays a failed build (inconclusive), as before
        RunCommand.missingCaptureJar("[ERROR] COMPILATION ERROR : cannot find symbol");
        RunCommand.missingCaptureJar("Could not find artifact org.example:other:jar:1.0");
    }

    @Test
    void helpListsTheCommandsAndExitsZero() throws Exception {
        PrintStream old = System.out;
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        System.setOut(new PrintStream(buf, true, StandardCharsets.UTF_8));
        try {
            for (String h : List.of("help", "--help", "-h")) {
                buf.reset();
                assertEquals(0, Main.run(new String[] {h}));
                String text = buf.toString(StandardCharsets.UTF_8);
                assertTrue(text.startsWith("Seismo " + Main.VERSION + ": runs a project's own tests"), text);
                for (String c : List.of("diff ", "doctor ", "compare ", "run ", "show ", "report ", "comment ",
                        "audit ", "Exit codes:")) {
                    assertTrue(text.contains(c), c);
                }
            }
        } finally {
            System.setOut(old);
        }
    }

    private static void git(Path dir, String... args) throws Exception {
        List<String> cmd = new ArrayList<>(List.of("git"));
        cmd.addAll(List.of(args));
        Process p = new ProcessBuilder(cmd).directory(dir.toFile()).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes());
        assertEquals(0, p.waitFor(), out);
    }
}
