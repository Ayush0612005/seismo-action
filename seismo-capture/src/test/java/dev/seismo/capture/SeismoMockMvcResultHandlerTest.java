package dev.seismo.capture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.ServletException;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.test.web.servlet.setup.StandaloneMockMvcBuilder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.async.DeferredResult;
import org.springframework.web.server.ResponseStatusException;

/**
 * The MockMvc result-handler capture path on its own, together with the servlet filter (duplicate prevention), and
 * for failed and async requests. A real Boot context is in {@link MockMvcCaptureBootContextTest}.
 */
class SeismoMockMvcResultHandlerTest {

    static Path dir;

    @RestController
    static class OrderController {
        @GetMapping("/api/orders/{id}")
        Map<String, Object> order(@PathVariable("id") String id) {
            if (id.equals("404")) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "no order");
            }
            if (id.equals("boom")) {
                throw new IllegalStateException("unhandled");
            }
            return Map.of("id", id, "amount", 12.5);
        }

        @PostMapping("/api/orders")
        Map<String, Object> create(@RequestBody Map<String, Object> body) {
            return Map.of("created", body.get("item"));
        }

        @GetMapping("/api/slow")
        DeferredResult<Map<String, Object>> slow() {
            DeferredResult<Map<String, Object>> r = new DeferredResult<>();
            r.setResult(Map.of("done", true));
            return r;
        }
    }

    @BeforeAll
    static void enableCapture() throws IOException {
        dir = CaptureDir.enable("capture-mockmvc-test");
    }

    @AfterAll
    static void disableCapture() {
        CaptureDir.disable();
    }

    /** MockMvc as Boot builds it with {@code addFilters = false}: no filters, Seismo's handler via alwaysDo. */
    private static MockMvc handlerOnly() {
        return MockMvcBuilders.standaloneSetup(new OrderController())
                .alwaysDo(new SeismoMockMvcResultHandler(1024)).build();
    }

    private static List<String> exchanges(String testMethod) throws IOException {
        return CaptureDir.exchangesOf(dir, testMethod);
    }

    @Test
    void handlerRecordsExchangeWithSameKeyFormatAsTheFilter() throws Exception {
        MockMvc mvc = handlerOnly();
        mvc.perform(get("/api/orders/7").header("Authorization", "Bearer secret-token")).andExpect(status().isOk());
        mvc.perform(get("/api/orders/8")).andExpect(status().isOk());
        mvc.perform(post("/api/orders").contentType(MediaType.APPLICATION_JSON).content("{\"item\":\"book\"}"))
                .andExpect(status().isOk());

        List<String> lines = exchanges("handlerRecordsExchangeWithSameKeyFormatAsTheFilter");
        assertEquals(3, lines.size(), lines.toString());
        String first = lines.get(0);
        assertTrue(first.contains("| GET /api/orders/{id} | 0\""), first);
        assertTrue(lines.get(1).contains("| GET /api/orders/{id} | 1\""), lines.get(1));
        assertTrue(lines.get(2).contains("| POST /api/orders | 0\""), lines.get(2));
        assertTrue(first.contains("\"capture\":\"mockmvc\""), first);
        assertTrue(first.contains("\"transport\":\"mock\""), first);
        assertTrue(first.contains("\"attribution\":\"TEST\""), first);
        assertTrue(first.contains("\"dispatch\":\"REQUEST\""), first);
        assertTrue(first.contains("\"status\":200"), first);
        assertTrue(first.contains("\"Authorization\":[\"<redacted>\"]"), first);
        assertFalse(first.contains("secret-token"), "token must never reach disk");
        assertTrue(first.contains("\\\"amount\\\":12.5"), first);
        assertTrue(lines.get(2).contains("{\\\"item\\\":\\\"book\\\"}"), lines.get(2));
    }

    @Test
    void mockMvcParamsAreRecordedWithSecretValuesRedacted() throws Exception {
        MockMvc mvc = handlerOnly();
        mvc.perform(get("/api/orders/9").param("lastName", "Davis").param("password", "hunter2")
                .param("apiKey", "k-123")).andExpect(status().isOk());
        mvc.perform(get("/api/orders/10")).andExpect(status().isOk());
        List<String> lines = exchanges("mockMvcParamsAreRecordedWithSecretValuesRedacted");
        assertEquals(2, lines.size(), lines.toString());
        String first = lines.get(0);
        assertTrue(first.contains("\"requestParams\":{\"lastName\":[\"Davis\"],\"password\":[\"<redacted>\"],"
                + "\"apiKey\":[\"<redacted>\"]}"), first);
        assertFalse(first.contains("hunter2") || first.contains("k-123"), "secret values never reach disk");
        assertFalse(lines.get(1).contains("requestParams"), "absent when there are no parameters");
    }

    @Test
    void filterAndHandlerTogetherRecordEachExchangeOnce() throws Exception {
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new OrderController())
                .addFilters(new SeismoCaptureFilter(1024))
                .alwaysDo(new SeismoMockMvcResultHandler(1024)).build();
        mvc.perform(get("/api/orders/1")).andExpect(status().isOk());
        mvc.perform(get("/api/orders/1")).andExpect(status().isOk());

        List<String> lines = exchanges("filterAndHandlerTogetherRecordEachExchangeOnce");
        assertEquals(2, lines.size(), lines.toString());
        assertTrue(lines.get(0).contains("| GET /api/orders/{id} | 0\"") && lines.get(0).contains("\"capture\":\"filter\""),
                lines.get(0));
        assertTrue(lines.get(1).contains("| GET /api/orders/{id} | 1\"") && lines.get(1).contains("\"capture\":\"filter\""),
                lines.get(1));
    }

    @Test
    void handledErrorResponseIsRecordedWithItsStatus() throws Exception {
        handlerOnly().perform(get("/api/orders/404")).andExpect(status().isNotFound());
        List<String> lines = exchanges("handledErrorResponseIsRecordedWithItsStatus");
        assertEquals(1, lines.size(), lines.toString());
        assertTrue(lines.get(0).contains("\"status\":404"), lines.get(0));
    }

    @Test
    void requestWhoseExceptionEscapesIsNotRecordedAndTheTestSeesTheSameException() throws Exception {
        MockMvc mvc = handlerOnly();
        ServletException e = assertThrows(ServletException.class, () -> mvc.perform(get("/api/orders/boom")));
        assertInstanceOf(IllegalStateException.class, e.getCause());
        assertEquals(List.of(), exchanges("requestWhoseExceptionEscapesIsNotRecordedAndTheTestSeesTheSameException"),
                "MockMvc runs no result handler here: the call stays unobserved, never invented");
    }

    @Test
    void unmatchedPathIsRecordedAsUnmatched() throws Exception {
        handlerOnly().perform(get("/nope")).andExpect(status().isNotFound());
        List<String> lines = exchanges("unmatchedPathIsRecordedAsUnmatched");
        assertEquals(1, lines.size(), lines.toString());
        assertTrue(lines.get(0).contains("| GET UNMATCHED /nope | 0\""), lines.get(0));
    }

    @Test
    void asyncExchangeIsRecordedOnceWhenTheTestCompletesIt() throws Exception {
        MockMvc mvc = handlerOnly();
        MvcResult started = mvc.perform(get("/api/slow")).andExpect(request().asyncStarted()).andReturn();
        assertEquals(List.of(), exchanges("asyncExchangeIsRecordedOnceWhenTheTestCompletesIt"),
                "nothing recorded while the request is still async");
        mvc.perform(asyncDispatch(started)).andExpect(status().isOk());

        List<String> lines = exchanges("asyncExchangeIsRecordedOnceWhenTheTestCompletesIt");
        assertEquals(1, lines.size(), lines.toString());
        assertTrue(lines.get(0).contains("| GET /api/slow | 0\""), lines.get(0));
        assertTrue(lines.get(0).contains("{\\\"done\\\":true}"), lines.get(0));
    }

    @Test
    void asyncExchangeTheTestNeverCompletesIsNotRecorded() throws Exception {
        handlerOnly().perform(get("/api/slow")).andExpect(request().asyncStarted());
        assertEquals(List.of(), exchanges("asyncExchangeTheTestNeverCompletesIsNotRecorded"));
    }

    @Test
    void handlerNeverThrowsIntoTheTest() {
        MvcResult broken = (MvcResult) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[] {MvcResult.class}, (p, m, a) -> {
                    throw new IllegalStateException("cannot read");
                });
        new SeismoMockMvcResultHandler(1024).handle(broken);
    }

    @Test
    void handlerRecordsNothingWhenCaptureIsOff() throws Exception {
        CaptureDir.disable();
        try {
            StandaloneMockMvcBuilder b = MockMvcBuilders.standaloneSetup(new OrderController());
            b.alwaysDo(new SeismoMockMvcResultHandler(1024)).build().perform(get("/api/orders/1"))
                    .andExpect(status().isOk());
        } finally {
            dir = CaptureDir.enable("capture-mockmvc-test");
        }
        assertEquals(List.of(), exchanges("handlerRecordsNothingWhenCaptureIsOff"));
    }

    @Test
    void eachBootLineImportsOnlyItsOwnAdapter() throws IOException {
        String boot35 = resource("META-INF/spring/org.springframework.boot.test.autoconfigure.web.servlet."
                + "AutoConfigureMockMvc.imports");
        String boot4 = resource("META-INF/spring/org.springframework.boot.webmvc.test.autoconfigure."
                + "AutoConfigureMockMvc.imports");
        assertEquals(List.of(SeismoCaptureConfiguration.class.getName(), SeismoMockMvcCaptureBoot35.class.getName()),
                boot35.lines().toList());
        assertEquals(List.of(SeismoCaptureConfiguration.class.getName(), "dev.seismo.capture.SeismoMockMvcCaptureBoot4"),
                boot4.lines().toList());
        assertTrue(org.springframework.boot.test.autoconfigure.web.servlet.MockMvcBuilderCustomizer.class
                .isAssignableFrom(SeismoMockMvcCaptureBoot35.class));
    }

    @Test
    void boot4AdapterImplementsTheBoot4InterfaceWithoutLoadingIt() throws IOException {
        // The Boot 4 jar is compile-only (not on this test classpath), so check the compiled class file itself.
        byte[] cls = Files.readAllBytes(Path.of("target", "classes", "dev", "seismo", "capture",
                "SeismoMockMvcCaptureBoot4.class"));
        String constants = new String(cls, StandardCharsets.ISO_8859_1);
        assertTrue(constants.contains("org/springframework/boot/webmvc/test/autoconfigure/MockMvcBuilderCustomizer"));
        assertFalse(constants.contains("org/springframework/boot/test/autoconfigure/web/servlet/"));
    }

    private static String resource(String name) throws IOException {
        try (var in = SeismoMockMvcResultHandlerTest.class.getClassLoader().getResourceAsStream(name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
