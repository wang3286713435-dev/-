# Collaboration Contacts V78 Formal Release

## Conclusion

Status: `RELEASED`

- V78 mobile messaging, current-active-phone resolution, DataHub-style Collaboration navigation, project contacts and contacts-to-DIRECT were released as one controlled backend/static deployment.
- AUTH-RBAC V79 was not included in the formal JAR or formal database.
- Viewer, BIM-LW Worker/Retry and Gate C remain disabled.

## Release Identity

- AUTH-RBAC safe-checkpoint main: `66a950d606262e2e636c9048fe8d67a9391fc4ca`
- V78 release parent: `dfecfa7a51508cf8cf6a039b3faf03df413e2f8c`
- V78 integrated release code: `13f6c5949c44719aedbfc8845d2bc18b94176b60`
- Unified JAR SHA-256: `dc7ada2b94876006cf09202afc605c7f3472c8d27ae0aaecb0a08a0f5fa5840f`
- Formal PID: `75213`
- Health: `UP`
- Flyway: `V78`, 75 successful records, 0 failed records

## Candidate Evidence

- Full backend: 1,318 tests, 0 failures, 0 errors, 54 conditional skips.
- Collaboration frontend: 428/428; typecheck and production build passed.
- Shared contracts: 49/49; typecheck and generated-contract gate passed.
- Focused messaging backend: 69/69.
- Contacts isolated gate: PASS=15 FAIL=0, including fresh V1 to V78 and V77 to V78 on MySQL 8.4.
- Current-active-phone MySQL integration: 2/2.

The first production frontend invocation failed closed because `VITE_DATAHUB_BASE_URL` was not supplied. The final immutable build used the required HTTPS DataHub URL and passed all gates; this was a build invocation issue, not a runtime product defect.

## Formal Smoke

- DataHub home, Collaboration home and local health returned 200/UP.
- A real DataHub login created a one-time project 503 `HOME` launch ticket; the public Collaboration exchange opened `/p/503/overview` in the same project.
- The formal account could see 17 authorized projects.
- Project 503 contacts returned 8 members with current formal states `AVAILABLE`, `MEMBER_DISABLED` and `SELF`; the complete six-state matrix remains covered by the isolated 15/0 gate.
- Contacts-to-DIRECT, message send, history, read position and unread summary passed.
- Cross-project access and a revoked web session both returned 401.
- Mobile password login and `/api/mobile/v1/me` returned 200.
- The historical-deleted plus current-active phone case returned a stable credential rejection for an invalid password, not 500/502, and no historical grant migration was performed.
- Mobile messaging inbox, unread summary and mentions returned 200.
- One clearly labelled formal canary message was added; conversation count stayed unchanged and message count changed from 7 to 8 as expected.

## Static Release

- URL: `https://collab.zhuoyusmart.top`
- Cloud release: `/opt/zhuoyu-collab/releases/contacts-v78-13f6c594-a7856bbb`
- `index.html`: `a7856bbbdb39c5d3ed8b81b19ae61a07330bbcc4606a1d234365c44d655aa11d`
- JavaScript: `fbe5bd27dae1afc6a767f28c8e7dc47206f6bd0adcc0a44faff755ee49453a8b`
- CSS: `7a68baeb65676c3c8bceafc4deecd7a247bdf21787b7ec507fcfd3e42766065e`
- Collaboration Nginx showed 0 recent 5xx after the static switch.

The final worker-enablement restart caused ten expected polling 502 responses from 20:25:47 to 20:25:55. No further 5xx appeared after the service became healthy. The final backend startup window contained no fatal exception, message body, credential pattern or 5xx marker.

## Queue And Storage Boundary

- Autopilot was paused before migration and resumed only after backend/static smoke.
- Final Autopilot state: `RUNNING`; heartbeat refreshed within seconds; outcome `NO_EXECUTABLE_CANDIDATE`.
- Active objectification jobs/items/leases: 0/0/0.
- Asset Worker, NAS patrol and objectification Worker are enabled.
- Viewer and BIM-LW Worker/Retry remain disabled.
- Core user/project/storage-object counts did not change. No MinIO object, NAS file or business file ledger entry was modified by this release.

## Backup And Rollback

- Local release directory: `/Users/vc/.zhuoyu-delivery/releases/collab-contacts-v78-20260801-200647`
- V77 database backup: `backup/delivery_platform_v77.sql.gz`
- Database backup SHA-256: `cf03c9b33f141e56dd81cc320dab387497dbb709b607b061b3a83f7a89037889`
- Previous JAR SHA-256: `012d1fb6ba587151f55b63e6493224f9980e7896251e03df6e5f5a2fe65c58d3`
- Backend rollback: `rollback.sh`
- Cloud static backup: `/opt/zhuoyu-backups/collab-contacts-v78-20260801-200647`
- Cloud static rollback: `/opt/zhuoyu-backups/collab-contacts-v78-20260801-200647/rollback-static.sh`

If Flyway is still V77, backend rollback restores the exact previous runtime. If Flyway is V78, rollback starts the verified maintenance artifact with Flyway and all queue schedulers disabled, preserving a fail-closed recovery state.
