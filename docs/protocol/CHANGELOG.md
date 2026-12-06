# Protocol changelog

The rules are in `docs/architecture.md` ("Compatibility policy"), and tests enforce them
(`ProtocolVersioningTest`, `GoldenV1Test`, `ReaderToleranceTest` in `seismo-cli`):

- **Additive change, same version:** a new optional field, a new `kind`, or a new known value of an open enum
  (label, category, kind, inconclusive code and the like). Add a line under the document's current version that
  names the field or value in backticks. Readers ignore fields and kinds they do not know, and accept enum values
  they do not know.
- **Breaking change, new version:** removing or renaming a field or a known enum value, making a field required,
  or changing a type, a `const`, a pattern or a meaning. Add `docs/protocol/<name>-v<N+1>.schema.json` and a
  `## <name> v<N+1>` section here, and change the version string the code writes. The v1 schema stays published,
  and v1 artifacts stay readable (the frozen golden fixtures in `seismo-cli/src/test/resources/protocol/golden`).
- The published schema of each version is compared with a frozen copy taken when the policy took effect
  (step 1c, 4 Dec 2026, `seismo-cli/src/test/resources/protocol/frozen/v1`). Every difference must be additive and
  named here.

## observation v1

`seismo.observation/v1`, `docs/protocol/observation-v1.schema.json`, `$id` `urn:seismo:protocol:observation:v1`.
One record per line of `observations.jsonl`. Record fields are `schema`, `kind`, `seq`, `testId`, `key` and
`value`. Kinds are `http.exchange`, `http.mappings`, `test.outcome` and `dep.resolved`.

- Week 1 (Phase 0): the original record shape and the four kinds.
- Before the corpus runs: `http.exchange` value `capture` (`filter` / `mockmvc`); `test.outcome` value
  `container` (a test class that failed as a whole).
- 4 Dec 2026 (step 1a): `seismo run` writes `\n` line ends on every OS. Format unchanged.
- 4 Dec 2026 (step 1b): first published schema. `seq` is per capture file and not unique within a side; records
  are located by line.
- 4 Dec 2026 (step 1c): the known values of `kind`, `dispatch`, `transport`, `capture` and test `status` are listed
  as open enums. Any other string is still valid.
- 6 Dec 2026 (F1a): `dep.resolved` value `direct` (boolean, optional): whether the project declares the artifact
  itself (`seismo run` lists dependencies a second time with `-DexcludeTransitive=true`). Absent in older records.
- 6 Dec 2026 (B, `seismo tests --snapshot`): `http.exchange` value `requestParams` (optional object of string
  lists): the request parameters (query and form, including MockMvc `.param(...)`), with the values of names like
  password, secret, token or key written as `<redacted>`. Written only when there are parameters.
- 6 Dec 2026 (F10, Python): `http.exchange` known values `transport` `asgi` (an ASGI app called in-process by
  Starlette's `TestClient` or HTTPX's `ASGITransport`) and `capture` `pytest` (the pytest plugin);
  `http.mappings` value `framework` (optional string, for example `fastapi 0.115.6`), with `springVersion` and
  `bootVersion` null. Python dependencies are `dep.resolved` records keyed `pypi:<name>:whl`.

## manifest v1

`manifest.json` of one side, `docs/protocol/manifest-v1.schema.json`, `$id` `urn:seismo:protocol:manifest:v1`.
Its `protocol` value is the observation version (`seismo.observation/v1`).

- Week 1 (Phase 0): the original fields.
- Before the corpus runs: `testSeconds` (duration of the test command alone) and `capture` (whether capture was on).
- 4 Dec 2026 (step 1b): first published schema.
- 4 Dec 2026 (step 1c): the known values of `runner`, `label` and `build` are listed as open enums. Fix:
  `command[0]` is the executable's file name only (`mvn.cmd`, `mvn`). An absolute `--mvn` path was recorded as
  given, which put a local path into the artifact. Format unchanged.
- 6 Dec 2026 (F8): `runner` known value `java-gradle`; optional `gradle` (the Gradle version line) on Gradle
  builds, where `maven` is null. `command` names the init script by file name only (`-I seismo-init-B.gradle`).
- 6 Dec 2026 (F10): `runner` known value `python-pytest`; optional `python` (the Python version line) on Python
  projects, where `java`, `maven` and `springBoot` are null.

## findings v1

`seismo.findings/v1`, `docs/protocol/findings-v1.schema.json`, `$id` `urn:seismo:protocol:findings:v1`.

- Week 1 (Phase 0): the original fields.
- 4 Dec 2026 (step 1a): finding `id` and `evidence` (`side`, `run`, `line`, `seq`, `record`).
- 4 Dec 2026 (step 1b): first published schema.
- 4 Dec 2026 (step 1c): `inconclusive` (`code`, `side`, `file`, `line`, `message`), a machine-readable reason
  whenever `exitCode` is 2. Codes: `protocol-newer`, `record-corrupt`, `record-truncated`, `build-failed`,
  `parallel-tests`, `no-exchanges`. `inconclusiveReason` is now also set when no exchanges were captured; it was
  null in that case before. The known values of `exitCode`, `label`, `category`, `kind` and evidence `side` are
  listed as open enums.
- 5 Dec 2026 (step 2a): `config` (`status`, `source`, `sha256`, `headDiffers`, `message`, `redact`,
  `ignored`, `accepted`, `unusedRules`, `expiringSoon`, `expired`): the `.seismo.yml` the comparison applied.
  Finding `policy` (`action`, `rule`, `reason`, `expires`, `source`): set when a rule ignores or accepts the
  finding, else null; the label is unchanged. Known values: `action` `ignored`, `accepted`; `status` `base`,
  `flag`, `none`, `head-only`. `counts` keep their meaning (all listed findings by label); `exitCode` and
  `verdict` count only findings without a `policy`. Values are also redacted by the config's `redact` rules.
- 5 Dec 2026 (step 2b): `environment` (`A`, `A2`, `B`: commit, build, Spring Boot, Java, Maven, OS, runner image,
  container images and per-side totals; `A2` null without a repeat run), `dependencyChanges` (`artifact`,
  `change`) and `uncovered` (endpoints no exchange exercised), so `report.html` is built from `findings.json`
  alone. Finding `repeat`: the value on the baseline repeat (A′), rendered like `before`, null without a repeat
  run. `before` and `after` now hold the full rendered value; earlier they were cut at about 120 characters with
  "…". Same type (string), so additive; readers that showed them as they were may want to shorten them.
- 5 Dec 2026 (polish before outside testers): `tests` (`baseline`, `candidate`: `total`, `successful`; schema
  definition `testCounts`), so the pull request comment can say whether every test passed on both sides. Optional.
- 6 Dec 2026 (F1a): `headline` (the upgrade and the main observed change, or the coverage when nothing changed),
  `upgrades` (`name`, `from`, `to`, `artifacts`), `dependencySummary` (`changed`, `direct`, `transitive`) and
  `dependencyChanges` item `direct` (boolean or null). All optional.
- 6 Dec 2026 (F1b): `coverage` fields `percent` (number), `minimum` (the `--min-coverage` gate, integer or null)
  and `passed` (boolean or null). Optional. Exit code 1 now also means coverage below `--min-coverage`.
- 6 Dec 2026 (F3): `uncoveredByController` (`controller`, `endpoints`): the uncovered endpoints grouped by the
  controller that handles them. Optional.
- 6 Dec 2026 (F5): `baseline` (`cached`, `mergeBase`, `savedSeconds`): present when the base runs were
  reused from a cached baseline (`seismo diff --baseline-dir`). Optional.
- 6 Dec 2026 (F7): finding `known` (`id`, `title`, `why`, `source`): the known-changes catalog entry the
  finding matches; label and exit code unchanged. Root `knownChanges` (the same fields plus `findings`, the
  number matched): absent when nothing matched. Both optional. Readers that print them use the id to look the text
  up in their own catalog.
- 6 Dec 2026 (F6): root `quick` (true when `seismo diff --quick` ran the base once; the verdict says so).
  Absent otherwise. Optional.
- 6 Dec 2026 (F8): `environment` side `gradle` (the Gradle version line), present on Gradle builds only, where
  `maven` is null. Optional.
- 6 Dec 2026 (F10): `environment` side `python` (the Python version line) and `framework` (for example
  `FastAPI 0.115.6`), present on Python projects only. Optional.

## config v1

`.seismo.yml` in the user's repository, `docs/protocol/config-v1.schema.json`, `$id` `urn:seismo:protocol:config:v1`.
Unlike the protocol documents, the config is closed: unknown keys are errors, so a typo never silently disables a
rule. Seismo reads it from the base commit. Rules: `docs/architecture.md` ("Policy: .seismo.yml").

- 5 Dec 2026 (step 2a): first version. Keys `version` (1), `ignore`, `accept`, `redact`, `unordered`.
