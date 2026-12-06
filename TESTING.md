# Testing Seismo: a guide for early testers

Thank you for trying Seismo. It runs your project's own tests on two versions of your code and tells you which HTTP
responses changed, even when every test passes. We want to know whether that is useful on **your** project, where
it is wrong, and what is confusing.

This takes about 30–60 minutes, most of it waiting for your tests to run.

## 1. Check that your project fits (2 minutes)

- Maven, with `pom.xml` at the repository root (no Gradle).
- Spring Boot 3.5 or 4.x with Spring MVC (no WebFlux).
- Tests that call the app over HTTP: `@WebMvcTest`, `@AutoConfigureMockMvc`, or `@SpringBootTest` with a real
  client. Tests built with `MockMvcBuilders.standaloneSetup(...)` are not seen.
- Tests that pass on your machine. If they use Testcontainers, Docker must be running.

## 2. How to run it

**While Seismo is in private testing**, the GitHub Action can only be used by repositories of its owner's account
(a GitHub rule for private actions). So for now you run the command-line tool on your machine, with the
`seismo.jar` and `seismo-capture-<version>.jar` you were sent. You need Java 17 or newer, Maven and git. The GitHub
Action ([docs/install.md](docs/install.md)) will be open to everyone when the repository is public.

**Once:** put the capture jar into your local Maven repository. Seismo adds it to your tests' classpath in a
temporary clone; your own `pom.xml` is never changed. Use the version in the file name:

    mvn install:install-file -Dfile=seismo-capture-<version>.jar -DgroupId=dev.seismo -DartifactId=seismo-capture -Dversion=<version> -Dpackaging=jar

If you skip this, Seismo stops with a one-line error that shows this command.

Seismo runs your project's tests, so run it only on code you trust, as you would `mvn test`.

**First, see what Seismo can observe** (one test run):

    java -jar seismo.jar doctor --repo /path/to/your/repo

It reports how many HTTP calls your tests make, how many of your endpoints they reach, and warnings for test styles
it cannot see. If it says nothing was observed, Seismo cannot help on this project yet: please tell us (section 4).

**Then compare two versions.** Pick a pull request whose outcome you know, ideally one that was already merged:

    java -jar seismo.jar diff --repo /path/to/your/repo --base <target branch or commit> --head <pr branch or commit> --out seismo-out

It runs your tests three times (the base twice, to learn what is random, and the head once), so it takes about
three times your test time. Your working copy is not touched; each run uses a temporary clone. Then:

- open `seismo-out/report.html` in a browser: every finding with its full values;
- run `java -jar seismo.jar comment --out seismo-out` and read `seismo-out/comment.md`: what Seismo would post on
  the pull request.

`java -jar seismo.jar help` lists all commands and options.

## 3. Good pull requests to try

- **A dependency upgrade** (Spring Boot, Spring Cloud, Jackson, a client library). This is where green tests most
  often hide changed responses.
- **A refactor** that was meant to change nothing.
- **A pull request that later caused a bug** that the tests did not catch. Did Seismo see it?
- **An ordinary feature.** Seismo should show the new behavior and little else. Noise here is worth reporting.

## 4. What to tell us

For each pull request you tried, the most useful things are:

1. **Your project:** Spring Boot version, roughly how many tests, test styles (MockMvc, real server, Testcontainers).
2. **What ran:** the last line Seismo printed (the verdict), the exit code, and how long it took.
3. **False alarms:** a finding that is not a real change, or a real change with the wrong label. Give its id
   (`f-…`, shown in `report.html`) and say why it is wrong.
4. **Misses:** a change you know happened that Seismo did not report.
5. **Confusing parts:** wording in the comment or the report you had to read twice, and any error message.
6. **Your verdict:** would you keep this on your pull requests? What would make you keep it?

Template to copy, one per pull request (leave out what you do not know):

```text
Project: Spring Boot <version>, about <N> tests; styles: MockMvc / real server / Testcontainers
Pull request kind: dependency upgrade / refactor / feature / known bug
Verdict line and exit code:
Time (seismo run total, or the Action job):
Headline / check title, and was it right?           yes / partly / no:
False alarms (id, why wrong):
Misses (what changed, which endpoint):
"Lock it in" snippet: pasted it? compiled? failed on the change?   yes / no / not tried:
Confusing wording or errors:
Would you keep it on your pull requests? What would make you keep it?
```

**Do not send `report.html`, `findings.json` or the `seismo-out` folder** unless you have checked them. Values are
redacted (secrets, tokens, e-mail addresses), but they are your API's responses and can still hold data you would
not share. Finding ids, endpoint names and your description are enough.

Send your notes to the person who invited you. When the repository is public, there will be an issue form for this
("Tester feedback").

## 5. If something goes wrong

- **A one-line error** (`seismo: …`) names what is missing or misspelled; the line after it says where to look.
- **"Inconclusive"** means Seismo could not judge the comparison, for example the build failed on one side or no
  HTTP call was captured. The report says why.
- **"internal error"** with a stack trace is a bug in Seismo. Please send us the whole output.
- `seismo-out/A/build.log` (and `A2`, `B`) hold the Maven output of each run.

## 6. Known limits

- Maven only (no Gradle); Spring MVC only (no WebFlux).
- Only what your tests exercise over HTTP. `MockMvcBuilders.standaloneSetup(...)` tests, outbound HTTP calls,
  database queries and messaging are not observed. Request bodies are captured but not compared.
- About three times your test time. Parallel test execution makes the comparison inconclusive.

More detail, once you have access to the repository: [README.md](README.md#limits) and
[docs/support-matrix.md](docs/support-matrix.md).
