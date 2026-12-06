package dev.seismo.cli;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** report.md and findings.json use "\n" on every OS (String.format's %n would give "\r\n" on Windows). */
class ReportLineEndingTest {

    @TempDir
    Path tmp;

    private static final String TEST = "[engine:junit-jupiter]/[class:x.T]/[method:m()]";

    private static String exchange(int status) {
        return "{\"schema\":\"seismo.observation/v1\",\"kind\":\"http.exchange\",\"seq\":1,\"testId\":\"" + TEST
                + "\",\"key\":\"" + TEST + " | GET /x | 0\",\"value\":{\"endpoint\":\"GET /x\",\"dispatch\":"
                + "\"REQUEST\",\"status\":" + status + "}}";
    }

    private void side(String name, int status) throws Exception {
        Path dir = Files.createDirectories(tmp.resolve(name));
        FileUtil.writeLines(dir.resolve("observations.jsonl"), List.of(exchange(status)));
        Files.writeString(dir.resolve("manifest.json"), "{\"build\":\"ok\",\"label\":\"" + name + "\"}");
    }

    @Test
    void reportAndFindingsHaveNoCarriageReturn() throws Exception {
        side("A", 200);
        side("A2", 200);
        side("B", 500);
        Main.compare(tmp.resolve("A"), tmp.resolve("A2"), tmp.resolve("B"), tmp, "none");
        String md = Files.readString(tmp.resolve("report.md"), StandardCharsets.UTF_8);
        assertTrue(md.contains("Noise: baseline run twice"), md); // the line that used %n
        assertFalse(md.contains("\r"), "report.md contains a carriage return");
        assertFalse(Files.readString(tmp.resolve("findings.json"), StandardCharsets.UTF_8).contains("\r"),
                "findings.json contains a carriage return");
    }
}
