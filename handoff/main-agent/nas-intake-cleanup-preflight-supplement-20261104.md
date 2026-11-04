# Union Preflight Supplement

Status: REVIEW_CANDIDATE_NOT_RELEASE_APPROVED / NOT_RELEASED. This supplements `nas-intake-cleanup-final-isolation-20261104.md`; it does not change the frozen backend, frontend source or dist.

## Explicit Frontend Typecheck

Current source checkpoint: `8be26c7347f304c75b3c1da6a28614a0443fcb4b`. The actual command `pnpm exec vue-tsc --noEmit -p tsconfig.app.json` exited2 with176 diagnostics. Current app-config SHA256 is `4011f7d31e243952e32abbf9aeb9a62a06daa556faffd85c38082cdd4824b694`. The default empty-root check remains insufficient.

Private evidence directory: `/Users/vc/.zhuoyu-delivery/acceptance/nas-intake-cleanup-union-20261104/61e1327/frontend-typecheck-20261104`. Machine-readable `receipt.json` SHA256: `99ce76bc9c8c32669c09a341d48aeecd32fbe6cf84a32e12c39d774309652087`.

- The existing project-file-manager focused configuration exited0.
- A separate explicit graph covers the new initialization APIs/components, all progress components/helpers, employee API, scan indicator/content-safety, AssetCatalog/ObjectStorageOverview and their imported dependencies, including tests with Node declarations. It exited0. No imported dependency was excluded. Its config SHA is `14dac4cbb3a2cd35a97630677fc951914db792058fba3f883117b4a35185c97e`; empty success-log SHA is `e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855`.
- Adding the two modified legacy parent components, AssetProjectDetailPage and AssetProjectFileBrowser, gives34 production diagnostics in those parents and resumableUpload. This graph excludes test entrypoints only, retains their actual production dependencies and the same strictness/ES2020 library. It is NOT green. Config SHA `e302c9456a2c1cb3870f01074f33250331e7255a4475fb0592067e1d1a341e9a`; failure-log SHA `d1e1383d8c7b171639cbef9827a6d3bb5c331427ba4e7dbf3139d3b3b7b10c8d`.
- All34 diagnostic source lines already exist in the pre-intake `5b7cac246420d8d27fd3f062be435bf6f7e623af` blobs. The receipt lists each path/line/code. This establishes source-line provenance, not a fresh typecheck of that old tree or proof that the surrounding old behavior is correct.
- Current full-app diagnostics match the old176-entry F3 log after removing location offsets and sorting only the WorkspaceCard tone literal-union members. Duplicate diagnostics are retained. The F3 handoff documents frontend `a088ca3c9eae5ecbef544fe92f6bdc6a59c3abff`; the old invocation itself did not embed a commit/config receipt. Other old logs' exact invocation source identities are unrecorded, so no identity is invented. Delta0 alone is not used to prove the new feature graph.

The initial external-config run could not locate `vite/client`; it was a harness location error, preserved separately. The successful explicit config loads the same installed Vite declaration file directly; it does not weaken strictness or silence a source diagnostic. A second diagnostic run with Node globals reached an unrelated browser timer type conflict; that overlay result is also preserved, not hidden. No thirty-file historical cleanup or BIM feature integration was attempted.

The34 parent/dependency diagnostics and176 whole-app diagnostics remain explicit release risks. The existing static packages stay review artifacts, not release-approved artifacts. No source fix, rebuild or deployment occurred during this classification.

## Minimal Remaining Runtime Proof

Root independently matched the frozen JAR's V110..V114 SQL bytes with the already accepted V109-to-V114 clone contract. The retained result at `/Users/vc/.zhuoyu-delivery/acceptance/project-file-manager-20261102/core-v114-clone-verification/root-upgrade-acceptance-20261103.json` reports194 original tables /75,748,705 original rows /106 original history rows preserved. It does not contain V115. The old full clone and retained F3 remain protected; no duplicate large clone or full-row scan was launched by main.

New tiny-window preparation is under `/Users/vc/.zhuoyu-delivery/acceptance/project-file-manager-20261102/union-intake-upgrade-20261104`. Root owns its fixtures/transport/lifecycle; main owns only `legacy-seed/` and did not connect to any database.

The offline legacy contract builds eleven representative V114 rows across eight tables: one project/mapping/file/source/object with NULL physical version, two current/historical object versions, two READY revisions and two bindings. Root supplies the new schema/UUID/user and actual local-source/object proof; no production IDs or credentials are borrowed. SQL text uses explicit UTF8 hex collation. The read-only comparer requires every old column unchanged, precise references/current pointer, old Flyway history unchanged, one successful V115 added and four empty new cleanup tables.

- `legacy-seed/contract.py` SHA256 `6d31912a0cb2d36488b871fe29f904b972612697ee3819a0b80b2a5a0bfc80bb`.
- Nine offline tests passed, including invalid identity/scope/content, SQL text encoding, changed old rows/history and nonempty cleanup negatives. Log SHA `f267272a3e910b5e64766efe419ab4d5df18ba3bb08148c2e290cd2a9fcadc89`.
- These are preparation tests only. Main has not seeded/migrated/started the tiny environment and does not claim its result.

Next the owner must actually verify tiny V114 data -> frozen V115, then use the same unified JAR to initialize a separate new project via real API, objectify six tiny files, and verify DataHub/Collab current plus fixed-version24 complete GETs and fail-closed cases. The earlier six cleanup cases alone do not establish this integration. A passing tiny upgrade will not be described as the75-million-row clone having migrated to V115.

Formal publication/migration, physical cleanup, historical-reference retirement and continuous all-type NAS synchronization remain outside this preparation. Formal bytes freed remain zero.

## Subsequent Actual Tiny Upgrade And Union Intake PASS

Root then executed the new owned window with the unchanged d16f JAR. U is `/Users/vc/.zhuoyu-delivery/acceptance/project-file-manager-20261102/union-intake-upgrade-20261104`. Main independently matched all ten files in `U/root-acceptance-manifest.json`, SHA256 `ff680caec072606e06c114595033a5b5f8b03b2ab5139cd8fc517274967e2840`.

| Actual receipt | SHA-256 |
| --- | --- |
| `acceptance-result.json` | `12dff6e89ab7c1faa11a55d132fe16862131b7662029ecd71fc94143878ad459` |
| `window-result.safe.json` | `64a3d68c4641cc87d4ab7d52c8cabbe17591adb113123ca7a3906b69869202a1` |
| `legacy-seed/generated-root-v1/comparison-receipt.private.json` | `4e79a4057fa64f5646a7076ec987e8b9028707ce7a0d505fd7ef91bf788f5951` |
| `target115/content-acceptance-result.json` | `9bbb2d6a9efd0f516980f93a19b8798285a52223cac6787a47a966dd1f639b6e` |
| `target115/file-object-closure.json` | `d541f19e435c1b13a039e078f51ac125b725543c4063db3b03c65c5616bec863` |

The tiny V114 -> V115 upgrade passed: all eleven full-column legacy rows and111 original Flyway rows unchanged; four new cleanup tables empty at the migration comparison boundary. The actual added V115 row is success1, script `V115__nas_copy_cleanup_exact_versions.sql`, checksum1216869740. Old-row canonical SHA256 is `895c2363820f7d48f2f21af7ce38abf9c27a88753c35de3dc958fe78f4b42bb1`. This supersedes the tiny-upgrade pending statement above, not the unexecuted full-clone V115 status.

On that same upgraded runtime, real initialization completed for owned project4: six files /9,341 bytes, objectified6/verified6/problem0, inventory complete, HTTP and database both COMPLETED/HEALTHY. Empty-directory persistence and the zero-byte file GET200/SHA256(empty) passed; Range for a zero-byte file was intentionally inapplicable. The24 complete GETs are exactly six MinIO physical-version reads, six authorized DataHub downloads, six Collab current reads and six Collab fixed-revision reads. This is18 platform downloads plus six object-store reads, not24 DataHub/Collab downloads or a new DataHub fixed-revision acceptance claim.

Main independently checked project/current binding and all file/object/version/revision/content-evidence size/checksum equality for the six rows. Their stored `object_version` fields remain NULL in all six new object rows. External exact-version test evidence does not mean the application persisted those physical-version identifiers. Main's extra named-version assumption failed and was corrected by inspecting the actual rows; no SQL or product guard was relaxed. Reads remain proven, but strict cleanup must retain these referenced/unpinned objects. SDK physical-version persistence/backfill is a separate unresolved capability, not a completed part of this intake.

Scan state is NOT_SCANNED with scannerQualified=false, consistent with the accepted gray-warning policy; this does not prove virus scanning. The synthetic OSGB fixture proves extension admission and opaque byte preservation only, not model parsing. This small run does not newly prove all roles, all projects, all formats or sustained NAS synchronization.

The full owned window took93.512 seconds; that number is not the SQL-only migration duration. Actual maintenance drain reached QUIESCENT/activeWork0, drainFailure/stopFailure/failure were null, and root stopped its application PID68669 plus both owned containers. Volumes and evidence remain retained. FormalResourcesTouched=false. Main rechecked formal listener39371/healthUP after this window. No formal SQL was added for this final document.

The two packaging-only static archives are retained under `/Users/vc/.zhuoyu-delivery/acceptance/project-file-manager-20261102/release-candidate-20261104/frontends/`, marked REVIEW_CANDIDATE_NOT_RELEASE_APPROVED. Main read back their archive hashes: DataHub `datahub/datahub-dist.tar.gz` SHA256 `fe95425d4ac0a863e61feb5e6531099c2fe04d0e96133443039720a9dd62d204`; Collab `collaboration/collaboration-dist.tar.gz` SHA256 `ba306f7f33d2f76469f50b4f858238d25d0464e02cc0e49595ab1467aaa05153`. No rebuild/deployment occurred.

Minimum remaining release gates are now: exact formal scope/approval and current-state safety window; matched database/JAR/config/static backup and executable rollback/old-JAR compatibility proof; explicit review or repair of the34 parent/176 full-app type diagnostics; per-project legacy/new-consumer ownership; and actual formal NAS/config/capacity acceptance. Historical-retention choice separately blocks retiring referenced copies, not this bounded initial-intake capability. Continuous synchronization remains unimplemented. Overall verdict stays NOT_RELEASED, not completion of the company's whole NAS-alignment goal.
