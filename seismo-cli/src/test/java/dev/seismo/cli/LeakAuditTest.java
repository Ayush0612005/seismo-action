package dev.seismo.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The leak audit (step 2d) finds each kind of secret, does not flag ordinary report text, and runs on our own output. */
class LeakAuditTest {

    @TempDir
    Path tmp;

    // assembled at run time, so the repository holds no token-shaped strings
    static final String JWT = "eyJ" + "hbGciOiJIUzI1NiJ9" + "." + "eyJzdWIiOiJ4In0" + "." + "c2lnbmF0dXJl";
    static final String GH = "gh" + "p_" + "a".repeat(36);
    static final String AWS = "AK" + "IA" + "ABCDEFGHIJKLMNOP";
    static final String KEY = "-----BEGIN " + "RSA PRIVATE KEY-----";

    static Set<String> kinds(List<LeakAudit.Hit> hits) {
        return hits.stream().map(LeakAudit.Hit::kind).collect(Collectors.toSet());
    }

    @Test
    void everyKindIsFound() {
        String text = String.join("\n", "token " + JWT, "Authorization: Bearer abcdefghijklmnop123", GH, AWS, KEY,
                "mail jane.doe@example.com", "json jane\\u0040example.org");
        List<LeakAudit.Hit> hits = LeakAudit.scan("report.md", text);
        assertEquals(Set.of("JWT", "bearer token", "GitHub token", "AWS access key", "private key", "e-mail address"),
                kinds(hits));
        assertEquals(2, hits.stream().filter(h -> h.kind().equals("e-mail address")).count(), "also JSON-escaped");
        for (LeakAudit.Hit h : hits) {
            assertTrue(h.start().length() <= 6, "a hit never prints the secret: " + h);
        }
    }

    @Test
    void ordinaryReportTextIsNotAHit() {
        String text = String.join("\n", "\"Bearer error=\\\"invalid_token\\\", error_description=\\\"Jwt expired\\\"\"",
                "\"Bearer resource_metadata=\\\"http://localhost/.well-known/oauth-protected-resource\\\"\"",
                "Bearer realm=\"api\"", "\"after\": \"\\\"Bearer resource_metadata=\\\\\\\"http://localhost/\\\\\\\"\\\"\"", "\"Bearer <redacted>\"", "GET /api/users/{login}", "@octocat in a code span",
                "version 1.2.3, sha256:abcdef0123456789, 2026-12-04T14:04:05Z");
        assertEquals(List.of(), LeakAudit.scan("report.md", text));
    }

    @Test
    void aSensitiveFieldWithAnUnredactedValueIsAHit() {
        Map<String, Object> ok = ReportHtmlTest.finding("changed", "header", "GET /a", "authorization",
                "\"<redacted>\"", "\"<redacted>\"");
        Map<String, Object> bad = ReportHtmlTest.finding("changed", "body", "GET /a", "$.user.password", "\"<redacted>\"",
                "\"hunter2\"");
        String json = Json.write(ReportHtmlTest.root(List.of(ok, bad)));
        List<LeakAudit.Hit> hits = LeakAudit.sensitiveValues(json);
        assertEquals(1, hits.size(), hits.toString());
        assertTrue(hits.get(0).kind().startsWith("unredacted $.user.password"), hits.toString());
        assertFalse(hits.get(0).toString().contains("hunter2"));
    }

    @Test
    void seismosOwnOutputOnTheGoldenArtifactsHasNoHit() throws Exception {
        Path out = tmp.resolve("out");
        Main.compare(GoldenV1Test.V1.resolve("A"), GoldenV1Test.V1.resolve("A2"), GoldenV1Test.V1.resolve("B"), out,
                "regression");
        Files.writeString(out.resolve("comment.md"),
                CommentCommand.render(Json.object(Json.parse(Files.readString(out.resolve("findings.json")))), null,
                        60_000));
        assertEquals(List.of(), LeakAudit.audit(out));
        assertEquals(0, Main.run(new String[] {"audit", "--out", out.toString()}));
        Files.writeString(out.resolve("report.md"), "leak " + JWT);
        assertEquals(1, Main.run(new String[] {"audit", "--out", out.toString()}));
    }
}
