# Security model

Written 4 Dec 2026. Seismo builds and runs code it does not control (a project's tests, including the code of a
pull request) and records what that code's HTTP endpoints return. Both are security-sensitive. This file states
what is in place **today** and what is **required before** each next step. Items under "required before" are not
implemented.

## Reporting a vulnerability

The repository is private. Report issues to the maintainer directly through GitHub (owner `Ayush0612005`); do not
open a public issue. A public reporting channel will be set up before any public release.

## Principles

1. Untrusted code runs only in ephemeral, least-privilege environments.
2. No secrets are ever available to untrusted code, including code from fork pull requests.
3. Sensitive data is redacted before it reaches any report, PR comment or log meant for people (D26).
4. Customer-controlled execution is first-class: the product runs on the customer's own CI runners (D19); no code
   or data leaves them unless the customer configures it.
5. Customer-controlled execution does not remove all risk: a malicious PR can still attack the runner, the token or
   other jobs. The model below assumes that.

## Today

### Seismo's own experiments on third-party code

Open-source apps (corpus, E1/E2 pairs) are treated as untrusted:

- They are built and run **only on GitHub-hosted runners**, never on the maintainer's laptop. Only Seismo's own
  sample apps (`spikes/e1/sample-*`) run locally.
- The workflows that run third-party code (`e1-capture.yml`, `seismo-diff.yml`, and the old direction's
  `discovery-spike.yml`, `replay-fixtures.yml`) run only on manual dispatch, with `permissions: contents: read` and
  `persist-credentials: false` on every checkout. None of them references repository secrets.
- Raw run artifacts (`runs/`, `work/`) can contain unredacted data and stay local; they are gitignored.

### Capture

- `seismo-capture` is added only to the **test classpath of Seismo's temporary clone**, never to the user's
  checkout or to production artifacts. It has no runtime dependencies.
- Capture writes only when `seismo.capture.dir` / `SEISMO_CAPTURE_DIR` is set.
- `Authorization`, `Proxy-Authorization`, `Cookie` and `Set-Cookie` header values are masked **at capture**, so they
  never reach disk.
- Bodies are stored as text up to a size limit (64 KiB by default); larger bodies are stored as a hash and a short
  preview. Request and response bodies can still contain personal data and are treated as sensitive.

### Reports

- `report.md` and `findings.json` redact values whose field names match a sensitive pattern (password, token,
  secret, email and similar). Covered by a unit test.
- Reports never say "safe to merge"; "no differences" means no change in covered behavior.

### Gaps today

- No container or sandbox of Seismo's own: isolation is whatever the CI runner provides.
- No network restrictions on the tests being run.
- Redaction is pattern-based by field name; values in unexpected fields are not detected.
- No customer-configurable redaction yet (`.seismo.yml` not implemented).
- No hosted service, so there is no multi-tenant data and no tenant isolation to describe.

## Required before the customer GitHub Action (Stage 1)

- **Fork pull requests:** the job that runs PR code uses the `pull_request` event (never `pull_request_target`
  with a checkout of the PR head), has a read-only token, and no secrets.
- **Writing results:** PR comments and check results are posted by a separate job or workflow (for example
  triggered by `workflow_run`) that never executes PR code and only reads the redacted report artifact. Only that
  job gets `pull-requests: write` / `checks: write`.
- **Auto-merge gate:** Seismo reports a check; the repository's own branch protection decides. Seismo never merges.
- **Resource limits:** job timeouts; artifact size limits; artifacts contain redacted reports by default, raw
  observations only when the customer opts in.
- **Self-hosted runners:** documented warning that running fork PRs on persistent self-hosted runners is unsafe;
  recommend ephemeral runners.
- **Customer redaction rules** via `.seismo.yml`, applied before any output.
- **Leak audit:** every corpus report checked by hand for secrets and personal data before the Action is published.

## Required before any hosted component (later stages)

Tenant isolation of stored data; encryption at rest and in transit; access control per organization, repository
and user; audit logs; retention and deletion controls; SSO for organizations that need it; a documented
sub-processor list. None of this exists, and no hosted component will be built before a customer needs it.

## Required before any AI feature (Stage 2.5 or later)

- Off by default. Nothing goes to an external AI provider without explicit, informed configuration.
- Customer-controlled or private model endpoints supported.
- Input is redacted findings and evidence; source code only with a separate explicit opt-in.
- Output is constrained by the evidence boundary in docs/architecture.md:
  the model cannot create or change findings.
- Prompt injection: text from the application under test (response bodies, test names) is untrusted input to the
  model and must never be able to change labels, policies or actions.
