# BIM Worker V109 Recovery Readiness

Date: 2026-10-30, Asia/Shanghai.

Decision: `NO_GO_WORKER / READ_ONLY_PREFLIGHT_COMPLETE / NOT_RELEASED`.

Current human decision: `DEFER_CERTIFICATE_MAINTENANCE_TOOL` (2026-10-30).
The user explicitly declined development of the proposed one-shot rotation tool.
Section 5C is an unapproved historical proposal, not executable work. Do not
substitute the unsafe legacy scripts or manual SQL. Certificate registration,
gateway switching, node activation and Worker start remain unperformed by main.
This does not pause unrelated approved DataHub work or roll back the already
released static frontend improvements.

Coordination scope confirmed after this audit: `HEALTH_CONNECTION_ONLY`.
Restore device authentication and heartbeat only. Do not select a fifth model,
recreate an existing READY task, enable submission/discovery, or create any new
job/attempt/artifact/READY. Conversion steps below are future gates, not part of
the current connection-recovery window. The Windows owner is preparing public
CSR and actual installed-build evidence; its private key stays on Windows and
the service remains Stopped. The main user explicitly authorized direct
technical coordination with Collab; no password or private key is requested.

This is a recovery plan and bounded evidence, not a claim that certificates,
gateway service or Windows execution have been restored. No formal database
write, configuration update, service switch, certificate issuance, Windows
command, task creation or object-store write occurred in this batch.

## 1. Ownership and Baseline

DataHub remains the company-level, authorization-filtered project platform.
Collab remains a single-project workspace. This recovery does not move Collab
features into DataHub, change either frontend or publish a Collab static build.

Source used for the focused checks:
`3b1d6f6`, branch `codex/datahub-project-navigation-race-20261030`, in
`/Users/vc/.codex/worktrees/existing-project-usability-20261029/数字化交付平台`.
The protected dirty shared checkout was not modified.

Formal browser backend:

- PID 65806, health UP, Flyway V109 / 106 success / 0 failed.
- Label `com.zhuoyu.datahub.backend.v109.readpaths.1d8d290.20261030`.
- JAR `/Users/vc/.zhuoyu-delivery/releases/existing-project-read-paths-v109-20261030-005421/staged/delivery-app-v109-1d8d290.jar`.
- SHA-256 `809584ae515f61b0b5349ffd655c5cf87ee93895796c1ca00bdd871507909630`.

Current scoped gateway and CRL:

- `192.168.1.68:18443`, PID 17223, label
  `com.zhuoyu.bim.worker.gateway.v106.ready-cleanup-fence.9816261a.20260830`.
- JAR `/Users/vc/.zhuoyu-delivery/releases/bim-lw-v106-ready-cleanup-fence-20260830-194223/staged/delivery-app-v106-ready-cleanup-fence-9816261a.jar`.
- SHA-256 `5da4d44f6758f458b05d0933044a20f568133a698cedadb6bafeb64cfc981b72`.
- `192.168.1.68:18444`, PID 77601, label
  `com.zhuoyu.bim.worker.crl.v104.ctower.20260828`.
- Historical `.66:18443` and `.66:18444` services also still listen, PIDs 85682
  and 27433. They were not stopped. Recovery must match the exact `.68` address,
  service label and peer certificate, not just any listener on port 18443.

## 2. Protocol Compatibility Evidence

Actual formal and gateway JARs were inspected; this is not an ancestry claim
about missing historical Git commits.

- Both contain 90 public Worker protocol contract classes. `javap -public
  -constants` signature sets match exactly.
- All six application `BimWorkerRemote*` classes are byte-identical across the
  two actual JARs: certificate filter, configuration, properties and its nested
  helper, security configuration, and TLS preflight.
- Current maintained source passed 14 focused test suites: 106 tests, zero
  failures/errors/skips. These cover protocol routes/contracts, progress rules,
  remote-control/recovery logic, TLS configuration, certificate guards,
  default-off object graph and node activation audit/configuration.
- Tests were unit/context tests, not a real MySQL/Windows/mTLS execution test.
- No evidence currently requires a wire-protocol version change or new Flyway
  migration. Public signature equality does not prove full runtime equivalence.

Private receipts and fresh XML archive:

`/Users/vc/.zhuoyu-delivery/acceptance/bim-worker-recovery-readiness-20261030/`

- `protocol-signature-comparison.json`
- `gateway-app-class-comparison.json`
- `targeted-regression.log`, `targeted-summary.json`, `targeted-reports.tar.gz`
- `formal-readonly-audit.json`
- `live-peer-and-crl-inspection.json`
- `gateway-pins.json`

The temporary nested-JAR inspection directory was removed. No candidate server
or new container was started.

## 3. Certificate and Node Blockers

The configured CA, gateway server leaf and Windows client leaf are all expired.
The actual `.68:18443` peer certificate matches the expired server file, not a
newer hidden certificate. CRL HTTP 200 only proves transport: its nextUpdate is
also expired.

| Material | Expired At (Asia/Shanghai) |
| --- | --- |
| Current private CA | 2026-09-27 04:44:58 |
| Windows node client certificate | 2026-09-27 04:44:58 |
| Gateway server certificate | 2026-09-27 04:57:43 |
| Published CRL nextUpdate | 2026-09-27 04:45:08 |

Runtime TLS requires `client-auth=need`; configuration files checked are 0600.
The read-only peer probe inspected public certificate material without a client
certificate. It is explicitly NOT a trusted TLS acceptance test.

Formal node2 is PAUSED, concurrency 1, rowVersion 13461. Certificate row3 is
still labeled ACTIVE but validUntil is expired; certificate row2 is RETIRED.
The existing certificate repository correctly checks validity at request time,
so an ACTIVE database label does not make row3 usable.

All current jobs are READY: job1/file18497, job2/file18498, job3/file18601 and
job4/file18496. Counts are jobs/attempts/artifactSets/READY/activeBindings =
4/11/4/4/0. There is no pending task to claim. Do not recreate a READY task or
select a fifth model implicitly to manufacture the requested E2E.

The old development `seed-bim-worker-v92-node-cert.sh` directly seeds identity
rows and can create an ACTIVE node. It is not an approved production rotation
mechanism. No application-level audited certificate rotation service was found
in the inspected current source. The existing audited node activation service
can be reused only AFTER a valid certificate has been registered.

A subsequent bounded release-script inspection found the historical
`bim-lw-ctower-pilot-20260828-043717/scripts/rotate-node-certificate.sh`.
It is not safe to execute unchanged: it does not pin the expected node handle,
node/certificate row versions or previous fingerprint, uses a NULL accountable
operator, has no durable idempotency key, and commits before the shell checks
the retired/inserted/audited counts. Its historical eligibility checks are not
the new exact-fenced application maintenance gate required by section 5C.

The adjacent `generate-empty-crl.sh` truncates the CA index and resets serial/CRL
counters. Never run it on an existing CA state directory. It would discard
issuance/revocation history. A new, separately owned CA can initialize its empty
database once; subsequent CRL refresh must preserve that database and counters.
Neither historical script was executed or modified during this inspection.

The historical release `activate-node2.sh` also must not run unchanged: it pins
old node row versions, old JAR/labels and 4/7/3/3 counts, not today's 4/11/4/4.

## 4. Dormant Policy and Build Pin Blockers

Formal database global automation policy is enabled=1/rowVersion5. Project505
policy is enabled=1/rowVersion5. They are dormant because the 8080 discovery,
submission, local Worker, retry, gateway and activation runtime flags are OFF.
Do not describe both persisted policies as disabled and do not enable discovery
as a shortcut for this single-model window.

The scoped gateway currently pins:

- Agent build digest `6529c338711dddb66a2a637ad748788a6fa7215926f843441cdc8c57ffe2152a`.
- Converter `3.4.7`.
- Worker build, provider digest, configuration digest and Fragments probe image
  are retained in the private `gateway-pins.json` receipt.
- The digest-pinned Fragments probe image is present locally; no container ran.

The reported Windows package name `v106-local-image-9f80d63a` is not proof that
its actual EXE/helper/image/config digests match these pins. The Windows owner
must deliver the actual installed manifest and public CSR before restoration.
Do not disable build-digest, lease/fencing, replay or publication checks to make
registration succeed.

## 5. Ordered Recovery Plan

### A. Freeze the Exact Window

1. Keep node2 PAUSED, Windows Stopped, submission/discovery/retry/activation OFF.
2. Freeze project505, IFC only, concurrency1, all four existing READY packages
   immutable, no other projects/RVT. Preserve the current 4/11/4/4/0 baseline.
3. Distinguish connection recovery from conversion acceptance. For a conversion
   E2E, first identify the already-authorized exact file/current revision/object
   version/checksum. If no eligible authorized target exists, stop after healthy
   connection; do not silently admit an extra model.
4. Snapshot current JAR/plists/config digests, node/certificate rows, policies,
   admission scope, counts and current database recovery point.

### B. Build and Qualify the Replacement Trust Chain in Isolation

1. Do not issue leaves from the expired CA. Prepare a new private CA, server leaf
   with the exact `.68` SAN, Windows client leaf from a fresh Windows-owned CSR,
   and a new signed CRL. Certificate lifetimes, renewal window and exact public
   fingerprints must be frozen in the maintenance manifest.
2. Generate/retain private keys only in private local files or the Windows
   machine key store. Private directories 0700/files0600. Never export the
   Windows private key or place passwords in command arguments/Git/logs.
3. Match the CSR proof to existing node2; keep the same node handle and
   maxConcurrency1. The Windows owner supplies public CSR and build manifest,
   not passwords or private keys in chat.
4. Verify CA constraints, server/client EKU, exact SAN, certificate chain,
   notBefore/notAfter, CRL issuer/signature/nextUpdate and immutable file hashes.
5. Run an isolated current-JAR gateway with isolated MySQL/identity rows and
   separate ports/prefixes. Require valid client success and no-certificate,
   wrong-CA, expired/revoked certificate rejection. Verify registration,
   heartbeat, replay, progress precision, lease fencing and cleanup semantics
   without a formal claim or model object write.

### C. Add the Missing Audited Rotation Maintenance Path

This is an unimplemented proposal. The user explicitly deferred its development
on 2026-10-30; the following design is retained for context, not authorization.

1. Use existing certificate/node tables, no new Flyway expected. Add a default-
   OFF one-shot application service, not a public self-activation endpoint.
2. Validate an accountable operator, exact node id/handle/row version,
   WINDOWS_ONE_STOP, PAUSED, maxConcurrency1, no ACTIVE binding, expected old
   certificate id/fingerprint/row version and the verified replacement leaf.
3. Lock in deterministic order. In one transaction retire the exact old expired
   ACTIVE certificate, insert the new ACTIVE certificate for the same node and
   write core audit. Keep the node PAUSED. No manual naked SQL or seed script.
4. An exact idempotent replay returns the original result; partial state,
   different CSR/certificate, ambiguous active certificates, audit failure,
   concurrent drift or active lease must reject/roll back fully.
5. Test fresh/upgrade-existing-schema, ten-way replay, rollback and negative
   fences in isolated MySQL. A new implementation must pass full backend and
   live isolated mTLS gates before formal adoption.

### D. Controlled Gateway and Certificate Switch

1. Only after B/C gates pass, back up current service/configuration and perform
   the audited certificate transaction while Windows remains stopped.
2. Install the new CA trust/client certificate on Windows through its owner.
   Retain prior material for evidence, but never trust expired certificates as
   a health fallback.
3. Use the current V109-compatible immutable JAR for the `.68` gateway, with
   Flyway, browser/mobile features, schedules, submission and all local workers
   OFF. Only the independent gateway JVM may have remote-gateway=true.
4. Match installed Windows build pins explicitly. Wait for the exact old PID
   and `.68:18443` listener to disappear before bootstrap. Verify managed PID,
   listener, actual JAR path/hash, new certificate and CRL all agree.
5. Existing `.66` services are out of this switch scope; never kill by port or
   mistake their health for `.68`. Any later retirement is a separate scoped
   maintenance decision.
6. Use the existing audited activation repository with newly frozen dynamic
   fences; do not reuse historical hardcoded activation scripts. Activate node2
   only with exactly one currently valid ACTIVE certificate and no active bind.
7. Windows owner starts the service, then verifies two fresh heartbeat/replay
   periods with concurrency1. Leave discovery and general submission OFF until
   the exact conversion window has been separately bounded.

### E. Exact Single-Model Acceptance and Rollback

1. Prefer explicit/manual exact admission, not discovery across all current
   C塔 IFC files. Persisted global/project enabled policies must not accidentally
   make the automatic path live.
2. Require one exact job/admission, one owned attempt and no extra claimable
   work; verify real progress, 8 business slots + manifest, READY, Viewer and
   terminal workspace cleanup ACK. Existing READY packages remain unchanged.
3. Failure closes new entry/claims and pauses the node through audited
   lifecycle, retaining any successful business data. Never delete successful
   outputs, fake counters or extend a stale lease.
4. Application rollback can restore the prior JAR/config; certificate rollback
   must remain fail-closed because the old trust chain is expired. An expired
   gateway restarted successfully is not restored Worker health.
5. Save endpoint-specific PID/JAR/certificate/CRL evidence, audit receipts,
   before/after task counts and exact rollback scripts. No Collab frontend
   publication or miniapp upload is part of the main recovery action.

## 6. Current Deliverable Boundary

The protocol/configuration audit and 106 focused tests are complete. Full
isolated mTLS, Windows build/CSR proof, the missing audited certificate rotation
path, exact single-model target, new PKI and formal service switch remain open.

No human password/private key is requested. The next inputs belong to the
Windows-owner task (CSR/installed public manifest/exact approved target). This
handoff alone does not authorize or perform a formal change.

## 7. Health-Only Coordination Update

The Windows owner explicitly confirmed no new conversion target in this window.
All conversion portions of section 5 remain future gates. Only authentication
and heartbeat recovery are being prepared; general submission/discovery stay
OFF and all existing READY tasks stay unchanged.

The received public CSR is:

`/Users/vc/.zhuoyu-delivery/acceptance/bim-worker-windows-recovery-20261030/public/node2.csr`

SHA-256:
`75be84c59b6b4aa09dfb36bcab98bd7da69659cf44064e96567636ff356a1bed`.

Main independently verified the raw file digest, CSR signature, exact existing
node subject, RSA3072 and requested CA:FALSE/ClientAuth. Public-key PEM SHA-256
is `2ab563fd1b5dff4bb6464022073027737d81272a5e8add8d984b57f4bbe1ff2b`.
Main received no private key and issued/registered no new certificate.
`csr-validation.json` is retained in the private readiness evidence directory.
Windows reports a fresh nonexportable machine key; installation-time challenge
signature and real mTLS proof are still required, not claimed by CSR inspection.

The Windows owner also reports AgentBuildDigest matching the gateway's full
`6529c338...2152a` pin. Actual EXE hash and installed public manifest verification
are separate checks, not equivalent to the configured agent digest. The owner
is checking the dedicated WSL Docker daemon/image/helper without starting the
Worker or model containers. Converter readiness is not yet accepted.

A new hard blocker is reported Windows UTC being approximately four days behind
the current Mac/clock time (2026-10-26 versus 2026-10-30). Windows time-service
diagnosis/restoration belongs to its owner. Do not backdate certificate windows,
increase allowed clock skew, disable validity/replay checks or start the Worker
to hide the discrepancy. Require synchronized UTC and repeated bounded offset
evidence before formal gateway/certificate activation.

The existing local `check-bim-worker-gateway-provisioning-contract.sh` was run
with a sanitized environment and passed. Its disposable RSA/keystore/fixture
seed/cleanup checks are not new formal PKI, live MySQL rotation or Windows mTLS
acceptance. Log: `provisioning-contract.log`; no server/container was started.

The user answered the default-OFF, one-shot certificate rotation proposal with
"暂不开发维护工具". No tool development, formal certificate registration,
service restart or Worker activation is authorized by that response. Main has
informed the Windows/Collab owner and retains the existing fail-closed boundary.
The Windows owner separately reports human authorization to restore W32Time
and collect UTC-offset receipts only; that does not authorize certificate,
gateway, node, Worker or conversion changes and is not a completed clock result.

### Installed Materials Received

The owner-supplied installed-verification file raw SHA-256 was independently
matched to `6f741d51c7b56bf12aad0515e3d70fe910ba13983a91866d7d04162e5495f2e5`.
All 38 file verification entries have expected=actual and Matches=true. This is
38 report entries; it is not restated as a count of distinct release files.
AgentBuildDigest matches the gateway pin, helper hashes match, IFC slots=1,
RVT slots=0, concurrency=1 and service state=Stopped. Its Windows timestamp is
still 2026-10-26, so it does not close the clock gate.

Private main-side receipt: `windows-install-verification-receipt.json`.

The later correct rootless image receipt is:

`/Users/vc/.zhuoyu-delivery/acceptance/bim-worker-windows-recovery-20261030/public/rootless-image-verification.json`

Raw SHA-256:
`df81cbc33fa764a17b8c63810680f2636826120d213ae67d0b04cc0c45e37b57`.

It reports ROOTLESS_DOCKER_UID1000 with expected=actual image
`sha256:7cb82ec8c29936a0e061fcc451e032b779edd33f3724edeb7ca5865f40e3d622`,
zero running containers and Worker Stopped. Main verified the receipt fields,
not by logging into or altering Windows. The earlier rootful-socket negative
was a wrong-endpoint probe, not evidence of a missing converter image. The
owner reports its accidentally started rootful diagnostic daemon stopped,
the rootful service remains masked and the intended rootless service was not
modified. No model execution is accepted by these checks.

### Windows Automatic Time Sync Receipt

The Windows owner completed its separately human-authorized W32Time operation.
Main read the resulting receipt, not the Windows host directly:

`/Users/vc/.zhuoyu-delivery/acceptance/bim-worker-windows-recovery-20261030/clock-recovery-receipt.json`

SHA-256:
`1140e8bb16d6d0277469a51bda1ba454a1bc8d43758b860ff9491be42de3ef02`.

The receipt reports W32Time RUNNING/AUTO_START, Type=NTP, the existing
`time.windows.com,0x9` peer, last successful sync 2026-10-30 13:53:07
Asia/Shanghai, Leap=0, Stratum=5 and last error=0. Two consecutive five-sample
sets at 13:53:27-13:53:35 and 13:54:12-13:54:21 report offsets from
+0.8945125 to +0.9051853 seconds. The date was already correct before this
operation; do not attribute correction of the previously observed four-day
offset to it. This is bounded synchronization evidence, not perpetual accuracy
or acceptance of the full Worker authentication chain.

Worker remains STOPPED and its reported configuration SHA-256 is unchanged.
The receipt reports no certificate issuance/ledger write, gateway switch, node
activation, model task or artifact write. Those are owner-reported invariants,
not a new main-side live database audit. Expired CA/server/client/CRL material
and the deferred certificate maintenance path remain blockers. No certificate,
gateway or Worker action follows automatically from this receipt.
