# TDD Evidence

Date: 2026-08-08 (Asia/Shanghai)

Scope: `workers/windows-bim-node/**` only. No backend or documentation outside
this directory was modified.

The Mac host did not have a `dotnet` executable (`zsh: command not found:
dotnet`). Tests and builds therefore used the official
`mcr.microsoft.com/dotnet/sdk:8.0` container. The observed SDK path was
`/usr/share/dotnet/sdk/8.0.423`. A persistent Docker volume held only the NuGet
cache between disposable containers.

## Harness corrections not counted as Red

Two bootstrap failures were rejected as invalid TDD evidence:

1. `CS0246 FactAttribute/Fact` because the test file initially omitted
   `using Xunit;`.
2. Missing NuGet metadata after a disposable container was rerun with
   `--no-restore`; subsequent runs mounted the persistent
   `zhuoyu-bim-node-nuget` volume.

Neither failure concerned production behavior. Production code was still empty
when the first valid Red was obtained.

## Incremental Red -> Green cycles

Each row represents one newly added test, its observed failing signal before
the implementation change, and the immediately following full-suite result.

| # | Test behavior | Valid Red signal | Green result |
|---:|---|---|---:|
| 1 | required lifecycle states | `CS0103/CS0246`: `AttemptState` missing | 1/1 |
| 2 | claim binds node, attempt, lease, and fence | `CS0246/CS0103`: binding, snapshot, and machine missing | 2/2 |
| 3 | ordered work pipeline reaches publication wait | `CS0117`: `Advance` missing | 3/3 |
| 4 | required phase cannot be skipped | `Assert.Throws`: no exception | 4/4 |
| 5 | another node cannot advance | `Assert.Throws`: no exception | 5/5 |
| 6 | another attempt cannot advance | `Assert.Throws`: no exception | 6/6 |
| 7 | older lease epoch cannot advance | `Assert.Throws`: no exception | 7/7 |
| 8 | stale fencing digest cannot advance | `Assert.Throws`: no exception | 8/8 |
| 9 | server READY permits cleanup then completion | `CS0117`: READY confirmation method missing | 9/9 |
| 10 | cleanup before server READY is rejected | `Assert.Throws`: no exception | 10/10 |
| 11 | READY cannot be confirmed before publication wait | `Assert.Throws`: no exception | 11/11 |
| 12 | a second claim cannot replace an active binding | `Assert.Throws`: no exception | 12/12 |
| 13 | `FAILED` is reachable and terminal | invalid transition `CLAIMED -> FAILED` | 13/13 |
| 14 | `CANCELLED` is reachable and terminal | invalid transition `CLAIMED -> CANCELLED` | 14/14 |
| 15 | lease epoch must be positive | `Assert.Throws`: no exception | 15/15 |
| 16 | fencing digest must be lowercase SHA-256 | `Assert.Throws`: no exception | 16/16 |
| 17 | a storage path cannot masquerade as node identity | `Assert.Throws`: no exception | 17/17 |
| 18 | attempt identity cannot be empty | `Assert.Throws`: no exception | 18/18 |
| 19 | record `with` cannot bypass validation | `Assert.Throws`: no exception | 19/19 |
| 20 | claim requires a non-null binding | `Assert.Throws`: no exception | 20/20 |
| 21 | advance requires a non-null binding | expected `ArgumentNullException`, got `NullReferenceException` | 21/21 |
| 22 | short `nodeId` is rejected | `Assert.Throws`: no exception | 22/22 |
| 23 | binding exposes frozen `AttemptHandle` name | `CS1061`: `AttemptHandle` missing | 23/23 |
| 24 | non-opaque attempt handles are rejected | `Assert.Throws`: no exception | 24/24 |
| 25 | READY alone cannot authorize local cleanup | `Assert.Throws`: no exception | 25/25 |
| 26 | cleanup authorization before READY is rejected | `CS0117`: cleanup authorization method missing | 26/26 |
| 27 | cleanup authorization must match the active attempt | `Assert.Throws`: no exception | 27/27 |
| 28 | repeated cleanup authorization is idempotent | returned a new snapshot | 28/28 |
| 29 | cleanup has explicit cleaning and acknowledgement states | `CS0117`: states missing | 29/29 |
| 30 | cleanup authorization carries exact publication/package identity | `CS0246`: authorization missing | 30/30 |
| 31 | READY is represented by an exact publication receipt | `CS0246`: receipt missing | 31/31 |
| 32 | READY stores that receipt in the snapshot | overload/property missing | 32/32 |
| 33 | structured cleanup authorization enters `CLEANUP_ALLOWED` | overload/property missing | 33/33 |
| 34 | cleanup authorization cannot jump directly to completion | no exception was thrown | 34/34 |
| 35 | cleanup begins only through the checked authorization | method missing | 35/35 |
| 36 | actual local cleanup result precedes acknowledgement | result type missing | 36/36 |
| 37 | only matching server acknowledgement completes | acknowledgement type missing | 37/37 |
| 38 | repeated identical authorization is idempotent | rejected from `CLEANUP_ALLOWED` | 38/38 |
| 39 | unknown local cleanup outcome is rejected | no exception was thrown | 39/39 |
| 40 | repeated identical acknowledgement is idempotent | rejected from `COMPLETED` | 40/40 |
| 41 | repeated identical local result is idempotent | rejected from acknowledgement wait | 41/41 |
| 42 | authorization errors use stable constructor parameter names | wrong parameter name casing | 42/42 |

After the cycles, enum members were refactored to the exact contract tokens
(`UNCLAIMED`, `AWAITING_PUBLICATION`, and so on), binding validation was moved
behind validating `init` accessors, and repeated test setup was extracted. The
full suite remained 19/19 after each refactor; the two subsequent null-binding
cycles brought that suite to 21/21.

Cycles 22-24 aligned the core to the frozen Java identity contract. `nodeId`
is now exactly `bimnode_` plus 64 lowercase hexadecimal characters;
`AttemptHandle` is exactly `bimattempt_` plus 64 lowercase hexadecimal
characters. The final rejection test covers a short handle, uppercase hex,
`project_505`, an URL, Windows and Unix paths, and a valid-looking handle with
a CRLF suffix. All positive node and attempt fixtures use 64-character
hexadecimal suffixes.

Cycles 25-42 split READY publication from local cleanup authorization and then
close the deletion boundary. The platform must confirm an exact publication,
issue a short-lived authorization bound to the same node, attempt, lease,
fence, package and artifact digest, receive an actual local deletion result,
and acknowledge that exact result. READY alone, an expired authorization, a
mismatched publication/package, or an unacknowledged local delete cannot enter
`COMPLETED`. Four additional regression checks cover credential redaction,
expiry-at-use, mismatched publication and mismatched cleanup evidence.

## Final commands and results

All commands ran from the repository root with the node directory mounted at
`/workspace`.

```sh
docker run --rm \
  -v zhuoyu-bim-node-nuget:/root/.nuget/packages \
  -v "$PWD/workers/windows-bim-node:/workspace" \
  -w /workspace mcr.microsoft.com/dotnet/sdk:8.0 \
  dotnet format Zhuoyu.Bim.WorkerNode.sln \
  --no-restore --verify-no-changes --verbosity minimal
```

Result: exit 0, no formatting changes required.

```sh
docker run --rm \
  -v zhuoyu-bim-node-nuget:/root/.nuget/packages \
  -v "$PWD/workers/windows-bim-node:/workspace" \
  -w /workspace mcr.microsoft.com/dotnet/sdk:8.0 \
  dotnet test Zhuoyu.Bim.WorkerNode.sln \
  --configuration Release --no-restore --nologo --verbosity minimal
```

Result: `Passed 44, Failed 0, Skipped 0` on `net8.0`.

```sh
docker run --rm \
  -v zhuoyu-bim-node-nuget:/root/.nuget/packages \
  -v "$PWD/workers/windows-bim-node:/workspace" \
  -w /workspace mcr.microsoft.com/dotnet/sdk:8.0 \
  dotnet build Zhuoyu.Bim.WorkerNode.sln \
  --configuration Release --no-restore --nologo --verbosity minimal
```

Result: `Build succeeded`, `0 Warning(s)`, `0 Error(s)`.

At this historical batch, the then-existing Protocol and Core projects targeted
ordinary `net8.0` with no Windows-specific target framework, runtime identifier,
package, or API. Later batches added the `net8.0-windows` Windows Service project;
the current production graph and test counts are recorded in the final section.
This historical result is not evidence of a running Windows worker, a service
installation, a DataHub connection, or a production release.

## Cleanup acknowledgement and durable-state hardening

The same date added a second strict Red-Green-Refactor batch for the cleanup
boundary. Valid Red signals included the missing Java-compatible
`CleanupAcknowledgementResponse`, missing request registration, missing Core
verification evidence, an unregistered locally constructed acknowledgement
incorrectly reaching `COMPLETED`, and the missing trusted-clock/CAS
orchestrator methods.

The resulting boundary now requires:

- the exact five-field Java response and echoed `bimrequest_*` ID;
- a successful `DELETED` or `ALREADY_ABSENT` response matching the sent request;
- local binding, publication, batch, artifact-set and cleanup-evidence identity;
- a non-public acknowledgement constructor;
- an injected `ITrustedClock` instead of public caller-supplied cleanup time;
- a revisioned `IAttemptSnapshotRepository` compare-and-swap before every
  cleanup transition.

Regression tests also cover missing response, server `FAILED`, wrong request
ID, mismatched publication identity, immutable first READY receipt, and two
branched writers attempting to advance revision zero concurrently.

Final Docker verification for this batch:

- Core tests: `60/60` passed.
- Protocol V1 tests: `21/21` passed.
- Full solution build: succeeded with zero warnings and zero errors.
- `dotnet format --verify-no-changes`: formatted `0 of 40` files.

These results prove the cross-platform protocol and state boundary only. They
do not prove a crash-safe Windows repository adapter, a real DataHub response,
or end-to-end cleanup on a workstation.

## Completion replay, trusted ACK, and file-CAS hardening

A third incremental batch closed the remaining restart and trust-boundary
findings. The valid Red signals were:

| # | Test behavior | Valid Red signal | Green result |
|---:|---|---|---:|
| 61 | identical server ACK replays after `COMPLETED` | verifier rejected every completed replay | 61/61 Core |
| 62 | local cleanup result retry reuses persisted completion time | retry read the throwing trusted clock | 62/62 Core |
| 63 | READY confirmation is persisted through orchestrator CAS | orchestrator method missing | 63/63 Core |
| 64 | ACK completion entry is reserved for trusted client | public method was discoverable | 64/64 Core |
| 65 | repository restarts without plaintext cleanup credential | repository/protector types missing | 65/65 Core |
| 66 | separate repository instances cannot both commit one revision | cross-instance CAS coverage missing | 66/66 Core |
| 67 | plaintext-embedding protector is rejected | unsafe protector was accepted | 67/67 Core |
| 68 | orchestrator continues from persisted revision after restart | restart continuation coverage missing | 68/68 Core |
| 69 | consistent-looking unsigned snapshot edit is rejected | edited state rehydrated successfully | 69/69 Core |
| 70 | evidence and verifier are internal trust-boundary types | types were public | 70/70 Core |
| P22 | public protocol DTOs cannot expose Core evidence conversion | both conversion methods were public | 22/22 Protocol |

One additional green regression serializes and rehydrates the complete
`COMPLETED` acknowledgement chain, including its non-public acknowledgement,
bringing the Core suite to 71 tests.

The file repository uses a per-attempt exclusive lock, revisioned CAS, a
flushed temporary file and same-directory atomic replacement. The injected
protector is mandatory: it protects the raw cleanup credential and a whole-file
integrity digest. Rehydration validates the schema, attempt identity, binding,
state/evidence relationships and protected integrity before returning a Core
snapshot. The deterministic test protector is not production code; the Windows
host must supply authenticated Windows DPAPI protection.

The trusted-response boundary is compile-time closed for this candidate:
request/response evidence, conversion helpers, verifier and completion entry
are internal. The later assembly-boundary batch below places the production
mTLS client in the same Core assembly rather than granting another production
assembly friend access. The Java golden mirror remains owned by the backend
integration batch; this work did not modify files outside
`workers/windows-bim-node/**`.

Final Docker verification for this batch:

- Core tests: `71/71` passed.
- Protocol V1 tests: `22/22` passed.
- Total: `93/93` passed, zero skipped.
- `dotnet format --verify-no-changes`: formatted `0 of 44` files.

This is still a code candidate. It does not prove DPAPI on the target Windows
account, a real mTLS DataHub response, process kill during physical disk I/O, or
an end-to-end workstation cleanup acknowledgement.

## Core-owned trusted client and Release assembly boundary

A fourth Red-Green-Refactor batch removed the third production client assembly
and made the Release trust boundary mechanically testable. The valid Red
signals included:

- Core did not reference the wire protocol while the protocol still exposed
  Core evidence conversion;
- a separate production `TrustedClient` assembly depended on signing and friend
  assembly shortcuts;
- the client could be constructed through an arbitrary HTTP factory seam;
- publication status and cleanup authorization used `GET` even though the
  frozen backend contract requires `POST` with metadata and worker binding;
- Release output had no automated reflection/file-system gate proving those
  shortcuts were absent.

At this historical batch, the production graph had exactly two assemblies.
Later batches added the third production assembly,
`Zhuoyu.Bim.WorkerNode.WindowsService`. Protocol V1 is pure
wire and has no Core reference. Core owns state, wire validation, exact source
download, canonical upload, publication/cleanup calls and conversion into
trusted state. Its only public remote-client constructor starts with
`WindowsBimWorkerClientOptions`; it loads the device certificate by exact
thumbprint from the Windows X509 store and leaves server-certificate validation
to the operating system. Release metadata has no friend assembly, signing key,
third client DLL, HTTP-handler constructor or factory interface.

The arbitrary `HttpClient` seam and test friend metadata exist only when
`WORKERNODE_TEST_BUILD` is explicitly defined. Those builds use separate
`bin/Test` and `obj/Test` outputs, so they cannot overwrite or be mistaken for
the ordinary Release Core DLL. Publication status and cleanup authorization now
each send a fresh `PublicationStatusRequest` by `POST`; tests assert the body
contains only `metadata` and `binding`, and that the echoed request and exact
attempt binding match before Core state changes.

Final Docker verification for this batch:

- Core tests: `83/83` passed.
- Protocol V1 tests: `22/22` passed.
- trusted network client tests: `26/26` passed.
- Release assembly-boundary tests: `2/2` passed.
- total: `133/133` passed, zero failed and zero skipped.
- Release solution build: succeeded with `0` warnings and `0` errors.
- Debug solution build used by formatter workspace discovery: succeeded with
  `0` warnings and `0` errors.
- `dotnet format --verify-no-changes`: exit `0`, formatted `0 of 74` files.

The formatter diagnostic reports the expected duplicate project-reference
discovery because Core is loaded once as ordinary production output and once
with the isolated `WorkerNodeTestBuild=true` property. It still loaded and
analyzed all six solution projects; both actual build configurations above are
warning-free.

This remains `CANDIDATE_ONLY / WORKER_OFF / NOT_RELEASED`. These automated
results do not prove the target Windows account can read the intended private
key, that the real DataHub certificate chain and mTLS policy accept the node, or
that download, upload, publication confirmation and authorized cleanup survive
a real network interruption. Those require a separate Windows X509Store/TLS
end-to-end run against an isolated backend.

## Windows service, WSL helper, and final P1 closure

The later batches completed the previously excluded production host while
preserving the release boundary. Red tests were observed before each behavior
was implemented. The final hardening batch specifically covered:

1. RVT is fail-closed: `MaxRvtSlots` must be zero, the node never advertises
   `REVIT_BRIDGE`, and a non-cancellation fatal service exception exits with
   code `78` while logging only its type.
2. Cleanup uses two durable phases. The WSL deletion receipt and DataHub ACK
   digest remain in DPAPI host state until Core persists `COMPLETED`; a restart
   between those writes discovers and finalizes the same attempt.
3. Host state carries the complete source/workspace identity. Discovery,
   quarantine and deletion reject another source even if its attempt handle was
   forged to match.
4. Host state uses an exclusive Windows Service SID ACL with inheritance off,
   refuses UNC and reparse paths, and writes through a unique temporary file
   followed by atomic replacement.
5. Drain is single-flight and bounded. Concurrent callers share one DataHub
   drain, a cancelled waiter does not cancel it, a failed drain may be retried,
   and disposal waits for the shared result before disposing the runtime.

Additional restart tests cover terminal failed/cancelled cleanup evidence,
stable request IDs and acknowledgement digests, replay with different server
timestamps, WSL acknowledgement replay, and a crash after Core completion but
before host finalization.

Final serial verification on 2026-08-08, at code commit `26d87d74`:

- Protocol V1: `35/35`.
- Core: `131/131`.
- Trusted client: `45/45`.
- Release boundary: `2/2`.
- Windows Service: `144/144`.
- Complete .NET solution: `357/357`, zero failed and zero skipped.
- Python WSL helper: `64` unique tests. The macOS run passed all applicable
  tests with one Linux-only `/proc` keeper test skipped; the dedicated non-root
  Linux Python 3.12 run executed and passed `64/64` with no skip.
- Unique automated-test total: `421` (`357` .NET + `64` Python).
- Release build: zero warnings and zero errors.
- `dotnet format --verify-no-changes`: exit `0`.
- `python3 -m py_compile`: exit `0`.
- `git diff --check`: exit `0`.

The final P1 closure adds a durable create-proof-start protocol. The first WSL
`run` creates and full-inspects a restricted container but does not start it.
It returns the exact container-spec and container-ID digests. Windows persists
those digests in DPAPI-protected state before a second proof-bound `run` may
start the container. A dedicated non-root FD keeper holds the exact source,
canonical config and output-directory descriptors across that boundary, and
the second run rechecks their process identity, inode/device identity, content
digests and exact container mount sources before start.

Restart and containment tests cover these crash windows:

- create succeeded before Windows persisted the proof;
- proof persisted before start;
- Docker start succeeded before the helper wrote `RUNNING` or returned;
- `status` persisted `RUNNING` or `SUCCEEDED` before Windows called `run` again;
- cancel response, quarantine response or deletion response was lost;
- a paused, running, restarting or exited proof-bound container required exact
  containment;
- a no-proof caller attempted to stop or remove a non-created container.

No-proof recovery may only remove a full-inspected, still-unstarted `created`
container. Proof-bound recovery never changes container identity, never starts
a terminal workload twice, and confirms absence after exact removal. A real
Docker check also verified that a paused container can be removed by immutable
ID with `rm --force`, whereas `stop` would return a conflict. The capability
probe now verifies the configured full `repo@sha256:...` against Docker's
`RepoDigests` JSON array; it does not confuse a config image ID with the pinned
manifest digest.

One attempted gate run incorrectly executed `dotnet test` and `dotnet build`
against the same output directory in parallel and produced one transient test
failure. It is not counted as product evidence. The final .NET result above was
rerun alone with `--maxcpucount:1` after the build process exited.

The .NET checks ran in the official `mcr.microsoft.com/dotnet/sdk:8.0`
container. The cross-language test installed Python only inside its disposable
SDK container and launched the real repository helper process; it did not use a
mock helper.

Windows-only ACL behavior remains conditionally gated by
`ZHUOYU_TEST_WINDOWS_SERVICE_SID`, because a Linux container cannot honestly
prove NTFS service-SID enforcement. The current Linux SDK run therefore does
not count as native NTFS, DPAPI, Job Object or Windows Service acceptance. This
is intentional evidence separation, not a passing Windows acceptance result.

Final status remains `CODE_CANDIDATE / IFC_ONLY / WORKER_OFF / NOT_RELEASED`.
Gate W1/W2 still require the prepared Windows workstation, real mTLS, exact
MinIO source download, restricted WSL conversion, upload/seal/READY publication,
Range re-read, crash recovery and authorized cleanup against an isolated
DataHub environment.
