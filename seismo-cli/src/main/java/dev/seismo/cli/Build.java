package dev.seismo.cli;

/** The build tool of a commit (F8): Maven when it has a root {@code pom.xml}, else Gradle. */
enum Build {
    MAVEN("java-maven"), GRADLE("java-gradle");

    /** The manifest's {@code runner}. */
    final String runner;

    Build(String runner) {
        this.runner = runner;
    }
}
