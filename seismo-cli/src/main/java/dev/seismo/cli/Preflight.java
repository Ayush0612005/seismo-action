package dev.seismo.cli;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

/**
 * Checks of what the user gave, before any build: a missing folder, a misspelled revision, a repository without
 * {@code pom.xml} or a Maven that cannot be started are usage errors with one clear line (exit 3), not internal
 * errors with a stack trace. Polish before outside testers (5 Dec 2026).
 */
final class Preflight {

    private Preflight() {
    }

    /** {@code --repo} is an existing folder inside a git work tree. */
    static void repo(Path repo) {
        if (!Files.isDirectory(repo)) {
            throw new Args.UsageException("--repo: no such folder: " + repo);
        }
        try {
            Proc.output(repo, null, "git", "rev-parse", "--git-dir");
        } catch (IOException e) {
            throw new Args.UsageException("--repo: not a git repository (or git is not installed): " + repo);
        }
    }

    /** The full commit id of {@code rev}, or a usage error naming the option it came from. */
    static String commit(Path repo, String rev, String option) {
        try {
            return Proc.output(repo, null, "git", "rev-parse", "--verify", "--quiet", rev + "^{commit}").strip();
        } catch (IOException e) {
            throw new Args.UsageException(option + ": no commit named '" + rev + "' in " + repo
                    + " (misspelled, or not fetched: in GitHub Actions use actions/checkout with fetch-depth: 0)");
        }
    }

    /** The merge base of two commits, or a usage error when the history does not connect them. */
    static String mergeBase(Path repo, String base, String head) {
        try {
            return Proc.output(repo, null, "git", "merge-base", base, head).strip();
        } catch (IOException e) {
            throw new Args.UsageException("no merge base between " + base + " and " + head
                    + " (a shallow clone? in GitHub Actions use actions/checkout with fetch-depth: 0)");
        }
    }

    /** Build files at the repository root that make a Gradle build (F8), Kotlin DSL included. */
    static final java.util.List<String> GRADLE_FILES = java.util.List.of("settings.gradle.kts", "settings.gradle",
            "build.gradle.kts", "build.gradle");
    /** F10 (D42): a Python project, tested with pytest. */
    static final java.util.List<String> PYTHON_FILES = java.util.List.of("pyproject.toml", "requirements.txt",
            "setup.py", "setup.cfg");

    /**
     * The build of {@code commit}: Maven with a root {@code pom.xml} (preferred when both exist, as before F8),
     * else Gradle with a root settings or build script; otherwise a usage error.
     */
    static Build build(Path repo, String commit) {
        if (exists(repo, commit, "pom.xml")) {
            return Build.MAVEN;
        }
        for (String f : GRADLE_FILES) {
            if (exists(repo, commit, f)) {
                return Build.GRADLE;
            }
        }
        for (String f : PYTHON_FILES) {
            if (exists(repo, commit, f)) {
                return Build.PYTHON;
            }
        }
        throw new Args.UsageException("no pom.xml, build.gradle(.kts), settings.gradle(.kts), pyproject.toml, "
                + "requirements.txt or setup.py at the repository root on " + shortSha(commit)
                + " (Seismo supports Maven, Gradle and Python projects)");
    }

    /** The build check alone (diff and warm, before anything runs). */
    static void pom(Path repo, String commit) {
        build(repo, commit);
    }

    private static boolean exists(Path repo, String commit, String file) {
        try {
            Proc.output(repo, null, "git", "cat-file", "-e", commit + ":" + file);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /** {@code --mvn} can be started, and {@code --java-home}, when given, is a folder. */
    static void tools(String mvn, String javaHome) {
        if (javaHome != null && !Files.isDirectory(Path.of(javaHome))) {
            throw new Args.UsageException("--java-home: no such folder: " + javaHome);
        }
        try {
            Process p = new ProcessBuilder(mvn, "-v").redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            if (!p.waitFor(60, TimeUnit.SECONDS)) {
                p.destroyForcibly();
            }
        } catch (IOException e) {
            throw new Args.UsageException("Maven not found: '" + mvn
                    + "' could not be started (put Maven on the PATH, or pass --mvn <path to mvn>)");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** {@code --base}, {@code --candidate} and the like: a folder with a side's files. */
    static void sideFolder(Path dir, String option) {
        if (dir != null && !Files.isDirectory(dir)) {
            throw new Args.UsageException(option + ": no such folder: " + dir);
        }
    }

    private static String shortSha(String sha) {
        return sha.substring(0, Math.min(10, sha.length()));
    }
}
