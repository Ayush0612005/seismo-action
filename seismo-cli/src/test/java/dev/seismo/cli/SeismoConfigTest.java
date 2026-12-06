package dev.seismo.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;
import java.io.InputStream;
import java.nio.file.Files;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.snakeyaml.engine.v2.api.Load;
import org.snakeyaml.engine.v2.api.LoadSettings;

/** Loading .seismo.yml: every part, and every kind of invalid config gives file:line:column (exit 3 in the CLI). */
class SeismoConfigTest {

    static final LocalDate BASE = LocalDate.parse("2026-12-04");

    static final String FULL = """
            version: 1
            ignore:
              - endpoint: "GET /api/**"
                header: X-Build
                reason: build stamp
              - path: "$.meta"
            accept:
              - id: f-303fb8f7134eb831
                reason: amount format change is intended
                expires: 2027-01-31
              - endpoint: "GET /api/orders/{id}"
                path: "$.amount"
                reason: same, by place
                expires: 2027-06-02
            redact:
              - field: "*nickname*"
              - path: "$.profile.address"
            unordered:
              - endpoint: "GET /api/authorities"
                path: "$"
              - path: "$.items[*].tags"
            """;

    static SeismoConfig load(String yaml) {
        return SeismoConfig.load(yaml, ".seismo.yml", BASE);
    }

    static String error(String yaml) {
        return assertThrows(SeismoConfig.ConfigException.class, () -> load(yaml)).getMessage();
    }

    @Test
    void everyPartIsRead() {
        SeismoConfig c = load(FULL);
        assertEquals(2, c.ignore.size());
        assertEquals("x-build", c.ignore.get(0).header(), "header names are case-insensitive");
        assertEquals(3, c.ignore.get(0).line());
        assertNull(c.ignore.get(1).endpoint());
        assertEquals(LocalDate.parse("2027-01-31"), c.accept.get(0).expires());
        assertEquals("$.amount", c.accept.get(1).path().text());
        assertTrue(c.redact.get(0).matchesName("userNickName"));
        assertEquals("$.profile.address", c.redact.get(1).path().text());
        assertEquals(2, c.unordered.size());
        assertEquals(List.of("ignore[0]", "ignore[1]", "accept[0]", "accept[1]", "redact[0]", "redact[1]",
                "unordered[0]", "unordered[1]"), c.rules().stream().map(SeismoConfig.Rule::name).toList());
        assertTrue(c.sha256().startsWith("sha256:"));
        assertEquals(0, load("version: 1\n").rules().size());
        assertEquals(0, load("version: 1\nignore:\n").rules().size());
    }

    @Test
    void invalidYamlNamesLineAndColumn() {
        // an unclosed flow sequence is detected where the input ends
        assertEquals(".seismo.yml:4:1: not valid YAML: ", error("version: 1\nignore:\n  - path: [\n").substring(0, 33));
        // a mapping key inside a plain scalar, on line 3
        assertTrue(error("version: 1\nignore:\n  - path: a: b\n").startsWith(".seismo.yml:3:"),
                error("version: 1\nignore:\n  - path: a: b\n"));
        assertTrue(error("version: 1\n---\nversion: 1\n").startsWith(".seismo.yml:"), "two documents");
        assertTrue(error("").contains("empty"));
        assertTrue(error("- 1\n").startsWith(".seismo.yml:1:1: the config must be a mapping"));
    }

    @Test
    void unknownKeysAreErrorsAtTheKey() {
        assertEquals(".seismo.yml:2:1: unknown key 'ignroe' in the config (allowed: accept, ignore, redact, unordered,"
                + " version)", error("version: 1\nignroe: []\n"));
        assertEquals(".seismo.yml:4:5: unknown key 'resaon' in ignore[0] (allowed: endpoint, header, path, reason)",
                error("version: 1\nignore:\n  - path: $.a\n    resaon: x\n"));
    }

    @Test
    void duplicateKeysAnchorsAndAliasesAreErrors() {
        assertEquals(".seismo.yml:2:1: duplicate key 'version'", error("version: 1\nversion: 1\n"));
        assertTrue(error("version: 1\nignore:\n  - &a {path: $.a}\n  - *a\n").contains("anchors and aliases"));
    }

    @Test
    void versionIsRequiredAndMustBeOne() {
        assertEquals(".seismo.yml:1:1: missing \"version: 1\"", error("ignore: []\n"));
        assertEquals(".seismo.yml:1:10: version 2 is not supported; this seismo reads version 1 (upgrade seismo)",
                error("version: 2\n"));
    }

    @Test
    void acceptNeedsReasonAndExpiryAndAnIdOrAPlace() {
        assertEquals(".seismo.yml:3:5: accept[0] needs a reason",
                error("version: 1\naccept:\n  - id: f-303fb8f7134eb831\n    expires: 2027-01-01\n"));
        assertEquals(".seismo.yml:3:5: accept[0] needs an expiry date (expires: YYYY-MM-DD)",
                error("version: 1\naccept:\n  - id: f-303fb8f7134eb831\n    reason: r\n"));
        assertTrue(error("version: 1\naccept:\n  - reason: r\n    expires: 2027-01-01\n")
                .contains("needs an id, or an endpoint and a path"));
        assertTrue(error("version: 1\naccept:\n  - endpoint: GET /a\n    reason: r\n    expires: 2027-01-01\n")
                .contains("needs an id, or an endpoint and a path"));
        assertTrue(error("version: 1\naccept:\n  - id: f-303fb8f7134eb831\n    path: $.a\n    reason: r\n"
                + "    expires: 2027-01-01\n").contains("not both"));
        assertEquals(".seismo.yml:3:9: 'f-12' is not a finding id (f- and 16 hex digits, e.g. f-303fb8f7134eb831)",
                error("version: 1\naccept:\n  - id: f-12\n    reason: r\n    expires: 2027-01-01\n"));
        assertEquals(".seismo.yml:5:14: '2027-02-30' is not a date (YYYY-MM-DD)",
                error("version: 1\naccept:\n  - id: f-303fb8f7134eb831\n    reason: r\n    expires: 2027-02-30\n"));
        assertTrue(error("version: 1\naccept:\n  - id: f-303fb8f7134eb831\n    reason: \"\"\n    expires: 2027-01-01\n")
                .contains("reason must not be empty"));
    }

    @Test
    void expiryIsCappedAt180DaysAfterTheBaseCommitDate() {
        String ok = "version: 1\naccept:\n  - id: f-303fb8f7134eb831\n    reason: r\n    expires: 2027-06-02\n";
        assertEquals(LocalDate.parse("2027-06-02"), load(ok).accept.get(0).expires(), "exactly 180 days is allowed");
        assertEquals(".seismo.yml:5:14: expires 2027-06-03 is more than 180 days after the base commit date "
                + "(2026-12-04); the latest allowed is 2027-06-02", error(ok.replace("2027-06-02", "2027-06-03")));
        load(ok.replace("2027-06-02", "2026-01-01")); // already expired: valid, it just does not suppress anything
    }

    @Test
    void patternsAndShapesAreChecked() {
        assertTrue(error("version: 1\nignore:\n  - path: items\n").startsWith(".seismo.yml:3:11: path: a JSON path starts with $"));
        assertTrue(error("version: 1\nignore:\n  - endpoint: /api\n").startsWith(".seismo.yml:3:15: endpoint: "));
        assertTrue(error("version: 1\nignore:\n  - header: vary\n    path: $.a\n").contains("either header or path"));
        assertTrue(error("version: 1\nignore:\n  - reason: r\n").contains("needs at least one of"));
        assertTrue(error("version: 1\nignore:\n  - header: \"a b\"\n").contains("is not a header name"));
        assertTrue(error("version: 1\nignore: {path: $.a}\n").contains("ignore must be a list"));
        assertTrue(error("version: 1\nredact:\n  - field: a\n    path: $.b\n").contains("exactly one of field, path"));
        assertTrue(error("version: 1\nredact:\n  - field: \"a/b\"\n").contains("a field pattern is"));
        assertTrue(error("version: 1\nunordered:\n  - endpoint: GET /a\n").contains("needs a path"));
        assertTrue(error("version: 1\nignore:\n  - path: [$.a]\n").contains("path must be a single value"));
    }

    @Test
    void sizeAndEncodingLimits() {
        String big = "version: 1\n# " + "x".repeat(SeismoConfig.MAX_BYTES) + "\n";
        assertTrue(error(big).contains("larger than 64 KiB"));
        SeismoConfig.ConfigException e = assertThrows(SeismoConfig.ConfigException.class,
                () -> Main.readConfig(new byte[] {'v', (byte) 0xC3, (byte) 0x28}, ".seismo.yml"));
        assertEquals(".seismo.yml:1:1: not valid UTF-8", e.getMessage());
    }

    @Test
    void theConfigOfCompareIsCheckedToo(@org.junit.jupiter.api.io.TempDir java.nio.file.Path tmp) throws Exception {
        java.nio.file.Path cfg = tmp.resolve("bad.yml");
        Files.writeString(cfg, "version: 1\nignore:\n  - hedaer: vary\n");
        SeismoConfig.ConfigException e = assertThrows(SeismoConfig.ConfigException.class,
                () -> Main.compare(GoldenV1Test.V1.resolve("A"), null, GoldenV1Test.V1.resolve("B"), tmp.resolve("o"),
                        "regression", cfg));
        assertTrue(e.getMessage().startsWith("bad.yml:3:5: unknown key 'hedaer'"), e.getMessage());
    }

    // ------------------------------------------------------------------ the published schema agrees with the loader

    @Test
    void thePublishedConfigSchemaAcceptsWhatTheLoaderAcceptsAndRejectsShapeErrors() throws Exception {
        JsonSchema schema;
        try (InputStream in = Files.newInputStream(ProtocolSchemas.PUBLISHED.resolve("config-v1.schema.json"))) {
            schema = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012).getSchema(in);
        }
        for (String ok : List.of(FULL, "version: 1\n", "version: 1\nignore:\n  - header: vary\n")) {
            load(ok);
            assertEquals("[]", schema.validate(json(ok)).toString(), ok);
        }
        for (String bad : List.of("version: 1\nignroe: []\n", "ignore: []\n", "version: 2\n",
                "version: 1\nignore:\n  - header: vary\n    path: $.a\n",
                "version: 1\naccept:\n  - id: f-303fb8f7134eb831\n    expires: 2027-01-01\n",
                "version: 1\naccept:\n  - id: f-303fb8f7134eb831\n    path: $.a\n    reason: r\n    expires: 2027-01-01\n",
                "version: 1\nredact:\n  - field: a\n    path: $.b\n", "version: 1\nunordered:\n  - endpoint: GET /a\n")) {
            assertThrows(SeismoConfig.ConfigException.class, () -> load(bad), bad);
            assertTrue(!schema.validate(json(bad)).isEmpty(), "the schema should reject: " + bad);
        }
    }

    /** The config schema follows the same compatibility policy as the protocol documents. */
    @Test
    void theConfigSchemaDiffersFromItsFrozenCopyOnlyAdditively() throws Exception {
        var frozen = ProtocolVersioningTest.read(ProtocolVersioningTest.FROZEN.resolve("v1/config-v1.schema.json"));
        var published = ProtocolVersioningTest.read(ProtocolSchemas.PUBLISHED.resolve("config-v1.schema.json"));
        ProtocolVersioningTest.Diff d = ProtocolVersioningTest.diff(frozen, published);
        assertEquals(List.of(), d.breaking(), "config v1: breaking change; add config-v2.schema.json instead");
        assertEquals(List.of(), ProtocolVersioningTest.missingFromChangelog(
                Files.readString(ProtocolVersioningTest.CHANGELOG), "config", 1, d.additions()));
        // and the rule catches a removed key
        var narrowed = ProtocolVersioningTest.copy(frozen);
        ((java.util.Map<?, ?>) narrowed.get("properties")).remove("unordered");
        assertTrue(ProtocolVersioningTest.diff(frozen, narrowed).breaking().stream().anyMatch(b -> b.contains("unordered")),
                ProtocolVersioningTest.diff(frozen, narrowed).toString());
    }

    /** YAML to JSON for the schema check (tests only; the CLI never constructs objects from YAML). */
    static JsonNode json(String yaml) {
        Object o = new Load(LoadSettings.builder().build()).loadFromString(yaml);
        return new ObjectMapper().valueToTree(o);
    }

}
