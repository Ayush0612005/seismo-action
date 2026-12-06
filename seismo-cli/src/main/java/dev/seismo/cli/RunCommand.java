package dev.seismo.cli;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

/**
 * {@code seismo run}: one side of a comparison. Checks out {@code --rev} into a temporary shared clone, records the
 * resolved dependencies, adds seismo-capture (test scope) to the clone's root pom only, runs the project's own
 * tests with capture on and writes {@code <out>/<label>/observations.jsonl} and {@code manifest.json}.
 * The repository itself is never modified.
 */
final class RunCommand {

    static final List<String> LABELS = List.of("A", "A2", "B");
    /** Label of a run without capture, used only to measure capture overhead; never compared. */
    static final String NO_CAPTURE_LABEL = "N";
    private static final Pattern CONTAINER_IMAGE = Pattern.compile("Creating container for image: (\\S+)");

    /**
     * @param mavenArgs extra build arguments, for Maven or Gradle (F8)
     * @param gradle    the Gradle command when the project has no wrapper ({@code gradlew} is used when it does)
     * @param python    the Python that creates each side's virtual environment (F10)
     */
    record Options(Path repo, String rev, String label, Path out, String mvn, String goal, List<String> mavenArgs,
            String javaHome, boolean keepCheckout, boolean capture, String gradle, String python) {

        Options(Path repo, String rev, String label, Path out, String mvn, String goal, List<String> mavenArgs,
                String javaHome, boolean keepCheckout, boolean capture) {
            this(repo, rev, label, out, mvn, goal, mavenArgs, javaHome, keepCheckout, capture, "gradle");
        }

        Options(Path repo, String rev, String label, Path out, String mvn, String goal, List<String> mavenArgs,
                String javaHome, boolean keepCheckout, boolean capture, String gradle) {
            this(repo, rev, label, out, mvn, goal, mavenArgs, javaHome, keepCheckout, capture, gradle,
                    Proc.windows() ? "python" : "python3");
        }
    }

    static Options options(Args a) {
        String label = a.required("label");
        boolean capture = !a.flag("no-capture");
        if (capture ? !LABELS.contains(label) : !label.equals(NO_CAPTURE_LABEL)) {
            throw new Args.UsageException("--label must be one of " + LABELS + ", or " + NO_CAPTURE_LABEL
                    + " with --no-capture");
        }
        return options(a, Path.of(a.required("repo")).toAbsolutePath().normalize(), a.required("rev"), label,
                Path.of(a.required("out")).toAbsolutePath().normalize(), a.get("java-home", null), capture);
    }

    /** Shared run options (mvn, goal, maven args, keep-checkout) from {@code a}; the rest given; capture on. */
    static Options options(Args a, Path repo, String rev, String label, Path out, String javaHome) {
        return options(a, repo, rev, label, out, javaHome, true);
    }

    static Options options(Args a, Path repo, String rev, String label, Path out, String javaHome,
            boolean capture) {
        String extra = a.get("build-args", a.get("maven-args", "")).trim();
        return new Options(repo, rev, label, out, a.get("mvn", Proc.windows() ? "mvn.cmd" : "mvn"),
                a.get("goal", "test"), extra.isEmpty() || extra.equals("true") ? List.of()
                        : Arrays.asList(extra.split("\\s+")),
                javaHome, a.flag("keep-checkout"), capture, a.get("gradle", Proc.windows() ? "gradle.bat" : "gradle"),
                a.get("python", Proc.windows() ? "python" : "python3"));
    }

    /** @return 0 when the build ran, 2 when it failed (the side is inconclusive) */
    static int run(Options o) throws Exception {
        Path side = o.out().resolve(o.label());
        Path work = o.out().resolve(".work").resolve(o.label());
        Files.createDirectories(side);
        Files.deleteIfExists(side.resolve("build.log"));
        Path log = side.resolve("build.log");
        Path raw = side.resolve("raw");
        Files.deleteIfExists(side.resolve("observations.jsonl"));
        FileUtil.deleteTree(raw);
        Files.createDirectories(raw);

        Instant started = Instant.now();
        Preflight.repo(o.repo());
        String commit = Preflight.commit(o.repo(), o.rev(), "--rev");
        Build build = Preflight.build(o.repo(), commit);
        if (build == Build.MAVEN) {
            Preflight.tools(o.mvn(), o.javaHome());
        } else if (o.javaHome() != null && !Files.isDirectory(Path.of(o.javaHome()))) {
            throw new Args.UsageException("--java-home: no such folder: " + o.javaHome());
        }
        FileUtil.deleteTree(work);
        Files.createDirectories(work.getParent());
        // A separate clone sharing the object store, not a worktree: build plugins that read git metadata
        // (git-commit-id) would otherwise read the parent repository's HEAD.
        Proc.output(o.repo(), null, "git", "clone", "-q", "--shared", "--no-checkout", o.repo().toString(),
                work.toString());
        Proc.output(work, null, "git", "checkout", "-q", "--detach", commit);

        Map<String, String> env = new HashMap<>();
        if (o.javaHome() != null) {
            env.put("JAVA_HOME", o.javaHome());
        }
        env.put("TESTCONTAINERS_REUSE_ENABLE", "false");
        int exit;
        List<String> testCmd;
        String mvnVersion;
        Duration testTime;
        try {
          if (build == Build.PYTHON) {
            // F10 (D42): a virtual environment per side, the project installed into it, then its own pytest run
            String python = o.python();
            try {
                mvnVersion = Proc.output(work, env, python, "--version");
            } catch (IOException e) {
                if (String.valueOf(e.getMessage()).startsWith("Cannot run program")) {
                    throw new Args.UsageException("Python not found: '" + python + "' could not be started (put "
                            + "Python 3.9 or newer on the PATH, or pass --python <path to python>)");
                }
                throw e;
            }
            Path tools = o.out().resolve(".work").resolve("seismo-python");
            writePythonTools(tools);
            Path venv = o.out().resolve(".work").resolve("venv-" + o.label());
            FileUtil.deleteTree(venv);
            int setup = Proc.run(work, log, env, List.of(python, "-m", "venv", venv.toString()));
            String vpy = venvPython(venv).toString();
            env.put("PIP_DISABLE_PIP_VERSION_CHECK", "1");
            env.put("PYTHONDONTWRITEBYTECODE", "1");
            if (setup == 0) {
                Proc.run(work, log, env, List.of(vpy, "-m", "pip", "install", "-q", "--upgrade", "pip"));
                for (List<String> cmd : pythonInstall(work, vpy, tools)) {
                    setup = Proc.run(work, log, env, cmd);
                    if (setup != 0) {
                        break;
                    }
                }
            }
            if (setup == 0 && Proc.run(work, log, env, List.of(vpy, "-c", "import pytest")) != 0) {
                setup = Proc.run(work, log, env, List.of(vpy, "-m", "pip", "install", "-q", "pytest"));
            }
            Path deps = side.resolve("dependencies.txt");
            Path direct = side.resolve("dependencies-direct.txt");
            Files.deleteIfExists(deps);
            Files.deleteIfExists(direct);
            if (setup == 0) {
                Proc.run(work, log, env, List.of(vpy, tools.resolve("seismo_deps.py").toString(), deps.toString(),
                        direct.toString(), work.toString()));
            }
            List<String> pytest = new ArrayList<>(List.of(vpy, "-m", "pytest", "-p", "no:cacheprovider"));
            if (o.capture()) {
                env.put("SEISMO_CAPTURE_DIR", raw.toString());
                env.put("PYTHONPATH", tools + java.io.File.pathSeparator
                        + System.getenv().getOrDefault("PYTHONPATH", ""));
                pytest.addAll(List.of("-p", "seismo_pytest"));
            }
            testCmd = Proc.concat(pytest, o.mavenArgs());
            Instant testStarted = Instant.now();
            exit = setup != 0 ? setup : pytestExit(Proc.run(work, log, env, testCmd));
            testTime = Duration.between(testStarted, Instant.now());
            FileUtil.deleteTree(venv);
          } else if (build == Build.GRADLE) {
            String gradle = gradleCommand(work, o.gradle());
            try {
                mvnVersion = Proc.output(work, env, gradle, "--version", "--no-daemon");
            } catch (IOException e) {
                if (String.valueOf(e.getMessage()).startsWith("Cannot run program")) {
                    throw new Args.UsageException("Gradle not found: the project has no gradlew and '" + gradle
                            + "' could not be started (put Gradle on the PATH, or pass --gradle <path to gradle>)");
                }
                throw e;
            }
            Path init = o.out().resolve(".work").resolve("seismo-init-" + o.label() + ".gradle");
            writeInitScript(init);
            List<String> common = List.of("--no-daemon", "--no-configuration-cache", "--no-build-cache",
                    "--console=plain", "-I", init.toString());
            // 1. resolved dependencies (runtime and test classpaths of every project), before capture is added
            Path deps = side.resolve("dependencies.txt");
            Path direct = side.resolve("dependencies-direct.txt");
            Files.deleteIfExists(deps);
            Files.deleteIfExists(direct);
            env.put("SEISMO_DEPS_FILE", deps.toString());
            env.put("SEISMO_DEPS_DIRECT_FILE", direct.toString());
            Proc.run(work, log, env, Proc.concat(Proc.concat(List.of(gradle), common),
                    Proc.concat(List.of("-q", "seismoDependencies"), o.mavenArgs())));
            env.remove("SEISMO_DEPS_FILE");
            env.remove("SEISMO_DEPS_DIRECT_FILE");
            if (o.capture()) {
                // 2. the capture jar, through the init script (never the repository's build files)
                env.put("SEISMO_CAPTURE_JAR", captureJar().toString());
                env.put("SEISMO_CAPTURE_DIR", raw.toString());
            }
            // 3. the project's own tests (failures ignored by the init script, like maven.test.failure.ignore)
            testCmd = Proc.concat(Proc.concat(List.of(gradle), common),
                    Proc.concat(List.of(o.goal(), "--continue"), o.mavenArgs()));
            Instant testStarted = Instant.now();
            exit = Proc.run(work, log, env, testCmd);
            testTime = Duration.between(testStarted, Instant.now());
          } else {
            mvnVersion = Proc.output(work, env, o.mvn(), "-v");
            // 1. resolved dependencies, before anything is added
            Path deps = side.resolve("dependencies.txt");
            Files.deleteIfExists(deps);
            Proc.run(work, log, env, Proc.concat(List.of(o.mvn(), "-B", "-ntp", "dependency:list",
                    "-DappendOutput=true", "-DoutputFile=" + deps), o.mavenArgs()));
            // F1a: the same list without transitive dependencies, so each change is marked direct or transitive
            Path direct = side.resolve("dependencies-direct.txt");
            Files.deleteIfExists(direct);
            Proc.run(work, log, env, Proc.concat(List.of(o.mvn(), "-B", "-ntp", "dependency:list",
                    "-DexcludeTransitive=true", "-DappendOutput=true", "-DoutputFile=" + direct), o.mavenArgs()));
            if (o.capture()) {
                // 2. capture jar into the clone's pom (never the repository's working copy)
                addCaptureDependency(work.resolve("pom.xml"));
                env.put("SEISMO_CAPTURE_DIR", raw.toString());
            }
            // 3. the project's own tests
            testCmd = Proc.concat(List.of(o.mvn(), "-B", "-ntp", o.goal(), "-Dmaven.test.failure.ignore=true"),
                    o.mavenArgs());
            Instant testStarted = Instant.now();
            exit = Proc.run(work, log, env, testCmd);
            testTime = Duration.between(testStarted, Instant.now());
          }
        } finally {
            if (!o.keepCheckout()) {
                FileUtil.deleteTree(work);
            }
        }
        Instant finished = Instant.now();
        if (o.capture() && exit != 0) {
            missingCaptureJar(Files.readString(log, StandardCharsets.UTF_8));
        }

        // merge per-JVM capture files, then dependencies
        List<String> lines = new ArrayList<>();
        try (var files = Files.list(raw)) {
            for (Path f : files.filter(p -> p.toString().endsWith(".jsonl")).sorted().toList()) {
                lines.addAll(Files.readAllLines(f, StandardCharsets.UTF_8));
            }
        }
        Path depsFile = side.resolve("dependencies.txt");
        Path directFile = side.resolve("dependencies-direct.txt");
        java.util.Set<String> directKeys = null;
        if (Files.exists(directFile)) {
            directKeys = new TreeSet<>();
            for (String[] d : dependencies(directFile)) {
                directKeys.add(d[0]);
            }
        }
        long seq = 0;
        for (String[] d : Files.exists(depsFile) ? dependencies(depsFile) : List.<String[]>of()) {
            lines.add(depRecord(++seq, d, directKeys == null ? null : directKeys.contains(d[0])));
        }
        // "\n" on every OS, like seismo-capture's ObservationWriter
        FileUtil.writeLines(side.resolve("observations.jsonl"), lines);
        FileUtil.deleteTree(raw);

        Observations obs = Observations.load(side);
        String buildLog = Files.readString(log, StandardCharsets.UTF_8);
        TreeSet<String> images = new TreeSet<>();
        Matcher m = CONTAINER_IMAGE.matcher(buildLog);
        while (m.find()) {
            images.add(m.group(1));
        }

        Map<String, Object> man = manifest(o, commit, started, finished, testTime, testCmd, exit, mvnVersion, obs,
                images, build);
        Files.writeString(side.resolve("manifest.json"), Json.pretty(man), StandardCharsets.UTF_8);
        System.err.println("[seismo] " + o.label() + ": build " + man.get("build") + ", "
                + obs.outcomes().size() + " tests, " + man.get("exchanges") + " exchanges, "
                + man.get("durationSeconds") + " s");
        return exit == 0 ? 0 : 2;
    }

    /** One {@code dep.resolved} record: d = [group:artifact:type[:classifier], version, scope]. */
    static String depRecord(long seq, String[] d) {
        return depRecord(seq, d, null);
    }

    /** {@code direct}: declared by the project itself (F1a); null leaves the field out (not known). */
    static String depRecord(long seq, String[] d, Boolean direct) {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("version", d[1]);
        value.put("scope", d[2]);
        if (direct != null) {
            value.put("direct", direct);
        }
        Map<String, Object> obs = new LinkedHashMap<>();
        obs.put("schema", "seismo.observation/v1");
        obs.put("kind", "dep.resolved");
        obs.put("seq", new Json.Num(Long.toString(seq)));
        obs.put("testId", null);
        obs.put("key", d[0]);
        obs.put("value", value);
        return Json.write(obs);
    }

    /** The side's {@code manifest.json} content (docs/protocol/manifest-v1.schema.json). */
    static Map<String, Object> manifest(Options o, String commit, Instant started, Instant finished,
            Duration testTime, List<String> testCmd, int exit, String mvnVersion, Observations obs,
            java.util.Collection<String> images) {
        return manifest(o, commit, started, finished, testTime, testCmd, exit, mvnVersion, obs, images, Build.MAVEN);
    }

    /** {@code toolVersion}: the output of {@code mvn -v} or {@code gradle --version}. */
    static Map<String, Object> manifest(Options o, String commit, Instant started, Instant finished,
            Duration testTime, List<String> testCmd, int exit, String toolVersion, Observations obs,
            java.util.Collection<String> images, Build build) {
        String mvnVersion = toolVersion;
        Map<String, Object> man = new LinkedHashMap<>();
        man.put("protocol", "seismo.observation/v1");
        man.put("tool", "seismo " + Main.VERSION);
        man.put("runner", build.runner);
        man.put("label", o.label());
        man.put("commit", commit);
        man.put("rev", o.rev());
        man.put("startedAt", started.toString());
        man.put("finishedAt", finished.toString());
        man.put("durationSeconds", new Json.Num(Long.toString(Duration.between(started, finished).toSeconds())));
        // the project's test command alone (no clone, no dependency:list): the basis for capture overhead
        man.put("testSeconds", new Json.Num(Long.toString(testTime.toSeconds())));
        man.put("capture", o.capture());
        // the executable's file name only: --mvn may be an absolute local path, and artifacts carry no local paths
        List<String> command = new ArrayList<>(testCmd);
        if (!command.isEmpty()) {
            command.set(0, executableName(command.get(0)));
        }
        for (int i = 1; i < command.size(); i++) { // F8: the init script's path is local
            if (command.get(i - 1).equals("-I")) {
                command.set(i, executableName(command.get(i)));
            }
        }
        man.put("command", command);
        man.put("exitStatus", new Json.Num(Integer.toString(exit)));
        man.put("build", exit == 0 ? "ok" : "failed");
        man.put("maven", build == Build.MAVEN ? firstLine(mvnVersion, "Apache Maven") : null);
        if (build == Build.GRADLE) { // F8: "Gradle 8.14.3"; the JVM line is "Launcher JVM: 21.0.9 (...)"
            man.put("gradle", firstLine(mvnVersion, "Gradle "));
        }
        if (build == Build.PYTHON) { // F10: "Python 3.12.8"
            man.put("python", firstLine(mvnVersion, "Python "));
        }
        String java = build == Build.MAVEN ? firstLine(mvnVersion, "Java version")
                : build == Build.GRADLE ? gradleJava(firstLine(mvnVersion, "Launcher JVM:")) : null;
        // drop ", runtime: <install path>": no local paths in artifacts
        man.put("java", java == null ? null : java.replaceFirst(",\\s*runtime:.*$", ""));
        man.put("os", System.getProperty("os.name") + " " + System.getProperty("os.version"));
        String image = System.getenv("ImageOS");
        man.put("image", image == null ? null : image + " " + System.getenv("ImageVersion"));
        man.put("springBoot", obs.bootVersion());
        man.put("parallelTests", obs.parallelConfigured());
        man.put("tests", new Json.Num(Integer.toString(obs.outcomes().size())));
        man.put("exchanges", new Json.Num(Integer.toString(obs.exchanges().size() + obs.unkeyedExchanges())));
        man.put("containerImages", new ArrayList<>(images));
        return man;
    }

    /**
     * A build that failed only because the capture jar is not in the local Maven repository is a setup step the user
     * has not done, not an inconclusive comparison: say how to do it (polish before outside testers, 5 Dec 2026).
     */
    static void missingCaptureJar(String buildLog) {
        String artifact = "dev.seismo:seismo-capture:jar:" + Main.VERSION;
        if (buildLog.contains(artifact) && (buildLog.contains("Could not find artifact")
                || buildLog.contains("Could not resolve") || buildLog.contains("was not found in"))) {
            throw new Args.UsageException("the capture jar " + artifact + " is not in your local Maven repository. "
                    + "Install it once with: mvn install:install-file -Dfile=seismo-capture-" + Main.VERSION
                    + ".jar -DgroupId=dev.seismo -DartifactId=seismo-capture -Dversion=" + Main.VERSION
                    + " -Dpackaging=jar");
        }
    }

    static void addCaptureDependency(Path pom) throws Exception {
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        Document doc = f.newDocumentBuilder().parse(pom.toFile());
        Element project = doc.getDocumentElement();
        Element deps = null;
        for (Node n = project.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element e && e.getTagName().equals("dependencies")) {
                deps = e;
            }
        }
        if (deps == null) {
            deps = doc.createElement("dependencies");
            project.appendChild(deps);
        }
        Element d = doc.createElement("dependency");
        for (String[] kv : new String[][] {{"groupId", "dev.seismo"}, {"artifactId", "seismo-capture"},
                {"version", Main.VERSION}, {"scope", "test"}}) {
            Element e = doc.createElement(kv[0]);
            e.setTextContent(kv[1]);
            d.appendChild(e);
        }
        deps.appendChild(d);
        var t = TransformerFactory.newInstance().newTransformer();
        t.setOutputProperty(OutputKeys.ENCODING, "UTF-8");
        t.transform(new DOMSource(doc), new StreamResult(pom.toFile()));
    }

    /** The project's Gradle wrapper when the commit has one (as its build expects), else {@code fallback}. */
    static String gradleCommand(Path work, String fallback) throws IOException {
        Path wrapper = work.resolve(Proc.windows() ? "gradlew.bat" : "gradlew");
        if (Files.isRegularFile(wrapper)) {
            if (!Proc.windows()) {
                wrapper.toFile().setExecutable(true);
            }
            return wrapper.toString();
        }
        return fallback;
    }

    static void writeInitScript(Path to) throws IOException {
        Files.createDirectories(to.getParent());
        try (var in = RunCommand.class.getResourceAsStream("seismo-init.gradle")) {
            if (in == null) {
                throw new IllegalStateException("seismo-init.gradle missing from the jar");
            }
            Files.write(to, in.readAllBytes());
        }
    }

    /** The pytest plugin and the dependency lister, bundled in the jar (F10). */
    static void writePythonTools(Path dir) throws IOException {
        Files.createDirectories(dir);
        for (String f : List.of("seismo_pytest.py", "seismo_deps.py")) {
            try (var in = RunCommand.class.getResourceAsStream("python/" + f)) {
                if (in == null) {
                    throw new IllegalStateException(f + " missing from the jar");
                }
                Files.write(dir.resolve(f), in.readAllBytes());
            }
        }
    }

    static Path venvPython(Path venv) {
        return Proc.windows() ? venv.resolve("Scripts").resolve("python.exe") : venv.resolve("bin").resolve("python");
    }

    private static final java.util.regex.Pattern GROUP = java.util.regex.Pattern.compile(
            "(?m)^\\s*([A-Za-z0-9][A-Za-z0-9_-]*)\\s*=\\s*\\[");

    /**
     * How the project is installed into the side's environment, from the files at its root: every
     * {@code requirements*.txt} ({@code requirements.txt} first), the project itself when it is a package
     * ({@code pip install -e .} with the common test extras), and the PEP 735 dependency groups of
     * {@code pyproject.toml} (as uv projects declare their test tools). Poetry's own groups are not read.
     */
    static List<List<String>> pythonInstall(Path work, String vpy) throws IOException {
        return pythonInstall(work, vpy, null);
    }

    /** {@code tools}: where seismo_deps.py is (it installs the declared dependencies of a project without a build). */
    static List<List<String>> pythonInstall(Path work, String vpy, Path tools) throws IOException {
        List<List<String>> cmds = new ArrayList<>();
        List<Path> reqs = new ArrayList<>();
        try (var files = Files.list(work)) {
            files.filter(p -> p.getFileName().toString().matches("requirements[\\w.-]*\\.txt")).sorted((x, y) -> {
                boolean xa = x.getFileName().toString().equals("requirements.txt");
                boolean ya = y.getFileName().toString().equals("requirements.txt");
                return xa == ya ? x.compareTo(y) : xa ? -1 : 1;
            }).forEach(reqs::add);
        }
        for (Path r : reqs) {
            cmds.add(List.of(vpy, "-m", "pip", "install", "-q", "-r", r.getFileName().toString()));
        }
        Path pyproject = work.resolve("pyproject.toml");
        String toml = Files.isRegularFile(pyproject) ? Files.readString(pyproject, StandardCharsets.UTF_8) : "";
        boolean pkg = Files.isRegularFile(work.resolve("setup.py")) || Files.isRegularFile(work.resolve("setup.cfg"))
                || toml.contains("[build-system]") || toml.contains("[tool.poetry]");
        if (pkg) {
            cmds.add(List.of(vpy, "-m", "pip", "install", "-q", "-e", ".[test,tests,testing,dev]"));
        } else if (toml.contains("[project]")) {
            // a uv-style application: [project] dependencies without a build system; the project is not a package,
            // so its declared dependencies are installed and its code is used from the checkout
            String script = tools == null ? "seismo_deps.py" : tools.resolve("seismo_deps.py").toString();
            cmds.add(List.of(vpy, script, "--install-declared", "."));
        }
        int at = toml.indexOf("[dependency-groups]");
        if (at >= 0) {
            int end = toml.indexOf("\n[", at + 1);
            java.util.regex.Matcher m = GROUP.matcher(toml.substring(at, end < 0 ? toml.length() : end));
            while (m.find()) {
                cmds.add(List.of(vpy, "-m", "pip", "install", "-q", "--group", m.group(1)));
            }
        }
        return cmds;
    }

    /**
     * pytest's exit code as a build result: 0 all passed, 1 some tests failed (like {@code
     * maven.test.failure.ignore}: a failed test is a finding, not a failed build), 5 no tests collected (the side has
     * nothing to compare, which the comparison reports). 2–4 (interrupted, internal error, usage error) fail the build.
     */
    static int pytestExit(int code) {
        return code == 1 || code == 5 ? 0 : code;
    }

    private static final java.util.regex.Pattern GRADLE_JVM = java.util.regex.Pattern.compile(
            "Launcher JVM:\\s+(\\S+)\\s+\\((.*?)(?:\\s+\\S*\\d\\S*)?\\)\\s*");

    /**
     * Gradle's "Launcher JVM:  17.0.21.1 (Eclipse Adoptium 17.0.21.1+2)" in Maven's form, "Java version: 17.0.21.1,
     * vendor: Eclipse Adoptium", so both builds read the same in reports (F8 corpus run, 6 Dec 2026). Any other
     * text is kept with its spaces collapsed.
     */
    static String gradleJava(String line) {
        if (line == null) {
            return null;
        }
        java.util.regex.Matcher m = GRADLE_JVM.matcher(line);
        return m.matches() ? "Java version: " + m.group(1) + ", vendor: " + m.group(2).strip()
                : line.strip().replaceAll("\\s+", " ");
    }

    /**
     * The capture jar for a Gradle build: {@code SEISMO_CAPTURE_JAR}, else the one installed in the local Maven
     * repository (where the Action and the Maven path put it).
     */
    static Path captureJar() {
        String env = System.getenv("SEISMO_CAPTURE_JAR");
        Path jar = env != null && !env.isBlank() ? Path.of(env)
                : Path.of(System.getProperty("user.home"), ".m2", "repository", "dev", "seismo", "seismo-capture",
                        Main.VERSION, "seismo-capture-" + Main.VERSION + ".jar");
        if (!Files.isRegularFile(jar)) {
            throw new Args.UsageException("the capture jar is not at " + jar + ". Install it once with: mvn "
                    + "install:install-file -Dfile=seismo-capture-" + Main.VERSION + ".jar -DgroupId=dev.seismo "
                    + "-DartifactId=seismo-capture -Dversion=" + Main.VERSION + " -Dpackaging=jar, or set "
                    + "SEISMO_CAPTURE_JAR");
        }
        return jar.toAbsolutePath();
    }

    /** {@code dependency:list} output → [group:artifact:type[:classifier], version, scope]. */
    static List<String[]> dependencies(Path file) throws IOException {
        TreeSet<String> seen = new TreeSet<>();
        List<String[]> out = new ArrayList<>();
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            String l = line.strip();
            int module = l.indexOf(" -- ");
            if (module >= 0) {
                l = l.substring(0, module).strip();
            }
            String[] p = l.split(":");
            if (l.contains(" ") || (p.length != 5 && p.length != 6)) {
                continue;
            }
            String key = p.length == 5 ? p[0] + ":" + p[1] + ":" + p[2] : p[0] + ":" + p[1] + ":" + p[2] + ":" + p[3];
            String version = p[p.length - 2];
            String scope = p[p.length - 1];
            if (seen.add(key + "@" + version + "@" + scope)) {
                out.add(new String[] {key, version, scope});
            }
        }
        return out;
    }

    /** {@code D:\tools\maven\bin\mvn.cmd} or {@code /opt/maven/bin/mvn} → {@code mvn.cmd} / {@code mvn}. */
    static String executableName(String path) {
        int cut = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'));
        return path.substring(cut + 1);
    }

    private static String firstLine(String text, String prefix) {
        for (String l : text.split("\\R")) {
            if (l.strip().startsWith(prefix)) {
                return l.strip();
            }
        }
        return null;
    }
}
