package dev.seismo.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.snakeyaml.engine.v2.api.Load;
import org.snakeyaml.engine.v2.api.LoadSettings;

/**
 * The GitHub Action and the example workflows follow SECURITY.md "Required before the customer GitHub Action"
 * (step 2c): the job that runs pull request code has a read-only token, no secrets and no persisted credentials; only
 * the comment workflow may write, and it never checks out or runs pull request code; no input or event value is
 * expanded inside a script.
 */
class ActionWorkflowTest {

    static final Path ACTION = Path.of("..", "action");

    @SuppressWarnings("unchecked")
    static Map<String, Object> yaml(Path p) throws Exception {
        return (Map<String, Object>) new Load(LoadSettings.builder().build())
                .loadFromString(Files.readString(p, StandardCharsets.UTF_8));
    }

    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> steps(Map<String, Object> doc) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (doc.get("runs") instanceof Map<?, ?> runs) {
            out.addAll((List<Map<String, Object>>) runs.get("steps"));
        }
        if (doc.get("jobs") instanceof Map<?, ?> jobs) {
            for (Object j : jobs.values()) {
                Object s = ((Map<String, Object>) j).get("steps");
                if (s != null) {
                    out.addAll((List<Map<String, Object>>) s);
                }
            }
        }
        return out;
    }

    /** The example never asks GitHub to merge before "Seismo verdict" succeeded on the pull request's head commit. */
    @Test
    void dependabotAutomergeWaitsForASuccessfulVerdictOnTheHeadCommit() throws Exception {
        Path file = ACTION.resolve("examples/dependabot-automerge.yml");
        assertEquals(Map.of("contents", "write", "pull-requests", "write", "checks", "read"),
                yaml(file).get("permissions"));
        assertFalse(steps(yaml(file)).stream().anyMatch(s -> uses(s, "actions/checkout@")), "no pull request code");
        String run = steps(yaml(file)).stream().map(s -> (String) s.get("run")).filter(s -> s != null)
                .reduce("", String::concat);
        int verdict = run.indexOf("commits/$HEAD_SHA/check-runs?check_name=Seismo%20verdict");
        int success = run.indexOf("if [[ \"$conclusion\" == \"success\" ]]");
        int merge = run.indexOf("gh pr merge");
        assertTrue(verdict >= 0 && success > verdict && merge > success, run);
        assertEquals(merge, run.lastIndexOf("gh pr merge"), "one merge command, behind the verdict");
        assertTrue(run.contains("--match-head-commit \"$HEAD_SHA\""), run);
    }

    static boolean uses(Map<String, Object> step, String prefix) {
        return step.get("uses") instanceof String u && u.startsWith(prefix);
    }

    @Test
    @SuppressWarnings("unchecked")
    void theJobThatRunsPullRequestCodeHasAReadOnlyTokenNoSecretsAndNoPersistedCredentials() throws Exception {
        Path file = ACTION.resolve("examples/seismo.yml");
        Map<String, Object> wf = yaml(file);
        Map<String, Object> on = (Map<String, Object>) wf.get("on");
        assertEquals(List.of("pull_request"), List.copyOf(on.keySet()));
        assertEquals(Map.of("contents", "read"), wf.get("permissions"));
        String text = Files.readString(file);
        assertFalse(java.util.regex.Pattern.compile("(?m)^\\s*pull_request_target\\s*:").matcher(text).find());
        assertFalse(text.contains("secrets."), "no secrets in the job that runs pull request code");
        Map<String, Object> job = (Map<String, Object>) ((Map<String, Object>) wf.get("jobs")).get("seismo");
        assertTrue(job.get("timeout-minutes") instanceof Integer, "a job timeout");
        assertFalse(job.containsKey("permissions"), "no job-level permission raise");
        Map<String, Object> checkout = steps(wf).stream().filter(s -> uses(s, "actions/checkout@")).findFirst()
                .orElseThrow();
        Map<String, Object> with = (Map<String, Object>) checkout.get("with");
        assertEquals(Boolean.FALSE, with.get("persist-credentials"));
        assertEquals(0, with.get("fetch-depth"), "seismo diff needs the base commit");
    }

    @Test
    @SuppressWarnings("unchecked")
    void onlyTheCommentWorkflowWritesAndItNeverChecksOutOrRunsPullRequestCode() throws Exception {
        Map<String, Object> wf = yaml(ACTION.resolve("examples/seismo-comment.yml"));
        assertEquals(List.of("workflow_run"), List.copyOf(((Map<String, Object>) wf.get("on")).keySet()));
        assertEquals(Map.of("actions", "read", "pull-requests", "write", "checks", "write"), wf.get("permissions"));
        Map<String, Object> comment = yaml(ACTION.resolve("comment/action.yml"));
        for (Map<String, Object> doc : List.of(wf, comment)) {
            for (Map<String, Object> s : steps(doc)) {
                assertFalse(uses(s, "actions/checkout@"), "no checkout in the comment job: " + s);
                Object run = s.get("run");
                if (run instanceof String r) {
                    assertFalse(r.contains("mvn") && !r.contains("GITHUB_ACTION_PATH"),
                            "Maven only on the Action's own source: " + r);
                }
            }
        }
        String text = Files.readString(ACTION.resolve("comment/action.yml"));
        assertTrue(text.contains(".head.sha") && text.contains("RUN_HEAD_SHA"),
                "the pull request number from the artifact is checked against the API");
        assertTrue(text.contains("comment --out"), "the comment is built by seismo comment, not copied");
        assertFalse(text.contains("report.md"), "report.md from the artifact is never posted");
    }

    @Test
    @SuppressWarnings("unchecked")
    void theVerdictCheckAlwaysEndsEvenWhenTheSeismoRunLeftNoReport() throws Exception {
        // F1c (D40): a required check must never stay pending
        Map<String, Object> wf = yaml(ACTION.resolve("examples/seismo-comment.yml"));
        Map<String, Object> job = (Map<String, Object>) ((Map<String, Object>) wf.get("jobs")).get("comment");
        assertFalse(String.valueOf(job.get("if")).contains("conclusion"), "runs after failed and cancelled runs too");
        List<Map<String, Object>> steps = steps(yaml(ACTION.resolve("comment/action.yml")));
        Map<String, Object> last = steps.get(steps.size() - 1);
        assertEquals("Post the Seismo verdict check", last.get("name"));
        assertTrue(String.valueOf(last.get("if")).startsWith("${{ always()"), "the last step always runs");
        String run = (String) last.get("run");
        assertTrue(run.contains("check --out") && run.contains("--run-conclusion"), run);
        assertTrue(run.contains("name: \"" + CheckCommand.NAME + "\""), run);
        assertTrue(run.contains("conclusion: \"failure\""), "a fallback verdict when seismo cannot run: " + run);
        for (Map<String, Object> s : steps) {
            if (uses(s, "actions/download-artifact@")) {
                assertEquals(Boolean.TRUE, s.get("continue-on-error"), "a missing artifact is the check's job");
            }
            if (uses(s, "actions/setup-java@") || "Get Seismo".equals(s.get("name"))) {
                assertTrue(String.valueOf(s.get("if")).startsWith("${{ always()"), s.toString());
            }
        }
        Map<String, Object> inputs = (Map<String, Object>) yaml(ACTION.resolve("comment/action.yml")).get("inputs");
        assertEquals("auto", ((Map<String, Object>) inputs.get("gate")).get("default"));
        assertEquals("", ((Map<String, Object>) inputs.get("dependency-label")).get("default"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void releasesAreBuiltByAWorkflowAndTheActionChecksTheJarsBeforeRunning() throws Exception {
        // step 2c′
        Path release = Path.of("..", ".github", "workflows", "release.yml");
        Map<String, Object> wf = yaml(release);
        assertEquals(List.of("workflow_dispatch"), List.copyOf(((Map<String, Object>) wf.get("on")).keySet()));
        String text = Files.readString(release);
        for (String must : List.of("verify", "sha256sum", "action/release.json", "gh release create", "SHA256SUMS")) {
            assertTrue(text.contains(must), must);
        }
        for (Map<String, Object> s : steps(wf)) {
            if (s.get("run") instanceof String r) {
                assertFalse(r.contains("${{"), "release.yml: use env in scripts: " + r);
            }
        }
        String get = Files.readString(ACTION.resolve("get-seismo.sh"));
        int check = get.indexOf("does not match release.json");
        assertTrue(check > 0 && get.indexOf("exit 1", check) > check, "a mismatch stops the step");
        assertTrue(get.contains("set -euo pipefail"));
        for (String f : List.of("action.yml", "comment/action.yml")) {
            String a = Files.readString(ACTION.resolve(f));
            assertTrue(a.contains("get-seismo.sh"), f + " gets Seismo through the checked path");
            assertTrue(a.indexOf("get-seismo.sh") < a.indexOf("seismo-bin/seismo.jar"), f + ": checked before use");
        }
    }

    @Test
    void noInputOrEventValueIsExpandedInsideAScript() throws Exception {
        for (String f : List.of("action.yml", "comment/action.yml", "examples/seismo.yml",
                "examples/seismo-comment.yml", "examples/seismo-warm.yml")) {
            for (Map<String, Object> s : steps(yaml(ACTION.resolve(f)))) {
                if (s.get("run") instanceof String r) {
                    assertFalse(r.contains("${{"), f + ": use env, not ${{ }} in a script: " + r);
                }
            }
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void theActionUploadsOnlyRedactedFilesUnlessRawIsOptedIn() throws Exception {
        Map<String, Object> action = yaml(ACTION.resolve("action.yml"));
        List<Map<String, Object>> uploads = steps(action).stream().filter(s -> uses(s, "actions/upload-artifact@"))
                .toList();
        assertEquals(2, uploads.size());
        String report = (String) ((Map<String, Object>) uploads.get(0).get("with")).get("path");
        for (String line : report.strip().split("\n")) {
            assertTrue(line.strip().matches(".*/seismo-out/(report\\.html|report\\.md|findings\\.json|pr\\.json)"),
                    line);
        }
        assertEquals("${{ always() && inputs.mode == 'diff' && inputs.upload-raw == 'true' }}",
                uploads.get(1).get("if"));
        Map<String, Object> inputs = (Map<String, Object>) action.get("inputs");
        assertEquals("false", ((Map<String, Object>) inputs.get("upload-raw")).get("default"));
        assertEquals("warn", ((Map<String, Object>) inputs.get("inconclusive")).get("default"));
        assertEquals("", ((Map<String, Object>) inputs.get("docker-min-api")).get("default"));
        String text = Files.readString(ACTION.resolve("action.yml"));
        assertFalse(text.contains("secrets."));
        assertTrue(text.contains("[ \"$EVENT\" = \"pull_request\" ]"), "refuses other events");
    }

    @Test
    @SuppressWarnings("unchecked")
    void eachSideUsesItsOwnCommitsJdkUnlessSet() throws Exception {
        // E2E 5 Dec 2026 (clubhub, Java 25): the defaults 17 / 21 compared an ordinary pull request across two JDKs
        Map<String, Object> action = yaml(ACTION.resolve("action.yml"));
        Map<String, Object> inputs = (Map<String, Object>) action.get("inputs");
        assertEquals("", ((Map<String, Object>) inputs.get("base-jdk")).get("default"));
        assertEquals("", ((Map<String, Object>) inputs.get("head-jdk")).get("default"));
        String text = Files.readString(ACTION.resolve("action.yml"));
        assertTrue(text.contains("pom_jdk \"$merge_base\"") && text.contains("pom_jdk \"$HEAD_SHA\""), text);
        // setup-java, the cache key, warm and diff use the resolved versions, not the raw inputs
        assertEquals(4, text.split("steps\\.inputs\\.outputs\\.base-jdk", -1).length - 1, text);
        assertEquals(2, text.split("steps\\.inputs\\.outputs\\.head-jdk", -1).length - 1, text);
        String example = Files.readString(ACTION.resolve("examples/seismo.yml"));
        assertFalse(example.contains("base-jdk") || example.contains("head-jdk"), "the example sets no JDK");
    }

    @Test
    @SuppressWarnings("unchecked")
    void theCoverageGateIsOffByDefaultAndReachesSeismoOnlyThroughEnv() throws Exception {
        // F1b: min-coverage is validated in the inputs step and passed as --min-coverage only when set
        Map<String, Object> action = yaml(ACTION.resolve("action.yml"));
        Map<String, Object> inputs = (Map<String, Object>) action.get("inputs");
        assertEquals("", ((Map<String, Object>) inputs.get("min-coverage")).get("default"));
        String text = Files.readString(ACTION.resolve("action.yml"));
        assertEquals(2, text.split(java.util.regex.Pattern.quote("MIN_COVERAGE: ${{ inputs.min-coverage }}"), -1)
                .length - 1, text);
        assertTrue(text.contains("gate=(--min-coverage \"$MIN_COVERAGE\")"), text);
        assertTrue(text.contains("\"${gate[@]}\""), text);
        assertFalse(text.contains("--min-coverage ${{"), "never interpolated into the script");
    }

    @Test
    void quickModeIsNeverUsedInCi() throws Exception {
        // F6: --quick skips A′ and gives more false alarms; it is for the local developer loop only
        for (String f : List.of("action.yml", "examples/seismo.yml", "examples/seismo-warm.yml")) {
            assertFalse(Files.readString(ACTION.resolve(f)).contains("--quick"), f);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void theBaselineCacheUsesExactKeysAndSavesOnlyABaselineThisRunBuilt() throws Exception {
        // F5: no restore-keys (a baseline of another merge-base is never restored), the key covers the merge-base,
        // runner image, Seismo jar and settings, and a restored or failed baseline is not saved again
        Map<String, Object> action = yaml(ACTION.resolve("action.yml"));
        Map<String, Object> inputs = (Map<String, Object>) action.get("inputs");
        assertEquals("true", ((Map<String, Object>) inputs.get("cache-baseline")).get("default"));
        assertEquals("diff", ((Map<String, Object>) inputs.get("mode")).get("default"));
        List<Map<String, Object>> steps = steps(action);
        List<Map<String, Object>> restore = steps.stream().filter(s -> uses(s, "actions/cache/restore@")).toList();
        List<Map<String, Object>> save = steps.stream().filter(s -> uses(s, "actions/cache/save@")).toList();
        assertEquals(1, restore.size());
        assertEquals(1, save.size());
        Map<String, Object> with = (Map<String, Object>) restore.get(0).get("with");
        assertFalse(with.containsKey("restore-keys"), "exact keys only");
        assertEquals("${{ steps.cachekey.outputs.key }}", with.get("key"));
        assertEquals(with.get("key"), ((Map<String, Object>) save.get(0).get("with")).get("key"));
        assertFalse(steps.stream().anyMatch(s -> uses(s, "actions/cache@")), "no combined restore and save");
        String text = Files.readString(ACTION.resolve("action.yml"));
        assertTrue(text.contains("seismo-baseline-v1-${ImageOS:-os}-${ImageVersion:-img}-$MERGE_BASE-$settings"),
                text);
        assertTrue(text.contains("sha256sum \"$RUNNER_TEMP/seismo-bin/seismo.jar\""), "the jar is in the key");
        assertTrue(text.contains("[ ! -f \"$RUNNER_TEMP/seismo-out/baseline-used.json\" ]"),
                "a restored baseline is not saved again");
        assertTrue(text.indexOf("actions/cache/restore@") < text.indexOf("name: seismo diff"));
        assertTrue(text.indexOf("name: seismo diff") < text.indexOf("actions/cache/save@"));
        // warm runs only on trusted events, never on pull requests, and never uploads or judges
        assertTrue(text.contains("^(push|workflow_dispatch|schedule)$"), text);
        Map<String, Object> warm = yaml(ACTION.resolve("examples/seismo-warm.yml"));
        assertFalse(((Map<String, Object>) warm.get("on")).containsKey("pull_request"), "warm never runs PR code");
        assertEquals(Map.of("contents", "read"), warm.get("permissions"));
        for (Map<String, Object> s : steps) {
            if (uses(s, "actions/upload-artifact@") || "Check result".equals(s.get("name"))) {
                assertTrue(String.valueOf(s.get("if")).contains("inputs.mode == 'diff'"), String.valueOf(s));
            }
        }
    }
}
