# Installing Seismo on a repository (about 10 minutes)

Seismo runs your project's own tests on a pull request's base and head and reports the HTTP behavior that changed.
This guide installs the GitHub Action (step 2c). Every claim below points to a row of
[support-matrix.md](support-matrix.md); anything not listed there is not supported.

> The Action is published at [Ayush0612005/seismo-action](https://github.com/Ayush0612005/seismo-action) and used as
> `Ayush0612005/seismo-action/action@v0` (releases are tagged `v0.x.y`; `v0` follows the latest 0.x release).

## 1. Check that your project fits (2 minutes)

- Maven build with a `pom.xml`, or Gradle build with `build.gradle(.kts)` or `settings.gradle(.kts)`, at the
  repository root. With Gradle the project's `gradlew` is used. Java and Kotlin tests both work.
- Or a Python project (support introduced in 0.3.0; early) with `pyproject.toml`, `requirements.txt`, `setup.py` or
  `setup.cfg` at the
  root, a FastAPI (Starlette) app and pytest tests that call it through `TestClient` or HTTPX's `ASGITransport`. The
  Action sets up Python from the `python-version` input, else the merge base's `.python-version`, else 3.12. The
  Spring-specific points below do not apply; tests that call a running server over the network are not observed.
  The pytest lock-in assertions are available in 0.3.2; Python snapshot and uncovered-test exports are not available.
- Spring MVC (servlet) app on Spring Boot 3.5 or 4.x. WebFlux is not supported.
- Tests that reach the app over HTTP:
  - `@WebMvcTest`, `@AutoConfigureMockMvc`, or `@SpringBootTest(webEnvironment = RANDOM_PORT)` with a real client:
    observed.
  - `@AutoConfigureMockMvc(addFilters = false)`: observed through the MockMvc result handler; security filters are
    not observed.
  - `MockMvcBuilders.standaloneSetup(...)`: **not observed** (uncovered).
- GitHub-hosted Ubuntu runners.

To check before installing, run the preflight on your machine from a Seismo build:

    java -jar seismo.jar doctor --repo /path/to/your/repo

It runs your tests once, on the committed `HEAD` (uncommitted changes are not included), with capture on. It prints:

- the HTTP exchanges captured;
- endpoints exercised / registered;
- the capture path;
- warnings for `standaloneSetup` and `addFilters = false`.

Exit 2 means nothing was observable: Seismo would only report "inconclusive" on this project. The doctor writes
its files under `seismo-doctor/`. It runs your project's tests, so run it only on code you trust.

## 2. Add the two workflow files (3 minutes)

Quickest: the [setup page](https://ayush0612005.github.io/seismo-action/setup/) opens GitHub with each file already
filled in; you commit them. Or by hand:

Copy them unchanged from the Seismo repository:

| File in your repository | Copy of | What it does |
|---|---|---|
| `.github/workflows/seismo.yml` | `action/examples/seismo.yml` | On `pull_request`: runs base and head, uploads the redacted report. Read-only token, no secrets |
| `.github/workflows/seismo-comment.yml` | `action/examples/seismo-comment.yml` | On `workflow_run`: posts, updates or deletes one comment and posts the "Seismo verdict" check. Never checks out or runs pull request code |

Inputs of the first file:

| Input | Default | Meaning |
|---|---|---|
| `base-jdk`, `head-jdk` | empty | JDK major version per side. Empty = that commit's own `pom.xml` (`java.version` or `maven.compiler.release`), else 21: the same JDK on both sides unless the pull request changes it |
| `repeat` | true | Run the base twice (A and A′) so that noise can be told apart |
| `goal`, `maven-args` | test, empty | Maven goal and extra arguments, for both sides |
| `fail-on` | regression | Which findings fail the check: `regression`, `breaking` or `none` |
| `inconclusive` | warn | Whether an inconclusive comparison fails the check: `warn` or `fail` |
| `upload-raw` | false | Also upload the raw, unredacted observations (7 days) |
| `docker-min-api` | empty | Only for Testcontainers before 1.21.4 on current runners (e.g. `1.32`) |
| `min-coverage` | empty | Coverage gate: the least share, in whole percent, of the app's registered endpoints that the tests must call on the head. Below it the run is blocking. Empty = no gate |
| `cache-baseline` | true | Reuse the base runs (A and A′) of an earlier run on the same merge-base from the Actions cache (section 6) |
| `mode` | diff | `diff` on pull requests; `warm` in `seismo-warm.yml` (section 6) |

Inputs of the second file:

| Input | Default | Meaning |
|---|---|---|
| `gate` | auto | `true`: the "Seismo verdict" check passes only when nothing is counted and the coverage gate (if set) is reached; anything else fails it. `false`: information only; inconclusive results and findings that do not block are neutral. `auto`: `true` for dependency pull requests, `false` for the rest |
| `dependency-label` | empty | A pull request label that also marks a dependency pull request for `gate: auto` (besides the authors `dependabot[bot]` and `renovate[bot]`) |

Merge the two files into your default branch. `workflow_run` runs only workflows from the default branch.

## 3. Optional: `.seismo.yml` (2 minutes)

`.seismo.yml` at the repository root can:

- ignore a JSON path or header;
- accept a known finding, with a reason and an expiry date at most 180 days out;
- add field names to redact;
- mark arrays as unordered.

The rules are in architecture.md, "Policy: .seismo.yml".

**The config is read from the base commit, never from the head.** A pull request cannot silence its own findings.
A `.seismo.yml` added in the same pull request is not applied, and the report says "config found on head only;
merge it first to apply". Add or change it in its own pull request first.

## 4. Read the result (3 minutes)

On each pull request:

- The **"Seismo verdict" check**, on every pull request, posted by the second workflow. Its title is the headline,
  for example "Spring Boot 4.1.1 → 4.2.0: error responses on 37 endpoints no longer contain `instance`", or, when
  nothing changed, "No response changes in 78 of 93 endpoints called (204 tests)". Its summary gives the coverage,
  the test counts, "N dependencies changed (M transitive)" with the named upgrades, and the CI time Seismo's test
  runs took. It always ends: if the Seismo run failed, timed out or was cancelled, or left no valid report, the
  check fails with the reason. Its conclusion follows `gate` (section 2).
- The `seismo` job's own result: fails on blocking findings (per `fail-on`) or coverage below `min-coverage`, warns
  on inconclusive.
- **One comment**, only when something changed (nothing changed: no comment, a green check). It is updated on each
  push and deleted when nothing is left to report. It gives:
  - the headline, and whether every test passed on both sides;
  - counts by label;
  - up to 20 rows of findings (the same change on many endpoints is one row);
  - one line per kind of row on what it can mean for clients;
  - how many registered endpoints the tests called.

  Captured text is shown in code spans.
- **`report.html`**, in the run's `seismo-report` artifact: every finding with full values, evidence ids, coverage
  and noise. It is self-contained (no network, strict CSP).

Labels:

- `regression`: a test passed before and fails now.
- `breaking`: shown as **potentially breaking**; a change likely to break clients, not a confirmed break.
- `changed`: behavior differs.
- `noise`: the base disagreed with itself.
- `inconclusive`: could not be judged.
- `uncovered`: a registered endpoint that no test called.

Seismo never accepts a label for you (D25).

## 5. Optional: automerge dependency upgrades that changed nothing (5 minutes)

> **Step 2 is mandatory.** Without "Seismo verdict" as a *required* check, GitHub or Renovate can merge an upgrade
> before Seismo has finished. Do not turn on automerge without it.

Renovate or Dependabot can merge an upgrade by themselves when the "Seismo verdict" check passes, that is, when the
tests' HTTP responses did not change and enough endpoints were called. Seismo never merges; your branch
protection decides (`SECURITY.md`).

1. **Let one pull request run first**, so that GitHub knows the check "Seismo verdict".
2. **Require the check.** Settings → Branches → add a branch protection rule for your default branch (or
   Settings → Rules → Rulesets → New branch ruleset) → "Require status checks to pass" → add **Seismo verdict**.
   Keep your other required checks (your own build and tests).
3. **Allow auto-merge.** Settings → General → Pull Requests → "Allow auto-merge".
4. **Set a coverage gate** in `seismo.yml`, so that an upgrade the tests barely exercise is never merged on its
   own:

       - uses: Ayush0612005/seismo-action/action@v0
         with:
           min-coverage: 70

   Pick a value just below what `seismo doctor` reports for your project.
5. **Turn on automerge in the bot:**
   - Renovate: `renovate.json` like [`action/examples/renovate.json`](../action/examples/renovate.json) (Maven
     minor and patch upgrades, `automerge` with `platformAutomerge`). Majors wait for a person.
   - Dependabot: add [`action/examples/dependabot-automerge.yml`](../action/examples/dependabot-automerge.yml). It
     waits for "Seismo verdict" on the pull request's current commit and turns on auto-merge only if that passed;
     after any other result, or 150 minutes without one, it does not merge.

With `gate: auto` (the default), the check is gated on pull requests by `dependabot[bot]` and `renovate[bot]`: only
"nothing counted and the coverage gate reached" passes. A finding of any label, an inconclusive comparison, a
failed, timed-out or cancelled run, or coverage below `min-coverage` fails it, and the upgrade waits for a person.
The check never says "safe to merge"; it says what was observed.

**How far to trust it.** The check is built by the second workflow, which never runs pull request code, from the
report of the first, which does. Like any CI result, it is as trustworthy as the code that ran: a pull request that
changes the build or the tests can change what they report. Automerge only pull requests from the dependency bots
you use, never from forks or outside contributors.

**If the check stays "Expected — Waiting for status to be reported":** the second workflow did not run. It runs only
from the default branch, and only after a workflow named `seismo` (check `workflows: [seismo]`). A `paths` filter on
`seismo.yml` that skips a pull request also skips the check; do not filter it if the check is required.

## 6. Optional: a cached baseline (2 minutes)

Each run builds the base twice (A and A′) and the head once (B). The base of a pull request is usually the tip of
the default branch, so the same A and A′ are built again and again. With `cache-baseline: true` (the default) a run
saves its A and A′ in the Actions cache, and the next run on the same merge-base restores them and builds only the
head. The comment and the check then say "Baseline: cached from <commit> (saved N min)".

A cache saved by a pull request is visible only to that pull request (GitHub's cache scoping), so it helps when a
pull request is pushed again. To share the baseline with every pull request, also copy
`action/examples/seismo-warm.yml` to `.github/workflows/seismo-warm.yml`: on each push to the default branch it
runs and caches only the baseline of that commit (`mode: warm`). It runs only your default branch's code, never
pull request code, with a read-only token. Keep `goal`, `maven-args`, `repeat` and the JDK inputs the same in both
files, or the keys differ and nothing is reused.

The cache key covers the merge-base commit, the runner image, the Seismo jar, the base JDK, the goal, the Maven
arguments and `repeat`; there are no partial matches. Seismo checks the same key again inside the cache before using
it, and a base build that failed is never cached. Set `cache-baseline: false` to build every side every time.

## Data handling

Nothing leaves your runner except the artifacts uploaded to your own repository's Actions storage, the one
comment on your pull request and the "Seismo verdict" check.

- **The report artifact** (`report.html`, `report.md`, `findings.json`): redacted before it is written (D26).
  Redaction covers:
  - built-in secret field and header names, plus your `redact` names;
  - JWTs and e-mail addresses;
  - unmatched paths and query values.
- **The comment:** built only from `findings.json`. A leak audit runs on it before posting; on any hit, nothing is
  posted.
- **The check summary:** built the same way, from numbers and fixed text plus the headline and upgrade names
  reduced to a safe character set. A leak audit runs on it; on any hit, the check keeps its conclusion and shows no
  details.
- **Raw observations:** uploaded only with `upload-raw: true`.

Seismo has no server and sends no telemetry.

## Known limits

- Maven or Gradle (Gradle tested on one single-module Kotlin app; no Android); Spring MVC only; GitHub-hosted
  Ubuntu runners only (others not tested).
- Python: FastAPI with pytest, tested on one demo app of our own. Lock-in snippets are pytest asserts.
  Flask, Django, `seismo tests --snapshot` and `--uncovered` are not available for Python.
- `standaloneSetup` MockMvc is uncovered. Outbound HTTP calls, database queries and messaging are not observed.
  Request bodies are captured but not compared.
- Tests that exist only on the head have nothing to compare against, so they produce no findings.
- Parallel test execution makes a comparison inconclusive.
- Dependencies from authenticated registries are not supported: the job gets no secrets.
- Large projects can take more than 30 minutes (A + A′ + B; see the support matrix "Performance"). A cached
  baseline (section 6) leaves only B.
- **Self-hosted runners:** do not use this workflow on persistent self-hosted runners for pull requests from forks.
  It runs the pull request's code, and a persistent runner keeps what that code leaves behind (`SECURITY.md`).
- Pull requests from forks: tested on a private repository with a collaborator's fork (read-only token, no secrets;
  5 Dec 2026). GitHub's approval step for first-time outside contributors has not been tested yet.
