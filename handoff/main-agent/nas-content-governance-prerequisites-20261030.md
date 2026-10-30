# NAS content availability prerequisites

## Goal and ownership

The final goal is that every objectified DataHub file is readable and stable,
and that DataHub follows the authoritative NAS through additions, content
changes, moves and removals without duplicate assets or damaged history.
The original 16 projects are the initial verified inventory, not proof that
every currently displayed project has already passed acceptance.

The subsequently verified root scope is 35 real project directories: the
original 16 mapped projects plus 19 not yet mapped. The deleted project 99
mapping overlaps project 505 and is not an additional active project. Root
business formats, including images and OSGB, must not be permanently excluded
by the existing 18-extension filter. Root-external sources are not part of
this expansion; legitimate independent platform uploads remain protected.

Main owns product implementation, isolated validation and release decisions.
The content-governance session owns real-content reconciliation and acceptance.
Neither a passing build nor an offline manifest is a content-repair receipt.

## Protected baseline

- Source baseline: `2b0f2bd308a8a38e291b2927dc2ff77fc884b506`.
- Branch: `codex/nas-content-governance-prerequisites-20261030`.
- Checkout: `/Users/vc/.codex/worktrees/existing-project-usability-20261029/数字化交付平台`.
- Formal Viewer CORS JAR SHA-256:
  `edd347746f65773fd5c4710b1c4c528b80fddd7100b0ffc9955b776a13245c71`.
- Last independently observed formal PID: 2228; Flyway V109, 106 successful,
  zero failed. These runtime observations must be refreshed before release.
- Shared main and unrelated reports are not a build or editing location.
- Preserve Viewer CORS repair; do not restore the preceding V109 application.
- This candidate must not require a migration, physical NAS/object deletion,
  Worker activation, strategy activation or additional project registration.

## Priority and delivery boundaries

### A: same-content current read binding repair

First deliver preview, exact execution, idempotency, audit and CAS-protected
application rollback. Start with one explicit file, then the other nine only
after real read acceptance. Preserve asset/file/revision identity, revision
number, checksum, size and current revision. Keep the retired binding and all
old object/version rows. Never retarget an already issued fixed ticket.

Exact project/file/revision/old-object-version/new-object-version mapping:

|Project|File|Revision|Old OV|New OV|
|---|---|---|---|---|
|505|13198|17|85|84759|
|505|13199|20|88|84760|
|506|18656|13|81|84751|
|506|18657|14|82|84752|
|506|18658|18|86|84753|
|506|18659|21|89|84754|
|512|33477|15|83|84758|
|512|33478|16|84|84757|
|512|33479|19|87|84756|
|512|33480|22|90|84755|

Old snapshot versions and full-byte proofs are inputs, not permission to skip
fresh source/object/identity checks. Do not assert the old objects are missing:
the audit did not access their out-of-scope buckets.

### B: exact reversible missing-source retirement

Start with project 504/file 125256 only. Keep the other 223 ambiguous records
on HOLD. Reuse high-confidence source retirement and its specific restore;
do not repurpose the weaker legacy reconciliation retirement path.
Preview must prove online mount identity, qualified repeated scans, current
absence, no ambiguous replacement identity, no history and no protected
reference. UNKNOWN is a refusal, not zero. Execution must be exact, audited,
transactional and idempotent, and rollback must reject intervening mutations.

Fresh evidence at 23:16-23:18 supersedes the earlier provisional eligibility:
strict project 504 traversal found one same-name/different-size candidate in
another directory (old 174,297,508 B, current 179,243,993 B). It has not been
proved to be either a moved-and-modified asset or an unrelated copy. Therefore
file 125256 is also HOLD for actual retirement; do not describe its candidate
count as universally zero. Exact-path and same-size exclusions remain true,
but they do not resolve this new identity question. A is not blocked by B.
The changed-size candidate already has an independent frozen identity,
file 125257/source binding 117680/revision 100453. That is not evidence for
merging it into file 125256. Project 504 receipt SHA is
`a2703bdcb1009b6add21482ba81667c1921c67d426313ad072449601f6f81a24`;
manifest SHA is `bca3d680fe903173004c15b1e9951cf2344496eea6dbdcb3c535f85b08c35c7f`.

### C/D: large-file processing remains separately gated

- C: project 512/files 103588, 103589, 103590 need new immutable revisions;
  never overwrite their old fixed checksum or size to hide source changes.
- D: project 506/file 138617 is a 661 MB ZIP. Current stream scanning coverage
  is insufficient. It is not CLEAN and cannot bypass archive/AV coverage.
- No broad project retry, raised production limits or Worker start is an
  acceptable substitute for exact safe processing and object compensation.

## Implementation direction

Reuse existing file-operation idempotency and core audit stores where their
schema supports the semantics. Do not create a shadow file ledger or write
rollback snapshots into user-visible revision notes. Heavy full-byte checks
run outside the short write transaction; execution re-locks and compares the
entire planned identity before changing the binding. A rollback restores the
recorded mapping only if post-execution guards still match; restoring an old
mapping does not establish that the old physical object is readable.

## Verification and current progress

- [x] Preserve the released Viewer CORS baseline in an independent branch.
- [x] Read the main repair request and mutation safety audit.
- [x] Record final objective and A-before-B priority without expanding scope.
- [x] A backend candidate: real-byte proof, durable plan/CAS, audit, restore.
- [x] A SUPER_ADMIN normal-UI entry, separately approved on 2026-10-30.
- [ ] B: exact preview/execute wrapper plus existing restore closure.
- [x] Isolated MySQL/MinIO/HTTP negative, concurrency and rollback tests.
- [ ] Inspect periodic scan/discovery/objectification/read-validation chain.
- [ ] Report precise defects versus current operational/configuration gates.
- [ ] Complete release preflight; no formal content changes in this candidate.

The existing 245-row offline repair manifest is not an executable batch.
Current status: implementation in progress, NOT_RELEASED, no formal content
repairs performed by this workstream.

### A backend checkpoint, 23:44 CST

Candidate endpoints (not deployed):

- `POST /api/data-steward/projects/{projectId}/file-read-repairs:preview`
- `POST /api/data-steward/projects/{projectId}/file-read-repairs:execute`
- `POST /api/data-steward/projects/{projectId}/file-read-repairs:rollback`

The default-off entry requires a live company SUPER_ADMIN. A project-admin
browser session is not a maintenance credential. Plans expire after five
minutes; rollback is bounded to 24 hours and requires an unchanged post-state.
The existing command unique key anchors strictly serialized, locator-redacted
snapshots in the existing audit store. No migration or shadow content table.

42 focused Java tests passed with zero skips; the pinned-source helper's three
directory/inode replacement tests passed. The final backend clean package
completed 3,501 tests, zero failures/errors and 187 existing conditional skips.
Shared contracts passed 67/67 and typecheck. These are candidate results, not
formal content acceptance. The first full clean build failed one unchanged BIM test
on a short process timeout; that exact test passed unchanged in isolation.
The failure is retained in `a-backend-clean-package.log`, and full clean
regression then passed in `a-final-backend-clean-package.log`. Earlier
investigation-only skipped-test builds were not used as release acceptance.

Final backend JAR SHA-256:
`ac066f15db0ad5e612f37d6333d53a379525e5468620b83854ed153ec163e5bf`.
Class-level comparison against the released Viewer CORS package found no
changed or removed existing class: only 20 added maintenance classes. All
106 migration resources remain unchanged, with maximum version V109.

Real MySQL 8.4/isolated MinIO/isolated ClamAV/18184 result: 14 groups PASS,
zero failures, evidence directory
`/Users/vc/.zhuoyu-delivery/acceptance/read-repair-1793374809372-6d76d3/evidence`.
It covers full-byte proof with a Chinese object key; ten concurrent identical
executions and ten rollbacks; ordinary employee fixed-revision full download
and Range 206; injected execute and rollback interruptions; complete file,
revision, binding, both ticket types, audit and command receipt fingerprints;
later file/source mutations; live role revocation; expired preview; real AV
virus rejection and unavailable scanner; physical object inventory stability;
runtime generated-contract consistency. No failure evidence is erased.
The isolated app, containers, credentials and fixtures were removed; 18184 was
released. Formal PID 2228 and its command fingerprint remained identical and
health remained UP. Formal content repair count remains zero.

`sourceObservedAt` is an explicit full-byte observation watermark. It is not
an atomic snapshot of arbitrary future SMB writes, and repair does not mark
source content IN_SYNC or rewrite any immutable revision. After object GET,
the source is hashed again, including inside the short commit preflight.
Same-inode/same-size replacement with restored mtime is covered by a controlled
test. Java SecureDirectoryStream is unavailable on this Mac; content reads now
use a hash-pinned, read-only POSIX helper opening every directory relative to
a pinned descriptor with O_NOFOLLOW. No request-selected command is executed.
The helper and Python executable require explicit immutable paths and hashes;
production NAS also requires an exact configured filesystem identity digest.

The later operator UI and logical-quarantine guard supersede the above JAR
fingerprint. Final product is `57073f5fdbe6ee1f46d80ef3de6d0459c87387df`,
after design `ddb18cc` and backend `04b7295`. Final JAR SHA-256 is
`b350cc3422a399f6fdee8c51c0d933165dc9e77838517a1dee379669aa873b70`.
The repeated final clean package remains 3,501/0 failures/0 errors/187 existing
conditional skips; 42 focused Java tests and three helper tests pass.

Final combination evidence is
`/Users/vc/.zhuoyu-delivery/acceptance/read-repair-1793377057876-2c61d0/evidence`:
16 parent groups PASS/0 FAIL (15 API/runtime groups plus one browser aggregate),
and 10 browser groups PASS with zero page runtime exceptions. Logical
quarantine is refused even when a legacy process status still says PROCESSED.
DataHub tests 147/147, typecheck and production build pass. Normal administrator
login, real commit followed by a deliberately dropped response, same-command
retry, target locking, different-receipt recovery, stale recovery result
removal, matching-current receipt recovery, reload recovery, ordinary-account
denial, desktop and 390px no-overflow/unobstructed action checks all passed.
The injected transport failure is expected test evidence, not a claim of zero
network failures throughout fault injection.

Runtime OpenAPI SHA-256:
`64d029fdbc7b681532355f481063041829b09eead047da8c5e8783a9635bfa2c`.
DataHub dist tree SHA-256 (sorted relative path + TAB + file SHA-256 + LF):
`3ab90ad5b48a8bd8fff272401287a4b525eedca500947560673a466c03f7dffa`.
The final package still changes/removes zero released classes, adds only 20
maintenance classes, and keeps all 106 SQL resources byte-identical.
All isolated containers, credentials, fixtures and ports 18184/15175 were
cleaned. Formal PID 2228/command hash/health stayed unchanged; the released
Viewer Origin preflight was independently rechecked as HTTP 200.

The same secure helper also performed a read-only real-SMB check of file
13198: 1,183,617 B, SHA-256
`8ecd0c159fa8489cfdfdb3eb85959507f03a47b1df1b2f2073dbe518b0f3d3a3`,
equal to the frozen full-byte proof. This is not a maintenance preview or an
execution receipt. It must not replace fresh execution-time checks.

Still pending: controlled formal release preparation/authorization and actual
single-item governance acceptance. The UI is not deployed. B is HOLD; C/D
remain independently gated. See the exact release preparation document
`handoff/main-agent/nas-read-repair-a-release-preparation-20261031.md`.

### Continuous sync defects and expansion queue

- Preserve historical FAILED migration audit, but stop obsolete snapshots
  from permanently excluding later stable NAS content. Files 103588/103589/
  103590 have 4/3/2 old FAILED rows followed by successful processing; current
  Autopilot still excludes them through a whole-history aggregate. Do not
  bypass this with one-time manual objectification.
- Prove complete-scan mount identity, stable directory boundaries and restart
  recovery; do not infer a permanent scan stall from one stale observation.
- Cover same-size/same-mtime content changes and changed quick fingerprints.
- Add safe business-format coverage and explicit temporary/system exclusions.
- Only after A/B and sync-root fixes, prepare reversible exact mappings and
  enrollment for the 19 root directories. Do not infer identities by names.
- Prefixes 118, 95 and 99 repeat among those directories. A prefix is not a
  project identity or a safe merge/deduplication key. Preserve exact path and
  project ownership, including subcontract/reference folders awaiting review.
- ZIP 138617 metadata suggests 853.407 MiB expanded content, exceeding current
  aggregate scan coverage. Metadata inspection is not an archive safety pass.

Incremental authoritative evidence lives under
`/Users/vc/.zhuoyu-delivery/acceptance/content-stability-20261030/`:
`isolation/sync-chain-audit.md`, `isolation/full-platform-scope.md`,
`isolation/acceptance-matrix.md`, `public/objective-and-progress.md`, and
`public/archive-coverage-planning.json`.

### Read-only entry/Viewer follow-up

At 22:50-22:51, formal local health remained UP, exact Viewer-Origin OPTIONS
returned 200, and public Viewer HTML returned HTTPS 200 with no-store headers.
DataHub and Collab root probes subsequently returned HTTPS 200. This does not
erase the reported transient TLS close or establish browser reload stability.
Collab's real model interaction pass is retained; blank iframe reload remains
PARTIAL and should be diagnosed with the failing frame's actual resource and
bootstrap evidence, not by assuming a cache cause or changing CORS again.
No backend, gateway, certificate or static configuration was changed for this
read-only follow-up.

Additional queued preview observations are separate from A: files 103181,
103424 and 109810 download successfully but their detail MIME/preview
availability differs from revision/object metadata. Do not fix inline safety
types from filename extensions. These remain unverified preview issues.

## Evidence inputs

- `/Users/vc/.zhuoyu-delivery/acceptance/nas-authority-reconcile-20261030-2122/public/main-repair-handoff.md`
- `/Users/vc/.zhuoyu-delivery/acceptance/nas-authority-reconcile-20261030-2122/public/repair-manifest.json`
- `/Users/vc/.zhuoyu-delivery/acceptance/nas-authority-reconcile-20261030-2122/public/reconciliation-report.md`
- `/Users/vc/.zhuoyu-delivery/acceptance/nas-authority-reconcile-20261030-2122/public/project-reconciliation.json`
- `/Users/vc/.zhuoyu-delivery/acceptance/nas-authority-reconcile-20261030-2122/isolation/application-entry-audit.md`
- `/Users/vc/.zhuoyu-delivery/acceptance/nas-authority-reconcile-20261030-2122/isolation/mutation-safety-review.md`
- `/Users/vc/.zhuoyu-delivery/acceptance/content-stability-20261030/public/runtime-before.json`
