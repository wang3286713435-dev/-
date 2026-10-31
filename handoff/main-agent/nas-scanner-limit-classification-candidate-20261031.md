# Scanner Capacity Classification Candidate

Status: ISOLATION_PASS / NOT_RELEASED.

Owned branch: `codex/nas-scanner-limit-classification-20261031`.
No shared dirty main edits, formal switch, schema change or size-cap increase.

## Exact Sequence

1. `16da2ce38ef461f304243c786f70ea515eb4fd65`: isolated scanner boundary
   experiment, protocol tests and retained failed-hypothesis evidence.
2. `dca8692e519cbf5000c9695fd5a9fe133dd400d2`: capacity classification,
   existing NAS coverage-code mapping, TDD and narrow design.
3. `08dfc7bf9c856763be1747b8e0edbcdab9787bbb`: real scanner file/transport
   limit scenarios added to the owned publication harness.

Only three production files changed: ClamAvFieldContentSafetyScanner,
FieldContentSafetyScanner and NasGenerationContentSafetyVerifier.
The queue policy itself is unchanged; its existing capacity disposition was
verified. No OpenAPI shape, generated DTO or consumer backport is required.

## Behaviour

Complete protocol replies `stream: Heuristics.Limits.Exceeded.* FOUND` and
`INSTREAM size limit exceeded. ERROR` now fail closed with UNAVAILABLE and
`FIELD_UPLOAD_SCAN_COVERAGE_EXCEEDED`, instead of falsely reporting malware
or silently losing the capacity reason. The public message contains neither
engine internals nor paths. Genuine malware remains REJECTED.

NAS generation verification maps this to the existing
`STORAGE_CONTENT_SCAN_COVERAGE_EXCEEDED`. Queue classification remains
SAFETY_LIMIT/GOVERNANCE_REQUIRED; blind automatic/manual queue retry is not
enabled. Source bytes, identities, prior successful versions and objects are
not modified by a rejected verification. Replay files are deleted on failure.
Unreceived or incomplete responses, timeouts and socket failures remain
generic scanner-unavailable, because their precise cause is not established.

## Build and Tests

Product commit `dca8692` built with `backend/./mvnw clean package`:
10 reactor modules SUCCESS; 3,557 tests, failures 0, errors 0, skipped 190.
The six focused scanner/verifier/queue/upload suites account for 48 tests,
all zero failures/errors. Three new behaviours were observed red then green:
engine limit falsely labelled malware; transport limit reason lost; NAS
capacity reason lost. The 6 Node protocol/Range assertion tests also passed.

Frozen candidate:
`/Users/vc/.zhuoyu-delivery/acceptance/nas-scanner-classification-20261031/delivery-app-dca8692.jar`
SHA-256:
`adab8e0883143989f650a22301216260c503fc7c2bfe26827d9085f1d4c422bf`.
Mode 0400. Clean-tree `-DskipTests package` at `08dfc7b` reproduced that exact
hash; the latter command is not a second full test run.
Build/repackage logs are retained in the same acceptance directory.

## Real Isolated Publication Tests

Each run preflight-checked the same candidate content SHA-256 and used
`--maintenance`, fresh MySQL 8.4, owned MinIO, real owned ClamAV and candidate
HTTP 18184. The first file-limit run launched the checked JAR from
`backend/delivery-app/target/delivery-app-1.0.0-SNAPSHOT.jar`; the remaining
three launched the 0400 frozen artifact path above. This is identical
preflight-checked content, not four launches from one immutable path.
Each fresh database
asserted Flyway `109:0:106` (maximum/failed/history rows). No new migration.

|Scenario|Run directory under acceptance|PASS groups|
|---|---|---|
|Scanner file limit|nas-publication-1793409794373-0bb53d|3|
|Scanner transport limit|nas-publication-1793409850929-a71fb2|3|
|Normal publication/current/fixed reads|nas-publication-1793409921053-120f55|8|
|Malware rejection|nas-publication-1793409977925-975ca4|3|

The two capacity runs deliberately set one owned scanner limit to **32
bytes**, not 32 MiB. Their tiny 67-byte synthetic PDF fixtures exercised the
real production Java scanner/NAS/queue path without expensive source reads.
Both emitted the coverage code and GOVERNANCE_REQUIRED, retained one old
revision and one physical object, preserved historical migration rows,
returned exact old bytes and Range slice, and left no scan replay behind.
The malware run still emitted STORAGE_CONTENT_SAFETY_REJECTED.

The positive run proved one new immutable revision under ten concurrent
ticks, repeat idempotency, separate current and two fixed-version complete
reads, actual bytes 17--32/Content-Range, cross-project/revoked-ticket refusal,
and authenticated maintenance cold start/drain/resume.
Synthetic PDFs are byte-level fixtures, not real engineering-preview proof.
The employee fixture is PROJECT_ADMIN, not a minimum-role acceptance claim.
This is not an in-flight business-stream drain or whole-NAS test.

All 17 assertion groups passed. Four runtime OpenAPI documents (parsed and
JSON-serialized snapshots, not raw HTTP transport) had SHA-256
`e6017d8453c55edac333adcab0b71ece2b3dc5cd7e659ae11468802f4d671e5d`.
All four generated-contract drift checks passed. Harness SHA-256:
`2d0b430252bef8c304210b2bf004ff67b20973b5d4f802a4c1474ec90a8b6224`.

Aggregate evidence:
`/Users/vc/.zhuoyu-delivery/acceptance/nas-scanner-classification-20261031/isolation-summary.json`
SHA-256:
`da47b51fb82111a81a1e46a5177d6d42061c7fb50b9275c8c08db9d9fe673003`.
It binds all retained result/cleanup/body/log/script member hashes. Run
evidence, artifact and logs are frozen 0400. All four process exits were 0
as observed by the execution tool; no separate outer-exit receipt is claimed.

## Formal and Remaining Gates

All four before/after formal fingerprints retained PID 72572, health UP,
command SHA-256
`783638c9c7e0af386ecb7699e858f1f75738a4742fab8c39d3a79697a9357341`.
All owned containers/private fixtures were removed; 18184 is released.
No formal SCAN/INSTREAM, business-table write, NAS/MinIO/COS body operation,
Worker activation or model action was performed. Background formal activity
was not globally frozen and is not claimed globally unchanged.

The sealed G artifact `2bc93a32...` remains unchanged. Do not replace its
manifest/JAR authorization with this newer `adab8e08...` artifact.
First legacy I/L bridge remains unimplemented/unvalidated and this candidate
is not a formal GO. No formal capacity settings or old governance rows have
been repaired by these local changes.

Still separate work: all-format discovery, zero-byte semantics, full large
file/embedded/archive coverage, a validated capacity profile, ordinary mirror
path scan unification, and the real-content repair/acceptance batches.
The observed 101 MiB custom tail-canary evidence must not be described as
complete arbitrary-format or multi-gigabyte malware coverage.

## Independent Static Review

The fixed `dca8692` static review was read in full and its SHA verified:
`/Users/vc/.zhuoyu-delivery/acceptance/content-stability-20261030/isolation/scanner-limit-classification-dca8692-independent-review-20261031.md`
SHA-256:
`391a39081ff46d856cd11ab262e0a089f96228f541762a27b9917c699673181e`.
Verdict: PASS_STATIC_SCOPED_CHANGE, no new confirmed P0/P1. That review did
not execute tests or accept the final JAR/four-chain runtime evidence; the
latter independent review is separate, as recorded below.

Inherited transport limits remain explicit: Java sends the body before
reading the reply. Early limit/RST can therefore become generic unavailable,
which retains the existing finite AUTO_RETRY policy. Read SO_TIMEOUT does
not establish a write deadline. Existing fake-server tests reply only after
the terminator, so they do not cover early RST. No claim that every limit is
precisely classified or that writes are bounded follows from this candidate.

## Independent Saved-Artifact Review

The final artifact/evidence report was read in full and its SHA verified:
`/Users/vc/.zhuoyu-delivery/acceptance/content-stability-20261030/isolation/scanner-classification-final-artifact-independent-review-20261031.md`
SHA-256:
`386fe10e59acf8927d948f9aed03b02d36610c432769fe15059fbb89780decd8`.
Verdict: PASS_SAVED_SCANNER_CLASSIFICATION_EVIDENCE_WITH_LIMITS, no newly
confirmed P0/P1. The reviewer independently hashed the 91,832,300-byte new
JAR once, checked 70 evidence members/3,161,775 bytes, and compared all six
full and six Range actual/expected pairs (414 client response body bytes).
The 48 related tests are included in, not additional to, the 3,557 total.

This is saved-artifact verification, not another test run or formal GO.
It retains the first mutable-target prehash/spawn gap, absence of a separate
outer-exit receipt and daemon-configuration dump for these four runs,
PROJECT_ADMIN fixture scope, post-work drain scope and inherited transport
limitations. No evidence requires repeating the completed chains merely to
erase these qualified limits. NOT_RELEASED, legacy I/L NO_FORMAL_GO and
whole-project NOT_ACCEPTED remain unchanged.
