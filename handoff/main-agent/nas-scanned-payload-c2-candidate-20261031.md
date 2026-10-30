# C2: bind recovered uploads to the scanned payload

Status: **C2_SELF_ACCEPTANCE_PASS / INDEPENDENT_FINAL_PENDING / NOT_RELEASED**.
This is a new candidate, not a retrospective approval of C1.

## Frozen source and artifacts

- Owned branch: `codex/nas-scanned-payload-binding-fix-20261031`.
- Base: C1 `5a85b0c50b52ba60da6f85d5bd506bb7fb205270`.
- Product: `d358ba01efdebd68cb30b69413c9bf762ce5584d`.
- Acceptance script: `d688c0b4df17b651f0f09859a13ad63319da6d83`.
- Final script SHA-256: `a04c78d92fa3810e4fc790c93fd2768a911c49bed93c9b5c48d444065b5f9e0d`.
- JAR SHA-256: `68f3e8227492385e38981587b43d50136c2d766c8fde67208597b8f4b98c7913`.
- Immutable C2 artifact directory:
  `/Users/vc/.zhuoyu-delivery/acceptance/nas-generation-recovery-20261031/artifacts/c2-scanned-payload-68f3e822`.
- No new migration, API/DTO/generated contract, frontend, Worker, BIM policy,
  or formal configuration change. Maximum migration remains V109.

## C1 rejection and evidence preservation

The independent C1 report remains unchanged:
`/Users/vc/.zhuoyu-delivery/acceptance/content-stability-20261030/isolation/c-generation-recovery-final-review-20261031.md`,
SHA `d9fc44b36515c184c88daaac8f0e2ab998a747ce73553692163a7c0cad5afadb`.
Its decision is **NO_GO_FOR_FORMAL_RELEASE / P1_OPEN / NOT_RELEASED**.

Main reproduced that precise interleaving against C1 JAR c778:
`/Users/vc/.zhuoyu-delivery/acceptance/nas-publication-1793386921078-334976/evidence/`.
The scanner-approved A was replaced after scanning with B of identical
size/mtime but a different inode. Physical object count became2 while the
current revision, revision count and storage-object ledger stayed at their
original values. The test failed at `2 != 1`; cleanup completed and formal
PID/command stayed unchanged. This is an isolated reproduction, not a
production occurrence or a current-version read bypass.

The old result serialized `expectedCode`, not a separate observed-code
receipt. The harness waited for that code before reaching the failing
object-count assertion, but this must not be represented as an independent
saved ledger observation. The old container was removed and was not rerun
to manufacture missing evidence.

C1 JAR, old pre-injection script, handoff and independent report are retained
0400 under `artifacts/c1-no-go-c7785d0b`; its manifest SHA is
`794a630c6f88aa430b96f3fa99e7058984391e58e96466fb799a344845722c01`.
The separate `artifacts/c1-p1-reproduction-reconstruction` directory holds
the injection-script reconstruction from the recorded patch sequence,
SHA `8cbcdfdde6792ed0abad40ad02f07bda76dae163c4715944bcc8e985515b8501`.
It is explicitly **not a pre-execution captured hash**. A post-execution
copy of the first four C2 runs' script, SHA
`ae2fe460f4876a272c92f05b06efde61e3f6b7198fd9ef04dbe8e7977c17a4ec`,
is likewise labeled rather than substituted for the final self-captured
script below. No original report/result was rewritten.

## Narrow implementation

Only the FAILED-history recovery path changes:

1. `NasGenerationContentSafetyVerifier.prepare` retains the fully scanned
   replay through a read-only FileChannel, validates its full SHA and
   unlinks its pathname. A replacement NAS pathname cannot change those
   upload bytes. The verified-content scope owns and closes the descriptor.
2. Before any mirror PUT, the target project/file/binding ID/row version/
   size/mtime must match the proof. The original source file identity and
   full SHA are revalidated using the pinned reader and trusted mount.
   Same-metadata in-place changes are covered by the full hash, not just
   the inode check.
3. Upload consumes only the retained scanned descriptor, never a reopened
   NAS pathname. Existing source checks, full object verification, final
   proof comparison and transactional publication CAS remain in place.
4. Verified/reused objects take the read-only reuse path. A known existing
   but unverified target is rejected without overwrite or deletion.
5. The descriptor closes before the publication transaction; scanner/audit/
   mirror failures also close it. The ordinary path without FAILED history
   retains its previous behavior.

This fixes the specified **unscanned B upload**. It is not a claim that
every object-store race or ambiguous network commit is solved. Existing
stable-key HEAD/PUT and by-key cleanup lack a general conditional PUT or
reference-ownership protocol. The single-thread queue worker, per-job lease
CAS, Autopilot scheduler lease/active-job guard and publication CAS provide
narrow queue protection, not proof of global serialization across all
manual writers. A PUT that commits then reports a network error can still
leave a **scanned** unreferenced object. Do not delete shared/history objects
or expand formal concurrency experiments under this candidate.

## Acceptance

Full backend `clean package`: **3519 tests, 0 failures, 0 errors, 190
conditional skips**, ten modules SUCCESS. Log:
`/Users/vc/.zhuoyu-delivery/acceptance/nas-generation-recovery-20261031/evidence/c2-backend-clean-package.log`.
Contracts **67/67**, typecheck PASS. Runtime generated-contract drift checks
passed in every primary run. Existing-object protection had its own red
`putObject` invocation before the guard and passed in the final full build.
The same-metadata in-place mutation unit test also checks the retained
stream still contains A and rejects repeated stream acquisition.

All primary HTTP runs below use the same JAR and the same **self-captured**
final script SHA a04c. Each creates MySQL8.4 fresh through V109, independent
fixture NAS/MinIO and ClamAV using the existing signature volume read-only.
They do not use production object credentials or source contents.

| Scenario | Evidence directory under `/Users/vc/.zhuoyu-delivery/acceptance/` | Group results |
|---|---|---|
| Scan A, then atomic same-size/mtime replacement B | `nas-publication-1793387721702-e49d74/evidence` | 2 PASS |
| Normal scan/update/publication/V1+V2 reads/concurrency/authorization | `nas-publication-1793388037727-32ffcb/evidence` | 5 PASS |
| Malware signature rejection | `nas-publication-1793388088089-c0f0f0/evidence` | 2 PASS |
| Real isolated ClamAV stop | `nas-publication-1793388139033-ee1602/evidence` | 2 PASS |

These are **four scenarios / eleven group results**, with repeated scan
preconditions, not eleven independent scenarios. Combined full employee
fixture downloads and Range payloads total291 bytes; this excludes scanner,
NAS, SDK verification and other internal I/O. The reader fixture has
PROJECT_ADMIN, not a minimum-role employee matrix. EICAR is rejected by the
existing signature layer before downstream ClamAV; the interruption test
does exercise the real stopped isolated ClamAV service.

The P1 run saves `executed-harness.mjs`, `harness-identity.json`,
`source-replacement.json` and `rejection-state.json`:

- Scan proof observed at `2026-10-30T19:15:56.578531Z`.
- Named-lock barrier observed at `19:15:57.488Z`, one waiting session,
  with zero committed verified-audit rows before release.
- Replacement observation and pre-release-call marker at `19:15:57.560Z`;
  this is not a separately recorded lock-release completion timestamp.
- Failure observed at `19:15:57.726Z` with actual
  `failureCode=STORAGE_CONTENT_SOURCE_CHANGED`, item FAILED and
  `retryDisposition=WAIT_SOURCE_STABILITY`.
- Committed verification audit contains the A checksum, not B.
- Physical objects1/current revision800001/revisions1/storage objects1;
  old fixed V1 full hash and Range206/status+8-byte length still pass,
  replay directory empty. Range bytes were not independently compared.

The audit's SQL created_at uses statement-start time, not evidence of commit
before the lock release. The barrier, code location and separate timestamps
establish the intended interleaving without that mistaken inference.

Representative runtime raw OpenAPI SHA from the P1/positive/interruption
runs is `ba674b0fa94f9bc36747962f4b7c28023755a8c6fd6f0c2d2e8ca81fb8d8f0a0`;
the malware run records
`64d029fdbc7b681532355f481063041829b09eead047da8c5e8783a9635bfa2c`.
These are raw JSON.stringify hashes; the full documents were not archived,
so byte equality or ordering-only attribution is not claimed. All shared
generated-contract checks pass, and this product changes no controller,
DTO or contract source. Preserve the per-run fingerprints rather than
silently replacing them with one value.

The C1 MySQL8.4/8.0.39 selection matrix31 cases each remains inherited
evidence for the unchanged SQL helper/query behavior; it was not newly
executed as a C2 dual-version matrix. C2's new real HTTP runs independently
exercise fresh MySQL8.4. No migration was added or changed.

## Cleanup and formal boundary

Every primary run's cleanup records owned JVM/container/volume removal,
private fixture/credential deletion and released18184. Formal PID72572,
command SHA `783638c9c7e0af386ecb7699e858f1f75738a4742fab8c39d3a79697a9357341`
and health UP are unchanged before/after those runs. No formal C source
bytes, database writes, config edits, MinIO/COS writes, queue edits, Worker
changes or deployment were performed. The prior formal V109/BIM count
snapshot remains dated evidence, not a new full production audit.

Governance independently observed scan9625 SUCCEEDED at03:12:11 China time
and A10 bindings unchanged at03:17; those are its dated observations, not a
new main NAS scan or a C-file byte acceptance.

Formal release still requires the human approval, independent final review,
fresh impact/CAS/inflight inventory, trusted mount/helper/Python/scanner
configuration, backup and application rollback. Formal scanner replay
directory must be protected0700; local-test filesystem must be false. The
100MiB C limit and unchanged10MiB A limit remain. Only the exact approved
C cohort may be processed by a controlled single writer; do not infer a
permanent three-file restriction from the generic shared predicate.

Do not use C1's old GO text or a generic approval to ship its known-bad JAR.
Keep A10 repairs, all historical versions and all NAS/MinIO files. B224,
D large archives, least-privilege/preview/stability coverage and nineteen
unmapped roots remain independent work. C2 is not all-file acceptance.
