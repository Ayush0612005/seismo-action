package dev.seismo.cli;

import java.util.LinkedHashMap;
import java.util.Map;

/** {@code --name value} and {@code --flag} options. A value may itself start with a single dash ("-Pci"). */
final class Args {

    private final Map<String, String> values = new LinkedHashMap<>();

    Args(String[] argv, int from) {
        for (int i = from; i < argv.length; i++) {
            if (!argv[i].startsWith("--")) {
                throw new UsageException("unexpected argument: " + argv[i]);
            }
            String name = argv[i].substring(2);
            if (i + 1 < argv.length && !argv[i + 1].startsWith("--")) {
                values.put(name, argv[++i]);
            } else {
                values.put(name, "true");
            }
        }
    }

    String required(String name) {
        String v = values.get(name);
        if (v == null || v.isBlank() || v.equals("true")) {
            throw new UsageException("missing --" + name);
        }
        return v;
    }

    String get(String name, String dflt) {
        String v = values.get(name);
        return v == null ? dflt : v;
    }

    boolean flag(String name) {
        return "true".equals(values.get(name));
    }

    static final class UsageException extends RuntimeException {
        UsageException(String message) {
            super(message);
        }
    }
}
