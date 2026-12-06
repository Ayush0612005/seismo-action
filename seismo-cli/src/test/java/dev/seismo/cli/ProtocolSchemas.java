package dev.seismo.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;
import com.networknt.schema.ValidationMessage;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Test helper: the published (lenient) protocol schemas in {@code docs/protocol} and their strict test-only variants
 * in {@code src/test/resources/protocol/strict}. Our current output must pass both; older artifacts only the
 * lenient one.
 */
final class ProtocolSchemas {

    enum Doc {
        OBSERVATION("observation"), MANIFEST("manifest"), FINDINGS("findings");

        final String name;

        Doc(String name) {
            this.name = name;
        }
    }

    /** Published schemas, relative to the module directory (Surefire's working directory). */
    static final Path PUBLISHED = Path.of("..", "docs", "protocol");
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final JsonSchemaFactory FACTORY = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012);
    private static final Map<String, JsonSchema> CACHE = new ConcurrentHashMap<>();

    private ProtocolSchemas() {
    }

    static JsonSchema lenient(Doc d) {
        return CACHE.computeIfAbsent("lenient:" + d.name, k -> {
            try (InputStream in = Files.newInputStream(PUBLISHED.resolve(d.name + "-v1.schema.json"))) {
                return FACTORY.getSchema(in);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
    }

    static JsonSchema strict(Doc d) {
        return CACHE.computeIfAbsent("strict:" + d.name, k -> {
            String res = "/protocol/strict/" + d.name + "-v1.strict.schema.json";
            try (InputStream in = ProtocolSchemas.class.getResourceAsStream(res)) {
                if (in == null) {
                    throw new IllegalStateException("missing test resource " + res);
                }
                return FACTORY.getSchema(in);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
    }

    /** Violations of {@code schema} by one JSON document, as readable strings; empty when it conforms. */
    static List<String> errors(JsonSchema schema, String json) {
        JsonNode node;
        try {
            node = JSON.readTree(json);
        } catch (IOException e) {
            return List.of("not JSON: " + e.getMessage());
        }
        return schema.validate(node).stream().map(ValidationMessage::getMessage).sorted().toList();
    }

    /** Violations of both the lenient and the strict schema: what our current output must satisfy. */
    static List<String> currentOutputErrors(Doc d, String json) {
        List<String> out = new java.util.ArrayList<>();
        errors(lenient(d), json).forEach(m -> out.add("lenient: " + m));
        errors(strict(d), json).forEach(m -> out.add("strict: " + m));
        return out;
    }
}
