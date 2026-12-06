package dev.seismo.capture;

import java.nio.file.Path;

/**
 * Capture is off unless Seismo's runner sets an output directory, as system property {@code seismo.capture.dir}
 * or environment variable {@code SEISMO_CAPTURE_DIR} (inherited by Surefire's forked JVMs).
 */
public final class CaptureSettings {

    public static final String DIR_PROPERTY = "seismo.capture.dir";
    public static final String DIR_ENV = "SEISMO_CAPTURE_DIR";
    public static final String MAX_BODY_PROPERTY = "seismo.capture.maxBodyBytes";
    public static final String MAX_BODY_ENV = "SEISMO_CAPTURE_MAX_BODY_BYTES";
    public static final int DEFAULT_MAX_BODY_BYTES = 65536;

    private CaptureSettings() {
    }

    /** Output directory, or {@code null} when capture is off. */
    public static Path dir() {
        String v = value(DIR_PROPERTY, DIR_ENV);
        return v == null ? null : Path.of(v);
    }

    public static boolean enabled() {
        return dir() != null;
    }

    public static int maxBodyBytes() {
        String v = value(MAX_BODY_PROPERTY, MAX_BODY_ENV);
        if (v == null) {
            return DEFAULT_MAX_BODY_BYTES;
        }
        try {
            return Math.max(0, Integer.parseInt(v.trim()));
        } catch (NumberFormatException e) {
            return DEFAULT_MAX_BODY_BYTES;
        }
    }

    private static String value(String property, String env) {
        String v = System.getProperty(property);
        if (v == null || v.isBlank()) {
            v = System.getenv(env);
        }
        return v == null || v.isBlank() ? null : v.trim();
    }
}
