package dev.seismo.capture;

import java.util.Collection;
import java.util.Map;

/** Minimal JSON writer: the capture jar has no runtime dependencies, so no Jackson. */
final class Json {

    private final StringBuilder sb = new StringBuilder();
    private boolean first = true;

    private Json() {
    }

    static Json object() {
        Json j = new Json();
        j.sb.append('{');
        return j;
    }

    Json put(String name, String value) {
        key(name);
        string(sb, value);
        return this;
    }

    Json put(String name, long value) {
        key(name);
        sb.append(value);
        return this;
    }

    Json put(String name, boolean value) {
        key(name);
        sb.append(value);
        return this;
    }

    /** Inserts already-serialized JSON. */
    Json raw(String name, String json) {
        key(name);
        sb.append(json == null ? "null" : json);
        return this;
    }

    Json strings(String name, Collection<String> values) {
        key(name);
        sb.append(array(values));
        return this;
    }

    /** Header map: name to list of values, in the map's order. */
    Json headers(String name, Map<String, ? extends Collection<String>> headers) {
        key(name);
        Json h = object();
        headers.forEach((k, v) -> h.raw(k, array(v)));
        sb.append(h.end());
        return this;
    }

    String end() {
        return sb.append('}').toString();
    }

    static String array(Collection<String> values) {
        StringBuilder a = new StringBuilder("[");
        boolean f = true;
        for (String v : values) {
            if (!f) {
                a.append(',');
            }
            f = false;
            string(a, v);
        }
        return a.append(']').toString();
    }

    private void key(String name) {
        if (!first) {
            sb.append(',');
        }
        first = false;
        string(sb, name);
        sb.append(':');
    }

    static void string(StringBuilder out, String s) {
        if (s == null) {
            out.append("null");
            return;
        }
        out.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                default -> {
                    if (c < 0x20 || c == ' ' || c == ' ') {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        out.append('"');
    }
}
