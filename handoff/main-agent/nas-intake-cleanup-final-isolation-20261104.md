# NAS Intake / Cleanup Final Isolated Acceptance

Status: ISOLATED_ACCEPTANCE_PASS / NOT_RELEASED / OVERALL_GOAL_NOT_COMPLETE.

## Frozen Source And Artifacts

Source/index owner remains main. Worktree: `/Users/vc/.codex/worktrees/nas-authoritative-v106-20261020/数字化交付平台`; branch `codex/nas-intake-cleanup-union-20261103`. The pre-closure HEAD is `3e4a541`; the backend product remains `61e132702bac41aa2dd7b319ba83953d06fbd8d0`. Later changes contain documentation and the separate three-file Collab null-compatibility patch, not different backend bytes.

Immutable JAR: `/Users/vc/.zhuoyu-delivery/acceptance/nas-intake-cleanup-union-20261104/61e1327/delivery-app-cleanup-61e1327.jar`.

| Artifact | SHA-256 |
| --- | --- |
| Unified JAR | `d16f1ecb4e972620e526a7d08d3ef31435a21c61ea7d0b54b420fb7030be85ec` |
| Actual owned runtime OpenAPI | `2938c506ee04a191a6fdfb5f63cc2375551b6daa2f1c792e0e506123912861ff` |
| Runtime cleanup contract receipt | `20ad8423753f524da5b432ab5414638c12d68f270ae0c1c010d286bcac884faf` |
| Main admission receipt | `1c1823e50054290a574834d89799a643c61f74bf18724225730611725c057d92` |
| Complete migration SHA-list | `764c777a69cb39436b5871409e03283fbd5ef72960c5b5c7d20bd5b60c6f222f` |
| Generated cleanup TypeScript | `69dfe060954b7b845569489a3135edd07ceb9859e679e0d6664d8646669cb95e` |
| DataHub dist manifest, 124 files | `42f2b7c1b904dcfcc2fe9f6e45278b56777a9a1c03a87a123b75dc248562ba5c` |
| Collab dist manifest, 12 files | `e4b458ec481fab171ad2598810a006adb9e88b02af3c67dfd3e8363c58f505ce` |

Dist hashes identify `{path,sha256}` entry arrays sorted with JavaScript `path.localeCompare`, serialized with `JSON.stringify` (compact, no trailing newline), not archive bytes. Main recomputed both values after the window closed. No static artifact was deployed.

## Main Runtime Gate

The root-owned window used the immutable JAR on an assigned loopback port, not retained F3 port 18184. Main did not own its seeds, maintenance state or lifecycle. Main's scripts and logs are under `F/main-runtime-v1`, where F is `/Users/vc/.zhuoyu-delivery/acceptance/project-file-manager-20261102/cleanup-http-e2e-20261104`.

The actual OpenAPI had all five cleanup operations and all twelve NAS initialization routes. Both `pnpm check:generated --nas-copy-cleanup-only` and `pnpm check:generated --nas-initialization-only` exited zero against that runtime. The full unfiltered generated check exited one because the deliberately disabled BIM Viewer operation was absent. Its failure log is retained; this is not a full global-contract PASS and no BIM flag was enabled to evade the isolation boundary.

Five actual HTTP admission negatives passed: unauthenticated 401, non-admin employee 403, invalid page limit 400, missing idempotency header 400, invalid preparation body 400. All responses retained `no-store, private`. Plan/item/command counts remained 0/0/0 before main returned the serial window to root. Main invoked no successful preparation, execute, pause or retry command.

## Root-Owned Real Storage Acceptance

Root's final manifest is `F/root-v1/final-acceptance-manifest.json`. Main independently recomputed and matched all seven referenced file hashes after the owner closed the window.

| Evidence | SHA-256 |
| --- | --- |
| `root-v1/six-case-result.private.json` | `c5bebc38749ebfdba3599a40996ac1e4361b4f3178750a7c40d999f5f360ebe7` |
| `root-v1/final-inventory.private.json` | `759b0c544ed471a6a17a98c95e0b0d9bb65b3b0541bf7a9328d2a79e6a5eccbb` |
| `root-v1/final-maintenance.private.json` | `cd9b6496370b651808e95e2530bc5f6228a3bd7b007e7c3bde1db86779dfc0e9` |
| `recovery-v1/window-result.safe.json` | `5fd8a61ac379807b047227ac1fe401d3aaefda7c0f04b57e8bf6fe7e0f2c64cf` |
| `live-v1/proxy-result.safe.json` | `9801a7fb6c58af9619c28867ed37bf6202a7b2fd22db3bd833f17104c0c806b4` |

All six cases passed: exact named-version deletion; pause/stale command/replay; real same-token permission revocation; lost delete reply recovery; missing named-version retention; historical-reference retention. These used eight tiny owned physical versions and six local synthetic NAS originals, not company NAS content.

- Exact deletion removed only its selected physical version. The companion version retained its complete content.
- Replaying the successful command did not add a command or delete again.
- Revoking the same fixture user's administrator role produced the exact 403 business denial, no delete intent and no object loss; the role was restored.
- The fault proxy forwarded one target DELETE, dropped one acknowledgement, then blocked confirmation. The product persisted OUTCOME_UNKNOWN. After the original 300-second lease expired naturally, retry used the original intent and confirmed absence without a second DELETE. No SQL time/state edits were used.
- Final ledger: 6 plans, 6 items, 4 commands; 2 ABSENT_CONFIRMED, 2 RETAINED, 2 READY. Six active files, six active source bindings and the one historical file-version row were preserved.
- Physical inventory: eight to six named versions; two owned test versions / 162 bytes removed. All six survivors passed complete GET/hash and per-key version-list verification; no unexpected version or delete marker. All six local source originals remained unchanged.
- Proxy receipt: 62 requests, target DELETE forwarded once, acknowledgement dropped once, unexpected requests zero.

Maintenance drained through the actual API to QUIESCENT / activeWork=0. Root then stopped its application PID29372, proxy PID29319 and exact owned MinIO/MySQL containers. The runner exited zero, cleanup errors were empty, and both test volumes/evidence were retained. No general Docker prune or unrelated service stop occurred.

## Build And Migration Scope

The frozen reactor completed all ten modules: 4,416 total cases, 4,083 executed passes, 333 conditional skips, zero failures/errors. Contracts 74/74; DataHub configured tests 249/249; Collab 566/566 with production typecheck/build. DataHub production build passed, but its default empty-root typecheck is not full-app proof; the explicit app-config diagnostic gate remains open as recorded in the F3 handoff.

The owned MySQL receipt records 112 successful versioned migrations through V115, failed=0, including each V109..V115. This is fresh isolated-schema evidence, not a new production-scale V109 data-clone upgrade/restore proof. Previously validated clone/core evidence is retained unchanged, not repeated or represented as testing the entire final combination.

## Formal Boundary And Remaining Work

After window closure, main rechecked the existing LaunchAgent and listener: both PID39371, actual V109 JAR path/hash unchanged, health UP. Formal Flyway109/failed0 and the reference classification are from this turn's earlier bounded read-only receipt; no second formal SQL session was opened for this document. Protected F3 PID433/18184 and gateway/CRL PID90855/90808 on 18443/18444 remained listening and untouched.

Formal writes by this batch: none. Formal bytes freed: zero. Current strict orphan-copy scope remains zero because all 98,807 classified active NAS-backed objects retain file-version references and lack a named storage version. Their logical byte total is not reclaimable physical space.

This closes the bounded isolated intake/cleanup integration checkpoint only. Formal migration/release, user acceptance, continuous all-type NAS change scheduling, moved/absent-file reconciliation, rebuild thresholds, historical-version retention policy and reference retirement remain separate work. First initialization is not continuous synchronization. No Worker, formal queue or NAS/MinIO source content was changed.
