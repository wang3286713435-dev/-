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
