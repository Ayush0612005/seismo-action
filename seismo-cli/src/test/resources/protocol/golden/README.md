# Frozen v1 golden artifacts (step 1c, 4 Dec 2026)

Every future build of seismo must still read these files: through the published schemas in `docs/protocol`, and
through `seismo compare` and `seismo show` (`GoldenV1Test`). They are never edited. Each directory's `SHA256SUMS`
lists every file, and a test fails if any file is changed, added or removed. `.gitattributes` marks them `-text`,
so checkouts keep the exact bytes. The manifest hashes in the evidence references depend on that.

- `v1/`: real output of `seismo diff` (seismo 0.1.0-SNAPSHOT, the step 1c code) on our own Boot 3.5 sample app
  (`spikes/e1/sample-boot35`, in a scratch git repository). The base is the sample as committed; the candidate
  changes the seeded order amount from `12.50` to `12.5`. It has three sides (A, A2, B), each with
  `observations.jsonl` (83 records) and `manifest.json`, plus the `findings.json` that `seismo compare` wrote
  (exit code 0, 5 `changed` body findings with ids and evidence). No third-party code or data.
- `v1-early/`: the same run, with the fields added after the first artifacts removed (exchange `capture`, outcome
  `container`, manifest `testSeconds` and `capture`, finding `id`, `evidence` and `inconclusive`). It stands for
  v1 artifacts written before those fields existed. Derived, not re-run; the transformation is exactly that list.

To change protocol v1, follow `docs/protocol/CHANGELOG.md`. To add a v2, add `golden/v2/` next to these. Never
replace these files.
