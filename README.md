# Seismo

**API snapshot tests for Spring, generated from the tests you already have.** On every dependency pull request,
see exactly which responses changed: no fixtures to maintain, no test code to write.

Seismo runs your project's **own tests** on a pull request's base and on its head, records the HTTP responses
those tests received, and tells you what changed: fields that disappeared, types and formats that changed, different
status codes, missing headers, tests that started failing. It does this on every pull request, as a GitHub Action,
with no change to your code.

It is for Spring MVC apps built with Maven or Gradle, and it is most useful on dependency upgrades and refactors.
**FastAPI support arrived in 0.3.0 (early); pytest lock-in assertions are in 0.3.2.** See [Python](#python-fastapi-early).


- **A quiet check.** One "Seismo verdict" check per pull request; a comment only when a response changed. An
  upgrade that changed nothing gets a green check that says so ("No response changes in 78 of 93 endpoints called
  (204 tests)"), and can be merged by Renovate or Dependabot behind it ([install guide](docs/install.md), section 5).
- **Dependencies first.** The check and the comment name the upgrade and count what moved: "Spring Boot 4.1.1 →
  4.2.0 and 3 more upgrades … 202 dependencies changed (180 transitive)"; `report.html` lists every one.
- **Keep what you learn.** For each change, the report gives the assertion that pins the old behavior, to paste
  into the test that made the call, or the `.seismo.yml` rule that accepts the change. `seismo tests --snapshot`
  writes plain JUnit snapshot tests of everything the baseline returned, to keep in your repository.

> **Quick setup:** [ayush0612005.github.io/seismo-action/setup](https://ayush0612005.github.io/seismo-action/setup/) adds both workflow
> files to your repository from one page (two commits, about a minute).

> **Status (11 Dec 2026): complete as a personal project; no longer in active development.** The last release is 0.3.2.
> It has been run on real repositories, but has no outside users. What is tested, and what is not:
> [docs/support-matrix.md](docs/support-matrix.md).

## What it caught

All three are from ordinary pull requests on real apps, run by the GitHub Action
(log):

| Pull request | The project's own CI | Seismo |
|---|---|---|
| Spring Boot 4.1.1 → 4.2.0 on clubhub-api (204 tests) and repomind (132 tests) | passed | Error responses on 37 and 14 endpoints no longer contain `instance` (`ProblemDetail`; Spring Framework [#35969](https://github.com/spring-projects/spring-framework/issues/35969)). No test asserted on the field |
| Spring AI 2.0.1 → 2.0.3 on repomind | passed, then failed on a rerun | A test that passes on the base fails on the head, on both of Seismo's runs: the new MCP client reports a rejected API key differently |
| A JSON field renamed (`defaultBranch` → `branch`) in repomind | passed | `defaultBranch` removed and `branch` added on 2 endpoints. No test checked the field |

The comment Seismo posts on the first one (shortened):

> ### Seismo: 102 potentially breaking change(s)
>
> **All 204 tests pass on the base and on this pull request**, yet the HTTP responses they received changed. No
> test failed on these differences.
>
> | Label | Where | What | Baseline | Candidate | Seen |
> | --- | --- | --- | --- | --- | ---: |
> | potentially breaking | `DELETE /api/club/members/{userId}` +36 more endpoints | `body removed $.instance` | `"/api/club/members/…"` | (absent) | 102 |
>
> **What these mean**
>
> - *body removed*: a field the base returned is gone; clients that read it now get nothing.
>
> 78 of 93 registered endpoints were called by the tests; Seismo sees only those.

Each run also uploads `report.html`: every finding with its full values, the evidence behind it, and coverage.

## Try it (about 10 minutes)

1. Check that your project fits: Maven with `pom.xml` at the root, Spring Boot 3.5 or 4.x, Spring MVC (not WebFlux),
   tests that call the app over HTTP (`@WebMvcTest`, `@AutoConfigureMockMvc`, or `@SpringBootTest` with a real
   client).
2. Add two workflow files to your repository: [docs/install.md](docs/install.md).
3. Open a pull request. Seismo comments on it, and updates or deletes that one comment on each push.

Testing Seismo for us? Start with [TESTING.md](TESTING.md): what to try and what to tell us.

To try it on your machine first: `java -jar seismo.jar doctor --repo <path>` runs your tests once and shows what
Seismo can see; `java -jar seismo.jar help` lists the commands. Before pushing, `seismo diff --quick` runs the base
once instead of twice (faster, marked lower confidence), and `seismo explain --out <dir> --id <finding-id>` explains
one finding in plain language: what changed, why it might matter, the likely cause and three ways out.

## How it works

1. The base is the point where the pull request left its target branch (`git merge-base`). Seismo runs the base
   twice (A and A′) and the head once (B), each in a temporary clone, with a capture jar added to the test classpath.
2. Responses are compared field by field. Dates, UUIDs and generated ids keep their shape but not their value.
   Whatever differs between A and A′ is noise and is not reported as a change.
3. Each finding is labelled **regression** (a test or a status got worse), **potentially breaking** (removed field,
   changed type or format, other status changes), **changed**, or **inconclusive** (could not be judged). Values are
   redacted before anything is written.
4. Findings that match a documented change of an upgrade in the pull request (for example Spring Framework 7 no
   longer adding `Vary: Origin` without a CORS configuration) are marked as known upgrade changes, with the reason
   and a source link. They still count.
5. The check fails on regressions by default (`fail-on`). Nothing is ever accepted automatically; `.seismo.yml` on
   your base branch can ignore or accept specific findings.

Seismo is deterministic and contains no AI. It has no server and sends no telemetry: everything runs on your CI
runner, and the only outputs are the report artifact and one pull request comment.

**"No differences" never means "safe to merge".** It means no change in the behavior your tests exercise. Endpoints
no test calls are listed as uncovered.

## Compared with

| Approach | What it gives you | Where Seismo differs |
|---|---|---|
| **Writing better tests** (assert every field and header) | Exactly the checks you choose, kept in your code | Seismo asserts nothing for you; it shows the responses your tests already received, so you can see what they did not check. Its "lock it in" snippets turn a finding into such an assertion |
| **Hand-written snapshot or approval tests** (JSON snapshots, ApprovalTests, Spring REST Docs snippets) | A stored copy of each response, compared on every run | No snapshot files to create, review or update: the base branch is the snapshot, recorded fresh on each pull request (twice, so noise is told apart) |
| **OpenAPI diff tools** (oasdiff, openapi-diff) | Changes in the declared contract | They compare what the spec says; Seismo compares what the running app returned. A framework upgrade that drops a field without touching the spec shows up only in the second |
| **Shadow or replayed traffic** (Diffy-style proxies, traffic replay) | Real production requests on two versions | Needs traffic, infrastructure and data handling. Seismo needs only your tests, runs in CI and sees only what your tests call |

## FAQ

**Isn't this just a sign that my tests are weak?** No test suite asserts every header and field of every response,
and none should. Seismo checks what the tests did not set out to check, on the pull requests where that matters
most: upgrades and refactors. Where a change matters to you, the report gives the assertion to add.

**Will it slow down CI?** It runs your tests three times (base twice, head once). The base runs are cached by
merge-base, so a pull request pushed again, or any pull request opened on a commit the optional warm workflow has
already run, builds only its head ([install guide, section 6](docs/install.md)). The check summary shows the CI time
Seismo's runs took.

**Does it send my code or responses anywhere?** No. It runs on your runner; outputs are the redacted report
artifact, one comment and one check ([install guide, "Data handling"](docs/install.md#data-handling)).

**Can a pull request silence its own findings?** No. `.seismo.yml` is read from the base commit.

**Is a green check "safe to merge"?** No. It says that the responses your tests received did not change, and how
many endpoints they called. Set `min-coverage` so that an upgrade the tests barely exercise is never green.

**What if I stop using Seismo?** Nothing to remove from your code. The assertions it suggested are ordinary MockMvc or
JUnit statements in your own tests, and `seismo tests --snapshot` turns the last baseline into plain JUnit
snapshot tests that run without Seismo.

## Python (FastAPI, early)

Since 0.3.0 the same Action works on a Python repository with a `pyproject.toml`, `requirements.txt` or `setup.py`
at the root. Each side gets its own virtual environment with the project's dependencies, then the project's pytest
suite runs with a small Seismo plugin that records every call made through FastAPI/Starlette's `TestClient` or
HTTPX's `ASGITransport`. Upgrades are named from the installed packages ("FastAPI 0.110.3 → 0.115.6").

Tested on our own demo app only (`demo/fastapi-notes`, on Actions); not yet on outside projects. Not observed: tests
that call a running server over the network. The "Lock it in" boxes give pytest asserts (v0.3.2). Not built yet: Flask
and Django, and Python forms of `seismo tests --snapshot` and `--uncovered`.

## Limits

- Maven or Gradle (Gradle tested on one Kotlin app); Spring MVC only (no WebFlux); GitHub-hosted Ubuntu runners.
- Python: FastAPI with pytest, tested on one demo app only.
- Only what your tests exercise over HTTP. `MockMvcBuilders.standaloneSetup(...)` tests are not observed. Outbound
  HTTP calls, database queries and messaging are not observed. Request bodies are captured but not compared.
- Three test runs per pull request: expect about three times your test time, or one time with a cached baseline.
- Parallel test execution makes the comparison inconclusive.

More: [docs/install.md](docs/install.md) ("Known limits") and [docs/support-matrix.md](docs/support-matrix.md).

## Documentation

| Document | What |
| --- | --- |
| [docs/install.md](docs/install.md) | Installing the GitHub Action, inputs, `.seismo.yml`, data handling |
| [TESTING.md](TESTING.md) | For testers: what to try, what to send back |
| [docs/support-matrix.md](docs/support-matrix.md) | What is tested, uncovered, not supported |
| [SECURITY.md](SECURITY.md) | Security model for running pull request code and handling captured data |


## Layout

| Path | What |
| --- | --- |
| `seismo-capture` | Capture jar: servlet filter (plus a MockMvc result handler for `addFilters = false`) and a JUnit Platform listener writing `seismo.observation/v1` JSONL |
| `seismo-cli` | `seismo diff`, `doctor`, `compare`, `report`, `comment`, `audit` and more (`seismo help`) |
| `action` | The GitHub Action and example workflows |

## Build

```
mvn -B -ntp -pl seismo-core,seismo-maven,seismo-capture,seismo-cli -am verify
```

## License

Apache-2.0 for the open parts (CLI, capture, protocol, integrations).
