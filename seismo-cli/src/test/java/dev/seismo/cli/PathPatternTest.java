package dev.seismo.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** The path and endpoint pattern syntax of .seismo.yml, as documented in docs/architecture.md. */
class PathPatternTest {

    @Test
    void elementWildcardMatchesEveryIndex() {
        PathPattern p = PathPattern.parse("$.items[*].id");
        assertTrue(p.matchesAtOrBelow("$.items[0].id"));
        assertTrue(p.matchesAtOrBelow("$.items[17].id"));
        assertFalse(p.matchesAtOrBelow("$.items[0].name"));
        assertFalse(p.matchesAtOrBelow("$.items.id"), "[*] matches elements, not members");
        assertFalse(p.matchesAtOrBelow("$.other[0].id"));
    }

    @Test
    void aPatternMatchesAtItsPathAndBelowButNotAbove() {
        PathPattern p = PathPattern.parse("$.meta");
        assertTrue(p.matchesAtOrBelow("$.meta"));
        assertTrue(p.matchesAtOrBelow("$.meta.page.size"));
        assertTrue(p.matchesAtOrBelow("$.meta[3]"));
        assertFalse(p.matchesAtOrBelow("$"), "a finding on the whole body is wider than the rule");
        assertFalse(p.matchesAtOrBelow("$.metadata"));
        assertTrue(PathPattern.parse("$").matchesAtOrBelow("$.anything[0]"));
    }

    @Test
    void exactMatchIsForArrayRules() {
        PathPattern p = PathPattern.parse("$[*].roles");
        assertTrue(p.matchesExactly("$[2].roles"));
        assertFalse(p.matchesExactly("$[2].roles[0]"));
        assertTrue(PathPattern.parse("$").matchesExactly("$"));
    }

    @Test
    void memberWildcardIndexAndQuotedNames() {
        assertTrue(PathPattern.parse("$.*.id").matchesAtOrBelow("$.user.id"));
        assertFalse(PathPattern.parse("$.*.id").matchesAtOrBelow("$[0].id"), ".* matches members, not elements");
        assertTrue(PathPattern.parse("$.items[2]").matchesAtOrBelow("$.items[2].x"));
        assertFalse(PathPattern.parse("$.items[2]").matchesAtOrBelow("$.items[3]"));
        assertTrue(PathPattern.parse("$['content-type'].x").matchesAtOrBelow("$['content-type'].x"));
        assertTrue(PathPattern.parse("$['it\\'s']").matchesAtOrBelow("$['it\\'s']"));
    }

    @Test
    void invalidPatternsAreRejectedWithTheProblem() {
        for (String bad : new String[] {"items", "$.", "$..a", "$[", "$[-1]", "$[x]", "$.a b", "$['open"}) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> PathPattern.parse(bad),
                    bad);
            assertFalse(e.getMessage().isBlank(), bad);
        }
        assertEquals(null, PathPattern.concrete("$.a[*]"), "wildcards only in patterns");
    }

    @Test
    void endpointPatterns() {
        EndpointPattern exact = EndpointPattern.parse("GET /api/authorities");
        assertTrue(exact.matches("GET /api/authorities"));
        assertFalse(exact.matches("POST /api/authorities"));
        assertFalse(exact.matches("GET /api/authorities/{id}"));
        assertTrue(EndpointPattern.parse("GET /api/authenticate").matches("GET UNMATCHED /api/authenticate"));
        EndpointPattern one = EndpointPattern.parse("* /api/*/{id}");
        assertTrue(one.matches("DELETE /api/users/{id}"));
        assertFalse(one.matches("GET /api/a/b/{id}"), "* stays within one segment");
        assertTrue(EndpointPattern.parse("get /api/**").matches("GET /api/a/b/{id}"));
        assertFalse(EndpointPattern.parse("GET /api/**").matches(null));
        for (String bad : new String[] {"/api/x", "GET api/x", "G-T /x", "GET /a b"}) {
            assertThrows(IllegalArgumentException.class, () -> EndpointPattern.parse(bad), bad);
        }
    }
}
