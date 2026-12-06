package dev.seismo.cli;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

/** Reading committed files and commit dates with git (stdout only, binary-safe). */
final class Git {

    private Git() {
    }

    /** The bytes of {@code path} as committed in {@code commit}, or null if the commit has no such file. */
    static byte[] file(Path repo, String commit, String path) throws IOException {
        Result r = run(repo, "git", "cat-file", "-e", commit + ":" + path);
        if (r.exit != 0) {
            return null;
        }
        r = run(repo, "git", "cat-file", "blob", commit + ":" + path);
        if (r.exit != 0) {
            throw new IOException("git cat-file blob " + commit + ":" + path + " failed");
        }
        return r.stdout;
    }

    /** The committer date of {@code commit} (UTC day). */
    static LocalDate commitDate(Path repo, String commit) throws IOException {
        Result r = run(repo, "git", "show", "-s", "--format=%cI", commit);
        if (r.exit != 0) {
            throw new IOException("git show -s " + commit + " failed");
        }
        return OffsetDateTime.parse(new String(r.stdout, StandardCharsets.UTF_8).strip())
                .atZoneSameInstant(ZoneOffset.UTC).toLocalDate();
    }

    private record Result(int exit, byte[] stdout) {
    }

    private static Result run(Path dir, String... cmd) throws IOException {
        ProcessBuilder pb = new ProcessBuilder(cmd).directory(dir.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD);
        Process p = pb.start();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (InputStream in = p.getInputStream()) {
            in.transferTo(out);
        }
        try {
            return new Result(p.waitFor(), out.toByteArray());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted", e);
        }
    }
}
