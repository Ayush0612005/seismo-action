package dev.seismo.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * F10: which commits are Python projects, how their dependencies are installed, what pytest's exit code means, and
 * that Python findings are not given Java code. The pytest plugin itself runs on Actions (no Python on the laptop).
 */
class PythonBuildTest {

    @TempDir
    Path tmp;

    private String commit(Path repo, String... files) throws Exception {
        Files.createDirectories(repo);
        if (!Files.exists(repo.resolve(".git"))) {
            Proc.output(repo, null, "git", "init", "-q");
            Proc.output(repo, null, "git", "config", "user.email", "t@example.invalid");
            Proc.output(repo, null, "git", "config", "user.name", "t");
        }
        for (String f : files) {
            Files.writeString(repo.resolve(f), "x\n", StandardCharsets.UTF_8);
            Proc.output(repo, null, "git", "add", f);
        }
        Proc.output(repo, null, "git", "commit", "-q", "--allow-empty", "-m", "c");
        return Proc.output(repo, null, "git", "rev-parse", "HEAD").strip();
    }

    @Test
    void pythonWhenThereIsAPythonProjectFileAndNoJavaBuild() throws Exception {
        for (String f : Preflight.PYTHON_FILES) {
            Path r = tmp.resolve("p-" + f);
            assertEquals(Build.PYTHON, Preflight.build(r, commit(r, f)), f);
        }
        assertEquals(Build.MAVEN, Preflight.build(tmp.resolve("mp"),
                commit(tmp.resolve("mp"), "pom.xml", "requirements.txt")), "a Java build wins over helper scripts");
        assertEquals(Build.GRADLE, Preflight.build(tmp.resolve("gp"),
                commit(tmp.resolve("gp"), "build.gradle", "pyproject.toml")));
        Path none = tmp.resolve("none");
        String c = commit(none, "main.py");
        Args.UsageException e = assertThrows(Args.UsageException.class, () -> Preflight.build(none, c));
        assertTrue(e.getMessage().contains("pyproject.toml"), e.getMessage());
    }

    @Test
    void requirementsFirstThenThePackageWithTestExtrasThenDependencyGroups() throws Exception {
        Path w = Files.createDirectories(tmp.resolve("pkg"));
        Files.writeString(w.resolve("requirements-dev.txt"), "pytest\n");
        Files.writeString(w.resolve("requirements.txt"), "fastapi\n");
        Files.writeString(w.resolve("pyproject.toml"), """
                [build-system]
                requires = ["hatchling"]

                [project]
                name = "app"
                dependencies = ["fastapi"]

                [dependency-groups]
                test = ["pytest", "httpx"]
                lint = ["ruff"]

                [tool.ruff]
                line-length = 100
                """);
        List<List<String>> cmds = RunCommand.pythonInstall(w, "py");
        assertEquals(List.of(
                List.of("py", "-m", "pip", "install", "-q", "-r", "requirements.txt"),
                List.of("py", "-m", "pip", "install", "-q", "-r", "requirements-dev.txt"),
                List.of("py", "-m", "pip", "install", "-q", "-e", ".[test,tests,testing,dev]"),
                List.of("py", "-m", "pip", "install", "-q", "--group", "test"),
                List.of("py", "-m", "pip", "install", "-q", "--group", "lint")), cmds);
    }

    @Test
    void anApplicationWithoutABuildSystemInstallsItsDeclaredDependenciesOnly() throws Exception {
        Path w = Files.createDirectories(tmp.resolve("app"));
        Files.writeString(w.resolve("pyproject.toml"), "[project]\nname = \"app\"\ndependencies = [\"fastapi\"]\n");
        Path tools = tmp.resolve("tools");
        assertEquals(List.of(List.of("py", tools.resolve("seismo_deps.py").toString(), "--install-declared", ".")),
                RunCommand.pythonInstall(w, "py", tools));
        Path only = Files.createDirectories(tmp.resolve("reqs"));
        Files.writeString(only.resolve("requirements.txt"), "flask\n");
        assertEquals(List.of(List.of("py", "-m", "pip", "install", "-q", "-r", "requirements.txt")),
                RunCommand.pythonInstall(only, "py"));
    }

    @Test
    void failedOrNoTestsAreResultsButPytestErrorsFailTheBuild() {
        assertEquals(0, RunCommand.pytestExit(0));
        assertEquals(0, RunCommand.pytestExit(1), "failed tests are findings");
        assertEquals(0, RunCommand.pytestExit(5), "no tests collected: the comparison reports it");
        for (int c : new int[] {2, 3, 4}) {
            assertEquals(c, RunCommand.pytestExit(c));
        }
    }

    @Test
    void eachPythonPackageIsItsOwnUpgradeWithItsUsualName() {
        List<Upgrades.Upgrade> ups = Upgrades.upgrades(List.of(
                new Upgrades.Change("pypi:fastapi:whl", "0.115.6 (compile)", "0.116.1 (compile)", true),
                new Upgrades.Change("pypi:starlette:whl", "0.41.3 (compile)", "0.47.2 (compile)", false),
                new Upgrades.Change("pypi:some-lib:whl", "1.0 (compile)", "1.1 (compile)", true)), null, null);
        List<String> names = ups.stream().map(u -> u.name() + " " + u.from() + " → " + u.to()).toList();
        assertTrue(names.contains("FastAPI 0.115.6 → 0.116.1"), names.toString());
        assertTrue(names.contains("some-lib 1.0 → 1.1"), names.toString());
        assertEquals(2, names.size(), "a transitive change (Starlette here) is a consequence, not an upgrade: " + names);
    }

    @Test
    void pytestNodeIdsAreShownAsTheyAre() {
        assertEquals("tests/test_notes.py::test_create_and_read",
                Report.shortTest("tests/test_notes.py::test_create_and_read"));
        assertEquals("tests/test_api.py::TestNotes::test_get[1]", Report.shortTest("tests/test_api.py::TestNotes::test_get[1]"));
        assertEquals("BookApiTest#listsBooks()", Report.shortTest(
                "[engine:junit-jupiter]/[class:com.example.BookApiTest]/[method:listsBooks()]"));
    }

    @Test
    void pythonFindingsGetNoJavaCode() {
        Map<String, Object> py = Map.of("environment", Map.of("A", Map.of("python", "Python 3.12.8"), "B", Map.of()));
        Map<String, Object> java = Map.of("environment", Map.of("A", Map.of("java", "Java version: 21"), "B", Map.of()));
        assertTrue(LockIn.python(py));
        assertFalse(LockIn.python(java));
        assertFalse(LockIn.python(Map.of()));
        assertEquals("", LockIn.section(py), "no finding, no section");
        String comment = CommentCommand.render(new java.util.HashMap<>(Map.of("environment", py.get("environment"),
                "inconclusive", Map.of("code", "build-failed", "side", "B"))), null, 10);
        assertFalse(comment.contains("MockMvc"), comment);
        assertTrue(comment.contains("pytest assert"), comment);
    }

    private static Map<String, Object> finding(String category, String kind, String path, String before, String after) {
        Map<String, Object> f = new java.util.HashMap<>();
        f.put("id", "f-1");
        f.put("category", category);
        f.put("kind", kind);
        f.put("path", path);
        f.put("before", before);
        f.put("after", after);
        f.put("testId", "tests/test_notes.py::test_get");
        f.put("endpoint", "GET /notes/{note_id}");
        return f;
    }

    private static String py(Map<String, Object> f) {
        PyLockIn.Assertion a = PyLockIn.of(f);
        return a == null ? null : a.code();
    }

    @Test
    void lockInGivesPytestAssertsThatHoldOnTheBaseAndFailOnTheHead() {
        assertEquals("assert response.status_code == 200", py(finding("status", "changed", null, "200", "404")));
        assertEquals("assert \"tags\" not in response.json()", py(finding("body", "added", "$.tags", null, "[]")));
        assertEquals("assert \"title\" in response.json()[0]", py(finding("body", "removed", "$[0].title", "\"a\"", null)));
        assertEquals("assert len(response.json()[\"items\"]) > 2",
                py(finding("body", "removed", "$.items[2]", "1", null)));
        assertEquals("assert response.json()[\"a b\"][\"n\"] == 3",
                py(finding("body", "changed", "$['a b'].n", "3", "4")));
        assertEquals("assert response.json()[\"ok\"] is True", py(finding("body", "changed", "$.ok", "true", "false")));
        assertEquals("assert response.json()[\"x\"] is None", py(finding("body", "changed", "$.x", "null", "1")));
        assertEquals("assert response.json()[\"name\"] == \"Ann \\\"A\\\"\"",
                py(finding("body", "changed", "$.name", "\"Ann \\\"A\\\"\"", "\"Bo\"")));
        assertEquals("assert type(response.json()[\"id\"]) in (int, float)",
                py(finding("body", "type", "$.id", "1", "\"1\"")));
        PyLockIn.Assertion ts = PyLockIn.of(finding("body", "changed", "$.at", "\"2026-12-06T10:00:00Z\"",
                "\"2026-12-06T10:00:00+00:00\""));
        assertTrue(ts.needsRe());
        assertEquals("assert re.fullmatch(r\"\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}Z\", response.json()[\"at\"])",
                ts.code());
        assertEquals(null, py(finding("body", "changed", "$.at", "\"2026-12-06T10:00:00Z\"", "\"2026-12-07T11:00:00Z\"")),
                "same format on both sides: nothing to pin");
        assertEquals("assert \"x-trace\" not in response.headers", py(finding("header", "added", "X-Trace", null, "\"1\"")));
        assertEquals("assert response.headers[\"content-type\"].split(\";\")[0].strip() == \"application/json\"",
                py(finding("content-type", "changed", null, "\"application/json\"", "\"text/html\"")));
        assertEquals(null, py(finding("body", "changed", "$[*].a", "1", "2")), "wildcards are not expressible");
    }

    @Test
    void pythonReportsGetAPytestLockInSection() {
        Map<String, Object> root = Map.of("environment", Map.of("A", Map.of("python", "Python 3.12.8")),
                "findings", List.of(finding("body", "added", "$.tags", null, "[]")));
        String md = LockIn.section(root);
        assertTrue(md.contains("```python\nassert \"tags\" not in response.json()  # f-1\n```"), md);
        assertTrue(md.contains("tests/test_notes.py::test_get"), md);
        assertFalse(md.contains("andExpect"), md);
    }
}
