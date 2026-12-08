# BIM Fragments Candidate Worker

> Controlled backflow source: Git commit
> `526c9e2c8d06d9dcc911981295495c8bd9abcda8`. The Windows/WSL composition
> record is maintained in
> `../windows-bim-node/composite-ifc-worker/SOURCE-PROVENANCE.md`.

This worker converts one already-verified private IFC snapshot into the frozen
`BIM_VIEW` candidate package. It is deliberately offline:

- no Main, MySQL, MinIO, HTTP, or cloud service access;
- no publication or revision binding;
- no `READY` claim;
- no overwrite of an existing output directory.

Every successful package remains:

```text
publicationState = CANDIDATE_UNBOUND
readyForBimView = false
```

## Runtime

- Node.js 20.11 or newer
- pnpm 10.11.1
- `@thatopen/fragments` 3.4.7
- `web-ifc` 0.0.77

Dependencies are pinned exactly in `package.json` and `pnpm-lock.yaml`.

## Candidate command

The IFC input and all three IfcOpenShell evidence files must be regular,
non-symlink files. They are opened with `O_NOFOLLOW`, checked against byte
budgets before allocation, and their device/inode/size identity is rechecked
after reading.

```bash
pnpm candidate \
  --input /private/path/model.ifc \
  --evidence /private/path/ifcopenshell-evidence \
  --output /private/tmp/bim-lw-fragments-candidate-001/artifact-set \
  --worker-build-id sha256:<exact-OCI-image-digest> \
  --ifc-image-digest sha256:<exact-IfcOpenShell-OCI-image-digest> \
  --model-id MODEL-001
```

`--output` must not exist. Publishing uses a sibling lock plus staging
directory and one atomic rename.

The Mac worker passes `--properties-encoding compact` to write the complete
property table without indentation. The manifest records this choice as
`COMPACT_SORTED_V1` in the conversion configuration. Omitting the option
preserves the original encoding and configuration hash.

## Fixed output

The output directory contains exactly:

```text
model.frag
properties.json
relations.json
component-index.json
model-metadata.json
quality-report.json
thumbnail.png
preview.png
manifest.json
```

The two PNG files are rendered from actual Fragments triangle surfaces.
`preview.png` is 1600×900; `thumbnail.png` is 512×512.

The independent IfcOpenShell evidence must match the IFC byte checksum and
size. Every Fragments pickable component must then match the independent
geometric `GlobalId` set and its normalized IFC class exactly. Spatial
relations must have a non-empty, unique, acyclic, budget-bounded V1 tree.
If the source IFC does not assign every pickable component into that hierarchy,
geometry can still pass, but `quality-report.json` records the assigned and
unassigned counts, sets `assignmentComplete=false`, and emits
`UNASSIGNED_SPATIAL_COMPONENTS`.

`workerBuildId` is never a mutable package version or invented Git SHA. The
restricted platform launcher derives it from the exact digest-pinned OCI image,
passes the same `sha256:<64 lowercase hex>` value to the offline CLI, and
rechecks that value before any candidate payload is staged.
`ifcImageDigest` similarly binds the upstream IfcOpenShell evidence stage to
the exact OCI image recorded on the attempt; it is included in the canonical
cross-language config hash.

## Validation

```bash
pnpm test
pnpm typecheck
pnpm build
```

Passing this worker only creates an independently checkable unbound candidate.
A separate validator and browser Viewer acceptance must pass before a Main
agent may bind the package to a real model revision or publish it.

## Isolated Viewer acceptance

`viewer-preview/` is the browser acceptance harness for a generated
`model.frag` plus its matching `component-index.json` and `relations.json`. It
classifies actual pickable IFC geometry into the approved engineering palette,
resolves a pick to the complete stable IFC component identity, and applies the
locally editable vivid-yellow selection through the Fragments model's native
material state. It does not create a second highlight mesh or retain dynamic
fragment vertex buffers. Clearing selection restores every local geometry ID
to its current engineering-category color.

The relation index accepts only reciprocal `DECOMPOSES` /
`IS_DECOMPOSED_BY` pairs whose outer component is an `IfcCovering`. Those
confirmed covering components receive a bounded native material depth offset;
ordinary walls, ducts, pipes, and unconfirmed coverings are not shifted. A
missing or invalid relation file disables only this depth priority, while a
missing or invalid component index degrades selection to the picked local
geometry. Neither case blocks basic model viewing. The harness never modifies
the IFC, the artifact package, or platform data.

Prepare an untracked public mount from one candidate package, then start it:

```bash
cd workers/bim-fragments-worker
mkdir -p viewer-preview/public
ln -s /absolute/path/to/artifact-set viewer-preview/public/assets
ln -s ../../../node_modules/@thatopen/fragments/dist/Worker/worker.mjs \
  viewer-preview/public/fragments-worker.mjs
pnpm viewer:test
pnpm viewer:preview
```

The mounted package and Worker symlink are ignored by Git. A successful local
preview is still a Viewer candidate; it is not a formal `READY` publication.

The Viewer calculates its home camera from all eight model-bound corners and
the current viewport. The default is a Y-up, 45-degree downward diagonal with
a 15 percent framing margin. **Reset view** restores the saved home camera,
including its near/far planes; **Fit window** recalculates and replaces that
home camera for the current viewport. Ordinary resize, orbit, pan, and zoom do
not overwrite it.

Wheel zoom follows the cursor so an employee can move from the full-model home
view to one pointed component. During orbit/dolly changes the Viewer derives a
scale-aware near/far pair from the current camera-target distance and model
diagonal. The near plane contracts down to a bounded model-scale floor instead
of retaining the full-model clipping distance, while the far plane keeps the
model range covered. This prevents close components from being sliced by the
camera without trading the depth buffer for an unbounded zero near plane.

The old custom selection-overlay symbols are forbidden in application source
and production output. The pinned `@thatopen/fragments` vendor bundle still
contains its own dormant `getItemDrawChunks` API implementation; acceptance
therefore verifies that Viewer application source never calls that API and
that the removed `SelectionOverlayController` / `zhuoyuSelectionOverlay`
symbols are absent from the production bundle.

## Restricted Fragments probe

The probe is a separate read-only entry point used by the platform semantic
gate. It accepts only a local `.frag` snapshot, its expected SHA-256 and byte
size, an empty result directory, and the digest-pinned worker build ID. It does
not accept URLs, project/file/revision identifiers, database IDs, MinIO/NAS
coordinates, or credentials.

```bash
pnpm probe \
  --input-root /input \
  --input /input/model.frag \
  --output-root /output \
  --output /output/result.json \
  --expected-sha256 <64-lowercase-hex> \
  --expected-size <bytes> \
  --worker-build-id sha256:<64-lowercase-hex>
```

The result is created without replacement using the strict
`bim-lw-fragments-probe/1` schema. It contains the actual input digest/size,
complete and separately unique component identities, triangle count, finite
non-degenerate bounds, and a positive sensitive-metadata scan attestation.
Any failure prints only one stable error code. The platform runs this command
inside a digest-pinned, network-disabled, read-only, capability-free container
and parses the result again with an independent strict Java parser.
