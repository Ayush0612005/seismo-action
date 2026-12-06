package dev.seismo.cli;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * {@code seismo report --out <dir>}: (re)builds {@code <dir>/report.html} from {@code <dir>/findings.json} alone
 * (step 2b). Exit 0 when written, 3 when {@code findings.json} is missing, unreadable or of another protocol.
 */
final class ReportCommand {

    static final String FINDINGS_V1 = "seismo.findings/v1";

    private ReportCommand() {
    }

    static int run(Args a) throws Exception {
        Path out = Path.of(a.required("out"));
        Path file = out.resolve("findings.json");
        if (!Files.isRegularFile(file)) {
            throw new Args.UsageException(file + ": not found");
        }
        Path html = out.resolve("report.html");
        Files.writeString(html, html(Files.readString(file, StandardCharsets.UTF_8), file.toString()),
                StandardCharsets.UTF_8);
        System.out.println("report: " + html);
        return 0;
    }

    /** {@code report.html} for the text of a {@code findings.json}; a usage error if it is not findings v1. */
    static String html(String findingsJson, String where) {
        Map<String, Object> root;
        try {
            root = Json.object(Json.parse(findingsJson));
        } catch (RuntimeException e) {
            throw new Args.UsageException(where + ": not valid JSON (" + e.getMessage() + ")");
        }
        if (root == null || !FINDINGS_V1.equals(root.get("schema"))) {
            Object schema = root == null ? null : root.get("schema");
            throw new Args.UsageException(where + ": not " + FINDINGS_V1 + " (schema " + schema + ")"
                    + (schema != null && schema.toString().startsWith("seismo.findings/") ? "; upgrade seismo" : ""));
        }
        return ReportHtml.render(root);
    }
}
