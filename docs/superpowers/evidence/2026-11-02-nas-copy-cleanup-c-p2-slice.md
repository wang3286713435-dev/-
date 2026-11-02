# C Cleanup P2 Slice Evidence

Date: 2026-11-02. Baseline: `de375c6`. Status: implemented/tested slice, V115 UNFROZEN / NOT_RELEASED.

## Scope

Only the unapplied cleanup migration, its focused MySQL test and cleanup scope/evidence documents changed. No repository, API, cleanup SDK, historical V113-or-earlier SQL or other worktree was edited. No formal DB, NAS, MinIO or root sessions 64427/59475 were accessed. Deleted port 57690 was not reused.

V114 was renamed to V115 before behavior changes. C has no real large-file V114 and installs no fake placeholder or ignoreMissing rule. The migration test runs this isolated slice from 113 to 115 and verifies prior Flyway history/users are unchanged. This is not full fresh acceptance of the future V114+V115 chain.

## Red / Green

| Increment | Actual red | Subsequent green |
| --- | --- | --- |
| Swapped A/B reference order | Clean focused run: 12 cases, exactly one MySQL deadlock in two conversion-attempt INSERT connections | 12 cases, zero failures/errors/skips |
| Frozen physical-version reread | 14 cases, one failed assertion: a version changed while the reference waited on its key lock was accepted | 14 cases passed after including physical version in the frozen/current comparison |
| Raw file URI | 16 cases, one failed assertion: raw URI bypassed a committed fence | 16 cases passed |
| Raw writer catalog | 17 cases, one failed assertion: missing delivery/mobile/inventory writer guards | 17 cases passed |
| Raw post-retirement reference | 18 cases, one failed assertion: key reopened without live unretired-version evidence | 18 cases passed |
| Unknown/ambiguous URI encodings | 26 cases, one failed assertion: accent-insensitive scheme comparison accepted `mínio://` | 26 cases passed with binary scheme/provider comparisons |
| Unknown object provider | 31 cases, one failed assertion: unknown provider skipped the object guard | 31 cases passed with an explicit supported-provider boundary |

An initial test-lambda compile error was corrected; a first incremental test run also exposed the old V114 resource still in target/classes. Those are harness/setup failures, not behavioral red evidence. A focused `clean test` removed C's stale build output; the first table row above is the subsequent single-behavior red result.

## Final Focused Verification

Executed with a cleared inherited environment (`env -i`), only the disposable NAS_COPY_MYSQL_URL, and the existing local dependency cache:

```sh
./backend/mvnw -f backend/pom.xml -pl delivery-app -am \
  -Dtest=NasCopyCleanupMysqlIntegrationTest,NasCopyCleanupPolicyTest,JdbcNasCopyCleanupKeyRetirementTest \
  -Dsurefire.failIfNoSpecifiedTests=false test -q
```

- `NasCopyCleanupMysqlIntegrationTest`: 32 tests, failures=0, errors=0, skipped=0 (including the final oversized-raw-bucket regression, already rejected by the guard).
- `NasCopyCleanupPolicyTest`: 7 tests, failures=0, errors=0, skipped=0.
- `JdbcNasCopyCleanupKeyRetirementTest`: 2 tests, failures=0, errors=0, skipped=0.
- Final combined focused command completed successfully: 41 tests across these three classes; this is not a full backend regression.
- The actual MySQL tests cover both trigger events for all 22 current direct FKs, binary key aliases, unknown objects/providers, real two-connection A/B swaps, current-version drift and a fence committed while a publication waits. The controlled race uses a test-only pause trigger and observes actual `performance_schema.data_lock_waits`.
- Real INSERT/UPDATE statements cover file locators, mobile artifacts and inventory manifests. Delivery reference namespace validation is exercised through its SQL procedure plus both installed writer-trigger metadata checks, not a full COS workflow.
- Artifact-set wiring is checked against actual trigger metadata; the swapped-row publication race uses conversion attempts. No separate full BIM artifact-set publication scenario was run.
- No full backend package, real object-store deletion, HTTP acceptance or NAS regeneration acceptance was run. Flyway reports its existing MySQL 8.4 support warning; that warning is not suppressed or represented as an engine certification.

## Owned Resources

- Container: `nas-cleanup-c-p2-1a19c797047-05ef10af`.
- Container ID: `05ec1878b19b3a1e679a4cb618c455ac109c5593c4350b9ade0b8f7eea280e94`.
- Exact ownership label: `com.zhuoyu.codex.owner=nas-cleanup-c-p2-1a19c797047-05ef10af`.
- Image ID: `sha256:8dbcf531a03aade657e181b9cf2f1d1803ce621a1d55610cb44cb531ab7d7db6`; server reported MySQL `8.4.10`.
- Random loopback port: `62647`. Each run used a new `nas_cleanup_test_<UUID>` schema and its AfterAll dropped only that schema.
- Final owned-server schema check returned no `nas_cleanup_test_%` schemas. Container/anonymous-volume cleanup is recorded below after exact-owner verification.

Cleanup receipt: rechecked the full container ID and exact ownership label, then removed only that ID with `docker rm --force --volumes`. The exact ownership-label container query returned zero rows afterwards. Its anonymous volume `f88e7ff05d4c19d407bbcb980ff34545661f37ac120f73a835852d3797378c55` subsequently returned `no such volume`. No shared container/volume prune was used.

## Pending Integration Owners

| Pending boundary | Owner / required exit evidence |
| --- | --- |
| Real V114 `data_file_content_evidence.storage_object_id` FK | W3 owns the real table/migration. Main must install V115 INSERT/UPDATE protection, retain evidence references in its inspector and update the explicit catalog before fresh acceptance. It is not silently exempted by today's 22-FK test. |
| Complete migration chain | Main reruns fresh with the actual V114, then freezes V115 only after the new reference is protected. |
| Repository/API/SDK deletion and recovery | Main-owned subsequent slice. This commit neither implements nor claims it. |
| Arbitrary multi-row/ledger-rewrite lock cycles | The tested order is per guard invocation; whole-transaction union ordering/retry ownership is not proven by these two-row tests. Abort/unknown outcomes must remain fail-closed. |
