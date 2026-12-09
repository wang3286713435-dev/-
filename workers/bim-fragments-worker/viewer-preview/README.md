# Mobile IFC sample preview

This entry consumes the single shared runtime at `packages/bim-viewer-runtime`. It does not contain a second renderer or read the source IFC in the browser.

## Build

```sh
cd workers/bim-fragments-worker/viewer-preview
pnpm install --frozen-lockfile --ignore-scripts
pnpm build
```

The portable result is `dist/`, including `/fragments-worker.mjs` and hashed JS/CSS/worker files. An isolated HTTP server must serve only these build files and the fixed artifact names `/assets/manifest.json`, `/assets/model.frag`, `/assets/component-index.json`, `/assets/relations.json`. It must not expose the repository or accept an arbitrary asset root from visitor input. The selected conversion directory is supplied by the operator, never by a browser URL.

The default production package entry `@zhuoyu/bim-viewer-runtime` always initializes the authenticated session/bootstrap path. This sample entry explicitly calls the same `mountViewer({ mode: 'sample' })` in source code. Query parameters and fragments cannot select sample mode.

Before assets exist the page displays a missing-output error with a retry button. Metadata is measured from the actual geometry package and parsed model; no sample component or size numbers are hardcoded.

## Checks

```sh
node --test packages/bim-viewer-runtime/test/*.test.mjs
```

Touch rules: one finger rotates; two fingers dolly and pan; a short stationary tap selects. Moving more than 8 CSS pixels, a second pointer, cancellation, or a press longer than 500 ms suppresses selection. The guard is exported as `@zhuoyu/bim-viewer-runtime/touch-guard` for other clients. Mobile pixel ratio is capped at 1.5. BFCache navigation pauses rendering and resumes it on pageshow; final unload releases controls, models, GPU resources, workers, object URLs, observers and listeners.

This is a candidate preview, not a formal READY publication or phone-device acceptance. Same-network access depends on the Mac remaining awake and the isolated HTTP service running.

## Large local sample properties

The standard `BIM_VIEW / CANDIDATE_UNBOUND` reader remains available. The actual large sample uses the separate `MAC_PREVIEW_SHARDED / LOCAL_PREVIEW_ONLY` contract with `readyForBimView=false` and `standardCandidateCompliant=false`; this does not raise the standard per-JSON artifact budget. `properties.json` is only the scalar `SUMMARY_ONLY` search summary. Every original complete component record remains in `properties/component-<positive localId>.json`. The browser checks manifest-bound byte size and SHA-256, numeric path, stable identity and local geometry identity before sending only the selected component's complete records to the existing property worker. SHA-256 uses pinned `@noble/hashes` pure JavaScript and works on LAN HTTP without WebCrypto. Selection/view changes cancel obsolete reads; no detail falls back to the summary.

The verified large sample exceeds the existing whole-model precision admission limits. Those limits remain unchanged. Expansion instead uses the SDK's public Editor to move each semantic component in DEFAULT LOD, combining slider requests over 200 ms and applying them serially. Picking is paused while updating; once ready, picking, visibility and focus use the active delta model. Zero percent reloads the original fragment and reapplies the latest selection, hidden IDs, palette and material preset. This is a display operation; it does not save an IFC or publish a model revision.

Component focus queries the active SDK model's precomputed world box for at most 256 explicitly selected visible geometry IDs, both before and after expansion. It never requests `ALL_VISIBLE` and reports `CONSERVATIVE_ITEM_BOX`, not GPU displayed precision. The public Editor internally creates a delta and can use substantial browser memory; the desktop probe is not physical-phone acceptance.
