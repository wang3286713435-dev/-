# NAS Intake / Exact Copy Cleanup Union Build Checkpoint

NOT_RELEASED. Runtime HTTP/MySQL/versioned-SDK acceptance is not claimed by this build report.

## Source

Exclusive source/index owner: main. Worktree: `/Users/vc/.codex/worktrees/nas-authoritative-v106-20261020/数字化交付平台`, branch `codex/nas-intake-cleanup-union-20261103`.

New sequence after e2daea0b: edf0f6750c32672b1e5c864bbab26335e9cf22f3 (conditional HTTP/OpenAPI/TS contract) -> d2d77ec (no-intent retained re-evaluation) -> 61e132702bac41aa2dd7b319ba83953d06fbd8d0 (NAS proof/antivirus regression) -> 58f42a7f97cb4f3d05d5eabdc4d32473a1efec28 (runtime configuration documentation only).

The exact 11 paths from d3ecc2a00e4e5c3d4b29ba9461c3ae420e403ed8 were compared with the union using `git diff --exit-code`; no difference. No old V111 SQL change, no fake migration, no rebuild of the previously validated full database clone. The JAR build source is 61e1327; subsequent source differences were documentation only at this checkpoint.

## Frozen Artifacts

JAR: `/Users/vc/.zhuoyu-delivery/acceptance/nas-intake-cleanup-union-20261104/61e1327/delivery-app-cleanup-61e1327.jar` (0600)

- JAR SHA-256: d16f1ecb4e972620e526a7d08d3ef31435a21c61ea7d0b54b420fb7030be85ec
- V111 SQL: 218e19d56b609d6938e24a86f7b3674e51842ff9876d43952cc6c3dca5cb36ba
- Real V114 SQL: f794347b6cfaf5cb41e6152910e32e6da30d83031e8c857d1d9ac8aa5f78cd9a
- V115 SQL: bbb9afabf599ccd896d4dc2c8588b6a9f962c55ad2b893df910bd35ff51fafc2
- Complete migration SHA-list: 764c777a69cb39436b5871409e03283fbd5ef72960c5b5c7d20bd5b60c6f222f
- Generated cleanup TypeScript: 69dfe060954b7b845569489a3135edd07ceb9859e679e0d6664d8646669cb95e
- DataHub dist manifest (124 files; path-sorted SHA256 entries serialized as JSON): 42f2b7c1b904dcfcc2fe9f6e45278b56777a9a1c03a87a123b75dc248562ba5c

The added H2 dependency is test scope only; executable JAR contains no H2 library. No static artifact has been deployed.

## Executed Checks

- Java 21 clean package: all 10 reactor modules SUCCESS. 4,416 test cases, 0 failures, 0 errors, 333 conditional skips. Real-infrastructure conditional tests are not presented as executed.
- Cleanup entry tests: 10/10. Enabled context requires no unrelated Clock bean. Default-off and gateway profile hide the entry. Early security/CSRF/maintenance responses retain private/no-store headers.
- Re-evaluation: PlanWriter 77/77; ReferenceInspector 172 executed / 2 MySQL conditional skips. Old retained observations remain byte-for-byte intact and audited; any execution evidence still blocks a new plan.
- Complete NAS proof / plan preparation: 58/58, including NOT_SCANNED not overriding the independently verified full source proof. Detected malicious content remains rejected by the shared verifier.
- OpenAPI schema/record/operation privacy check passed. Contracts 74/74, typecheck passed. These use the actual backend unit export; live runtime generated consistency is still pending.
- DataHub: 249/249, typecheck + production build passed after a frozen-lockfile offline install refreshed the local file dependency.
- Collab: 563/563 passed, but production typecheck/build exposed the existing nullable-progress and dashboard fixture incompatibilities in three files. A narrowly scoped consumer backport was requested from the Collab owner. This is a remaining gate, not a passing build.

Logs and the migration SHA-list are retained beside the immutable JAR. Clean package log SHA-256: f43ff0c18fc72415e651ae86149c9e0eedc77dae8a02812f3e15ee8af672f10b.

## Runtime Ownership / Formal Boundary

The new root-owned environment is reserved as cleanup-http-20261104-6de7b0935cbb; root will create it after frozen source/JAR/config checks. Main will use that same owned environment for runtime OpenAPI/generated/entry checks, then return the serial window to root for independent exact-version and uncertain-outcome SDK acceptance. No second environment is started by main.

Read-only formal checks in this window: 8080 PID 39371, health UP, running V109 JAR SHA b350cc3422a399f6fdee8c51c0d933165dc9e77838517a1dee379669aa873b70. Preserved F3 JVM 433 on 18184 and gateway/CRL 90855/90808 on 18443/18444 were not stopped or reused. Main did not query or mutate formal SQL, call formal login, write NAS/MinIO, start Workers, or change existing automation policies. This is not a claim that background formal business activity was frozen.

Pending: owned runtime/OpenAPI drift gate, current union real MySQL/catalog checks, real exact-version deletion/other-version retention/UNKNOWN original-intent recovery, consumer typecheck/build, and final independent acceptance. Historical NULL version rows are not an authorized deletion list. Formal deployment/deletion remains separate.

## Later Consumer And Formal Read-Only Checks

Collab consumer gate resolved by separate three-file commit 4b3b512, independently supplied/reviewed by its owner and applied by main after matching the original file hashes. C red tests reproduced two nullable-response failures. The final patch preserves null as unknown, rejects invalid known progress/required fields, and adds only existing dashboard fields to fixtures. Current C Collab suite 566/566 and production typecheck/build pass with `VITE_DATAHUB_BASE_URL=https://datahub.zhuoyusmart.top/`. Backend source/JAR remain exactly 61e1327 / d16f1ecb; no BIM/Worker/Viewer protocol increment was included.

Current formal metadata was then independently queried through the existing SHA-pinned bounded read-only transport. Database identity is delivery_platform / UUID 9db65feb-4a2b-11f1-b59f-ba008cf53e47, Flyway 109 / failed 0. Formal container/PID/JAR binding was checked before and after the single aggregation connection. The SQL has 3-second statement/lock budgets and a 15-second process cap; an invalid reviewed wrapper SHA was first rejected with zero DB access.

Result: 98,807 active MINIO+NAS object rows, logical size sum 1,311,571,189,393 bytes. Every row has NULL object_version and at least one data_file_object_versions reference, without filtering active/deleted/history states. Objects without that reference: 0. Thus all rows fail a necessary cleanup admission condition. No heavier reference/source/provenance scan or storage metadata probe was used to invent eligibility. This is neither a full content-health result nor a measurement of physical disk bytes; there is no currently proven reclaimable space under the strict orphan-copy policy.

Private evidence next to the frozen JAR: formal-classification.sql, formal-classification-readonly.py and formal-classification-result.json (result SHA-256 19b828a40161a5e4d36f596a52c561e9ef0d6e7a6d2beff5a445865e80dbaedb). No prepare, formal login, application DML, NAS read, SDK/content GET, deletion or Worker change occurred. Reclaiming referenced copies would require a separate controlled read-source/reference-retirement design; adding named versions alone would not make these records deletable.

Remaining gates are owned runtime/OpenAPI/MySQL/SDK/UNKNOWN and independent acceptance, not the resolved consumer build. No formal release is asserted.

## Final Owned Runtime Closure

The owned runtime and all six exact-copy cleanup cases subsequently passed and the owner stopped its application, proxy and two containers with zero cleanup errors. See `nas-intake-cleanup-final-isolation-20261104.md` for exact receipts, hashes, generated-contract scope and retained resources. This supersedes the runtime-pending statements above only; it does not authorize a formal release or prove continuous NAS synchronization.

Release preparation and unresolved prerequisites are listed in `nas-intake-cleanup-release-readiness-20261104.md`. The default DataHub `vue-tsc --noEmit` entry uses an empty root configuration: its exit zero and Vite build are not a full-app TypeScript acceptance claim. The earlier explicit app-config diagnostics remain an open release-readiness item rather than being concealed by this build checkpoint.
