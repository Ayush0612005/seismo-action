package dev.seismo.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

/** F3: uncovered endpoints grouped by controller. */
class UncoveredTest {

    static final Path GOLDEN_B = Path.of("src/test/resources/protocol/golden/v1/B");

    @Test
    void goldenGroupsCoverExactlyTheUncoveredEndpoints() throws Exception {
        Observations b = Observations.load(GOLDEN_B);
        Map<String, List<String>> g = Uncovered.byController(b);
        int sum = g.values().stream().mapToInt(List::size).sum();
        assertEquals(Report.uncovered(b).size(), sum, g.toString());
        assertFalse(g.containsKey(Uncovered.UNKNOWN), "the golden mappings name their handlers: " + g);
        List<Integer> sizes = new ArrayList<>();
        g.values().forEach(l -> sizes.add(l.size()));
        for (int i = 1; i < sizes.size(); i++) {
            assertTrue(sizes.get(i - 1) >= sizes.get(i), "largest group first: " + g);
        }
    }

    @Test
    void neverCalledWording() {
        assertEquals("15 of 93 endpoints are never called by your tests", Uncovered.neverCalled(93, 78));
        assertEquals("1 of 4 endpoints is never called by your tests", Uncovered.neverCalled(4, 3));
        assertEquals("0 of 4 endpoints are never called by your tests", Uncovered.neverCalled(4, 4));
        assertNull(Uncovered.neverCalled(0, 0));
        assertNull(Uncovered.neverCalled(3, 4));
    }

    private static Map<String, Object> root() {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("coverage", Map.of("registeredEndpoints", new Json.Num("93"), "exercisedEndpointsCandidate",
                new Json.Num("78")));
        root.put("uncoveredByController", List.of(
                Map.of("controller", "OwnerController", "endpoints", List.of("GET /a", "GET /b", "GET /c")),
                Map.of("controller", "Vet<script>Controller", "endpoints", List.of("GET /v")),
                Map.of("controller", Uncovered.UNKNOWN, "endpoints", List.of("GET /x"))));
        return root;
    }

    @Test
    void checkSummaryAndCommentNameTheLargestGroupsSafely() {
        String check = CheckCommand.coverage(root());
        assertTrue(check.contains("15 of 93 endpoints are never called by your tests; most in OwnerController (3), "
                + "VetscriptController (1)."), check);
        assertFalse(check.contains("<"), check);
        String comment = CommentCommand.coverageLine(root());
        assertTrue(comment.contains("(most in `OwnerController` (3), `VetscriptController` (1))."), comment);
        assertFalse(comment.contains("not recorded"), comment);
    }

    @Test
    void reportHtmlGroupsByController() {
        Map<String, Object> root = root();
        root.put("uncovered", List.of("GET /a", "GET /b", "GET /c", "GET /v", "GET /x"));
        String html = ReportHtml.render(root);
        assertTrue(html.contains("15 of 93 endpoints are never called by your tests"), html);
        assertTrue(html.contains("<code>OwnerController</code>: 3 endpoint(s)"), html);
        assertTrue(html.contains(ReportHtml.esc("Vet<script>Controller")), "escaped");
    }

    /**
     * F3 acceptance, local only: on every saved side B under {@code -Dseismo.corpus=<dir>} (normally {@code runs/}),
     * the groups add up to registered minus exercised endpoints.
     */
    @Test
    void corpusGroupsAddUp() throws Exception {
        String dir = System.getProperty("seismo.corpus");
        Assumptions.assumeTrue(dir != null && !dir.isBlank(), "set -Dseismo.corpus=<dir> to run");
        List<Path> sides;
        try (Stream<Path> s = Files.walk(Path.of(dir))) {
            sides = s.filter(p -> p.getFileName().toString().equals("observations.jsonl")
                    && p.getParent().getFileName().toString().equals("B")).map(Path::getParent).toList();
        }
        int checked = 0;
        int unknown = 0;
        for (Path side : sides) {
            Observations b;
            try {
                b = Observations.load(side);
            } catch (Exception e) {
                continue; // corrupt or truncated sides are covered by the reader tests
            }
            int expected = b.endpoints().size() - (int) b.endpoints().stream().filter(b.exercised()::contains).count();
            Map<String, List<String>> g = Uncovered.byController(b);
            assertEquals(expected, g.values().stream().mapToInt(List::size).sum(), side.toString());
            unknown += g.getOrDefault(Uncovered.UNKNOWN, List.of()).size();
            checked++;
        }
        System.out.println("[F3 corpus] " + checked + " sides checked; endpoints without a recorded controller: "
                + unknown);
        assertTrue(checked > 0);
        assertEquals(0, unknown, "every endpoint name comes from a mapping that names its handler");
    }
}
