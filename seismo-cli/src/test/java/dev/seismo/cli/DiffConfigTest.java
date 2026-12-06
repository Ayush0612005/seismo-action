package dev.seismo.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Which .seismo.yml {@code seismo diff} applies: the base commit's, never the head's (step 2a). Uses a scratch git
 * repository; the builds themselves are not run.
 */
class DiffConfigTest {

    @TempDir
    Path repo;

    static final String IGNORE_ALL_ORDERS = "version: 1\nignore:\n  - endpoint: \"* /api/orders/**\"\n";

    @Test
    void noConfigAnywhere() throws Exception {
        String base = commit("README", "x");
        String head = commit("README", "y");
        Policy p = Main.basePolicy(repo, base, head);
        assertEquals(Policy.Status.NONE, p.status);
        assertFalse(p.applied());
    }

    @Test
    void aConfigAddedOnTheHeadOnlyIsNotApplied() throws Exception {
        String base = commit("README", "x");
        String head = commit(SeismoConfig.FILE, IGNORE_ALL_ORDERS);
        Policy p = Main.basePolicy(repo, base, head);
        assertEquals(Policy.Status.HEAD_ONLY, p.status);
        assertFalse(p.applied());
    }

    @Test
    void theBaseConfigIsAppliedWithItsCommit() throws Exception {
        String base = commit(SeismoConfig.FILE, IGNORE_ALL_ORDERS);
        String head = commit("README", "y");
        Policy p = Main.basePolicy(repo, base, head);
        assertEquals(Policy.Status.BASE, p.status);
        assertEquals(base, p.commit);
        assertFalse(p.headDiffers);
        assertEquals(1, p.config.ignore.size());
    }

    @Test
    void aConfigChangedOnTheHeadIsAppliedInItsBaseVersion() throws Exception {
        String base = commit(SeismoConfig.FILE, "version: 1\n");
        String head = commit(SeismoConfig.FILE, IGNORE_ALL_ORDERS);
        Policy p = Main.basePolicy(repo, base, head);
        assertEquals(Policy.Status.BASE, p.status);
        assertTrue(p.headDiffers);
        assertEquals(0, p.config.rules().size(), "the head's rule is not applied");

        Path out = repo.resolve("out");
        int exit = Main.compare(GoldenV1Test.V1.resolve("A"), GoldenV1Test.V1.resolve("A2"),
                GoldenV1Test.V1.resolve("B"), out, "regression", p);
        assertEquals(0, exit);
        String md = Files.readString(out.resolve("report.md"));
        assertTrue(md.contains("Config: `.seismo.yml` from base commit `" + base.substring(0, 10) + "`"), md);
        assertTrue(md.contains("differs on the head. The base version is applied"), md);
        var root = GoldenV1Test.json(out.resolve("findings.json"));
        var config = Json.object(root.get("config"));
        assertEquals("base", config.get("status"));
        assertEquals(base, Json.object(config.get("source")).get("commit"));
        assertEquals(true, config.get("headDiffers"));
        for (var f : GoldenV1Test.findings(root)) {
            assertNull(f.get("policy"));
        }
    }

    @Test
    void anInvalidBaseConfigNamesFileLineColumnAndTheBaseCommit() throws Exception {
        String base = commit(SeismoConfig.FILE, "version: 1\nignore:\n  - hedaer: vary\n");
        String head = commit("README", "y");
        SeismoConfig.ConfigException e = assertThrows(SeismoConfig.ConfigException.class,
                () -> Main.basePolicy(repo, base, head));
        assertEquals(".seismo.yml:3:5: unknown key 'hedaer' in ignore[0] (allowed: endpoint, header, path, reason)"
                + " (as committed on the base, " + base.substring(0, 10) + ")", e.getMessage());
    }

    @Test
    void theExpiryCapCountsFromTheBaseCommitDate() throws Exception {
        String yaml = "version: 1\naccept:\n  - id: f-303fb8f7134eb831\n    reason: r\n    expires: %s\n";
        String base = commitAt(SeismoConfig.FILE, yaml.formatted("2027-06-02"), "2026-12-04T23:30:00+05:30");
        String head = commit("README", "y");
        assertEquals(1, Main.basePolicy(repo, base, head).config.accept.size(), "180 days after 2026-12-04 (UTC)");
        String tooLate = commitAt(SeismoConfig.FILE, yaml.formatted("2027-06-03"), "2026-12-04T23:30:00+05:30");
        String e = assertThrows(SeismoConfig.ConfigException.class, () -> Main.basePolicy(repo, tooLate, head))
                .getMessage();
        assertTrue(e.startsWith(".seismo.yml:5:14: expires 2027-06-03 is more than 180 days after the base commit "
                + "date (2026-12-04)"), e);
    }

    // ------------------------------------------------------------------ helpers

    private String commit(String file, String content) throws Exception {
        return commitAt(file, content, "2026-12-04T10:00:00Z");
    }

    private String commitAt(String file, String content, String date) throws Exception {
        if (!Files.exists(repo.resolve(".git"))) {
            git("init", "-q");
        }
        Files.writeString(repo.resolve(file), content);
        git("add", "-A");
        List<String> cmd = new ArrayList<>(List.of("-c", "user.name=seismo-test", "-c",
                "user.email=seismo-test@example.invalid", "-c", "commit.gpgsign=false", "commit", "-q",
                "--allow-empty", "-m", file));
        git(cmd.toArray(String[]::new), date);
        return git("rev-parse", "HEAD").strip();
    }

    private String git(String... args) throws Exception {
        return git(args, null);
    }

    private String git(String[] args, String date) throws Exception {
        List<String> cmd = new ArrayList<>(List.of("git"));
        cmd.addAll(List.of(args));
        ProcessBuilder pb = new ProcessBuilder(cmd).directory(repo.toFile()).redirectErrorStream(true);
        if (date != null) {
            pb.environment().put("GIT_AUTHOR_DATE", date);
            pb.environment().put("GIT_COMMITTER_DATE", date);
        }
        Process p = pb.start();
        String out = new String(p.getInputStream().readAllBytes());
        assertEquals(0, p.waitFor(), out);
        return out;
    }
}
