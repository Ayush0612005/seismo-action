# Security model

Updated 7 Dec 2026 for Seismo 0.3.2. Seismo builds and runs project code, including code from pull requests, and records
HTTP responses returned during tests. This file describes the safeguards in the released Action and the risks that
remain.

## Reporting a vulnerability

Please report suspected vulnerabilities privately through the **Report a vulnerability** option on the
[Seismo Action repository's Security tab](https://github.com/Ayush0612005/seismo-action/security). Do not open a public
issue. If GitHub does not show the private reporting option, contact the maintainer privately through GitHub.

## Security boundaries

1. Pull request code runs in a separate `pull_request` job with a read-only token and no repository secrets.
2. The job that writes a pull request comment or check runs separately on `workflow_run`. It does not check out or run
   pull request code. Only this job receives pull request and check write permissions.
3. Seismo runs on the repository owner's GitHub Actions runner. It has no hosted service, sends no telemetry, and does
   not send source code or captured data to Seismo.
4. The comment job accepts an artifact only after checking its size and verifying the pull request head SHA through
   GitHub's API. Comments and check summaries are leak-audited before posting.
5. Seismo never merges a pull request. Branch protection and auto-merge settings belong to the repository owner.

See the [installation guide](docs/install.md) for the two-workflow setup and its permissions.

## Capture and data handling

- The Java capture JAR is added to the test classpath of a temporary clone. It is not added to the user's checkout or
  production artifact, and it has no runtime dependencies. Python capture is loaded by pytest for the test run.
- Capture is active only when Seismo sets its output directory. It records HTTP calls made through supported test
  paths. Request and response bodies can contain personal or otherwise sensitive data.
- `Authorization`, `Proxy-Authorization`, `Cookie` and `Set-Cookie` values are masked at capture. Secret-looking
  request parameter names are also masked. JSON request and response bodies up to 64 KiB may be recorded as text;
  larger JSON bodies are stored as a hash and short preview. Non-JSON bodies are stored as a hash and content type.
- Reports (`findings.json`, `report.md`, `report.html`, comments and check summaries) use built-in sensitive-name
  redaction. `.seismo.yml` can add field-name or JSON-path redaction; its rules are read from the base commit, so a
  pull request cannot use its own changes to hide findings. Unmatched request paths and queries are also redacted for
  reports. The comparison still evaluates redacted values.
- Redaction is pattern-based. A sensitive value in an unexpected field may not be recognized. The leak audit checks
  for known token formats, email addresses and unredacted sensitive fields; it is a safeguard, not a guarantee that
  every sensitive value will be found.
- The default `seismo-report` artifact contains the redacted reports and is retained for 30 days. Raw observations
  are not uploaded unless `upload-raw: true` is set; that artifact is retained for 7 days. Raw observations remain
  sensitive even when kept only in the runner's temporary directory.
- Tests have the network access and other capabilities provided by the runner. Seismo does not sandbox test code or
  restrict its network access. Do not run untrusted pull requests on persistent self-hosted runners; use ephemeral
  runners if self-hosted execution is required.

## Current limits and future work

There is no hosted component, tenant data store, or AI feature. Tenant isolation, hosted data retention, and AI-specific
controls are not part of the released product. Any future hosted or AI feature needs a separate security design before
it is built.

Seismo observes only supported HTTP test paths. A green check describes the behavior the tests exercised; it does not
mean that unobserved endpoints or other application behavior are safe.
