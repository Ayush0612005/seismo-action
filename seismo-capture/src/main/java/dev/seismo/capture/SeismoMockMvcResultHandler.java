package dev.seismo.capture;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultHandler;
import org.springframework.web.servlet.HandlerMapping;

/**
 * Second capture path, for context-built MockMvc whose servlet filters are switched off
 * ({@code @AutoConfigureMockMvc(addFilters = false)}), where {@link SeismoCaptureFilter} never runs. Registered
 * with {@code alwaysDo} by the Boot-line adapters ({@link SeismoMockMvcCaptureBoot35},
 * {@link SeismoMockMvcCaptureBoot4}), the same mechanism Boot itself uses for {@code print}.
 *
 * <p>MockMvc runs default result handlers on the test thread right after the filter chain and the
 * {@code DispatcherServlet} return, so the handler sees the completed exchange. It only reads the mock request
 * and response, and it never throws into the test.
 *
 * <p>What it does not see, and therefore never records (the endpoint stays uncovered unless another call reaches
 * it): requests whose exception escapes the {@code DispatcherServlet} (MockMvc rethrows before result handlers
 * run), async requests the test never completes with {@code asyncDispatch}, and MockMvc instances built by hand or
 * from a user-defined {@code MockMvcBuilder} bean (Boot's customizers are not applied there).
 */
public final class SeismoMockMvcResultHandler implements ResultHandler {

    private final int maxBodyBytes;

    public SeismoMockMvcResultHandler() {
        this(CaptureSettings.maxBodyBytes());
    }

    SeismoMockMvcResultHandler(int maxBodyBytes) {
        this.maxBodyBytes = maxBodyBytes;
    }

    @Override
    public void handle(MvcResult result) {
        try {
            record(result);
        } catch (RuntimeException | LinkageError e) {
            // Observation must never change the test's outcome; an exchange that cannot be read is not recorded.
        }
    }

    private void record(MvcResult result) {
        ObservationWriter writer = ObservationWriter.global();
        if (writer == null) {
            return;
        }
        MockHttpServletRequest req = result.getRequest();
        if (req.getAttribute(SeismoCaptureFilter.RECORDED_ATTRIBUTE) != null) {
            return; // the servlet filter already wrote this exchange
        }
        if (req.isAsyncStarted()) {
            return; // not complete yet: recorded when the test performs asyncDispatch(...)
        }
        MockHttpServletResponse res = result.getResponse();

        String testId = TestContext.current();
        String attribution = TestContext.attribution().name();
        Object patternAttr = req.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        String pattern = patternAttr == null ? null : patternAttr.toString();
        String method = req.getMethod();
        String endpoint = method + " " + (pattern != null ? pattern : "UNMATCHED " + req.getRequestURI());
        String key = testId == null ? null
                : testId + " | " + endpoint + " | " + TestContext.nextCallIndex(testId, method, endpoint);

        Map<String, List<String>> reqHeaders = new LinkedHashMap<>();
        for (String name : Collections.list(req.getHeaderNames())) {
            reqHeaders.put(name, SeismoCaptureFilter.redact(name, Collections.list(req.getHeaders(name))));
        }
        Map<String, List<String>> resHeaders = new LinkedHashMap<>();
        for (String name : res.getHeaderNames()) {
            resHeaders.put(name, SeismoCaptureFilter.redact(name, res.getHeaders(name)));
        }
        byte[] reqBody = req.getContentAsByteArray();

        String value = SeismoCaptureFilter.exchangeValue(SeismoCaptureFilter.CAPTURE_MOCKMVC, method, pattern,
                endpoint, "REQUEST", req.getRequestURI(), req.getQueryString(), "mock", attribution, res.getStatus(),
                null, reqHeaders,
                SeismoCaptureFilter.body(reqBody == null ? new byte[0] : reqBody, req.getContentType(), maxBodyBytes),
                SeismoCaptureFilter.params(req.getParameterMap()), resHeaders, SeismoCaptureFilter.body(res.getContentAsByteArray(), res.getContentType(), maxBodyBytes));
        req.setAttribute(SeismoCaptureFilter.RECORDED_ATTRIBUTE, Boolean.TRUE);
        writer.write("http.exchange", testId, key, value);
    }
}
