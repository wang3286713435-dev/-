import { describe, expect, it, vi } from "vitest";

const identity = {
  elements: [
    1, 0, 0, 0,
    0, 1, 0, 0,
    0, 0, 1, 0,
    0, 0, 0, 1,
  ],
};

const mesh = {
  localId: 7,
  positions: Float64Array.from([
    -2, -1, 0,
    2, -1, 0,
    0, 2, 0,
    0, 0, 0,
    1.2, -1.5, 1,
    0, 0, 1,
    0, 0, 0,
    1, 1, 1,
    2, 2, 2,
  ]),
  indices: Uint32Array.from([0, 1, 2, 3, 4, 5, 6, 7, 8]),
  transform: identity,
};

vi.mock("@thatopen/fragments", () => ({
  SingleThreadedFragmentsModel: class {
    getItemsIdsWithGeometry() {
      return [7];
    }

    getItemsGeometry() {
      return [[mesh]];
    }

    dispose() {}
  },
}));

import { renderFragmentsSurfacePreview } from "../src/surface-preview.js";

describe("renderFragmentsSurfacePreview triangle evidence", () => {
  it("counts submitted edge-on and world-degenerate primitives at both resolutions", () => {
    const wide = renderFragmentsSurfacePreview(
      "edge-on-fixture",
      Uint8Array.of(1),
      { width: 320, height: 180 },
    );
    const square = renderFragmentsSurfacePreview(
      "edge-on-fixture",
      Uint8Array.of(1),
      { width: 256, height: 256 },
    );

    expect(wide.renderedTriangleCount).toBe(3);
    expect(square.renderedTriangleCount).toBe(3);
    expect(wide.visiblePixelCount).toBeGreaterThan(0);
    expect(square.visiblePixelCount).toBeGreaterThan(0);
  });
});
