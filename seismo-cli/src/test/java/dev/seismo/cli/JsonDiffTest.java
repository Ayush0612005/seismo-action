package dev.seismo.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.seismo.cli.JsonDiff.Change;
import dev.seismo.cli.JsonDiff.Kind;
import java.util.List;
import org.junit.jupiter.api.Test;

class JsonDiffTest {

    private static List<Change> diff(String a, String b) {
        return JsonDiff.diff(Json.parse(a), Json.parse(b));
    }

    @Test
    void identicalBodiesHaveNoChanges() {
        assertTrue(diff("{\"a\":1,\"b\":[1,2],\"c\":{\"d\":null}}", "{\"b\":[1,2],\"a\":1,\"c\":{\"d\":null}}")
                .isEmpty());
    }

    @Test
    void timestampValuesAreMaskedButFormatIsCompared() {
        assertTrue(diff("{\"t\":\"2026-01-01T10:00:00.123Z\"}", "{\"t\":\"2027-05-06T11:22:33.456789Z\"}").isEmpty());
        List<Change> c = diff("{\"t\":\"2026-12-02T08:38:16.347+00:00\"}", "{\"t\":\"2026-12-02T08:38:41.011Z\"}");
        assertEquals(1, c.size());
        assertEquals(Kind.FORMAT, c.get(0).kind());
        assertEquals("$.t", c.get(0).path());
    }

    @Test
    void uuidAndEpochMillisAreMasked() {
        assertTrue(diff("{\"id\":\"3f2b6a1e-1d2c-4b5a-9c8d-7e6f5a4b3c2d\",\"at\":1764666000000}",
                "{\"id\":\"9a8b7c6d-5e4f-4a3b-8c2d-1e0f9a8b7c6d\",\"at\":1764669999999}").isEmpty());
    }

    @Test
    void typeRemovalAdditionAndNumberRepresentation() {
        List<Change> c = diff("{\"amount\":12.50,\"price\":12.50,\"gone\":1,\"n\":1}",
                "{\"amount\":\"12.50\",\"price\":12.5,\"new\":true,\"n\":2}");
        assertEquals(List.of(
                        "$.amount TYPE", "$.price FORMAT", "$.gone REMOVED", "$.n VALUE", "$.new ADDED"),
                c.stream().map(x -> x.path() + " " + x.kind()).toList());
    }

    @Test
    void arraysCompareByIndexAndGenericPathDropsIndexes() {
        List<Change> c = diff("{\"items\":[{\"q\":1},{\"q\":2}]}", "{\"items\":[{\"q\":1},{\"q\":3},{\"q\":4}]}");
        assertEquals(2, c.size());
        assertEquals("$.items[1].q", c.get(0).path());
        assertEquals("$.items[*].q", c.get(0).genericPath());
        assertEquals(Kind.ADDED, c.get(1).kind());
    }

    @Test
    void generatedPartsInsideStringsAreMaskedButTheRestCounts() {
        assertTrue(diff("{\"p\":\"/api/labels/4823007530\",\"u\":\"/x/48ac1ad5-76a4-4325-9373-eb7c448ff49d\"}",
                "{\"p\":\"/api/labels/5996523688\",\"u\":\"/x/738ec0ca-199c-4c00-8db0-6c9f546fe992\"}").isEmpty());
        assertEquals(1, diff("{\"p\":\"/api/labels/4823007530\"}", "{\"p\":\"/api/v2/labels/5996523688\"}").size());
        assertEquals(1, diff("{\"n\":\"order 1234\"}", "{\"n\":\"order 1235\"}").size(), "short numbers count");
        assertTrue(diff("{\"m\":\"Jwt expired at 2026-12-02T09:00:01Z\"}", "{\"m\":\"Jwt expired at 2026-12-02T09:05:44Z\"}")
                .isEmpty());
    }

    @Test
    void oddMemberNamesAreQuoted() {
        assertEquals("$['content-type']", diff("{\"content-type\":1}", "{\"content-type\":2}").get(0).path());
    }

    @Test
    void parserKeepsNumberTextAndRejectsGarbage() {
        assertEquals("12.50", Json.parse("12.50").toString());
        assertNull(Json.tryParse("{\"a\":"));
        assertNull(Json.tryParse("<html>"));
    }
}
