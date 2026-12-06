package dev.seismo.cli;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * {@code seismo tests --out <dir> [--id f-1,f-2]}: writes {@code <dir>/lock-in.md}, the MockMvc assertions that pin
 * the baseline behavior of each finding (or the given ones), grouped by the test that made the call (F2a, D40).
 */
final class TestsCommand {

    private TestsCommand() {
    }

    static int run(Args a) throws Exception {
        Path out = Path.of(a.required("out"));
        Path file = out.resolve("findings.json");
        if (!Files.isRegularFile(file)) {
            throw new Args.UsageException(file + ": not found (run seismo diff first)");
        }
        Map<String, Object> root;
        try {
            root = Json.object(Json.parse(Files.readString(file, StandardCharsets.UTF_8)));
        } catch (RuntimeException e) {
            throw new Args.UsageException(file + ": not valid JSON");
        }
        if (root == null || !ReportCommand.FINDINGS_V1.equals(root.get("schema"))) {
            throw new Args.UsageException(file + ": not " + ReportCommand.FINDINGS_V1);
        }
        String id = a.get("id", "");
        List<String> ids = id.isBlank() ? List.of() : Arrays.stream(id.split(",")).map(String::strip).toList();
        Path target = out.resolve("lock-in.md");
        Files.writeString(target, LockIn.markdown(root, ids), StandardCharsets.UTF_8);
        System.out.println("lock-in: " + target);
        return 0;
    }
}
