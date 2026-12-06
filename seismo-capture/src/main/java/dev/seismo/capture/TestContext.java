package dev.seismo.capture;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Which test is running right now, shared between the JUnit listener and the servlet filter. Deliberately a JVM
 * global, not a thread local: real-server tests handle requests on server threads. That is only sound while one
 * test runs at a time, so attribution is refused (not guessed) when several tests run at once.
 */
public final class TestContext {

    /** How an exchange was tied to a test. */
    public enum Attribution {
        /** Exactly one test was running. */
        TEST,
        /** No test was running (context startup, between tests). */
        NONE,
        /** More than one test was running at the same moment. */
        AMBIGUOUS
    }

    private static final Set<String> running = ConcurrentHashMap.newKeySet();
    private static final Map<String, AtomicInteger> callIndex = new ConcurrentHashMap<>();
    private static volatile boolean parallelConfigured;

    private TestContext() {
    }

    static void started(String testId) {
        running.add(testId);
    }

    static void finished(String testId) {
        running.remove(testId);
    }

    static void parallelConfigured(boolean value) {
        parallelConfigured = value;
    }

    public static boolean parallelConfigured() {
        return parallelConfigured;
    }

    public static Attribution attribution() {
        int n = running.size();
        return n == 1 ? Attribution.TEST : n == 0 ? Attribution.NONE : Attribution.AMBIGUOUS;
    }

    /** The running test's id, or {@code null} unless exactly one test is running. */
    public static String current() {
        if (running.size() != 1) {
            return null;
        }
        for (String id : running) {
            return id;
        }
        return null;
    }

    /**
     * 0-based index of this call among calls with the same test, method and path pattern. Counting per endpoint
     * (not per test) keeps keys stable when an upgrade adds or removes an unrelated call in the same test.
     */
    static int nextCallIndex(String testId, String method, String pattern) {
        return callIndex.computeIfAbsent(testId + '\u0000' + method + '\u0000' + pattern, k -> new AtomicInteger())
                .getAndIncrement();
    }

    static void reset() {
        running.clear();
        callIndex.clear();
        parallelConfigured = false;
    }
}
