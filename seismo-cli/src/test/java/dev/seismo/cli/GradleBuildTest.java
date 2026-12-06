package dev.seismo.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** F8: which build a commit has, and the Gradle init script's contract with {@link RunCommand}. */
class GradleBuildTest {

    @TempDir
    Path tmp;

    private String commit(Path repo, String... files) throws Exception {
        Files.createDirectories(repo);
        if (!Files.exists(repo.resolve(".git"))) {
            Proc.output(repo, null, "git", "init", "-q");
            Proc.output(repo, null, "git", "config", "user.email", "t@example.invalid");
            Proc.output(repo, null, "git", "config", "user.name", "t");
        }
        for (String f : files) {
            Files.writeString(repo.resolve(f), "x\n", StandardCharsets.UTF_8);
            Proc.output(repo, null, "git", "add", f);
        }
        Proc.output(repo, null, "git", "commit", "-q", "--allow-empty", "-m", "c");
        return Proc.output(repo, null, "git", "rev-parse", "HEAD").strip();
    }

    @Test
    void mavenWhenThereIsAPomElseGradleWithAnyRootBuildScript() throws Exception {
        assertEquals(Build.MAVEN, Preflight.build(tmp.resolve("m"), commit(tmp.resolve("m"), "pom.xml")));
        assertEquals(Build.MAVEN, Preflight.build(tmp.resolve("both"),
                commit(tmp.resolve("both"), "pom.xml", "build.gradle")), "a pom.xml wins, as before F8");
        for (String f : Preflight.GRADLE_FILES) {
            Path r = tmp.resolve("g-" + f);
            assertEquals(Build.GRADLE, Preflight.build(r, commit(r, f)), f);
        }
        Path none = tmp.resolve("none");
        String c = commit(none, "README.md");
        Args.UsageException e = assertThrows(Args.UsageException.class, () -> Preflight.build(none, c));
        assertTrue(e.getMessage().contains("Maven, Gradle and Python"), e.getMessage());
    }

    @Test
    void theWrapperIsUsedWhenTheCommitHasOne() throws Exception {
        Path work = Files.createDirectories(tmp.resolve("w"));
        assertEquals("gradle", RunCommand.gradleCommand(work, "gradle"));
        Files.writeString(work.resolve(Proc.windows() ? "gradlew.bat" : "gradlew"), "#!/bin/sh\n");
        assertTrue(RunCommand.gradleCommand(work, "gradle").endsWith(Proc.windows() ? "gradlew.bat" : "gradlew"));
    }

    @Test
    void theInitScriptAddsCaptureToTestsOnlyAndWritesDependencyListLines() throws Exception {
        Path init = tmp.resolve("init.gradle");
        RunCommand.writeInitScript(init);
        String s = Files.readString(init, StandardCharsets.UTF_8);
        for (String must : List.of("SEISMO_CAPTURE_JAR", "SEISMO_CAPTURE_DIR", "SEISMO_DEPS_FILE",
                "SEISMO_DEPS_DIRECT_FILE", "'testRuntimeOnly'", "ignoreFailures = true", "upToDateWhen { false }",
                "cacheIf { false }", "register('seismoDependencies')", "runtimeClasspath", "testRuntimeClasspath")) {
            assertTrue(s.contains(must), must);
        }
        // the lines it writes are read by the same parser as Maven's dependency:list
        Path deps = tmp.resolve("deps.txt");
        Files.writeString(deps, "org.springframework:spring-web:jar:7.0.3:compile\n"
                + "org.junit.jupiter:junit-jupiter-api:jar:5.13.4:test\n", StandardCharsets.UTF_8);
        List<String[]> d = RunCommand.dependencies(deps);
        assertEquals(2, d.size());
        assertEquals("org.springframework:spring-web:jar", d.get(0)[0]);
        assertEquals("7.0.3", d.get(0)[1]);
        assertEquals("test", d.get(1)[2]);
    }

    @Test
    void gradlesJvmLineReadsLikeMavens() {
        // as printed by gradlew --version on the GitHub runner (corpus run 47642358353)
        assertEquals("Java version: 17.0.21.1, vendor: Eclipse Adoptium",
                RunCommand.gradleJava("Launcher JVM:  17.0.21.1 (Eclipse Adoptium 17.0.21.1+2)"));
        assertEquals("Java version: 21.0.9, vendor: Oracle Corporation",
                RunCommand.gradleJava("Launcher JVM:  21.0.9 (Oracle Corporation 21.0.9+7-LTS-338)"));
        assertEquals("Launcher JVM: something else", RunCommand.gradleJava("Launcher JVM:   something  else"));
        assertEquals(null, RunCommand.gradleJava(null));
    }
}
