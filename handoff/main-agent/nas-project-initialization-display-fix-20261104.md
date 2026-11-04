# Project Initialization Display Fix

Status: REVIEW_CANDIDATE_NOT_RELEASE_APPROVED / NOT_RELEASED.

Product `2db8e8ffa61efd8ebbdd21fda7662cc6c0638025` changes only `AssetProjectDetailPage.vue` and the new `projectInitializationDisplay.test.ts`. It maps existing `InitializationStatus.standardStatus.hasSectionTree`, `hasNodeTypes` and `nodeTypesLocked` to shared page computed values. Header, steps, blockers and completion no longer read nonexistent `sectionStatus`/`nodeTypeStatus` fields. Node readiness requires both presence and lock. Existing readiness fallback, calculation weights and unrelated BIM/finance/browser behavior are unchanged.

The first regression executes actual Vue SFC computed declarations via the repository's existing AST/VM test pattern and a typed real DTO shape. Before the fix it failed `50 !== 100`. It now passes along with missing/unlocked-node and unavailable-response cases. DataHub configured full suite:252/252, failures/errors/skips0. Explicit new-feature/test graph typecheck passed. The full affected production graph fell34 ->20 diagnostics; the full app check is still red at166 (four new test imports lack Node declarations in that old app config, while the explicit Node test graph is green). No all-app typecheck PASS is claimed.

Production build passed. New private candidate directory: `/Users/vc/.zhuoyu-delivery/acceptance/nas-intake-cleanup-union-20261104/61e1327/datahub-project-display-2db8e8f`.

-124 regular files /12,974,398 bytes.
-`datahub-dist.tar.gz` SHA256 `dfc1fa51cd8faa9293c6ce588377827555b940b63122907e1d84c27d3d8a5248`.
-Locale-sorted compact `{path,sha256}` manifest SHA256 `760ca36d7990f285e1086fcaa77b07d88798340277b19d7ee5c0cd78fd03555d`.
-`receipt.json` SHA256 `3460cf691f31d1260967aba424fc9de8917755a1b3aa95d4bf52f43901311a41`.

The archive was extracted and its full file/path/size/hash set matched staged and original dist. The source dist was read again after packaging and remained unchanged. Red/green/full-test/typecheck/build logs are retained beside the new package. The old DataHub archive remains untouched; Collab and the backend JAR are unchanged. No public deployment or formal data mutation occurred.

Actual browser acceptance of this specific fix remains pending; three computed regressions are not represented as a real-page click-through. Remaining type debt/risk review is explicit. Consumer ownership and old-V109 rollback boundaries are documented separately in `nas-intake-legacy-consumer-ownership-audit-20261104.md`.
