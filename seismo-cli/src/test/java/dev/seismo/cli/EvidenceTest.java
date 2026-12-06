package dev.seismo.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.seismo.cli.Finding.Label;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** D35: finding ids and evidence references, and {@code seismo show}. */
class EvidenceTest {

    @TempDir
    Path tmp;

    private static final String TEST = "[engine:junit-jupiter]/[class:x.OrderTest]/[method:get()]";

    private static String exchange(int seq, int status, String body) {
        return "{\"schema\":\"seismo.observation/v1\",\"kind\":\"http.exchange\",\"seq\":" + seq + ",\"testId\":\""
                + TEST + "\",\"key\":\"" + TEST + " | GET /api/orders/{id} | 0\",\"value\":{\"endpoint\":"
                + "\"GET /api/orders/{id}\",\"dispatch\":\"REQUEST\",\"status\":" + status + ",\"responseHeaders\":"
                + "{\"Content-Type\":[\"application/json\"]},\"responseBody\":{\"contentType\":\"application/json\","
                + "\"sha256\":\"" + Integer.toHexString(body.hashCode()) + "\",\"json\":true,\"text\":"
                + Json.write(body) + "}}}";
    }

    private static String outcome(int seq, String status) {
        return "{\"schema\":\"seismo.observation/v1\",\"kind\":\"test.outcome\",\"seq\":" + seq + ",\"testId\":\""
                + TEST + "\",\"key\":\"" + TEST + "\",\"value\":{\"status\":\"" + status + "\"}}";
    }

    private Path side(Path out, String name, String... lines) throws Exception {
        Path dir = Files.createDirectories(out.resolve(name));
        FileUtil.writeLines(dir.resolve("observations.jsonl"), List.of(lines)); // LF; the CRLF test converts
        Files.writeString(dir.resolve("manifest.json"), "{\"build\":\"ok\",\"label\":\"" + name + "\"}");
        return dir;
    }

    private static final String BODY_A = "{\"id\":1,\"amount\":12.5,\"password\":\"hunter2\"}";
    private static final String BODY_B = "{\"id\":1,\"amount\":\"12.50\",\"password\":\"hunter2\"}";

    /** A, A′ and B on disk under out/, compared as {@code seismo compare} does; returns findings.json parsed. */
    @SuppressWarnings("unchecked")
    private Map<String, Object> compared(Path out) throws Exception {
        side(out, "A", outcome(1, "SUCCESSFUL"), exchange(2, 200, BODY_A));
        side(out, "A2", outcome(1, "SUCCESSFUL"), exchange(2, 200, BODY_A));
        side(out, "B", outcome(1, "FAILED"), exchange(2, 200, BODY_B));
        Main.compare(out.resolve("A"), out.resolve("A2"), out.resolve("B"), out, "none");
        return Json.object(Json.parse(Files.readString(out.resolve("findings.json"))));
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> findings(Map<String, Object> root) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object o : (List<Object>) root.get("findings")) {
            out.add(Json.object(o));
        }
        return out;
    }

    @Test
    @SuppressWarnings("unchecked")
    void everyFindingHasAUniqueIdAndEvidenceOnEachSideWhereTheRecordExists() throws Exception {
        List<Map<String, Object>> fs = findings(compared(tmp.resolve("out")));
        assertFalse(fs.isEmpty());
        Set<String> ids = new HashSet<>();
        for (Map<String, Object> f : fs) {
            String id = (String) f.get("id");
            assertNotNull(id);
            assertTrue(id.matches("f-[0-9a-f]{16}(-\\d+)?"), id);
            assertTrue(ids.add(id), "duplicate id " + id);
            List<Object> ev = (List<Object>) f.get("evidence");
            assertEquals(3, ev.size(), f.toString()); // the record exists on A, A2 and B
            Map<String, Object> e = Json.object(ev.get(0));
            assertEquals("A", e.get("side"));
            assertTrue(((String) e.get("run")).startsWith("sha256:"));
            assertTrue(((String) e.get("record")).startsWith("sha256:"));
        }
        // test-level finding cites the test.outcome record (seq 1), body findings the exchange (seq 2)
        assertTrue(fs.stream().anyMatch(f -> "test".equals(f.get("category"))
                && Json.integer(Json.object(((List<Object>) f.get("evidence")).get(2)), "seq", 0) == 1));
        assertTrue(fs.stream().anyMatch(f -> "body".equals(f.get("category"))
                && Json.integer(Json.object(((List<Object>) f.get("evidence")).get(2)), "seq", 0) == 2));
    }

    @Test
    void sameInputsGiveTheSameIds() throws Exception {
        List<Object> first = findings(compared(tmp.resolve("one"))).stream().map(f -> f.get("id"))
                .map(Object.class::cast).toList();
        List<Object> second = findings(compared(tmp.resolve("two"))).stream().map(f -> f.get("id"))
                .map(Object.class::cast).toList();
        assertEquals(first, second);
    }

    @Test
    void identicalIdentitiesGetDeterministicSuffixes() {
        Finding f = new Finding(Label.CHANGED, "header", "GET /x", "t", "k", "vary", "removed", "a", null, null);
        List<String> ids = Evidence.ids(List.of(f, f, f));
        assertEquals(ids.get(0) + "-2", ids.get(1));
        assertEquals(ids.get(0) + "-3", ids.get(2));
    }

    private record Shown(int exit, String text) {
    }

    private static Shown show(String... args) throws Exception {
        PrintStream old = System.out;
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        System.setOut(new PrintStream(buf, true, StandardCharsets.UTF_8));
        try {
            String[] argv = new String[args.length + 1];
            argv[0] = "show";
            System.arraycopy(args, 0, argv, 1, args.length);
            int code = ShowCommand.run(new Args(argv, 1));
            return new Shown(code, buf.toString(StandardCharsets.UTF_8));
        } finally {
            System.setOut(old);
        }
    }

    @Test
    void showMatchesUntouchedRecordsAndRedactsBodies() throws Exception {
        Path out = tmp.resolve("out");
        String id = findings(compared(out)).stream().filter(f -> "body".equals(f.get("category")))
                .map(f -> (String) f.get("id")).findFirst().orElseThrow();
        Shown s = show("--out", out.toString(), "--id", id);
        assertEquals(0, s.exit(), s.text());
        assertTrue(s.text().contains("all references match"), s.text());
        assertFalse(s.text().contains("hunter2"), s.text());
        assertTrue(s.text().contains(Report.REDACTED), s.text());
    }

    @Test
    void showReportsAMismatchWhenOneByteOfACitedRecordChanges() throws Exception {
        Path out = tmp.resolve("out");
        String id = findings(compared(out)).stream().filter(f -> "body".equals(f.get("category")))
                .map(f -> (String) f.get("id")).findFirst().orElseThrow();
        Path b = out.resolve("B").resolve("observations.jsonl");
        Files.writeString(b, Files.readString(b).replace("12.50", "12.51"));
        Shown s = show("--out", out.toString(), "--id", id);
        assertEquals(1, s.exit(), s.text());
        assertTrue(s.text().contains("record: MISMATCH"), s.text());
    }

    @Test
    void showReportsAMismatchWhenAManifestChanges() throws Exception {
        Path out = tmp.resolve("out");
        String id = (String) findings(compared(out)).get(0).get("id");
        Files.writeString(out.resolve("A").resolve("manifest.json"), "{\"build\":\"ok\",\"label\":\"A \"}");
        Shown s = show("--out", out.toString(), "--id", id);
        assertEquals(1, s.exit(), s.text());
        assertTrue(s.text().contains("run: MISMATCH"), s.text());
    }

    @Test
    void unknownIdIsAUsageError() throws Exception {
        Path out = tmp.resolve("out");
        compared(out);
        assertThrows(Args.UsageException.class, () -> show("--out", out.toString(), "--id", "f-0000000000000000"));
    }
    @Test
    @SuppressWarnings("unchecked")
    void crlfFilesGiveTheSameIdsAndRecordHashesAsLfFiles() throws Exception {
        List<Map<String, Object>> lf = findings(compared(tmp.resolve("lf")));
        Path crlf = tmp.resolve("crlf");
        compared(crlf);
        for (String side : List.of("A", "A2", "B")) {
            Path f = crlf.resolve(side).resolve("observations.jsonl");
            String text = Files.readString(f).replace("\r\n", "\n");
            Files.writeString(f, text.replace("\n", "\r\n"));
            assertTrue(Files.readString(f).contains("\r\n"));
        }
        Main.compare(crlf.resolve("A"), crlf.resolve("A2"), crlf.resolve("B"), crlf, "none");
        List<Map<String, Object>> cr = findings(Json.object(Json.parse(Files.readString(crlf.resolve("findings.json")))));
        assertEquals(lf.size(), cr.size());
        for (int i = 0; i < lf.size(); i++) {
            assertEquals(lf.get(i).get("id"), cr.get(i).get("id"));
            List<Object> a = (List<Object>) lf.get(i).get("evidence");
            List<Object> b = (List<Object>) cr.get(i).get("evidence");
            for (int j = 0; j < a.size(); j++) {
                assertEquals(Json.object(a.get(j)).get("record"), Json.object(b.get(j)).get("record"));
            }
        }
        String id = (String) cr.get(0).get("id");
        Shown s = show("--out", crlf.toString(), "--id", id);
        assertEquals(0, s.exit(), s.text());
    }

    @Test
    void showFindsTheCitedLineWhenSeqRepeatsAcrossTestJvms() throws Exception {
        // two capture files merged: both start at seq 1, so seq alone is ambiguous
        Path out = tmp.resolve("dup");
        String other = outcome(2, "SUCCESSFUL").replace("method:get()", "method:other()");
        side(out, "A", outcome(1, "SUCCESSFUL"), exchange(2, 200, BODY_A), other);
        side(out, "A2", outcome(1, "SUCCESSFUL"), exchange(2, 200, BODY_A), other);
        side(out, "B", outcome(1, "SUCCESSFUL"), other, exchange(2, 200, BODY_B));
        Main.compare(out.resolve("A"), out.resolve("A2"), out.resolve("B"), out, "none");
        Map<String, Object> f = findings(Json.object(Json.parse(Files.readString(out.resolve("findings.json")))))
                .stream().filter(x -> "body".equals(x.get("category"))).findFirst().orElseThrow();
        Map<String, Object> bEv = Json.object(((List<?>) f.get("evidence")).get(2));
        assertEquals("B", bEv.get("side"));
        assertEquals(3, Json.integer(bEv, "line", 0)); // line 2 has the same seq but is another record
        Shown s = show("--out", out.toString(), "--id", (String) f.get("id"));
        assertEquals(0, s.exit(), s.text());
        assertTrue(s.text().contains("[B line 3 seq 2]"), s.text());
    }

    @Test
    void jsonlIsWrittenWithLfOnEveryOs() throws Exception {
        Path f = tmp.resolve("x.jsonl");
        FileUtil.writeLines(f, List.of("{\"a\":1}", "{\"b\":2}"));
        assertEquals("{\"a\":1}\n{\"b\":2}\n", Files.readString(f));
        FileUtil.writeLines(f, List.of());
        assertEquals("", Files.readString(f));
    }
}
