# NAS Large-File Scanner Boundary Evidence

Status: ISOLATED_BOUNDARY_VERIFIED / NOT_RELEASED.

Baseline: `ce827e1df6b721f4ed845ab93a7a1d37bc4c255f`.
Branch: `codex/nas-clamav-boundary-evidence-20261031`.
No application source, schema, formal configuration or sealed G JAR changed.

## Final Reproduction

Run from the owned checkout with Node 22 and the existing local Docker context:

```sh
node --test scripts/dev/clamav-boundary-protocol.test.mjs
node scripts/dev/check-clamav-large-file-boundary-isolated.mjs
```

The runner refuses a changed formal PID/command fingerprint, a remote Docker
endpoint, and formal port 3310. It creates sequential, uniquely labelled
containers with one CPU, a 2 GiB memory limit and loopback-only random ports.
The official signature volume is mounted read-only at `/official-signatures`.
Its CVD/CLD files and one private synthetic canary signature are linked into
an ephemeral container directory. No official database file is modified.
All test bodies are generated in memory; no NAS/MinIO source is read.

Final evidence directory:
`/Users/vc/.zhuoyu-delivery/acceptance/clamav-boundary-1793409250860-456933/evidence`.
Window: 2026-10-31 09:14:11--09:15:20 Asia/Shanghai.
Child process exit: 0, observed by the execution tool.
Manifest SHA-256:
`e5bbe3ec5cc00d16cf261746ff9189e706691f67fb6bf0ee738e756ae1e6acd4`.
Executed runner SHA-256:
`c1feff2b637482d4f74c00d19812b98c4340270edb5ecfbe03be254be24709c2`.
Executed protocol module SHA-256:
`06399b264b832adaf4bf30deb32edc1bd63c435712897efa278aca41f50fcd8d`.

## Results

All four containers used image
`sha256:a73435b0fa51886e9e6dd1881656023ba9dce756e055f23981270badbb8ca3d7`.
The identity receipts retain VERSION, launch arguments, mount flags and port
bindings. The official signature volume is live and externally maintained,
not an immutable signature snapshot; the canary is explicitly UNOFFICIAL.

|Stream/File MiB|AlertExceedsMax|Synthetic sample|Actual reply|
|---|---|---|---|
|100/100|no|68-byte official EICAR control|Eicar-Test-Signature FOUND|
|100/100|no|1 MiB, private canary at tail|Nas-Isolated-Tail-Canary.UNOFFICIAL FOUND|
|100/100|no|exactly 100 MiB benign bytes|stream: OK|
|100/100|no|100 MiB + 1 byte|INSTREAM size limit exceeded. ERROR|
|200/100|no|101 MiB, private canary at tail|stream: OK|
|200/100|yes|same 101 MiB canary body|Heuristics.Limits.Exceeded.MaxFileSize FOUND|
|200/200|yes|101 MiB benign bytes|stream: OK|
|200/200|yes|same 101 MiB canary body|Nas-Isolated-Tail-Canary.UNOFFICIAL FOUND|

Seven declared response assertions passed. One alert-disabled result is an
observation, not an assertion that the file was clean. The three 101 MiB
canary bodies have identical queued-body SHA-256
`bc8773af1e63b7da061ddf4134c2c33879b65f6255086e5a6724612ffc3effb3`.
Protocol unit tests: 3/3, covering early limit response, exact body/framing
with fragmented response, and refusal of unterminated OK.

`bytesQueued` counts client writes; `streamCompleted` means all payload and
the terminator were queued. Neither measures server-processed/scanned bytes.
The positive tail-canary result is narrower evidence of matcher coverage at
that offset, not complete parser or malware coverage of arbitrary formats.

## Retained Failed Hypothesis

The initial run used official EICAR bytes appended to a 101 MiB body and
expected a detection. The 200/200 configuration returned OK, so that run
FAILED and was not counted as successful:
`/Users/vc/.zhuoyu-delivery/acceptance/clamav-boundary-1793409075445-35a1e0/evidence`.
Its cleanup completed. This does not establish why that signature did not
match; official EICAR is not a validated arbitrary-offset control here.
The next run introduced an explicit any-offset private signature and passed:
`/Users/vc/.zhuoyu-delivery/acceptance/clamav-boundary-1793409172356-8ff6e8/evidence`.
The final run above additionally freezes the finalized protocol accounting.
No prior failure was deleted, relabelled or silently removed from evidence.

## Product Consequences, Not Yet Implemented Here

1. A larger transport limit alone is insufficient. Engine size limits and
   exceeded-limit alerts must be part of the same validated profile.
2. `Heuristics.Limits.Exceeded.* FOUND` is a capacity/coverage failure, not
   proof of malware. Current Java parsing labels every FOUND as malware;
   a separate narrow candidate should preserve fail-closed behaviour while
   reporting capacity distinctly and avoiding blind automatic retry.
3. The Java verifier/native pinned reader still cap recovery at 100 MiB.
   This experiment does not lift that cap or authorize a formal change.
4. Archive expansion, recursion, embedded-parser limits, timeouts, encrypted
   content, files above the engine hard limit and zero-byte semantics remain
   independent acceptance requirements. No all-file coverage claim follows.

Primary references checked on 2026-10-31:
- [ClamD INSTREAM protocol](https://docs.clamav.net/manual/Usage/ClamdProtocol.html).
- [ClamAV 1.5.3 sample configuration](https://raw.githubusercontent.com/Cisco-Talos/clamav/clamav-1.5.3/etc/clamd.conf.sample).

## Cleanup and Formal Invariance

All owned containers/private configuration directories were removed.
Evidence files and manifest are frozen mode 0400. Before/after formal PID
remained 72572, health UP, command SHA-256
`783638c9c7e0af386ecb7699e858f1f75738a4742fab8c39d3a79697a9357341`.
The formal ClamAV container ID, image and startedAt remained identical.
No formal SCAN/INSTREAM/RELOAD, database write, NAS body read, object-store
write, application switch or Worker action was performed. These narrow
fingerprints do not prove unrelated background database activity stopped.
