package dev.seismo.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** F3: {@code seismo tests --uncovered}. */
class SkeletonsTest {

    private static Map<String, Object> root(String boot) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("environment", Map.of("B", Map.of("springBoot", boot)));
        root.put("uncoveredByController", List.of(
                Map.of("controller", "BookController", "endpoints",
                        List.of("GET /api/stats", "GET /api/books/{id}/summary", "POST /api/books/import")),
                Map.of("controller", "Ev\"il<Controller", "endpoints", List.of("GET /x\"y"))));
        return root;
    }

    @Test
    void runnableTestsOnlyForGetWithoutPathVariables() {
        String src = Skeletons.sources(root("3.5.16"), "demo.library").get("BookControllerUncoveredTest");
        assertTrue(src.startsWith("package demo.library;"), src);
        assertTrue(src.contains("import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;"));
        assertTrue(src.contains("    @Test\n    void get_api_stats() throws Exception {\n        mvc.perform(get(\"/api/stats\"))"),
                src);
        assertTrue(src.contains("// TODO: assert the body"));
        assertTrue(src.contains("    // void get_api_books_by_summary() throws Exception {"), src);
        assertTrue(src.contains("    //     mvc.perform(post(\"/api/books/import\""), src);
        assertEquals(1, src.split("\n    @Test\n", -1).length - 1, "one runnable test");
    }

    @Test
    void boot4UsesTheMovedAnnotation() {
        String src = Skeletons.sources(root("4.2.0"), "").get("BookControllerUncoveredTest");
        assertTrue(src.contains("import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;"));
        assertFalse(src.contains("package "), "default package");
    }

    @Test
    void hostileNamesStayInsideIdentifiersAndLiterals() {
        Map<String, String> s = Skeletons.sources(root("3.5.0"), "");
        assertTrue(s.containsKey("EvilControllerUncoveredTest"), s.keySet().toString());
        String src = s.get("EvilControllerUncoveredTest");
        assertTrue(src.contains("get(\"/x\\\"y\")"), src);
        assertTrue(src.contains("\"GET /xy: status \""), src);
    }

    @Test
    void methodNamesAreUnique() {
        List<String> taken = new ArrayList<>();
        taken.add(Skeletons.methodName("GET", "/a-b", taken));
        taken.add(Skeletons.methodName("GET", "/a_b", taken));
        assertEquals(List.of("get_a_b", "get_a_b_2"), taken);
        assertEquals("get_root", Skeletons.methodName("GET", "/", List.of()));
    }
}
