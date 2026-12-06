package dev.seismo.capture;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Appends {@code seismo.observation/v1} lines to {@code <dir>/observations-<pid>.jsonl}. One file per JVM, so
 * Surefire forks never interleave writes; the runner merges them by file and {@code seq}.
 */
public final class ObservationWriter {

    public static final String SCHEMA = "seismo.observation/v1";

    private static volatile ObservationWriter global;

    private final Path file;
    private final AtomicLong seq = new AtomicLong();
    private BufferedWriter out;

    ObservationWriter(Path dir) {
        this.file = dir.resolve("observations-" + ProcessHandle.current().pid() + ".jsonl");
    }

    /** The JVM-wide writer, or {@code null} when capture is off. */
    public static ObservationWriter global() {
        ObservationWriter w = global;
        if (w == null) {
            synchronized (ObservationWriter.class) {
                w = global;
                if (w == null) {
                    Path dir = CaptureSettings.dir();
                    if (dir == null) {
                        return null;
                    }
                    w = new ObservationWriter(dir);
                    global = w;
                }
            }
        }
        return w;
    }

    /** For tests: forget the JVM-wide writer so the next call re-reads the settings. */
    static synchronized void resetGlobal() {
        if (global != null) {
            global.close();
        }
        global = null;
    }

    Path file() {
        return file;
    }

    /**
     * @param kind   observation kind ({@code http.exchange}, {@code http.mappings}, {@code test.outcome})
     * @param testId JUnit unique id of the test that produced it, or {@code null}
     * @param key    comparison key; the core matches baseline and candidate observations by (kind, key)
     * @param value  serialized JSON object
     */
    public void write(String kind, String testId, String key, String value) {
        String line = Json.object()
                .put("schema", SCHEMA)
                .put("kind", kind)
                .put("seq", seq.incrementAndGet())
                .put("testId", testId)
                .put("key", key)
                .raw("value", value)
                .end();
        synchronized (this) {
            try {
                if (out == null) {
                    Files.createDirectories(file.getParent());
                    out = Files.newBufferedWriter(file, StandardCharsets.UTF_8,
                            StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                }
                out.write(line);
                out.write('\n');
                // Flush every line: forked test JVMs can be killed without running shutdown hooks.
                out.flush();
            } catch (IOException e) {
                throw new UncheckedIOException("seismo-capture: cannot write " + file, e);
            }
        }
    }

    synchronized void close() {
        if (out != null) {
            try {
                out.close();
            } catch (IOException ignored) {
                // best effort
            }
            out = null;
        }
    }
}
