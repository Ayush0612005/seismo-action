package dev.seismo.capture;

import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.launcher.TestExecutionListener;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.TestPlan;

/**
 * Registered through {@code META-INF/services}, so the JUnit Platform launcher (Surefire, Gradle, IDEs) picks it up
 * without any annotation in the app's tests. Publishes the running test's id for the filter and records each
 * test's outcome. Does nothing when capture is off.
 */
public final class SeismoTestListener implements TestExecutionListener {

    static final String PARALLEL_PARAMETER = "junit.jupiter.execution.parallel.enabled";

    @Override
    public void testPlanExecutionStarted(TestPlan testPlan) {
        if (!CaptureSettings.enabled()) {
            return;
        }
        boolean parallel = testPlan.getConfigurationParameters().getBoolean(PARALLEL_PARAMETER).orElse(false);
        TestContext.parallelConfigured(parallel);
    }

    @Override
    public void executionStarted(TestIdentifier id) {
        if (id.isTest() && CaptureSettings.enabled()) {
            TestContext.started(id.getUniqueId());
        }
    }

    @Override
    public void executionFinished(TestIdentifier id, TestExecutionResult result) {
        if (!CaptureSettings.enabled()) {
            return;
        }
        String throwable = result.getThrowable().map(t -> t.getClass().getName()).orElse(null);
        if (id.isTest()) {
            TestContext.finished(id.getUniqueId());
            outcome(id, result.getStatus().name(), throwable, false);
        } else if (result.getStatus() != TestExecutionResult.Status.SUCCESSFUL) {
            // A test class (or engine) that failed as a whole, e.g. its Spring context did not start: its test
            // methods never run and would otherwise vanish without a trace.
            outcome(id, result.getStatus().name(), throwable, true);
        }
    }

    @Override
    public void executionSkipped(TestIdentifier id, String reason) {
        if (id.isTest() && CaptureSettings.enabled()) {
            outcome(id, "SKIPPED", null, false);
        }
    }

    private static void outcome(TestIdentifier id, String status, String throwable, boolean container) {
        ObservationWriter w = ObservationWriter.global();
        if (w == null) {
            return;
        }
        String value = Json.object()
                .put("status", status)
                .put("displayName", id.getDisplayName())
                .put("legacyName", id.getLegacyReportingName())
                .put("throwable", throwable)
                .put("parallelConfigured", TestContext.parallelConfigured())
                .put("container", container)
                .end();
        w.write("test.outcome", id.getUniqueId(), id.getUniqueId(), value);
    }
}
