package dev.seismo.capture;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class JsonTest {

    @Test
    void escapesControlCharactersQuotesAndLineSeparators() {
        String json = Json.object().put("s", "a\"b\\c\nd\u0001e ").end();
        assertEquals("{\"s\":\"a\\\"b\\\\c\\nd\\u0001e\\u2028\"}", json);
    }

    @Test
    void writesNullsNumbersBooleansArraysAndHeaders() {
        Map<String, List<String>> h = new LinkedHashMap<>();
        h.put("Content-Type", List.of("application/json"));
        String json = Json.object()
                .put("n", (String) null)
                .put("i", 42)
                .put("b", true)
                .strings("a", List.of("x", "y"))
                .headers("h", h)
                .raw("r", null)
                .end();
        assertEquals("{\"n\":null,\"i\":42,\"b\":true,\"a\":[\"x\",\"y\"],"
                + "\"h\":{\"Content-Type\":[\"application/json\"]},\"r\":null}", json);
    }
}
