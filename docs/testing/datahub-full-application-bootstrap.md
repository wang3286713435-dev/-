# Packaged application bootstrap fixture

`scripts/dev/datahub-full-bootstrap.py` runs the actual Spring Boot executable JAR and full migrations against new, disposable MySQL 8.0.39 and MinIO containers. It does not manually wire a controller, replace application services with mocks, or mint authentication tokens.

This local macOS fixture requires Docker, the cached images named in the runner, Java 21 at its explicit local path, Python 3, and an explicitly selected LibreOffice executable. No installed production service is used. Run from the repository root, with a new evidence directory:

```sh
python3 scripts/dev/datahub-full-bootstrap.py \
  --jar backend/delivery-app/target/delivery-app-1.0.0-SNAPSHOT.jar \
  --office-executable /absolute/path/to/soffice \
  --evidence /absolute/path/to/new-private-evidence \
  --exercise-http --exercise-office --exercise-membership
```

The default new-instance gate is nonpersistent. The HTTP scenario uses the actual automatic Worker; it does not manually resume the gate or invoke a Worker method. Test persistent maintenance separately with `--persistent-maintenance` (without HTTP lifecycle flags): authentication and maintenance status must show `QUIESCENT`; the fixture never opens that gate.

## Isolation and evidence

- The runner creates its bucket, enables S3 versioning, and requires an actual GetBucketVersioning `Enabled` response before importing any source. This is a fixture prerequisite; it does not establish permission to enable or inspect versioning in the formal MinIO service.
- Each run creates new container IDs with an ownership UUID label, dynamic ports bound only to `127.0.0.1`, an empty private local authority directory, a fresh schema, and a unique bucket. Containers use disposable tmpfs data.
- The source JAR is frozen and hashed before execution. `manifest.json` records source commit, backend tree, JAR SHA, PID, container IDs, ports, steps, and cleanup results.
- Credentials are random and stored only in mode-0600 files inside a mode-0700 temporary directory. The JVM gets a private `user.home`, a sanitized environment, and an explicit empty local MinIO override file. It cannot discover the operator's normal `~/.zhuoyu-delivery/minio.env`.
- NAS/helper executables and their checksums are explicit. `allow-local-test-filesystem` is enabled **only in this fixture**. This proves application integration on a local test filesystem, not SMB/NAS mount behavior.
- Only NAS initialization/source refresh/sync, file-task Worker and Office are enabled. Legacy producers are explicitly disabled. Scanner qualification is false; files retain `NOT_SCANNED` evidence, and internal preview remains permitted under the approved product policy.
- The JVM runs in a new private process group/session. Cleanup signals only live members of that exact group, escalates if needed, and retains the temporary directory if any live member remains; naturally completed processes receive no signal. Three real parent/child process tests cover SIGTERM, an exited parent with a stubborn child, and a naturally completed process. Containers are stopped by their exact IDs; containers are stopped/removed only after checking their exact IDs and ownership labels. `SIGTERM` follows the same cleanup path. Temporary credentials, authority, object contents and test database disappear; evidence remains.

## What the optional HTTP scenarios verify

The fixture randomizes the migrated `id=1, username=admin` credential in its own schema and calls the real login API. Migration V33 renamed the earlier V2 `platform.admin`; checking the update count prevents an unnoticed zero-row password update. This SQL fixture preparation is not a production account change.

`--exercise-http` archives only the fixture's `SAMPLE-*` migration projects through the real project API, verifies the visible list is empty, discovers a newly created local project directory, preflights it, submits attributes, repeats the same idempotency key, and polls automatic objectification to completion. It checks file-tree results and the generated root metadata document. **Active-project count zero is not physical database count zero**: the two migration sample rows remain archived and are recorded separately. This scenario does not fulfill the user's formal platform-reset operation.

`--exercise-office` adds a small generated DOCX, logs into collaboration through its actual password-login endpoint and HttpOnly cookie, bootstraps CSRF for writes, enters the project, checks files-v2 root/entries, and requests a fixed-revision preview. The expected path is HTTP 202 → background conversion → ticket → authenticated PDF 200. Raw credentials, cookies, CSRF tokens and ticket paths are not retained in public evidence. The final test edits only its own metadata text and verifies that the changed file stays visible and a GET does not rewrite it.

`--exercise-membership` additionally creates a normal fixture employee through the administrator API, logs in separately, and checks unjoined denial → administrator membership assignment → successful project read → removal → denial. Both DataHub and collaboration use their actual HTTP authentication paths.

## Discovered bootstrap prerequisites

The old migrations expect the schema's inherited default collation to agree with the explicit `utf8mb4_unicode_ci` definitions (V66); the disposable database is configured accordingly. V82 creates a SQL function, so the isolated schema-limited migrator uses a server with binlogging disabled. These are fixture deployment prerequisites, not edits to historical migrations or production database settings.

An actual Spring CGLIB bootstrap failure exposed `final` on `ProjectMetadataIntentRepository`. The repository is now proxyable, with a real Spring exception-translation regression test. A real root-directory HTTP response also exposed the system metadata text as an unregistered physical file. Its correction uses a read-only descriptor-pinned proof of current project/root/mapping, verified SQL intent, current content hash, file identity, version and timestamp; only an exact proof hides the file. External edits, foreign same-name documents and unknown source state remain visible.

A packaged startup, synthetic Office PDF, and synthetic employee checks do not establish production deployment, genuine staff-browser acceptance, all Office formats, or safe formal cleanup. Those require separately recorded acceptance.

## Denial diagnostics during acceptance

Collection endpoints may return HTTP 200 with an empty scoped list while explicit project endpoints return 403. The membership probe checks both shapes and rejects any unexpected visible file. An observed collaboration entry fallback can return `FEATURE_DISABLED` for an unjoined employee while messaging is disabled; the earlier M evidence records this as `COLLAB_ENTRY_DENIAL_WRONG_FEATURE_DISABLED_REASON` and `BOOTSTRAP_PASS_WITH_FINDINGS`. The final runner requires an explicit central 403 denial after the product correction; a repeated 404 or 401 entry denial fails acceptance. File access must still be denied, and successful access is required after administrator membership assignment. This diagnostic finding requires its own product correction and final candidate verification.
