package dev.seismo.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.seismo.cli.ProtocolSchemas.Doc;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A header finding end to end (the golden set has body findings only). Fixture
 * {@code src/test/resources/protocol/fixtures/header}: the golden v1 sides plus one synthetic exchange per side, modeled
 * on what a week-2 corpus re-run surfaced (docs/build/step-1.md, addendum). A 401 whose {@code WWW-Authenticate}
 * names an expiry time that differs between A and A′, and to which B adds a {@code resource_metadata} parameter, as
 * Spring Security 7 does.
 *
 * <p>The A vs A′ difference is only the embedded time, so it must be masked, not learned as noise at the header; the B
 * difference must be reported. The week-2 engine (before 34643b7) learned the header as noise and hid it.
 */
class HeaderFindingFixtureTest {

    static final Path FIXTURE = Path.of("src", "test", "resources", "protocol", "fixtures", "header");

    @TempDir
    Path tmp;

    @Test
    void compareReportsTheAddedChallengeParameterAndNotTheExpiryTime() throws Exception {
        Path out = tmp.resolve("out");
        int exit = Main.compare(FIXTURE.resolve("A"), FIXTURE.resolve("A2"), FIXTURE.resolve("B"), out, "regression");
        assertEquals(0, exit);
        Map<String, Object> root = GoldenV1Test.json(out.resolve("findings.json"));
        List<Map<String, Object>> all = GoldenV1Test.findings(root);
        List<Map<String, Object>> headers = all.stream().filter(f -> "header".equals(f.get("category"))).toList();
        assertEquals(1, headers.size(), "" + headers);
        Map<String, Object> h = headers.get(0);
        assertEquals("changed", h.get("label"));
        assertEquals("GET /api/orders", h.get("endpoint"));
        assertEquals("www-authenticate", h.get("path"));
        assertEquals("value", h.get("kind"));
        // before/after are excerpts cut at a fixed length, which here ends before the difference; the full values are
        // checked through show below.
        assertTrue(((String) h.get("before")).startsWith("\"Bearer error="), "" + h.get("before"));
        assertEquals(3, ((List<?>) h.get("evidence")).size(), "evidence for A, A2 and B");

        // The rest of the golden comparison is unchanged: its 5 body findings, and no A vs A′ noise.
        List<Map<String, Object>> golden = GoldenV1Test.findings(GoldenV1Test.json(GoldenV1Test.V1.resolve("findings.json")));
        assertEquals(golden.size() + 1, all.size());
        for (Map<String, Object> g : golden) {
            assertTrue(all.stream().anyMatch(f -> g.get("id").equals(f.get("id"))), g.get("id") + " missing");
        }
        Map<String, Object> noise = Json.object(root.get("noise"));
        assertEquals(12, Json.integer(noise, "exchangesCompared", -1));
        assertEquals(0, Json.integer(noise, "exchangesDiffering", -1), "the expiry time must be masked, not noise");
    }

    @Test
    void showVerifiesTheHeaderFinding() throws Exception {
        Path out = tmp.resolve("out");
        Main.compare(FIXTURE.resolve("A"), FIXTURE.resolve("A2"), FIXTURE.resolve("B"), out, "regression");
        String id = GoldenV1Test.findings(GoldenV1Test.json(out.resolve("findings.json"))).stream()
                .filter(f -> "header".equals(f.get("category"))).findFirst().orElseThrow().get("id").toString();
        GoldenV1Test.Shown s = GoldenV1Test.show("--out", out.toString(), "--id", id,
                "--base", FIXTURE.resolve("A").toString(), "--base-repeat", FIXTURE.resolve("A2").toString(),
                "--candidate", FIXTURE.resolve("B").toString());
        assertEquals(0, s.exit(), s.text());
        assertTrue(s.text().contains("all references match"), s.text());
        assertTrue(s.text().contains("resource_metadata"), s.text());
        assertFalse(s.text().contains("MISMATCH"), s.text());
    }

    @Test
    void fixtureRecordsLookLikeCurrentOutput() throws Exception {
        for (String side : List.of("A", "A2", "B")) {
            for (String line : Files.readAllLines(FIXTURE.resolve(side).resolve("observations.jsonl"))) {
                assertEquals(List.of(), ProtocolSchemas.errors(ProtocolSchemas.strict(Doc.OBSERVATION), line),
                        side + ": " + line);
            }
        }
    }
}
