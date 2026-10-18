# Windows/WSL IFC Composite Worker

This image is the provider-neutral IFC conversion payload used by the Windows
BIM Worker node. It combines the independently verified IfcOpenShell analysis
stage with the THAT Open Fragments artifact stage; it does not connect to
DataHub, MySQL, MinIO, NAS, or any external network.

The image is a candidate converter only. A successful exit still produces
`CANDIDATE_UNBOUND`; the trusted host must independently validate, upload, and
bind the package before Main may publish a READY pointer.

## Fixed runtime contract

The image entry point is fixed:

```text
/opt/zhuoyu/bin/convert-ifc /input/model.ifc /output
```

The host supplies exactly four mounts:

- `/input/model.ifc`: read-only, source-object-exact IFC snapshot;
- `/input/conversion-config.json`: read-only canonical release-pinned config;
- `/input/model-id`: read-only `bimmodel_<64 lowercase hex>` handle;
- `/output`: empty writable attempt directory.

`model-id` is deliberately not part of `conversion-config.json`. The config is
global and release-pinned, while the model handle is attempt-specific. The
trusted Windows/WSL helper must freeze `SourceDescriptor.ModelHandle` in the
attempt marker and mount that exact marker-bound value as `/input/model-id`.

The container writes only `/output` and its private temporary directory under
that output mount. The host still runs it with a read-only root filesystem,
`--network=none`, all capabilities dropped, `no-new-privileges`, bounded CPU,
memory, PID count, and a private `/tmp` tmpfs.

## Pipeline

1. Validate canonical config and the opaque model handle without following
   symbolic links.
2. Run the real `zhuoyu-ifc-evidence` IfcOpenShell stage against the exact IFC.
3. Run the real Fragments 3.4.7 / web-ifc 0.0.77 candidate stage using that
   evidence and the opaque model handle.
4. Recheck source identity, config binding, converter identity, exact slots,
   sizes, SHA-256 values, and regular-file identities.
5. Hand off exactly eight artifacts plus `manifest.json`; failures remove all
   staging and partial handoff files.

The output slots are `FRAGMENTS_MODEL`, `PROPERTIES`, `RELATIONS`,
`COMPONENT_INDEX`, `MODEL_METADATA`, `QUALITY_REPORT`, `THUMBNAIL_IMAGE`, and
`PREVIEW_IMAGE`.

## Build

Build from the `workers` directory so the Dockerfile-specific ignore list can
admit only the two controlled Worker source trees and the composite entrypoint:

```bash
docker buildx build \
  --platform linux/amd64 \
  --load \
  -f windows-bim-node/composite-ifc-worker/Containerfile \
  -t zhuoyu/bim-lw-composite-ifc:candidate \
  .
```

Formal use must pin the resulting registry digest, not a mutable tag. The
canonical config's `ifcAnalysis.converter.imageDigest` must be that same exact
composite OCI digest; it is used for both stage provenance records.

## Tests

```bash
python -m pytest -q windows-bim-node/composite-ifc-worker/tests
pnpm --dir bim-fragments-worker test
pnpm --dir bim-fragments-worker typecheck
PYTHONPATH=ifc-open-shell-worker/src \
  python -m pytest -q ifc-open-shell-worker/tests
```

See [SOURCE-PROVENANCE.md](SOURCE-PROVENANCE.md) for the controlled backflow
identity and baseline evidence.
