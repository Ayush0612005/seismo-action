# Seismo — support matrix

What has actually been tested, as of 4 Dec 2026 (updated after the yas / opencookbook rerun). Anything not listed as tested is **not supported**, even if it
might work. Customer-facing claims must point to a row here and its evidence. Update this file whenever a new
experiment runs; never add a row without evidence.

Status words: **Tested** = run on real apps with recorded results. **Sample only** = tested on our own sample apps
in `spikes/e1`. **Uncovered** = Seismo runs but reports the behavior as not observed. **Not supported** = not
built, or out of scope.

## Platforms and versions

| Item | Status | Evidence |
| --- | --- | --- |
| Spring Boot 3.5.6, 3.5.7, 3.5.8 (real apps) | Tested | e1.md: spring-petclinic `b26f235`, petclinic-rest `5030c75`, a generated sample app `87cea5d` |
| Spring Boot 4.0.0, 4.0.2 (real apps) | Tested | e1.md: spring-petclinic `37d5315`, petclinic-rest `a66fd63`, a generated sample app `3991c9c` |
| Spring Boot 3.5.16 and 4.2.0 | Sample only | e1.md, `spikes/e1/sample-boot35`, `sample-boot4` |
| Boot 3.5 → 4.0 upgrade diff end to end | Tested on 3 pairs (2 with captured behavior) | week-2.md, `spikes/e2/pairs.csv` |
| JDK 17, 21, 25 for the app under test | Tested | petclinic 17 → 25, sample app 21, petclinic-rest 17 |
| Seismo itself (capture jar, CLI) | Java 17 bytecode; CI builds Seismo on JDK 21 | `seismo-capture`, `seismo-cli` poms; `seismo-diff.yml` |
| Maven 3.9.x | Tested (GitHub runner Maven; local 3.9.11) | E1/E2 runs |
| GitHub-hosted Ubuntu runners | Tested | Actions runs 46844718512, 46848980126 |
| Windows / macOS runners | Not tested | |
| Spring Boot below 3.5 | One data point, not a support claim: yas baseline on Boot 3.3.5 captured normally (run 47268271828) | |
| Gradle (F8, 6 Dec 2026): wrapper or `--gradle`, init script, no edits to the build | Tested on 1 app: spring-petclinic-kotlin, Gradle 8.11, 9.3.1, 9.8.0 and 9.9.2, 3 pairs judged on Actions (run 47642358353). Multi-module Gradle and Android not tested | `GradleBuildTest`, f8.md |
| Kotlin | Tested on 1 app (spring-petclinic-kotlin, MockMvc tests, Gradle Kotlin DSL) | f8.md |
| Other JVM languages | Not tested | |
| Python (F10, 6 Dec 2026): FastAPI + pytest, `TestClient` / `ASGITransport`, a venv per side | Sample only: `demo/fastapi-notes` (FastAPI 0.110.3 → 0.115.6 upgrade and a feature pull request), on Actions with Python 3.12 (runs 47646668711, 47647032603). No outside project yet | `PythonBuildTest`, f10.md |
| Flask, Django, other Python frameworks | Not supported | |
| Other non-JVM ecosystems | Not supported | |

## How tests reach the app

| Test style | Status | Evidence / note |
| --- | --- | --- |
| `@WebMvcTest` and `@AutoConfigureMockMvc` (Boot-built MockMvc) | Tested | sample app, petclinic, opencookbook (head), samples |
| `@AutoConfigureMockMvc(addFilters = false)` | Tested on 1 real app (MockMvc result handler, D22a) | yas (Boot 3.3.5 → 4.0.2, 25 modules): 0 exchanges before (run 47261450877); after (run 47268271828) 164 / 164 / 161 exchanges on A / A′ / B, all via the handler, one record per key, 124 / 160 endpoints exercised on A. Samples: `spikes/e1/sample-boot35`, `sample-boot4` `OrderNoFiltersTest`. Security filters are switched off by these tests, so their behavior is not observed |
| `@SpringBootTest(webEnvironment = RANDOM_PORT)` with a real HTTP client | Tested | petclinic (5–7 server exchanges), samples |
| Hand-built `MockMvcBuilders.standaloneSetup(...)` | **Uncovered** (D30) | petclinic-rest: 0 exchanges, reported as 0 / 35 endpoints |
| `MockMvcBuilders.webAppContextSetup(...)` built by hand | Not tested | |
| Async handlers (`DeferredResult`, `Callable`, SSE) | `DeferredResult` unit-tested on the MockMvc handler path only | Recorded once when the test performs `asyncDispatch`; not recorded if it never does. Filter path and SSE not tested |
| MockMvc request whose exception escapes the `DispatcherServlet` | Recorded by the filter (with exception class); **not observed** on the handler path (`addFilters = false`) | MockMvc rethrows before result handlers run; unit-tested. The endpoint counts as uncovered unless another call reaches it |
| Failsafe integration tests (`*IT`) with `goal: verify` (5 Dec 2026) | Tested on 1 real app | repomind copy: 132 tests incl. 56 failsafe, 108 exchanges per side, MockMvc and a real MCP client over HTTP, Testcontainers Postgres and Kafka (Action E2E) |
| Parallel test execution | Detected, results marked inconclusive | `junit.jupiter.execution.parallel.enabled` is read |
| Spring WebFlux | Not supported (D20) | |
| Testcontainers-based tests | Tested | petclinic (`PostgresIntegrationTests`); images recorded in the manifest |
| Shared external databases | Not supported (D27) | FAIRDataPoint excluded from the corpus for this reason |
| Dependencies from authenticated registries (e.g. GitHub Packages) | Not supported on Seismo's own runs | dataportal-backend: build failed on every side (401); reported inconclusive. Untrusted builds never get tokens (`SECURITY.md`) |
| Test classes that fail as a whole (context does not start) | Tested on 1 real app: recorded, reported, findings from them inconclusive | opencookbook (run 47268271828): 9 failed classes on A and A′ reported with a baseline-problem warning, 9 "recovered" on B, the one B call from such a class inconclusive (week 3 had shown "24 / 24 passed") |

## What is observed and compared

| Behavior | Status |
| --- | --- |
| HTTP status, media type, response headers, JSON bodies by path | Tested |
| Non-JSON bodies | Compared by hash only |
| Bodies over the size limit (default 64 KiB) | Truncated; compared by hash |
| Error responses rendered in Boot's ERROR dispatch | Tested (linked `… \| error` exchange) |
| Test outcomes (pass/fail per test) | Tested |
| Registered vs exercised endpoints (coverage) | Tested |
| Resolved Maven dependencies | Recorded and listed; not validated against a real dependency-only change |
| JSON objects or arrays emptied, filled or replaced (no member in common) | One finding at the container path, every member named (subtree collapsing). Re-comparison of 14 local run artifacts: only OpenCookbook #411 changed, 238 → 226 findings (the login body: 14 findings → 2), the other 13 identical |
| Finding ids and evidence references (`seismo show`) | Tested: unit tests; re-comparison of 9 saved corpus comparisons (runs 47351413905, 47305905230) identical apart from the added fields |
| JSON Schemas for observations, manifest and findings (`docs/protocol`, draft 2020-12) | Tested: CI conformance tests of capture and CLI output against the published and strict test-only schemas, broken fixtures rejected; locally, all 256 saved corpus artifacts (45,151 records) pass the published schemas, and fresh `spikes/e1` and `seismo diff` output passes both (4 Dec 2026) |
| Protocol compatibility policy (frozen v1 golden artifacts; readers skip unknown kinds, fields and enum values; unreadable sides are inconclusive with a machine-readable reason: `protocol-newer`, `record-corrupt`, `record-truncated`) | Tested: CI (`GoldenV1Test`, `ReaderToleranceTest`, `ProtocolVersioningTest`, mutation checks); week-2 artifacts re-read locally (4 Dec 2026) |
| `.seismo.yml` v1 from the base commit (`ignore`, `accept` with reason and expiry, `redact`, `unordered`; unused rules; head-only config not applied) | Tested: CI unit tests (`SeismoConfigTest`, `PathPatternTest`, `PolicyTest`, `DiffConfigTest`, `ShadedJarIT` on the packaged jar); locally on saved run 47351413905 (`SavedRunPolicyTest`); without a config, 9 saved corpus comparisons identical apart from the added fields (5 Dec 2026). Not tried by an outside user |
| `report.html` (step 2b): self-contained page from `findings.json`, escaped values, strict CSP, no network, full values, deterministic | Tested: CI (`ReportHtmlTest`: hostile `<script>` / `onerror=` input inert, allowed tags only, CSP hashes, no URLs in markup, byte-identical rebuilds, counts equal `report.md`; `PolicyTest` redaction grep includes it); locally, 9 saved corpus comparisons (runs 47351413905, 47305905230): same exit codes, verdicts and findings as `5c785cf`, counts per label equal `report.md`, `seismo report` rebuilds identical bytes (5 Dec 2026). Readability follow-up (5 Dec 2026): "What changed" box, kind filter, folding only when identical after masking (`ReportHtmlTest` checks a non-masked difference does not fold), added/removed text marked (`TextDiffTest`); 9 comparisons regenerated, counts still equal `report.md`; sample app 156 findings in 76 entries; checked in a browser at 1366 and 375 px. Owner reviewed the sample app page. Step 2b″ (5 Dec 2026): unmatched endpoint paths, exchange keys and the `uri` / `query` of records in `seismo show` redacted (`PolicyTest`: an email, a JWT and a query secret appear in no output); folded previews on token boundaries (`TextDiffTest`); 9 saved comparisons: same findings, ids and counts, no endpoint name changed. Step 2b′ (D39): `breaking` shown as "potentially breaking" in `report.md`, `report.html` and the verdict, still emitted as `breaking` (`ReportHtmlTest`); 9 saved comparisons: `findings.json` identical apart from the verdict sentence. Not tried by an outside user; leak audit (2d) not built. (Note, 5 Dec 2026, later: the leak audit was built in 2d; see "Delivery".) |
| Request bodies | Captured, not compared |
| Outbound HTTP calls made by the app | Not observed |

Labels emitted today (D25, unchanged in Phase 0 v2): `regression`, `breaking`, `changed`, `inconclusive`, `noise`;
unexercised endpoints are listed as `uncovered`. In product-facing text, the implementation label `breaking` means
**potentially breaking**: a change likely to break clients, not a confirmed break.
| Database queries, messaging, configuration | Not observed |

## Delivery (steps 2c–2f, 5 Dec 2026)

| Item | Status | Evidence |
| --- | --- | --- |
| GitHub Action, two workflows (`action/`): `pull_request` job with a read-only token and no secrets; `workflow_run` comment job that never runs pull request code | Built, **not yet run end to end** (needs the owner's private test repository) | `ActionWorkflowTest` (CI) checks the permissions, events, no `${{ }}` in scripts, uploads; step-2c.md. (Note, 5 Dec 2026, later: run end to end on 7 pull requests of the private test repository, demo app only: normal, update, delete, no findings, regression, inconclusive, head-only and base config, fork. 4 issues found and fixed in `cd4117e`; E2E log) |
| One pull request comment (`seismo comment`): headline, counts, up to 20 findings, captured text in code spans; updated in place, deleted when nothing is left | Unit-tested; built for the 7 saved corpus comparisons with findings, exit 4 (nothing to post) for the other 2 | `CommentCommandTest`; step-2c.md |
| Leak audit (`seismo audit`), run on the comment before posting (fail closed) | Unit-tested; 0 hits on the reports of 9 saved corpus comparisons | `LeakAuditTest`; step-2d.md |
| Released jars checked against `action/release.json` SHA-256 before running | Built, script checked locally with stubs; **no release made yet** | `release.yml`, `action/get-seismo.sh`; step-2c-prime.md. (Note, 5 Dec 2026, later: a trial release 0.1.0 was run on a branch of the private repository: build, checksums, `release.json`, tag and assets correct after one fix; `get-seismo.sh` checked against the real assets with a stubbed download, including tampered jars; then deleted. A download from a real public release is still untested, D38.) |
| Fork pull requests | **Not tested** (needs a second GitHub account). (Note, 5 Dec 2026, later: tested once, from a collaborator's fork: read-only token, no secrets, comment posted by the workflow_run job. Approval gate for outside contributors not tested; E2E log) | |
| `seismo doctor` preflight: exchanges, coverage, capture path, `standaloneSetup` / `addFilters = false` warnings | Unit-tested; on 6 saved corpus sides A (run 47351413905) its numbers equal side A's and petclinic-rest is reported uncovered; warns on both `spikes/e1` samples. No fresh run on a real repository | `DoctorCommandTest`; step-2f.md |
| Comment additions (5 Dec 2026, polish): "all N tests pass on both sides" line when no test regressed, one fixed-text line per kind of row on what it means for clients, endpoint coverage line, "(absent)" for removed/added values, test names in test rows; `tests` counts in findings.json | Unit-tested (fixed text by code, counts validated); re-rendered from the saved clubhub and repomind run data, leak audit 0 hits. Posted by the Action on c57d8df (clubhub PR 1, test PR 4; Action E2E) | `CommentCommandTest` |
| First-run errors (5 Dec 2026, polish): one line, exit 3, before any build, for a missing or non-git `--repo`, a misspelled or unfetched revision, no merge base, no root `pom.xml`, Maven not startable, missing `--java-home`, missing compare folders, capture jar not installed; `seismo help` | Unit-tested | `PreflightTest` |
| Tester guide and feedback form (`TESTING.md`, `.github/ISSUE_TEMPLATE/tester-feedback.yml`) | Written; followed step by step on the demo app with the beta.1 bundle (tester flow); **not yet used by an outside tester** | [TESTING.md](../TESTING.md) |
| Headline and dependency changes (F1a, 6 Dec 2026): the upgrade and the main observed change, or "No response changes in X of Y endpoints called (N tests)"; "N dependencies changed (M transitive)" and named upgrades | Unit-tested; headlines read correctly on the 28 stored corpus comparisons. Direct vs transitive needs observations from this version (older runs show the total only). **Not yet on Actions** (Note, 6 Dec 2026, later: verified on Actions in F1e, see f1.md.) | `UpgradeHeadlineTest`, feature-program.md |
| Coverage gate `min-coverage` (F1b) | Unit-tested (exact comparison, exit 1 below the gate). **Not yet on Actions** (Note, 6 Dec 2026, later: verified on Actions in F1e, see f1.md.) | `CoverageGateTest`, `ActionWorkflowTest` |
| "Seismo verdict" check run, gate on/off, always ended (F1c, D40) | Unit-tested for every conclusion, including a failed, timed-out or cancelled run and a missing, invalid or foreign artifact. **Not yet on Actions** (the check-runs API call and jq are verified in F1e) (Note, 6 Dec 2026, later: verified on Actions in F1e, see f1.md.) | `CheckCommandTest`, `ActionWorkflowTest` |
| Automerge with Renovate or Dependabot behind the required "Seismo verdict" check (F1d) | Documented ([install.md](install.md), section 5) with example files. **Not yet tried end to end** (F1e) (Note, 6 Dec 2026, later: branch protection and auto-merge are not available on private repositories of a free account; the end-to-end check moves to the public demo, F4) (Note, 6 Dec 2026, F4: **tested end to end with Dependabot** on the public `Ayush0612005/seismo-demo`: a patch upgrade with no response change was merged by GitHub behind the required check (PR 2); a major upgrade that did not compile was not (PR 1). Renovate not tried, see f4.md) | `action/examples/renovate.json`, `action/examples/dependabot-automerge.yml` |
| "Lock it in" (F2, 6 Dec 2026): `seismo tests --out <dir>` writes `lock-in.md`; report.html shows the same per finding. A MockMvc `.andExpect(...)` line, and for real-server tests a `JsonPathExpectationsHelper` statement on the body; redacted values never appear, timestamps pin their exact format; an assertion is offered only if it fails on the head value | Unit-tested; on Actions (F2c): the generated statement, pasted unchanged into the demo app, compiles and passes on Spring Boot 3.5.15 and fails on 4.2.0. Snapshot export (B) **not built**. (Note, 6 Dec 2026, later: built, see the next row.) Status and header checks for real-server tests are a `status` comparison only (no header form) | `LockInTest`, `ReportHtmlTest`, f2.md |
| Snapshot export (B, 6 Dec 2026): `seismo tests --snapshot` writes plain JUnit classes from the baseline's raw observations, one per test class, replaying each test's calls in order through MockMvc (status, content type, JSON body; timestamps and UUIDs by pattern, values that differed between A and A′ by existence); calls whose credentials were redacted are `@Disabled` with the reason | Unit-tested; demo app: 3 classes, 7 tests generated, compile and pass next to the originals (Boot 3.5). Not tried on an app with authentication, mock beans or containers | `SnapshotsTest`, b-snapshot.md |
| Cached baseline (F5, 6 Dec 2026): `cache-baseline` input and a `mode: warm` workflow on push to main; exact cache key (runner image, merge base, jar SHA-256, JDK, goal, build arguments, repeat); a restored baseline skips A and A′; coverage trend vs the base | Unit-tested; on Actions (private demo PR 9): a miss stored the baseline, the next push restored it and ran B only (1 min 40 s → 55 s, same verdict) | `BaselineTest`, `ActionWorkflowTest`, f5.md |
| `seismo explain` and `diff --quick` (F6, 6 Dec 2026): one finding in plain words (what changed, why it may matter, likely cause, how sure, ways out); `--quick` skips the repeat run and says so in the verdict; never used in CI | Unit-tested; read on real sample app findings | `ExplainCommandTest`, `ActionWorkflowTest`, f6.md |
| Known-changes catalog (F7, 6 Dec 2026): 4 Spring Boot 3 → 4 entries, matched only when the pull request upgrades the artifact across the major version; shown with a source link, still counted | Unit-tested; corpus: 148 of 153 sample app findings and the petclinic timestamp explained, no match without an upgrade; on Actions (private demo PR 11) | `KnownChangesTest`, f7.md |
| Install guide | Written; **not yet tried by someone new** | [install.md](install.md) |
| Demo app `demo/library-api` (3 test styles; Boot 3.5 → 4 upgrade and feature pull requests) | Sources only; **no repository yet** (owner's decision). Local `seismo diff`: upgrade gives 1 potentially breaking finding (error-page `timestamp` format, Jackson 2 → 3), feature gives 1 `call added`; fresh `seismo doctor` equals side A | step-2e.md |

## Noise handling

| Item | Status | Evidence |
| --- | --- | --- |
| A/A′ noise learning | Tested on 2 apps: 2.9% (sample app, 140 exchanges), 0% (petclinic, 33). Corpus run 47351413905: sample app 2.1% (140), petclinic 2.9% (35), yas 0.6% (164) | week-2.md, corpus run |
| Normalizers: datetime shape, UUID, epoch ms, JWT/UUID/datetime/8+ digit ids inside strings, set-like headers | Unit-tested, used on the 2 apps | `seismo-cli` tests |
| Unordered JSON arrays | Tested via `.seismo.yml` `unordered` (step 2a): unit tests; saved run 47351413905 (sample app authority list, 3 order-only findings removed) | `PolicyTest`, `SavedRunPolicyTest` |
| A field removed, added or retyped where only its value was noisy (5 Dec 2026) | Keeps its label when A and A′ both had the field; inconclusive when either lacked it. Unit-tested; clubhub rerun data (6 inconclusive → potentially breaking) | `CompareTest`, Action E2E |
| Same comma-separated list in a different order inside a text (5 Dec 2026) | Labelled noise, from the values alone (not from A/A′). Unit-tested; clubhub PR 2 rerun data | `CompareTest`, Action E2E |
| A number in a field named like a duration (latency, elapsed, duration, …) (5 Dec 2026) | Labelled noise, from the field name and values alone; timeouts and limits not matched. Unit-tested; repomind PR 2 rerun data | `CompareTest`, Action E2E |
| Differences on calls of a test that passed on A and fails on B (5 Dec 2026) | Inconclusive (the test regression is its own finding); noise stays noise. Unit-tested; repomind PR 2 data | `CompareTest`, Action E2E |
| The same change in every element of a list (5 Dec 2026) | One finding per response, with the element count in its note. Unit-tested; repomind PR 3 (604 → 14 findings), 29 saved runs re-checked | `CompareTest`, `ReportGroupingTest`, Action E2E |
| JSON object key order | Ignored by design (objects compared by path) | yas (run 47268271828): on B (Boot 4) 2 response bodies came out with keys in alphabetical order; they differ from A only in key order and are not reported. Cause not investigated |

## Not implemented (do not claim)

accepted and test-updated labels; history; consumer impact; any AI feature; any hosted service.

(Note, 6 Dec 2026: the known-changes catalog (F7), the customer GitHub Action with comments, checks and the
auto-merge gate (step 2c, F1, F4) and the cached baseline (F5) were built and moved out of this list; see the rows
above and `docs/build/f5.md`, `f6.md`, `f7.md`. A known change is shown as explained but is still counted: no
finding is accepted automatically.)

## Performance

| Measure | Result | Evidence |
| --- | --- | --- |
| A + A′ + B total, GitHub Ubuntu runner | 3.2–5.1 min on 3 small apps (week 2); 1.9–6.5 min on 5 corpus apps and 28.8 min on yas (run 47351413905) | week-2.md, corpus run |
| Capture overhead vs a run without capture | Diagnostic, one or two samples per app: within 0–4 s of the run without capture on 5 apps, 7 samples (e.g. yas 303 s vs 307 s, sample app 88 s vs 87 s) | `seismo-diff.yml` overhead step, runs 47261450877 and 47268271828. Run 47351413905 (one sample each, N last): A′ − N between −25 s (yas) and +4 s on 5 apps, mixed signs; no overhead detectable above run-to-run variation |
| Large applications | yas (25 modules, 422 / 428 tests on A / B): A + A′ + B test steps 316 + 303 + 538 s; whole job 26 min including the overhead run. Run 47351413905: A + A′ + B 1729 s (28.8 min), whole job 38 min 48 s; 28% slower than run 47305905230 on the same inputs, so runner speed can put it over 30 min | Runs 47268271828, 47351413905 |
