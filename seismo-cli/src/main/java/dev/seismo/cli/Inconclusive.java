package dev.seismo.cli;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Why a comparison is inconclusive (exit 2), machine-readable: {@code findings.json} carries it as
 * {@code inconclusive} next to the human-readable {@code inconclusiveReason}.
 *
 * @param code    one of the {@code CODE_*} values; readers must accept codes they do not know
 * @param side    A, A2 or B, or null when no single side is at fault
 * @param file    file name within the side's directory ({@code observations.jsonl}, {@code manifest.json}), or null
 * @param line    1-based line in {@code file}, or 0 when not about one line
 * @param message human-readable, without a trailing period
 */
record Inconclusive(String code, String side, String file, long line, String message) {

    /** A side was written by a newer protocol version than this seismo reads; upgrade seismo. */
    static final String CODE_PROTOCOL_NEWER = "protocol-newer";
    /** A record or manifest is not valid v1 data (bad JSON, missing kind, wrong types, unknown schema value). */
    static final String CODE_RECORD_CORRUPT = "record-corrupt";
    /** The last line of observations.jsonl is cut off (no line end, not valid JSON), e.g. a test JVM was killed. */
    static final String CODE_RECORD_TRUNCATED = "record-truncated";
    static final String CODE_BUILD_FAILED = "build-failed";
    static final String CODE_PARALLEL_TESTS = "parallel-tests";
    static final String CODE_NO_EXCHANGES = "no-exchanges";

    /** The side's data cannot be read as protocol v1; thrown by {@link Observations#load}. */
    static final class DataException extends RuntimeException {
        final String code;
        final String file;
        final long line;

        DataException(String code, String file, long line, String message) {
            super(message);
            this.code = code;
            this.file = file;
            this.line = line;
        }

        Inconclusive on(String side) {
            String where = "side " + side + ", " + file + (line > 0 ? " line " + line : "");
            return new Inconclusive(code, side, file, line, where + ": " + getMessage());
        }
    }

    Map<String, Object> toJson() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("code", code);
        m.put("side", side);
        m.put("file", file);
        m.put("line", line > 0 ? new Json.Num(Long.toString(line)) : null);
        m.put("message", message);
        return m;
    }
}
