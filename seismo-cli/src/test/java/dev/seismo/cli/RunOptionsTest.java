package dev.seismo.cli;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class RunOptionsTest {

    private static Args args(String... argv) {
        return new Args(argv, 0);
    }

    @Test
    void captureIsOnByDefaultForComparedLabels() {
        RunCommand.Options o = RunCommand.options(args("--repo", ".", "--rev", "HEAD", "--label", "A2", "--out", "o"));
        assertTrue(o.capture());
    }

    @Test
    void noCaptureRunUsesItsOwnLabelOnly() {
        RunCommand.Options o = RunCommand.options(
                args("--repo", ".", "--rev", "HEAD", "--label", "N", "--out", "o", "--no-capture"));
        assertFalse(o.capture());
        assertThrows(Args.UsageException.class, () -> RunCommand.options(
                args("--repo", ".", "--rev", "HEAD", "--label", "A", "--out", "o", "--no-capture")),
                "a compared label must never be produced without capture");
        assertThrows(Args.UsageException.class, () -> RunCommand.options(
                args("--repo", ".", "--rev", "HEAD", "--label", "N", "--out", "o")),
                "N without --no-capture is ambiguous");
    }
}
