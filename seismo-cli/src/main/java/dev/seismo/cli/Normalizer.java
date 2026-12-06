package dev.seismo.cli;

import java.math.BigDecimal;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Built-in, type-preserving normalizers (D24). A masked value is replaced by a token describing its type and
 * format, so "2026-01-01T10:00:00.123Z" vs "2026-01-02T11:00:00.456Z" compare equal, but a change of format
 * ("…+00:00" → "…Z", string → number) is still seen.
 */
final class Normalizer {

    private static final Pattern DATETIME = Pattern.compile(
            "^\\d{4}-\\d{2}-\\d{2}([T ])\\d{2}:\\d{2}(:\\d{2})?(\\.\\d+)?(Z|[+-]\\d{2}:\\d{2}|[+-]\\d{4}|[+-]\\d{2})?$");
    private static final Pattern UUID = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");
    private static final BigDecimal EPOCH_MS_MIN = new BigDecimal("1000000000000"); // 2001-09-09
    private static final BigDecimal EPOCH_MS_MAX = new BigDecimal("4000000000000"); // 2096-10-02

    // The same shapes embedded in longer strings ("/api/labels/4823007530", "Jwt expired at 2026-…Z").
    static final Pattern EMBEDDED_DATETIME = Pattern.compile(
            "\\d{4}-\\d{2}-\\d{2}[T ]\\d{2}:\\d{2}(:\\d{2})?(\\.\\d+)?(Z|[+-]\\d{2}:?\\d{2})?");
    static final Pattern EMBEDDED_UUID = Pattern.compile(
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    static final Pattern EMBEDDED_JWT = Pattern.compile("eyJ[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]*");
    /** 8+ digit runs: generated ids, random longs, epoch values. Shorter numbers stay significant. */
    static final Pattern EMBEDDED_LONG_NUMBER = Pattern.compile("(?<![\\d.])\\d{8,}(?![\\d.])");

    private Normalizer() {
    }

    /**
     * A string with generated parts masked but the surrounding text kept, so "/api/labels/4823007530" and
     * "/api/labels/5996523688" compare equal while "/api/labels/…" vs "/api/v2/labels/…" does not.
     */
    static String maskEmbedded(String s) {
        String t = token(s);
        if (t != null) {
            return t;
        }
        String r = EMBEDDED_JWT.matcher(s).replaceAll("<jwt>");
        r = EMBEDDED_UUID.matcher(r).replaceAll("<uuid>");
        r = EMBEDDED_DATETIME.matcher(r).replaceAll("<datetime>");
        return EMBEDDED_LONG_NUMBER.matcher(r).replaceAll("<n>");
    }

    /** Token for a masked value, or {@code null} when the value is compared as is. */
    static String token(Object v) {
        if (v instanceof String s) {
            Matcher m = DATETIME.matcher(s);
            if (m.matches()) {
                String zone = m.group(4);
                String zoneShape = zone == null ? "local" : zone.equals("Z") ? "Z"
                        : zone.length() == 6 ? "+hh:mm" : zone.length() == 5 ? "+hhmm" : "+hh";
                return "<datetime " + (m.group(1).equals("T") ? "T" : "space")
                        + (m.group(2) != null ? " seconds" : "") + (m.group(3) != null ? " fraction" : "")
                        + " zone=" + zoneShape + ">";
            }
            if (UUID.matcher(s).matches()) {
                return s.equals(s.toLowerCase()) ? "<uuid>" : "<UUID>";
            }
            return null;
        }
        if (v instanceof Json.Num n && n.text().matches("\\d{13}")) {
            BigDecimal d = n.value();
            if (d.compareTo(EPOCH_MS_MIN) >= 0 && d.compareTo(EPOCH_MS_MAX) < 0) {
                return "<epoch-ms>";
            }
        }
        return null;
    }
}
