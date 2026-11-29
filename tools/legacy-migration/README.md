# Legacy migration offline analysis

This directory contains a deliberately read-only legacy-migration analysis tool. It reads one explicitly supplied local JSON snapshot and emits a deterministic inventory or an analysis-only report. It has no Firebase/Admin SDK, emulator, network, credentials, production adapter, or mutation operation.

## Input contract

The input is a JSON object with `documents`, where each item is `{ "path": "/collection/id", "fields": { ... } }`. Paths must be absolute, canonical, traversal-free, and non-duplicated. Every field and nested value must be a single valid Firestore JSON typed value. Integer strings are validated and retained exactly; malformed numeric, timestamp, bytes, reference, geo, array, and map values fail closed during parsing. Doubles use a canonical decimal/scientific grammar and explicitly reject empty, whitespace, hexadecimal, `NaN`, and infinities. Nested geo/array/map objects reject schema-extra keys, and reference values require an alternating non-empty resource path with no control characters, backslashes, `.` or `..` segments.

Resource bounds are deliberate and enforced with controlled error codes: input is limited to 16 MiB and 100,000 documents; each document to 1,000 fields; each string to 1 MiB; arrays and maps to 10,000 entries; and typed nesting to 64 levels. These bounds reduce stack and memory denial-of-service risk; they are parser safety limits, not claims about the source system's undocumented production limits.

Group evidence is conservative: group IDs, registry `groupId`, member path IDs, member `groupId`/`userId`, roles, `createdBy`, member IDs, registry linkage, generations, and exactly-one-owner relationships must be valid. Missing owner, registry, or generation evidence blocks the group. Duplicate membership IDs, missing member documents, extra member documents, and duplicate member documents are classified as blocked; the tool does not infer whether a real legacy system intended a different membership semantic. RSVP documents require valid path relationships, `outingId`, `userId`, `groupId`, `groupGenerationId`, and an allowed `choice`; malformed, orphaned, or contradictory RSVPs are quarantined.

Every unsupported descendant under every declared root/depth is quarantined. If it can be attributed to a group, that group is blocked. If it cannot, the report is incomplete and all groups are blocked in the plan view.

## Commands

```sh
install -d -m 700 "$HOME/legacy-migration-reports"
node tools/legacy-migration/legacy-migration.js inventory \
  --input "$(pwd)/tools/legacy-migration/fixtures/adversarial.json" \
  --output "$HOME/legacy-migration-reports/inventory.json"

node tools/legacy-migration/legacy-migration.js plan \
  --input "$(pwd)/tools/legacy-migration/fixtures/adversarial.json" \
  --output "$HOME/legacy-migration-reports/plan.json"

node --test tools/legacy-migration/legacy-migration.test.js
node --check tools/legacy-migration/legacy-migration.js
```

All groups are explicitly `TENTATIVE` and `NO_EXECUTION`. The plan always has `operations: []`; it never emits a migration disposition and is not an authorization to write.

## Redaction and output safety

Reports never emit raw field values. Untrusted field names and every document ID/path segment are represented by stable opaque SHA-256 prefixes. Only a small, documented allowlist of schema keys may appear (`groupId`, `generationId`, `createdBy`, `memberIds`, `userId`, `role`, `outingId`, `groupGenerationId`, `choice`). Error/evidence paths use the same opaque representation. These unsalted deterministic hashes protect casual disclosure and preserve byte-stable offline reports, but low-entropy identifiers remain guessable to someone who can test candidates; reports must stay local. A secret HMAC is intentionally not used because it would harm reproducibility and introduce secret-handling risk.

Input files are opened with `O_NOFOLLOW`, read through the opened descriptor, and checked with `fstat` against the named file after opening. Outputs require an existing private directory owned by the current user (or a newly created private child), refuse symlinks and all existing output files, use `O_EXCL|O_NOFOLLOW`, and are created with mode `0600`. Existing directories are never chmodded; neither input files nor symlinks are modified.

If creating or writing a report fails, a partial file may remain. The tool does not unlink the output path on failure because another process could have replaced it; inspect any partial file manually before removing it and use a new output name for another run.

These descriptor and inode checks reduce common symlink and replacement hazards, but Node does not provide a portable `openat`/directory-handle workflow here. Consequently the tool does **not** claim race-proof security against a hostile concurrent filesystem actor; use a trusted private directory and stable local input.

## Explicit limitations

This is not a backup, production inventory, migration executor, emulator rehearsal, rules verifier, Auth verifier, or production-readiness proof. It does not synthesize generations, infer roles from names/content/array order, unwrap values into reports, or propose schema mutations. A clean result is still tentative and no-execution. The checked-in design remains the authority for any later emulator-only work.

## Integrity verification of an existing analysis-only plan

The `verify-plan` command checks that a previously produced plan is exactly the plan recomputed by this checked-out analyzer from the supplied snapshot. It is an offline integrity check only: it does **not** establish migration readiness, approval, provenance, authenticity, or authorization. Recomputation is not authentication. The verified plan must explicitly set `executable: false` and must contain exactly zero operations.

```sh
node tools/legacy-migration/legacy-migration.js verify-plan \
  --input "$(pwd)/tools/legacy-migration/fixtures/adversarial.json" \
  --plan "$HOME/legacy-migration-reports/plan.json" \
  --output "$HOME/legacy-migration-reports/verification.json"
```

The CLI is strict: the command must be one of `inventory`, `plan`, or `verify-plan`; options may not be duplicated or unknown; `inventory` and `plan` accept only `--input` and `--output`; `verify-plan` requires exactly `--input`, `--plan`, and `--output`. Snapshot and plan inputs are opened without following symlinks, checked for replacement after opening, and bounded (16 MiB for snapshots, 8 MiB for plans). Verification rejects malformed JSON/shape, oversized plans, symlinked or replaced inputs, executable plans, any operation, stale or changed snapshot digest, changed issue/inventory data, changed plan digest, and any other difference from exact recomputation.

On success, the output is a minimal mode `offline-integrity-only` report with `verified: true`, `integrityOnly: true`, `readinessEvaluated: false`, `approvalGranted: false`, the recomputed plan/source digests, an explicit limitation statement, and `execution: NO_EXECUTION`. Output-file protections remain unchanged: the destination must be new and inside a private directory, is created with mode `0600`, and is never overwritten. A failed verification does not create a report.
