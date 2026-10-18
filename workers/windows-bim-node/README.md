# Windows BIM Worker Node

Status: `CODE_CANDIDATE / IFC_ONLY / WORKER_OFF / NOT_RELEASED`

This directory contains the Windows-side candidate that lets DataHub use one
company workstation as a controlled BIM conversion node. The current code candidate
accepts only already-objectified IFC sources. RVT/Revit support is intentionally
fail-closed and advertises zero capacity until the separate Revit Bridge is
implemented and accepted.

In plain language, the node performs this loop:

```text
DataHub grants one exact MinIO IFC version
-> Windows downloads it into one private attempt workspace
-> a restricted WSL2 helper runs the pinned IFC container
-> the helper exports eight canonical payloads plus one manifest
-> Windows uploads those exact members back through DataHub
-> DataHub publishes READY in company MinIO
-> DataHub authorizes local cleanup
-> WSL and Windows delete the attempt workspace
-> DataHub acknowledges the exact deletion evidence
-> only then is the durable local attempt finalized
```

The workstation is therefore temporary compute, not a second file server. The
source of truth and all READY artifacts remain bound to the exact DataHub/MinIO
object version.

## Assemblies and responsibilities

- `Zhuoyu.Bim.WorkerNode.Protocol.V1` owns strict versioned wire DTOs.
- `Zhuoyu.Bim.WorkerNode.Core` owns claim fencing, exact source transfer,
  multipart upload, publication polling, cleanup authorization, crash-safe
  state and restart recovery.
- `Zhuoyu.Bim.WorkerNode.WindowsService` is a real .NET 8 Windows Service host.
  It probes capabilities, registers and heartbeats, claims one attempt at a
  time, applies resource slots, contains child processes in a Windows Job
  Object, talks to the restricted WSL helper, and drains through DataHub before
  shutdown.
- `wsl/ifc_helper.py` is the bounded JSON-frame helper used inside the dedicated
  WSL2 distribution. It never receives DataHub or MinIO credentials.

## Code-level security and recovery constraints

The guarantees in this section are enforced by code and automated tests. They
are not evidence that NTFS ACLs, DPAPI, Job Objects, mTLS or crash recovery have
already passed on the target Windows workstation; those remain Gate W1/W2
acceptance items.

Every command is bound to an opaque node, job and attempt identity, a positive
lease epoch, a fencing-token digest, the exact source handle/binding/SHA-256,
and the canonical configuration digest. A stale lease, another project/model
source or another workspace cannot advance or delete the attempt.

The Windows service uses:

- Windows certificate-store mTLS for DataHub calls;
- DPAPI-protected local state with integrity proofs;
- local NTFS paths only, protected by the configured Windows Service SID;
- inheritance-disabled exclusive ACLs for attempt and host-state files;
- rejection of UNC paths, symlinks, junctions and other reparse points;
- write-through temporary files and same-directory atomic replacement;
- a kill-on-close Windows Job Object for the WSL child process;
- a release-pinned helper digest, container image and canonical config;
- fixed resource slots and a minimum free-resource floor;
- fail-closed exit code `78` on fatal service failures, without logging raw
  exception messages or secrets.

Cleanup is a two-phase durable protocol. The host first keeps its DPAPI state
after WSL deletion and records DataHub's stable acknowledgement digest. Core
then persists `COMPLETED`. Only after both facts can be re-read does the host
remove its final state file. A crash in any gap is recovered on restart. Failed
or cancelled attempts also persist complete terminal cleanup evidence before
they can become `COMPLETED`.

Container launch is separately two-phase. The first WSL call only creates and
full-inspects the restricted container. Windows persists the exact container
spec and immutable container-ID digests in DPAPI state, then makes a second
proof-bound call that is allowed to start it. A non-root FD keeper holds the
exact source, canonical config and output-directory descriptors until that
second call has revalidated their process, inode/device, digest and mount
identity. If power is lost between the two calls, recovery either resumes the
same proved container or safely removes the still-unstarted container. A
caller without the exact proof can never stop or adopt a running workload.

The startup probe verifies the complete configured `repo@sha256:...` against
Docker's `RepoDigests` array. It does not compare the repository manifest
digest with Docker's different config image ID.

Drain is single-flight: concurrent stop requests share one platform drain
operation, caller cancellation does not cancel that operation, and runtime
disposal waits for the bounded shared result.

## Deliberate release boundary

This candidate does **not** prove a real Windows conversion yet. Gate W0 found
that the workstation hardware is sufficient for concurrency 1. The target now
has WSL2, a restricted rootless container runtime, mTLS and key-only SSH. The
company-local work drive is intentionally unencrypted under the owner's
2026-08-10 risk acceptance; this is permitted only when configuration carries
the explicit `riskaccept_...` identifier. The default remains fail-closed for
every other node. Service installation, signed enabled configuration and the
real IFC package lifecycle still require candidate acceptance.

Until those gates are completed:

- `MaxRvtSlots` must be `0` and `REVIT_BRIDGE` is never advertised;
- no Worker or Retry feature switch may be enabled;
- no formal IFC job may be claimed;
- no result may be described as Windows W1/W2 end-to-end acceptance;
- MainAgent retains ownership of main integration, migration and release.

Known non-blocking code-audit items remain tracked for the Windows gate: the
startup probe does not separately preflight the WSL default UID (the helper
still rejects root at execution), the release-boundary project does not yet
inspect the Windows Service assembly, and recursive NTFS cleanup still needs
native junction-race stress testing. These do not authorize Worker enablement.

See [TDD-EVIDENCE.md](TDD-EVIDENCE.md) for automated evidence and
[the W0 report](../../handoff/windows-bim-worker/windows-w0-capability-report-2026-08-08.md)
for the remaining workstation preparation gates.
