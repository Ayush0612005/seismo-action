package dev.seismo.cli;

/**
 * The build of a commit: Maven when it has a root {@code pom.xml}, else Gradle (F8), else Python with pytest (F10,
 * D42) when it has a root {@code pyproject.toml}, {@code requirements.txt}, {@code setup.py} or {@code setup.cfg}.
 */
enum Build {
    MAVEN("java-maven"), GRADLE("java-gradle"), PYTHON("python-pytest");

    /** The manifest's {@code runner}. */
    final String runner;

    Build(String runner) {
        this.runner = runner;
    }
}
