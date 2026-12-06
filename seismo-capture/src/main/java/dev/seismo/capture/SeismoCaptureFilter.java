package dev.seismo.capture;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.core.Ordered;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.util.ContentCachingRequestWrapper;
import org.springframework.web.util.ContentCachingResponseWrapper;
import org.springframework.web.util.WebUtils;

/**
 * Records every HTTP exchange that reaches the app's servlet filter chain, for real-server tests and for MockMvc
 * built from the application context. Runs first, so it also sees responses produced by security filters.
 *
 * <p>Async requests follow the same pattern as Spring's {@code ShallowEtagHeaderFilter}: the exchange is recorded
 * and the cached body copied to the real response on the last dispatch, not when the first dispatch returns.
 */
public class SeismoCaptureFilter extends OncePerRequestFilter implements Ordered {

    static final String TEST_ID_ATTRIBUTE = SeismoCaptureFilter.class.getName() + ".testId";
    static final String ATTRIBUTION_ATTRIBUTE = SeismoCaptureFilter.class.getName() + ".attribution";
    static final String TRANSPORT_ATTRIBUTE = SeismoCaptureFilter.class.getName() + ".transport";
    static final String ENDPOINT_ATTRIBUTE = SeismoCaptureFilter.class.getName() + ".endpoint";
    static final String KEY_ATTRIBUTE = SeismoCaptureFilter.class.getName() + ".key";
    /**
     * Set on the request once its exchange is written, by this filter or by {@link SeismoMockMvcResultHandler}, so
     * the same exchange is never written twice when both capture paths are active.
     */
    static final String RECORDED_ATTRIBUTE = SeismoCaptureFilter.class.getName() + ".recorded";

    /** Value of an exchange's {@code capture} field: which capture path observed it. */
    static final String CAPTURE_FILTER = "filter";
    static final String CAPTURE_MOCKMVC = "mockmvc";

    /** Header values never written to disk. */
    static final Set<String> REDACTED_HEADERS = Set.of("authorization", "proxy-authorization", "cookie", "set-cookie");
    static final String REDACTED = "<redacted>";

    private final int maxBodyBytes;

    public SeismoCaptureFilter() {
        this(CaptureSettings.maxBodyBytes());
    }

    SeismoCaptureFilter(int maxBodyBytes) {
        this.maxBodyBytes = maxBodyBytes;
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }

    @Override
    protected boolean shouldNotFilterAsyncDispatch() {
        return false;
    }

    /** Error pages (Boot's /error) are rendered in a separate ERROR dispatch after the chain returns. */
    @Override
    protected boolean shouldNotFilterErrorDispatch() {
        return false;
    }

    @Override
    protected void doFilterNestedErrorDispatch(HttpServletRequest request, HttpServletResponse response,
            FilterChain chain) throws ServletException, IOException {
        ObservationWriter writer = ObservationWriter.global();
        if (writer == null) {
            chain.doFilter(request, response);
        } else {
            errorDispatch(writer, request, response, chain);
        }
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        ObservationWriter writer = ObservationWriter.global();
        if (writer == null) {
            chain.doFilter(request, response);
            return;
        }
        if (request.getDispatcherType() == DispatcherType.ERROR) {
            errorDispatch(writer, request, response, chain);
            return;
        }
        if (!isAsyncDispatch(request)) {
            // First dispatch: decide the test now; on a server thread the test may finish before an async reply.
            request.setAttribute(TEST_ID_ATTRIBUTE, TestContext.current());
            request.setAttribute(ATTRIBUTION_ATTRIBUTE, TestContext.attribution().name());
            request.setAttribute(TRANSPORT_ATTRIBUTE, transport(request));
        }
        HttpServletRequest req = WebUtils.getNativeRequest(request, ContentCachingRequestWrapper.class) != null
                ? request : new ContentCachingRequestWrapper(request, maxBodyBytes + 1);
        ContentCachingResponseWrapper existing =
                WebUtils.getNativeResponse(response, ContentCachingResponseWrapper.class);
        ContentCachingResponseWrapper res = existing != null ? existing : new ContentCachingResponseWrapper(response);
        Throwable failure = null;
        try {
            chain.doFilter(req, res);
        } catch (IOException | ServletException | RuntimeException | Error e) {
            failure = e;
            throw e;
        } finally {
            if (!isAsyncStarted(req)) {
                try {
                    record(writer, req, res, failure, false);
                } finally {
                    res.copyBodyToResponse();
                }
            }
        }
    }

    /**
     * Records the error page as its own exchange, keyed after the original one ("<key> | error"), so a changed
     * error body (a common Boot upgrade change) is compared like any other response.
     */
    private void errorDispatch(ObservationWriter writer, HttpServletRequest request, HttpServletResponse response,
            FilterChain chain) throws ServletException, IOException {
        ContentCachingResponseWrapper res = new ContentCachingResponseWrapper(response);
        Throwable failure = null;
        try {
            chain.doFilter(request, res);
        } catch (IOException | ServletException | RuntimeException | Error e) {
            failure = e;
            throw e;
        } finally {
            try {
                record(writer, request, res, failure, true);
            } finally {
                res.copyBodyToResponse();
            }
        }
    }

    private void record(ObservationWriter writer, HttpServletRequest req, ContentCachingResponseWrapper res,
            Throwable failure, boolean errorDispatch) {
        String testId = (String) req.getAttribute(TEST_ID_ATTRIBUTE);
        String attribution = (String) req.getAttribute(ATTRIBUTION_ATTRIBUTE);
        Object patternAttr = req.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        String pattern = patternAttr == null ? null : patternAttr.toString();
        String method = req.getMethod();
        String endpoint;
        String key = null;
        if (errorDispatch) {
            endpoint = (String) req.getAttribute(ENDPOINT_ATTRIBUTE);
            String original = (String) req.getAttribute(KEY_ATTRIBUTE);
            key = original == null ? null : original + " | error";
            pattern = null;
        } else {
            endpoint = method + " " + (pattern != null ? pattern : "UNMATCHED " + req.getRequestURI());
            if (testId != null) {
                key = testId + " | " + endpoint + " | " + TestContext.nextCallIndex(testId, method, endpoint);
            }
            req.setAttribute(ENDPOINT_ATTRIBUTE, endpoint);
            req.setAttribute(KEY_ATTRIBUTE, key);
            req.setAttribute(RECORDED_ATTRIBUTE, Boolean.TRUE);
        }

        ContentCachingRequestWrapper cachedReq = WebUtils.getNativeRequest(req, ContentCachingRequestWrapper.class);
        byte[] reqBody = cachedReq == null ? new byte[0] : cachedReq.getContentAsByteArray();
        byte[] resBody = res.getContentAsByteArray();

        Map<String, List<String>> reqHeaders = new LinkedHashMap<>();
        for (String name : Collections.list(req.getHeaderNames())) {
            reqHeaders.put(name, redact(name, Collections.list(req.getHeaders(name))));
        }
        Map<String, List<String>> resHeaders = new LinkedHashMap<>();
        for (String name : res.getHeaderNames()) {
            resHeaders.put(name, redact(name, res.getHeaders(name)));
        }

        String value = exchangeValue(CAPTURE_FILTER, method, pattern, endpoint, errorDispatch ? "ERROR" : "REQUEST",
                req.getRequestURI(), req.getQueryString(), (String) req.getAttribute(TRANSPORT_ATTRIBUTE), attribution,
                res.getStatus(), failure == null ? null : failure.getClass().getName(), reqHeaders,
                body(reqBody, req.getContentType()), params(req.getParameterMap()), resHeaders,
                body(resBody, res.getContentType()));
        writer.write("http.exchange", testId, key, value);
    }

    /**
     * The {@code http.exchange} value, shared by both capture paths so their records have the same fields in the
     * same order. {@code capture} says which path observed the exchange; it is evidence, not compared.
     */
    static String exchangeValue(String capture, String method, String pattern, String endpoint, String dispatch,
            String uri, String query, String transport, String attribution, int status, String exception,
            Map<String, List<String>> reqHeaders, String reqBody, Map<String, List<String>> reqParams,
            Map<String, List<String>> resHeaders, String resBody) {
        Json j = Json.object()
                .put("method", method)
                .put("pathPattern", pattern)
                .put("endpoint", endpoint)
                .put("dispatch", dispatch)
                .put("uri", uri)
                .put("query", query)
                .put("transport", transport)
                .put("attribution", attribution)
                .put("capture", capture)
                .put("parallelConfigured", TestContext.parallelConfigured())
                .put("status", status)
                .put("exception", exception)
                .headers("requestHeaders", reqHeaders)
                .raw("requestBody", reqBody);
        if (reqParams != null && !reqParams.isEmpty()) {
            j.headers("requestParams", reqParams); // F2/B (6 Dec 2026): optional, for replaying the request
        }
        return j.headers("responseHeaders", resHeaders)
                .raw("responseBody", resBody)
                .end();
    }

    /**
     * JSON bodies up to {@code maxBodyBytes} are kept as text; larger ones as hash + preview; anything else as hash
     * + content type only. No binary content goes into JSONL.
     */
    String body(byte[] bytes, String contentType) {
        return body(bytes, contentType, maxBodyBytes);
    }

    static String body(byte[] bytes, String contentType, int maxBodyBytes) {
        Json b = Json.object()
                .put("contentType", contentType)
                .put("size", bytes.length)
                .put("sha256", sha256(bytes));
        boolean json = contentType != null && contentType.toLowerCase(Locale.ROOT).contains("json");
        b.put("json", json);
        if (json && bytes.length > 0) {
            // RFC 8259: JSON exchanged between systems is UTF-8, whatever the servlet default charset says.
            if (bytes.length <= maxBodyBytes) {
                b.put("text", new String(bytes, StandardCharsets.UTF_8));
            } else {
                b.put("truncated", true);
                b.put("preview", new String(bytes, 0, Math.min(bytes.length, 512), StandardCharsets.UTF_8));
            }
        }
        return b.end();
    }

    /** Names of request parameters whose values are never recorded (passwords, tokens, keys). */
    static final java.util.regex.Pattern SECRET_PARAM = java.util.regex.Pattern.compile(
            "(?i).*(pass|secret|token|apikey|api_key|credential|otp).*");

    /**
     * The request parameters (query and form) as the servlet API parsed them, with the values of secret-looking
     * names redacted. MockMvc {@code .param(...)} values appear only here, not in the query or the body.
     */
    static Map<String, List<String>> params(Map<String, String[]> parameters) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        if (parameters == null) {
            return out;
        }
        for (Map.Entry<String, String[]> e : parameters.entrySet()) {
            List<String> values = new ArrayList<>();
            for (String v : e.getValue() == null ? new String[0] : e.getValue()) {
                values.add(SECRET_PARAM.matcher(e.getKey()).matches() ? REDACTED : v);
            }
            out.put(e.getKey(), values);
        }
        return out;
    }

    static List<String> redact(String name, Collection<String> values) {
        List<String> out = new ArrayList<>(values.size());
        boolean secret = REDACTED_HEADERS.contains(name.toLowerCase(Locale.ROOT));
        for (String v : values) {
            out.add(secret ? REDACTED : v);
        }
        return out;
    }

    private static String transport(HttpServletRequest request) {
        jakarta.servlet.ServletRequest r = request;
        while (r instanceof HttpServletRequestWrapper w) {
            r = w.getRequest();
        }
        return r.getClass().getName().startsWith("org.springframework.mock.") ? "mock" : "server";
    }

    static String sha256(byte[] bytes) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(bytes);
            StringBuilder sb = new StringBuilder(64);
            for (byte x : d) {
                sb.append(Character.forDigit((x >> 4) & 0xF, 16)).append(Character.forDigit(x & 0xF, 16));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
