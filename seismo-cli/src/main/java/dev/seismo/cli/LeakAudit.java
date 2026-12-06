package dev.seismo.cli;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * {@code seismo audit --out <dir>} (step 2d, required by SECURITY.md before the Action is published): checks the files
 * Seismo writes for people to read ({@code findings.json}, {@code report.md}, {@code report.html},
 * {@code comment.md}) for secrets and personal data that redaction should have removed: JWTs, bearer tokens, AWS and
 * GitHub tokens, private keys, e-mail addresses, and values of sensitive headers or fields that are not
 * {@code <redacted>}. A hit is printed with only its first characters. Exit 0 when there is no hit, 1 when there is.
 */
final class LeakAudit {

    record Hit(String file, int line, String kind, String start) {
        @Override
        public String toString() {
            return file + ":" + line + ": " + kind + " (" + start + "…)";
        }
    }

    static final List<String> FILES = List.of("findings.json", "report.md", "report.html", "comment.md",
            AuditReportCommand.FILE);

    private static final Object[][] PATTERNS = {
        {"JWT", Normalizer.EMBEDDED_JWT},
        {"bearer token", Pattern.compile("(?i)\\bbearer\\s+(?!error\\b|realm\\b|<|[A-Za-z_][A-Za-z0-9_-]*=\\\\*\")[A-Za-z0-9._~+/-]{12,}=*")},
        {"AWS access key", Pattern.compile("\\b(?:AKIA|ASIA)[0-9A-Z]{16}\\b")},
        {"GitHub token", Pattern.compile("\\b(?:gh[pousr]_[A-Za-z0-9]{36,}|github_pat_[A-Za-z0-9_]{60,})\\b")},
        {"private key", Pattern.compile("-----BEGIN [A-Z ]*PRIVATE KEY-----")},
        {"e-mail address", Redactor.EMAIL},
    };

    private LeakAudit() {
    }

    static int run(Args a) throws Exception {
        Path out = Path.of(a.required("out"));
        List<Hit> hits = audit(out);
        int files = 0;
        for (String f : FILES) {
            files += Files.isRegularFile(out.resolve(f)) ? 1 : 0;
        }
        if (files == 0) {
            throw new Args.UsageException(out + ": none of " + FILES + " found");
        }
        for (Hit h : hits) {
            System.out.println(h);
        }
        System.out.println("audit: " + files + " file(s), " + hits.size() + " hit(s)");
        return hits.isEmpty() ? 0 : 1;
    }

    static List<Hit> audit(Path out) throws Exception {
        List<Hit> hits = new ArrayList<>();
        for (String f : FILES) {
            Path p = out.resolve(f);
            if (Files.isRegularFile(p)) {
                String text = Files.readString(p, StandardCharsets.UTF_8);
                hits.addAll(scan(f, f.endsWith(".html") ? unescape(text) : text));
                if (f.equals("findings.json")) {
                    hits.addAll(sensitiveValues(text));
                }
            }
        }
        return hits;
    }

    static List<Hit> scan(String file, String text) {
        List<Hit> hits = new ArrayList<>();
        // JSON escapes ("@", "\/") would hide a match
        String t = text.replace("\\u0040", "@").replace("\\/", "/");
        for (Object[] p : PATTERNS) {
            Matcher m = ((Pattern) p[1]).matcher(t);
            while (m.find()) {
                hits.add(new Hit(file, line(t, m.start()), (String) p[0], start(m.group())));
            }
        }
        return hits;
    }

    /** In findings.json: a finding at a sensitive field or header whose values are not redacted. */
    static List<Hit> sensitiveValues(String json) {
        List<Hit> hits = new ArrayList<>();
        Map<String, Object> root;
        try {
            root = Json.object(Json.parse(json));
        } catch (RuntimeException e) {
            return hits;
        }
        Redactor rd;
        try {
            Map<String, Object> config = root == null ? null : Json.object(root.get("config"));
            rd = Redactor.fromJson(config == null ? null : config.get("redact"));
        } catch (IllegalArgumentException e) {
            rd = Redactor.DEFAULT;
        }
        if (root != null && root.get("findings") instanceof List<?> l) {
            for (Object o : l) {
                Map<String, Object> f = Json.object(o);
                String path = Json.str(f, "path");
                if (f == null || path == null || !rd.hides(path)) {
                    continue;
                }
                for (String side : List.of("before", "repeat", "after")) {
                    Object v = f.get(side);
                    if (v != null && !"null".equals(v) && !Redactor.REDACTED.equals(v)
                            && !Report.quoteJson(Redactor.REDACTED).equals(v)) {
                        hits.add(new Hit("findings.json", 0, "unredacted " + path.toLowerCase(Locale.ROOT)
                                + " (" + Json.str(f, "id") + ", " + side + ")", start(v.toString())));
                    }
                }
            }
        }
        return hits;
    }

    private static String unescape(String html) {
        return html.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'")
                .replace("&amp;", "&");
    }

    private static int line(String t, int at) {
        int n = 1;
        for (int i = 0; i < at; i++) {
            if (t.charAt(i) == '\n') {
                n++;
            }
        }
        return n;
    }

    private static String start(String s) {
        return s.substring(0, Math.min(6, s.length()));
    }
}
