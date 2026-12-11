# Seismo — support matrix

Updated 11 Dec 2026. Seismo is complete as a personal project and no longer in active development. The last public release is **0.3.2** (`v0.3.2`). This matrix records what has actually been
run, what Seismo leaves uncovered, and what has not been tested. Do not infer support beyond the evidence below.

**Tested** means run on a real application or repository with recorded results. **Sample only** means tested on a
Seismo-owned demo. **Uncovered** means Seismo runs but does not observe that behavior. **Not tested** means no evidence
yet; **not supported** means the capability is absent or out of scope.

## Platforms and versions

| Item | Status | Evidence |
| --- | --- | --- |
| Spring Boot 3.5.6, 3.5.7, 3.5.8 | Tested on real apps | Three upgrade pairs; E1 and E2 runs |
| Spring Boot 4.0.0 and 4.0.2 | Tested on real apps | Three upgrade pairs; E1 and E2 runs |
| Spring Boot 3.5.16 and 4.2.0 | Sample only | `spikes/e1/sample-boot35` and `sample-boot4` |
| Spring Boot 3.3.5 | One baseline capture only; not a support claim | `yas` baseline, Actions run 47268271828 |
| JDK 17, 21 and 25 for the app under test | Tested | Maven applications across the E1/E2 runs |
| Maven 3.9.x | Tested | GitHub-hosted runner builds and local Maven 3.9.11 |
| Gradle 8.11, 9.3.1, 9.8.0 and 9.9.2 | Tested on one Kotlin application | Single-module `spring-petclinic-kotlin`; three upgrade pairs, Actions run 47642358353. Multi-module Gradle and Android are not tested |
| Python 3.12, FastAPI and pytest | Sample only | `demo/fastapi-notes`; upgrade and feature pull requests, Actions runs 47646668711 and 47647032603. No outside Python project has been tested |
| Seismo release | 0.3.2 | Public release tag `v0.3.2`; the Action checks downloaded JARs against `action/release.json` |
| GitHub-hosted Ubuntu runners | Tested | Action and corpus runs |
| Windows and macOS runners | Not tested | |
| Flask, Django and other Python frameworks | Not supported | |
| WebFlux and other non-servlet Spring applications | Not supported | |
| Other JVM languages | Not tested | Kotlin is the one non-Java app tested |
| Other non-JVM ecosystems | Not supported | |

The Action supports root-level Maven and Gradle builds. Python detection supports root-level `pyproject.toml`,
`requirements.txt`, `setup.py` or `setup.cfg`; the tested Python adapter is only FastAPI with pytest.

## How tests reach the application

| Test style | Status | Limit |
| --- | --- | --- |
| Boot-built `@WebMvcTest` and `@AutoConfigureMockMvc` | Tested | Servlet filter capture |
| `@AutoConfigureMockMvc(addFilters = false)` | Tested on one real application and Boot 3.5/4 samples | MockMvc result handler captures exchanges; security filters are bypassed and their behavior is not observed |
| `@SpringBootTest(webEnvironment = RANDOM_PORT)` with a real HTTP client | Tested | Servlet filter capture, including Boot error dispatch |
| Hand-built `MockMvcBuilders.standaloneSetup(...)` | Uncovered | No application context or capture filter; petclinic-rest reported 0 of 35 endpoints |
| Hand-built `webAppContextSetup(...)` | Not tested | |
| Async `DeferredResult` | MockMvc handler path tested | Captured when the test completes the request with `asyncDispatch`; the filter path and SSE are not tested |
| Failsafe integration tests with `goal: verify` | Tested on one real application | 132 tests, including 56 Failsafe tests, with MockMvc, HTTP clients, Postgres and Kafka Testcontainers |
| Parallel test execution | Detected; comparison is inconclusive | JUnit parallel configuration is recorded; Seismo refuses to guess test attribution |
| Testcontainers | Tested | Postgres and Kafka examples in real-app runs |
| Shared external databases | Not supported | The database state is not isolated by Seismo |
| Dependencies from authenticated registries | Not supported in Seismo's own Action runs | Untrusted builds receive no registry credentials |
| FastAPI `TestClient` and HTTPX `ASGITransport` | Sample only | The pytest plugin records in-process ASGI requests; calls to a running server are not observed |

## What Seismo observes

| Behavior | Status | Limit |
| --- | --- | --- |
| HTTP status, response headers, media type and JSON bodies | Tested | Bodies are compared by JSON path; request bodies are captured but not compared |
| Non-JSON and oversized response bodies | Tested | Hash comparison only; JSON bodies over 64 KiB are stored as a hash and preview |
| Boot error responses | Tested | Recorded as a linked `ERROR` dispatch |
| Test outcomes and test-class startup failures | Tested | Calls from tests that failed or did not run are not treated as successful behavior comparisons |
| Registered and exercised endpoint counts | Tested | Counts only endpoints the adapter can register and tests actually call |
| Dependency changes and upgrade names | Tested | Recorded in reports for Maven, Gradle and Python; they do not determine behavior verdicts |
| A/A′ noise handling and built-in normalizers | Tested on real applications | Run-to-run differences are suppressed or marked inconclusive; normalizers include dates, UUIDs and generated IDs |
| `.seismo.yml` ignore, accept, redact and unordered rules | Unit-tested and exercised on saved comparisons | Read from the base commit; has not been evaluated by an outside user |
| `report.html` and Markdown report | Tested | HTML is self-contained, escaped and uses a restrictive CSP; reports are redacted before upload |
| Evidence references and `seismo show` | Tested | References identify the recorded observation lines and hashes |
| `seismo tests` lock-in assertions | Tested | Java and pytest assertions are available; Python lock-in is part of 0.3.2 |
| `seismo tests --snapshot` and `--uncovered` for Java | Demo app tested | Generated tests compiled and passed beside the demo tests; authentication, mocks and containers are not tested |
| Snapshot and uncovered-test export for Python | Not supported | The commands stop with a clear message |
| Outbound HTTP, database queries, messaging and configuration behavior | Not observed | |

Labels emitted in `findings.json` are `regression`, `breaking`, `changed`, `inconclusive` and `noise`. The product
shows `breaking` as **potentially breaking**; it is a rule-based warning, not proof that a client breaks. Uncovered
endpoints are listed separately.

## Action and release

| Item | Status | Evidence and limit |
| --- | --- | --- |
| Pull-request workflow | Tested | Runs on `pull_request` with read-only permissions and no secrets; uploads redacted reports by default |
| Comment and check workflow | Tested | Separate `workflow_run` job checks the artifact's pull request head SHA, does not run pull request code, and posts or updates one comment plus the `Seismo verdict` check |
| Fork pull request | Tested once from a collaborator's fork | Read-only token, no secrets, comment posted. GitHub's approval flow for an outside contributor is not tested |
| Required check and Dependabot auto-merge | Tested on the public demo | A patch upgrade with no response change merged; an upgrade whose candidate did not build was blocked. Renovate is not tested |
| Public release JAR checksums | Tested | Release `v0.3.2`; `action/release.json` contains the expected CLI and capture JAR hashes |
| Cached baseline | Tested on Actions | Baseline restored on a follow-up run; the candidate ran without repeating A/A′ and the verdict matched |
| Coverage gate, check conclusions and inconclusive handling | Tested on Actions and in unit tests | Gate behavior is configurable; a required check does not remain pending after failed or missing runs |
| Leak audit | Tested | Runs before posting comments and check summaries; it detects known token patterns, email addresses and unredacted sensitive fields, not every possible secret |
| Install guide | Written; not yet followed by an outside tester | No outside tester or customer has adopted the Action yet |

The PR job uses GitHub-hosted Ubuntu runners in the tested configuration. Self-hosted runners are not tested; a
persistent self-hosted runner should not run untrusted fork code. `upload-raw` is off by default because raw
observations can contain sensitive data.

## Performance

| Measure | Evidence |
| --- | --- |
| Three runs (A, A′, B) on small applications | About 1.9–6.5 minutes on the tested GitHub Ubuntu runners |
| Larger application | 25-module `yas`: 28.8 minutes for A+A′+B in one run; runner variation pushed the full job to 38 minutes 48 seconds |
| Cached baseline | One Actions run dropped from 1 minute 40 seconds to 55 seconds when A/A′ were restored; same verdict |
| Capture overhead | No overhead distinguishable from normal run-to-run variation in the available samples |

Performance depends on the application, its tests, dependency downloads and runner speed. Large test suites can take
more than 30 minutes.
