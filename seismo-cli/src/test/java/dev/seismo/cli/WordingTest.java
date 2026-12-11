package dev.seismo.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** Text Seismo generates never calls a change safe (P2), and the docs state what the code does. */
class WordingTest {

    private static final Pattern LITERAL = Pattern.compile("\"(?:\\\\.|[^\"\\\\])*\"");
    private static final Pattern SAFE = Pattern.compile("\\bsafe(ly)?\\b", Pattern.CASE_INSENSITIVE);

    @Test
    void noStringLiteralSaysSafeExceptNeverMeansSafeToMerge() throws Exception {
        List<String> hits = new ArrayList<>();
        try (Stream<Path> files = Files.list(Path.of("src/main/java/dev/seismo/cli"))) {
            for (Path f : files.filter(p -> p.toString().endsWith(".java")).sorted().toList()) {
                for (String line : Files.readAllLines(f)) {
                    String s = line.strip();
                    if (s.startsWith("*") || s.startsWith("//") || s.startsWith("/*")) {
                        continue;
                    }
                    Matcher m = LITERAL.matcher(line);
                    while (m.find()) {
                        if (SAFE.matcher(m.group().replaceAll("means \\\\\"safe to merge\\\\\"", "")).find()) {
                            hits.add(f.getFileName() + ": " + s);
                        }
                    }
                }
            }
        }
        assertEquals(List.of(), hits);
    }

    @Test
    void architectureDoesNotClaimUniqueSeqOrUnredactedPaths() throws Exception {
        Path doc = Path.of("..", "docs", "architecture.md");
        assumeTrue(Files.exists(doc), "the public export has no architecture.md");
        String text = Files.readString(doc);
        assertFalse(text.contains("raw request path, which is not redacted"), "unmatched paths are redacted");
        assertFalse(text.contains("`seq` is renumbered so it is unique"), "seq is unique per capture file");
        assertFalse(text.contains("`seq` is already unique per side"), "seq is unique per capture file");
    }
}
