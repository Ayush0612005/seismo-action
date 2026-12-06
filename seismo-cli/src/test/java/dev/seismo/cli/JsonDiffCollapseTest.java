package dev.seismo.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.seismo.cli.JsonDiff.Change;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Subtree collapsing: a whole object or array that was emptied, filled or replaced is one change; anything with a
 * member in common is still diffed member by member, so no individual behavior change is hidden.
 */
class JsonDiffCollapseTest {

    private static List<String> diff(String a, String b) {
        return JsonDiff.diff(Json.parse(a), Json.parse(b)).stream()
                .map(c -> c.path() + " " + c.kind() + (c.detail() == null ? "" : " (" + c.detail() + ")")).toList();
    }

    private static List<Change> changes(String a, String b) {
        return JsonDiff.diff(Json.parse(a), Json.parse(b));
    }

    // ------------------------------------------------------------------ collapsed

    @Test
    void nestedObjectEmptiedIsOneRemovalWithEveryFieldNamed() {
        assertEquals(List.of("$.fieldErrors REMOVED (all 4 fields removed; object now empty: address, email, name, phone)"),
                diff("{\"status\":400,\"fieldErrors\":{\"name\":\"blank\",\"email\":\"bad\",\"address\":null,\"phone\":\"x\"}}",
                        "{\"status\":400,\"fieldErrors\":{}}"));
    }

    @Test
    void nestedObjectFilledIsOneAddition() {
        assertEquals(List.of("$.meta ADDED (object was empty; 2 fields added: page, size)"),
                diff("{\"items\":[],\"meta\":{}}", "{\"items\":[],\"meta\":{\"page\":0,\"size\":20}}"));
    }

    @Test
    void wholeObjectMissingOnOneSideWasAlreadyASingleChangeAndStillIs() {
        List<Change> c = changes("{\"id\":1,\"fieldErrors\":{\"name\":\"blank\",\"email\":\"bad\"}}", "{\"id\":1}");
        assertEquals(1, c.size());
        assertEquals("$.fieldErrors", c.get(0).path());
        assertEquals(JsonDiff.Kind.REMOVED, c.get(0).kind());
        assertNull(c.get(0).detail());
        assertEquals(Map.of("name", "blank", "email", "bad"), c.get(0).before(), "the whole subtree is kept as evidence");
    }

    @Test
    void severalNestedLevelsRemovedCollapseAtTheHighestEmptiedObject() {
        assertEquals(List.of("$.a REMOVED (all 2 fields removed; object now empty: b, e)"),
                diff("{\"a\":{\"b\":{\"c\":{\"d\":1}},\"e\":[1,2]},\"k\":1}", "{\"a\":{},\"k\":1}"));
        // the emptied object is deeper: its parent kept a member, so only the deeper object collapses
        assertEquals(List.of("$.a.b REMOVED (all 2 fields removed; object now empty: c, d)"),
                diff("{\"a\":{\"b\":{\"c\":1,\"d\":{\"x\":2}},\"keep\":true}}", "{\"a\":{\"b\":{},\"keep\":true}}"));
    }

    @Test
    void objectWithNoFieldInCommonIsOneReplacementWithBeforeAndAfterIntact() {
        List<Change> c = changes("{\"refreshToken\":null,\"token\":null,\"userActive\":false}",
                "{\"code\":\"ACCOUNT_NOT_ACTIVATED\",\"message\":\"m\",\"retryable\":false,\"status\":401}");
        assertEquals(1, c.size());
        assertEquals("$", c.get(0).path());
        assertEquals(JsonDiff.Kind.REPLACED, c.get(0).kind());
        assertEquals("no field in common; removed 3: refreshToken, token, userActive; added 4: code, message, retryable, "
                + "status", c.get(0).detail());
        assertEquals(3, ((Map<?, ?>) c.get(0).before()).size());
        assertEquals(4, ((Map<?, ?>) c.get(0).after()).size());
    }

    @Test
    void arrayEmptiedOrFilledIsOneChange() {
        assertEquals(List.of("$.tags REMOVED (all 3 elements removed; array now empty)"),
                diff("{\"tags\":[\"a\",\"b\",\"c\"],\"id\":1}", "{\"tags\":[],\"id\":1}"));
        assertEquals(List.of("$.items ADDED (array was empty; 2 elements added)"),
                diff("{\"items\":[]}", "{\"items\":[{\"q\":1},{\"q\":2}]}"));
    }

    @Test
    void nullValuedFieldsCountAsFieldsWhenTheObjectIsEmptied() {
        assertEquals(List.of("$.e REMOVED (all 2 fields removed; object now empty: a, b)"),
                diff("{\"e\":{\"a\":null,\"b\":null}}", "{\"e\":{}}"));
    }

    // ------------------------------------------------------------------ preserved

    @Test
    void oneChildRemovedStaysAnIndividualFinding() {
        assertEquals(List.of("$.e.b REMOVED"), diff("{\"e\":{\"a\":1,\"b\":2}}", "{\"e\":{\"a\":1}}"));
        // a single member is not collapsed either: the member path is already the most precise description
        assertEquals(List.of("$.e.a REMOVED"), diff("{\"e\":{\"a\":1}}", "{\"e\":{}}"));
    }

    @Test
    void restructuredObjectThatKeepsAFieldIsDiffedFieldByField() {
        // OpenCookbook #411: `field` survives, so each removal and addition is a separate, visible change
        assertEquals(List.of("$.fieldErrors[0].code REMOVED", "$.fieldErrors[0].defaultMessage REMOVED",
                        "$.fieldErrors[0].message ADDED"),
                diff("{\"fieldErrors\":[{\"code\":null,\"defaultMessage\":\"must not be blank\",\"field\":\"name\"}]}",
                        "{\"fieldErrors\":[{\"field\":\"name\",\"message\":\"must not be blank\"}]}"));
    }

    @Test
    void unrelatedChangesAtDifferentPlacesStaySeparate() {
        assertEquals(List.of("$.a VALUE", "$.b.c REMOVED", "$.d ADDED"),
                diff("{\"a\":1,\"b\":{\"c\":1,\"keep\":0}}", "{\"a\":2,\"b\":{\"keep\":0},\"d\":true}"));
    }

    @Test
    void mixedAdditionsRemovalsAndModificationsAreNotMerged() {
        assertEquals(List.of("$.user.name VALUE", "$.user.email REMOVED", "$.user.mail ADDED",
                        "$.audit REMOVED (all 2 fields removed; object now empty: by, reason)"),
                diff("{\"user\":{\"id\":1,\"name\":\"a\",\"email\":\"e\"},\"audit\":{\"by\":\"x\",\"reason\":\"y\"}}",
                        "{\"user\":{\"id\":1,\"name\":\"b\",\"mail\":\"e\"},\"audit\":{}}"));
    }

    @Test
    void arraysOfObjectsKeepPerElementDiffsWhenBothSidesHaveElements() {
        assertEquals(List.of("$.items[0].q VALUE", "$.items[1] REMOVED"),
                diff("{\"items\":[{\"q\":1},{\"q\":2}]}", "{\"items\":[{\"q\":3}]}"));
        // an emptied object inside an array element still collapses at its own path
        assertEquals(List.of("$.items[0].opts REMOVED (all 2 fields removed; object now empty: x, y)"),
                diff("{\"items\":[{\"id\":1,\"opts\":{\"x\":1,\"y\":2}}]}", "{\"items\":[{\"id\":1,\"opts\":{}}]}"));
    }

    @Test
    void emptyContainersOnBothSidesAndSingleElementArraysAreUnchanged() {
        assertTrue(diff("{\"a\":{},\"b\":[]}", "{\"a\":{},\"b\":[]}").isEmpty());
        assertEquals(List.of("$.b[0] REMOVED"), diff("{\"b\":[1]}", "{\"b\":[]}"));
    }

    @Test
    void objectBecomingNullIsATypeChangeNotACollapse() {
        assertEquals(List.of("$.e TYPE"), diff("{\"e\":{\"a\":1,\"b\":2}}", "{\"e\":null}"));
    }

    @Test
    void normalizedValuesInsideAPartlyChangedObjectStayEqual() {
        assertEquals(List.of("$.o.gone REMOVED"),
                diff("{\"o\":{\"at\":\"2026-01-01T10:00:00Z\",\"id\":\"3f2b6a1e-1d2c-4b5a-9c8d-7e6f5a4b3c2d\",\"gone\":1}}",
                        "{\"o\":{\"at\":\"2026-02-02T11:00:00Z\",\"id\":\"9a8b7c6d-5e4f-4a3b-8c2d-1e0f9a8b7c6d\"}}"));
    }

    @Test
    void collapsedDetailDoesNotDependOnFieldOrder() {
        List<String> first = diff("{\"e\":{\"b\":1,\"a\":2,\"c\":3}}", "{\"e\":{}}");
        List<String> second = diff("{\"e\":{\"c\":3,\"a\":2,\"b\":1}}", "{\"e\":{}}");
        assertEquals(first, second);
        for (int i = 0; i < 20; i++) {
            assertEquals(first, diff("{\"e\":{\"b\":1,\"a\":2,\"c\":3}}", "{\"e\":{}}"));
        }
    }
}
