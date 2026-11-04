# Owned Cleanup Runtime Configuration

NOT_RELEASED. Only a new owned schema/bucket/local source fixture may be used. Never inherit a formal properties file, formal environment variables or the retained F3 JVM/ports. Java 21 is required. The executable artifact is the single reactor-built delivery-app JAR; pin its final SHA before startup. All V1..V115 migration resources are required, including the actual V114 content-evidence migration. No out-of-order/ignore/baseline shortcut.

Set `server.address=127.0.0.1`, `server.port=0`; record the actual port from the owned JVM log and confirm its listener PID. Bind `spring.datasource.url/username/password` only to the owned MySQL loopback endpoint/schema; enable Flyway and retain its normal validation. Set a private isolated JWT secret and minimum fixture roles/account/project access; do not borrow a formal token.

Required cleanup settings:

```properties
delivery.storage.nas-copy-cleanup.enabled=true
delivery.storage.nas-copy-cleanup.allowed-buckets=<single owned versioned private bucket>
delivery.storage.nas-copy-cleanup.max-object-bytes=<bounded fixture maximum>
delivery.storage.nas-copy-cleanup.io-timeout-ms=5000
delivery.storage.minio.enabled=true
delivery.storage.minio.endpoint=<owned loopback MinIO or exact-target fault proxy>
delivery.storage.minio.access-key=<isolated only>
delivery.storage.minio.secret-key=<isolated only>
delivery.storage.minio.default-bucket=<same owned bucket>
delivery.storage.s3-compatible.enabled=false
```

The shared adapter validates versioning ENABLED, a private bucket with no policy, and no current/noncurrent expiration. The fault proxy must forward configuration/inspection requests unchanged and scope its failure window to one exact frozen key/version. It must not expose DELETE to fixture setup code.

Local synthetic source proof uses these existing settings, never a mount or a write into `/Volumes/zyzn`:

```properties
delivery.storage.objectification.safety.allow-local-test-filesystem=true
delivery.storage.objectification.safety.source-reader=<absolute immutable scripts/ops/native/nas-pinned-read.py>
delivery.storage.objectification.safety.source-reader-sha256=<actual helper SHA>
delivery.storage.objectification.safety.python-executable=<absolute resolved Python binary>
delivery.storage.objectification.safety.python-executable-sha256=<actual resolved binary SHA>
delivery.storage.nas-intake.content.max-file-bytes=<bounded fixture maximum>
delivery.storage.nas-intake.scanner.qualified=false
delivery.storage.nas-intake.scanner.max-input-bytes=0
delivery.storage.nas-intake.scanner.host=127.0.0.1
delivery.storage.nas-intake.scanner.port=1
delivery.mobile.upload.temporary-directory=<owned private temporary directory>
```

With no qualified/best-effort scanner capacity, the intake verifier produces NOT_SCANNED while still completely reading, hashing and rechecking the source. This is distinct from malicious content detection, which remains rejected. The fixture does not need a fabricated SAFE receipt or a borrowed ClamAV endpoint. Freeze source file size/mtime/checksum and source binding; the server must prove them itself.

For root discovery/API metadata, set `delivery.nas.initialization.enabled=true`, `delivery.nas.initialization.authority-root=<owned parent>`, and actual Java FileStore `expected-store-name` / `expected-store-type`. Keep `delivery.nas.initialization.worker.enabled=false` in the cleanup window; its inventory helper/python pins are only required in the separately authorized intake-worker window.

Explicitly close all unrelated execution:

```properties
spring.task.scheduling.enabled=false
delivery.nas.initialization.worker.enabled=false
delivery.asset.job-worker.enabled=false
delivery.asset.nas-scan-patrol.enabled=false
delivery.storage.objectification.queue-worker.enabled=false
delivery.directory.projection.enabled=false
delivery.file-upload.cleanup.enabled=false
delivery.file-task.worker-enabled=false
delivery.file-delivery.worker-enabled=false
delivery.file-delivery.enabled=false
delivery.bim-lw.worker.enabled=false
delivery.bim-lw.retry.enabled=false
delivery.bim-lw.submission.enabled=false
delivery.bim-lw.remote-gateway.enabled=false
delivery.bim-lw.activation.worker=false
delivery.bim-lw.activation.retry=false
delivery.bim-lw.automation.discovery-enabled=false
delivery.bim-lw.viewer.enabled=false
delivery.bim-lw.public-viewer.enabled=false
delivery.collaboration.viewer-enabled=false
delivery.mobile.enabled=false
delivery.mobile.development-password-login.enabled=false
delivery.mobile.registration.enabled=false
delivery.mobile.upload.enabled=false
delivery.mobile.viewer.enabled=false
delivery.file-maintenance.enabled=false
```

These explicit keys are separate boundaries, not aliases for the scheduling flag. In particular, FileDeliveryCacheWorker and FileDeliveryQuotaCleanupScheduler read `worker-enabled`; BIM discovery reads `discovery-enabled`. The intake configuration independently checks both initialization enabled and worker enabled. Verify the effective condition/bean report and threads in the owned JVM; `spring.task.scheduling.enabled=false` alone is not proof that all custom executors are off.

Maintenance disabled does not substitute a private cleanup gate: the existing shared singleton FileWorkGate is OPEN and is passed through the facade, command and SDK adapter. For a separate maintenance/drain acceptance, enable `delivery.file-maintenance.enabled=true` with an owned state directory and the exact build SHA. A new controlled runtime starts QUIESCENT, so use the existing authorized resume protocol before work; never edit its state file into OPEN. Do not combine that lifecycle test with a pending uncertain deletion unless the test explicitly owns and verifies recovery.

Start with an empty owned local-MinIO env file via `-Ddelivery.local-minio-env-file=<owned empty file>` and an owned `java.io.tmpdir` to avoid external local overlays. Before each SQL/SDK/HTTP step, validate container IDs, DB server UUID, bind ports, bucket, source fixture, JVM PID/JAR/config SHA and the formal read-only fingerprint. Stop/clean only resources in that recorded ownership receipt.
