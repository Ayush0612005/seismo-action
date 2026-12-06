package dev.seismo.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** F9: {@code seismo audit-report}, the written summary of an upgrade audit, from findings.json only. */
class AuditReportCommandTest {

    @TempDir
    Path tmp;

    private static Json.Num n(long v) {
        return new Json.Num(Long.toString(v));
    }

    static Map<String, Object> upgradeRoot() {
        Map<String, Object> f = ExplainCommandTest.timestampFinding();
        Map<String, Object> f2 = new LinkedHashMap<>(f);
        f2.put("id", "f-1111111111111111");
        f2.put("endpoint", "GET /vets");
        Map<String, Object> accepted = new LinkedHashMap<>(f);
        accepted.put("id", "f-2222222222222222");
        accepted.put("policy", new LinkedHashMap<>(Map.of("action", "accept")));
        Map<String, Object> up = new LinkedHashMap<>();
        up.put("name", "Spring Boot");
        up.put("from", "3.5.7");
        up.put("to", "4.0.2");
        Map<String, Object> dep = new LinkedHashMap<>();
        dep.put("artifact", "tools.jackson.core:jackson-databind:jar");
        dep.put("change", "added 3.0.4");
        Map<String, Object> r = ExplainCommandTest.root(true, new ArrayList<>(List.of(dep)), f);
        r.put("schema", ReportCommand.FINDINGS_V1);
        r.put("tool", "seismo 0.2.0");
        r.put("headline", "Spring Boot 3.5.7 → 4.0.2: $.timestamp format changed on 2 endpoints");
        r.put("upgrades", new ArrayList<>(List.of(up)));
        @SuppressWarnings("unchecked")
        List<Object> fs = (List<Object>) r.get("findings");
        fs.add(f2);
        fs.add(accepted);
        Map<String, Object> noise = new LinkedHashMap<>();
        noise.put("repeatRun", true);
        noise.put("exchangesCompared", n(120));
        noise.put("exchangesDiffering", n(3));
        r.put("noise", noise);
        Map<String, Object> cov = new LinkedHashMap<>();
        cov.put("registeredEndpoints", n(18));
        cov.put("exercisedEndpointsBaseline", n(16));
        cov.put("exercisedEndpointsCandidate", n(17));
        cov.put("percent", new Json.Num("94.4"));
        r.put("coverage", cov);
        Map<String, Object> tests = new LinkedHashMap<>();
        tests.put("baseline", new LinkedHashMap<>(Map.of("total", n(41), "successful", n(41))));
        tests.put("candidate", new LinkedHashMap<>(Map.of("total", n(41), "successful", n(41))));
        r.put("tests", tests);
        Map<String, Object> a = new LinkedHashMap<>();
        a.put("commit", "7ae992a32b391d9d1f4f2dca09e90de60352df0d");
        a.put("springBoot", "3.5.7");
        a.put("gradle", "Gradle 8.11");
        a.put("tests", n(41));
        Map<String, Object> b = new LinkedHashMap<>(a);
        b.put("commit", "38dd9943256fbfa9692f717e680fd5fc3e3e7deb");
        b.put("springBoot", "4.0.2");
        b.put("gradle", "Gradle 9.3.1");
        Map<String, Object> env = new LinkedHashMap<>();
        env.put("A", a);
        env.put("B", b);
        r.put("environment", env);
        Map<String, Object> unc = new LinkedHashMap<>();
        unc.put("controller", "CrashController");
        unc.put("endpoints", new ArrayList<>(List.of("GET /oups")));
        r.put("uncoveredByController", new ArrayList<>(List.of(unc)));
        KnownChanges.annotate(r);
        return r;
    }

    @Test
    void anUpgradeWithFindingsGetsEverySectionAndOneItemPerChange() {
        String md = AuditReportCommand.render(upgradeRoot(), "Acme GmbH", "2026-12-06");
        assertTrue(md.startsWith("# Upgrade audit: Acme GmbH\n\nDate: 2026-12-06. Tool: seismo 0.2.0."), md);
        for (String s : List.of("## 1. Summary", "## 2. What was compared", "## 3. Changes to review",
                "## 4. Recommended next steps", "## 5. What this audit did not check", "## 6. How sure")) {
            assertTrue(md.contains(s), s);
        }
        assertTrue(md.contains("the upgrade Spring Boot 3.5.7 → 4.0.2"), md);
        assertTrue(md.contains("**Result: 1 distinct change(s) to review** (0 test regression(s), 2 potentially "
                + "breaking, 0 other, 0 could not be judged; 2 finding(s) in all)."), md);
        assertTrue(md.contains("Tests passed: 41 of 41 on the base, 41 of 41 on the candidate."), md);
        assertTrue(md.contains("Endpoints called by the tests: 17 of 18 (94.4%), ↑ +1 vs the base."), md);
        assertTrue(md.contains("1 finding(s) are accepted or ignored by the project's `.seismo.yml`"), md);
        // one item for the two endpoints, with the known change as the likely cause
        assertTrue(md.contains("### 3.1 Potentially breaking: body format `$.timestamp`"), md);
        assertFalse(md.contains("### 3.2"), md);
        assertTrue(md.contains("(2 findings)"), md);
        assertTrue(md.contains("**Likely cause:** a documented upgrade change, "
                + KnownChanges.byId("jackson-3-utc-z").title()), md);
        assertTrue(md.contains("  2. Keep the base behavior: add the test assertion"), md);
        assertTrue(md.contains("f-0123456789abcdef, f-1111111111111111"), md);
        assertFalse(md.contains("f-2222222222222222"), "accepted findings are not listed");
        // the Gradle row, short commits
        assertTrue(md.contains("| Gradle | `Gradle 8.11` | `Gradle 9.3.1` |"), md);
        assertTrue(md.contains("`7ae992a32b`"), md);
        assertTrue(md.contains("| `CrashController` | 1 |"), md);
        assertTrue(md.contains("3 of 120 exchanges differed"), md);
        assertTrue(md.contains("decide with the owners of the API's clients"), md);
    }

    @Test
    void anInconclusiveRunListsNoChangesAndSaysToRunAgain() {
        Map<String, Object> r = upgradeRoot();
        Map<String, Object> inc = new LinkedHashMap<>();
        inc.put("code", Inconclusive.CODE_BUILD_FAILED);
        inc.put("side", "B");
        r.put("inconclusive", inc);
        String md = AuditReportCommand.render(r, null, "2026-12-06");
        assertTrue(md.startsWith("# Upgrade audit\n"), md);
        assertTrue(md.contains("**Result: inconclusive.**"), md);
        assertTrue(md.contains("None listed: the comparison is inconclusive."), md);
        assertTrue(md.contains("1. Fix the cause of the inconclusive run"), md);
        assertFalse(md.contains("### 3.1"), md);
    }

    @Test
    void quickModeAndNoFindingsAreSaid() {
        Map<String, Object> r = upgradeRoot();
        r.put("findings", new ArrayList<>());
        r.put("quick", true);
        String md = AuditReportCommand.render(r, null, "2026-12-06");
        assertTrue(md.contains("**Result: no response changes found**"), md);
        assertTrue(md.contains("Do not hand this report over"), md);
    }

    @Test
    void theCommandWritesTheFileThatTheLeakAuditReads() throws Exception {
        Path out = Files.createDirectories(tmp.resolve("out"));
        Files.writeString(out.resolve("findings.json"), Json.pretty(upgradeRoot()), StandardCharsets.UTF_8);
        assertEquals(0, Main.run(new String[] {"audit-report", "--out", out.toString(), "--client", "Acme GmbH",
                "--date", "2026-12-06"}));
        String md = Files.readString(out.resolve(AuditReportCommand.FILE), StandardCharsets.UTF_8);
        assertTrue(md.contains("# Upgrade audit: Acme GmbH"), md);
        assertTrue(LeakAudit.FILES.contains(AuditReportCommand.FILE));
        assertTrue(LeakAudit.audit(out).isEmpty());
        // a token in a value would be caught in the audit report too
        Files.writeString(out.resolve(AuditReportCommand.FILE), md + "\nghp_" + "a".repeat(36) + "\n");
        assertFalse(LeakAudit.audit(out).isEmpty());
    }

    @Test
    void badOptionsAreUsageErrors() throws Exception {
        Path out = Files.createDirectories(tmp.resolve("o"));
        assertThrows(Args.UsageException.class, () -> Main.run(new String[] {"audit-report", "--out", out.toString()}));
        Files.writeString(out.resolve("findings.json"), Json.pretty(upgradeRoot()), StandardCharsets.UTF_8);
        assertThrows(Args.UsageException.class, () -> Main.run(new String[] {"audit-report", "--out", out.toString(),
                "--client", "<script>"}));
        assertThrows(Args.UsageException.class, () -> Main.run(new String[] {"audit-report", "--out", out.toString(),
                "--date", "6 Dec"}));
    }
}
