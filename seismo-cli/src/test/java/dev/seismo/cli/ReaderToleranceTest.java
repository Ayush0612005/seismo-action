package dev.seismo.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.seismo.cli.GoldenV1Test.Shown;
import dev.seismo.cli.ProtocolSchemas.Doc;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Step 1c: readers skip what they do not know (kinds, fields, enum values) and turn data they cannot read into an
 * inconclusive result with a machine-readable reason, never a crash. Inputs are copies of the golden v1 sides.
 */
class ReaderToleranceTest {

    @TempDir
    Path tmp;

    // ------------------------------------------------------------------ unknown things are skipped

    @Test
    void compareSkipsUnknownKindsAndFields() throws Exception {
        Path plain = copyGolden("plain");
        Path extra = copyGolden("extra");
        for (String side : List.of("A", "A2", "B")) {
            editRecords(extra.resolve(side), o -> {
                o.put("futureTop", Map.of("x", 1));
                Map<String, Object> v = Json.object(o.get("value"));
                v.put("futureValueField", List.of(1, 2));
                for (String h : List.of("requestHeaders", "responseHeaders", "requestBody", "responseBody")) {
                    Map<String, Object> m = Json.object(v.get(h));
                    if (m != null && h.endsWith("Body")) {
                        m.put("futureBodyField", true);
                    }
                }
                return o;
            });
            append(extra.resolve(side), "{\"schema\":\"seismo.observation/v1\",\"kind\":\"db.query\",\"seq\":1,"
                    + "\"testId\":null,\"key\":\"q1\",\"value\":{\"sql\":\"select 1\"}}");
            editManifest(extra.resolve(side), m -> {
                m.put("futureManifestField", "x");
                return m;
            });
        }
        int plainExit = compare(plain);
        int extraExit = compare(extra);
        assertEquals(plainExit, extraExit);
        assertEquals(GoldenV1Test.identities(findings(plain)), GoldenV1Test.identities(findings(extra)));
        assertNull(findings(extra).get("inconclusive"));
    }

    @Test
    void compareToleratesUnknownEnumValuesInRecords() throws Exception {
        Path dir = copyGolden("enums");
        for (String side : List.of("A", "A2", "B")) {
            editRecords(dir.resolve(side), o -> {
                Map<String, Object> v = Json.object(o.get("value"));
                if ("test.outcome".equals(o.get("kind"))) {
                    v.put("status", "TIMED_OUT");
                }
                if ("http.exchange".equals(o.get("kind"))) {
                    v.put("transport", "grpc");
                    v.put("capture", "agent");
                }
                return o;
            });
            editManifest(dir.resolve(side), m -> {
                m.put("runner", "java-gradle");
                m.put("label", side.equals("B") ? "B" : m.get("label"));
                return m;
            });
        }
        int exit = compare(dir);
        assertTrue(exit == 0 || exit == 1, "exit " + exit);
        assertEquals(List.of(), ProtocolSchemas.errors(ProtocolSchemas.lenient(Doc.FINDINGS),
                Files.readString(dir.resolve("out/findings.json"))));
    }

    @Test
    void showToleratesUnknownFieldsAndUnknownLabelsCategoriesAndKinds() throws Exception {
        Path dir = copyGolden("show");
        Files.copy(GoldenV1Test.V1.resolve("findings.json"), dir.resolve("findings.json"));
        Map<String, Object> root = GoldenV1Test.json(dir.resolve("findings.json"));
        root.put("futureTop", 1);
        Map<String, Object> f = GoldenV1Test.findings(root).get(0);
        f.put("label", "explained");
        f.put("category", "config");
        f.put("kind", "renamed");
        f.put("futureFindingField", Map.of("a", 1));
        for (Object e : (List<?>) f.get("evidence")) {
            Json.object(e).put("futureRef", "x");
        }
        Files.writeString(dir.resolve("findings.json"), Json.pretty(root));
        Shown s = GoldenV1Test.show("--out", dir.toString(), "--id", (String) f.get("id"));
        assertEquals(0, s.exit(), s.text());
        assertTrue(s.text().contains("explained config renamed"), s.text());
        assertTrue(s.text().contains("all references match"), s.text());
    }

    @Test
    void showReportsAFindingWithoutEvidenceInsteadOfFailing() throws Exception {
        Path dir = copyGolden("noevidence");
        Map<String, Object> root = GoldenV1Test.json(GoldenV1Test.V1.resolve("findings.json"));
        Map<String, Object> f = GoldenV1Test.findings(root).get(0);
        f.remove("evidence");
        Files.writeString(dir.resolve("findings.json"), Json.pretty(root));
        Shown s = GoldenV1Test.show("--out", dir.toString(), "--id", (String) f.get("id"));
        assertEquals(1, s.exit(), s.text());
        assertTrue(s.text().contains("no evidence recorded"), s.text());
    }

    @Test
    void showRefusesNewerOrForeignFindingsFiles() throws Exception {
        Path dir = copyGolden("newer");
        String text = Files.readString(GoldenV1Test.V1.resolve("findings.json"));
        Files.writeString(dir.resolve("findings.json"), text.replace("seismo.findings/v1", "seismo.findings/v2"));
        Args.UsageException e = assertThrows(Args.UsageException.class,
                () -> GoldenV1Test.show("--out", dir.toString(), "--id", "f-303fb8f7134eb831"));
        assertTrue(e.getMessage().contains("upgrade seismo"), e.getMessage());
        Files.writeString(dir.resolve("findings.json"), text.replace("seismo.findings/v1", "other/v1"));
        e = assertThrows(Args.UsageException.class,
                () -> GoldenV1Test.show("--out", dir.toString(), "--id", "f-303fb8f7134eb831"));
        assertTrue(e.getMessage().contains("not a seismo findings file"), e.getMessage());
        Files.writeString(dir.resolve("findings.json"), "[1,");
        e = assertThrows(Args.UsageException.class,
                () -> GoldenV1Test.show("--out", dir.toString(), "--id", "f-303fb8f7134eb831"));
        assertTrue(e.getMessage().contains("not a JSON object"), e.getMessage());
    }

    @Test
    void showReportsACitedLineThatIsNoLongerValidJsonAsAMismatch() throws Exception {
        Path dir = copyGolden("badline");
        Files.copy(GoldenV1Test.V1.resolve("findings.json"), dir.resolve("findings.json"));
        Map<String, Object> f = GoldenV1Test.findings(GoldenV1Test.json(dir.resolve("findings.json"))).get(0);
        Map<String, Object> bRef = Json.object(((List<?>) f.get("evidence")).get(2));
        int line = Json.integer(bRef, "line", 0);
        List<String> lines = new ArrayList<>(Files.readAllLines(dir.resolve("B/observations.jsonl")));
        lines.set(line - 1, lines.get(line - 1).substring(0, 40));
        FileUtil.writeLines(dir.resolve("B/observations.jsonl"), lines);
        Shown s = GoldenV1Test.show("--out", dir.toString(), "--id", (String) f.get("id"));
        assertEquals(1, s.exit(), s.text());
        assertTrue(s.text().contains("record: MISMATCH"), s.text());
    }

    // ------------------------------------------------------------------ every inconclusive reason

    @Test
    void protocolNewerRecordTellsTheUserToUpgrade() throws Exception {
        Path dir = copyGolden("newer-record");
        editLine(dir.resolve("B"), 7, l -> l.replace("seismo.observation/v1", "seismo.observation/v2"));
        Map<String, Object> why = inconclusive(dir, "protocol-newer", "B", "observations.jsonl", 7);
        assertTrue(((String) why.get("message")).contains("upgrade seismo"), why.toString());
        assertTrue(((String) why.get("message")).contains("seismo.observation/v2"), why.toString());
    }

    @Test
    void protocolNewerManifestTellsTheUserToUpgrade() throws Exception {
        Path dir = copyGolden("newer-manifest");
        editManifest(dir.resolve("A2"), m -> {
            m.put("protocol", "seismo.observation/v3");
            return m;
        });
        Map<String, Object> why = inconclusive(dir, "protocol-newer", "A2", "manifest.json", 0);
        assertTrue(((String) why.get("message")).contains("upgrade seismo"), why.toString());
    }

    @Test
    void invalidJsonInTheMiddleIsCorrupt() throws Exception {
        Path dir = copyGolden("corrupt-json");
        editLine(dir.resolve("A"), 5, l -> l.substring(0, 30));
        inconclusive(dir, "record-corrupt", "A", "observations.jsonl", 5);
    }

    @Test
    void aCutOffLastLineIsTruncated() throws Exception {
        Path dir = copyGolden("truncated");
        Path f = dir.resolve("B/observations.jsonl");
        String text = Files.readString(f);
        int lines = (int) text.lines().count();
        Files.writeString(f, text + "{\"schema\":\"seismo.observation/v1\",\"kind\":\"http.exch");
        inconclusive(dir, "record-truncated", "B", "observations.jsonl", lines + 1);
    }

    @Test
    void aCutOffLineThatStillEndsWithANewlineIsCorruptNotTruncated() throws Exception {
        Path dir = copyGolden("cut-with-newline");
        Path f = dir.resolve("B/observations.jsonl");
        String text = Files.readString(f);
        int lines = (int) text.lines().count();
        Files.writeString(f, text + "{\"schema\":\"seismo.observation/v1\",\"kind\":\"http.exch\n");
        inconclusive(dir, "record-corrupt", "B", "observations.jsonl", lines + 1);
    }

    @Test
    void missingKindValueNotAnObjectWrongTypesUnknownSchemaAndBadManifestAreCorrupt() throws Exception {
        Map<String, UnaryOperator<String>> cases = new LinkedHashMap<>();
        cases.put("no-kind", l -> l.replaceFirst("\"kind\":\"[^\"]+\",", ""));
        cases.put("kind-not-string", l -> l.replaceFirst("\"kind\":\"[^\"]+\"", "\"kind\":5"));
        cases.put("value-not-object", l -> l.replaceFirst("\"value\":\\{.*\\}\\}$", "\"value\":\"oops\"}"));
        cases.put("unknown-schema", l -> l.replace("seismo.observation/v1", "acme.events/v1"));
        cases.put("no-schema", l -> l.replace("\"schema\":\"seismo.observation/v1\",", ""));
        cases.put("not-an-object", l -> "[1,2,3]");
        int i = 0;
        for (Map.Entry<String, UnaryOperator<String>> c : cases.entrySet()) {
            Path dir = copyGolden("corrupt-" + c.getKey());
            editLine(dir.resolve("B"), 3, c.getValue());
            inconclusive(dir, "record-corrupt", "B", "observations.jsonl", 3);
            i++;
        }
        // a known kind whose fields have the wrong v1 types: endpoints not a list
        Path dir = copyGolden("corrupt-types");
        int mappingsLine = lineOfKind(dir.resolve("A"), "http.mappings");
        editLine(dir.resolve("A"), mappingsLine,
                l -> l.replaceFirst("\"endpoints\":\\[[^\\]]*\\]", "\"endpoints\":\"x\""));
        inconclusive(dir, "record-corrupt", "A", "observations.jsonl", mappingsLine);
        // manifest that is not JSON
        Path man = copyGolden("corrupt-manifest");
        Files.writeString(man.resolve("B/manifest.json"), "{\"protocol\":");
        inconclusive(man, "record-corrupt", "B", "manifest.json", 0);
        assertEquals(6, i);
    }

    @Test
    void buildFailedParallelTestsAndNoExchangesCarryTheirCodes() throws Exception {
        Path failed = copyGolden("build-failed");
        editManifest(failed.resolve("B"), m -> {
            m.put("build", "failed");
            return m;
        });
        inconclusive(failed, "build-failed", "B", "manifest.json", 0);

        Path parallel = copyGolden("parallel");
        editRecords(parallel.resolve("A"), o -> {
            if ("test.outcome".equals(o.get("kind"))) {
                Json.object(o.get("value")).put("parallelConfigured", true);
            }
            return o;
        });
        inconclusive(parallel, "parallel-tests", "A", null, 0);

        Path none = copyGolden("no-exchanges");
        Path b = none.resolve("B/observations.jsonl");
        FileUtil.writeLines(b, Files.readAllLines(b).stream().filter(l -> !l.contains("\"kind\":\"http.exchange\""))
                .toList());
        inconclusive(none, "no-exchanges", "B", "observations.jsonl", 0);
        assertEquals(json(none, "inconclusive", "message"), findings(none).get("inconclusiveReason"));
    }

    // ------------------------------------------------------------------ helpers

    /** Runs compare and checks the machine-readable reason; returns the {@code inconclusive} object. */
    private Map<String, Object> inconclusive(Path dir, String code, String side, String file, long line)
            throws Exception {
        int exit = compare(dir);
        assertEquals(2, exit, dir.toString());
        Map<String, Object> root = findings(dir);
        String text = Files.readString(dir.resolve("out/findings.json"));
        assertEquals(List.of(), ProtocolSchemas.currentOutputErrors(Doc.FINDINGS, text), text);
        Map<String, Object> why = Json.object(root.get("inconclusive"));
        assertEquals(code, why.get("code"), text);
        assertEquals(side, why.get("side"), text);
        assertEquals(file, why.get("file"), text);
        assertEquals(line, (long) Json.integer(why, "line", 0), text);
        assertEquals(why.get("message"), root.get("inconclusiveReason"), text);
        String md = Files.readString(dir.resolve("out/report.md"));
        assertTrue(md.contains((String) why.get("message")), md);
        return why;
    }

    private static Object json(Path dir, String obj, String field) throws Exception {
        return Json.object(findings(dir).get(obj)).get(field);
    }

    private Path copyGolden(String name) throws Exception {
        Path dir = tmp.resolve(name);
        for (String side : List.of("A", "A2", "B")) {
            Files.createDirectories(dir.resolve(side));
            for (String f : List.of("observations.jsonl", "manifest.json")) {
                Files.copy(GoldenV1Test.V1.resolve(side).resolve(f), dir.resolve(side).resolve(f));
            }
        }
        return dir;
    }

    private static int compare(Path dir) throws Exception {
        return Main.compare(dir.resolve("A"), dir.resolve("A2"), dir.resolve("B"), dir.resolve("out"), "regression");
    }

    private static Map<String, Object> findings(Path dir) throws Exception {
        return GoldenV1Test.json(dir.resolve("out/findings.json"));
    }

    private static void editRecords(Path side, UnaryOperator<Map<String, Object>> edit) throws Exception {
        Path f = side.resolve("observations.jsonl");
        List<String> out = new ArrayList<>();
        for (String l : Files.readAllLines(f, StandardCharsets.UTF_8)) {
            out.add(Json.write(edit.apply(Json.object(Json.parse(l)))));
        }
        FileUtil.writeLines(f, out);
    }

    private static void editLine(Path side, int line, UnaryOperator<String> edit) throws Exception {
        Path f = side.resolve("observations.jsonl");
        List<String> lines = new ArrayList<>(Files.readAllLines(f, StandardCharsets.UTF_8));
        String before = lines.get(line - 1);
        String after = edit.apply(before);
        assertTrue(!after.equals(before), "edit changed nothing on line " + line + ": " + before);
        lines.set(line - 1, after);
        FileUtil.writeLines(f, lines);
    }

    private static int lineOfKind(Path side, String kind) throws Exception {
        List<String> lines = Files.readAllLines(side.resolve("observations.jsonl"));
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).contains("\"kind\":\"" + kind + "\"")) {
                return i + 1;
            }
        }
        throw new AssertionError("no " + kind + " in " + side);
    }

    private static void editManifest(Path side, UnaryOperator<Map<String, Object>> edit) throws Exception {
        Path f = side.resolve("manifest.json");
        Files.writeString(f, Json.pretty(edit.apply(Json.object(Json.parse(Files.readString(f))))));
    }

    private static void append(Path side, String line) throws Exception {
        Path f = side.resolve("observations.jsonl");
        List<String> lines = new ArrayList<>(Files.readAllLines(f, StandardCharsets.UTF_8));
        lines.add(line);
        FileUtil.writeLines(f, lines);
    }
}
