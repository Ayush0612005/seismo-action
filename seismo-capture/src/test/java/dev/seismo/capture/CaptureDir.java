package dev.seismo.capture;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

/** Test helper: points capture at an empty directory under target/ and reads back the exchanges of one test. */
final class CaptureDir {

    private CaptureDir() {
    }

    static Path enable(String name) throws IOException {
        Path dir = Files.createDirectories(Path.of("target", name));
        try (Stream<Path> files = Files.list(dir)) {
            for (Path p : files.toList()) {
                Files.delete(p);
            }
        }
        ObservationWriter.resetGlobal();
        System.setProperty(CaptureSettings.DIR_PROPERTY, dir.toString());
        return dir;
    }

    static void disable() {
        ObservationWriter.resetGlobal();
        System.clearProperty(CaptureSettings.DIR_PROPERTY);
    }

    /** The {@code http.exchange} lines written while test method {@code testMethod} ran. */
    static List<String> exchangesOf(Path dir, String testMethod) throws IOException {
        try (Stream<Path> files = Files.list(dir)) {
            return files.flatMap(CaptureDir::lines)
                    .filter(l -> l.contains("\"kind\":\"http.exchange\""))
                    .filter(l -> l.contains("[method:" + testMethod + "()]"))
                    .toList();
        }
    }

    private static Stream<String> lines(Path p) {
        try {
            return Files.readAllLines(p, StandardCharsets.UTF_8).stream();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
