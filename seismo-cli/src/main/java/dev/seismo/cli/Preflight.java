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

    /** Seismo builds Maven projects with a {@code pom.xml} at the repository root. */
    static void pom(Path repo, String commit) {
        try {
            Proc.output(repo, null, "git", "cat-file", "-e", commit + ":pom.xml");
        } catch (IOException e) {
            throw new Args.UsageException("no pom.xml at the repository root on " + shortSha(commit)
                    + " (Seismo supports Maven projects only; Gradle is not supported)");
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
