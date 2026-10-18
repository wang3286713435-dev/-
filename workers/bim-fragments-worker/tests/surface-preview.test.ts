import { describe, expect, it } from "vitest";

import { convertIfcToFragments } from "../src/fragments-converter.js";
import { renderFragmentsSurfacePreview } from "../src/surface-preview.js";
import { MINIMAL_IFC } from "./fixtures/minimal-ifc.js";

describe("renderFragmentsSurfacePreview", () => {
  it("renders actual Fragments triangle surfaces into the 1600x900 preview", async () => {
    const fragments = await convertIfcToFragments(
      new TextEncoder().encode(MINIMAL_IFC),
      { modelId: "fixture-model" },
    );

    const rendered = renderFragmentsSurfacePreview(
      "fixture-model",
      fragments,
      { width: 1600, height: 900 },
    );

    expect(rendered.png.subarray(0, 8)).toEqual(
      Uint8Array.from([137, 80, 78, 71, 13, 10, 26, 10]),
    );
    expect(rendered.width).toBe(1600);
    expect(rendered.height).toBe(900);
    expect(rendered.renderedTriangleCount).toBe(12);
    expect(rendered.visiblePixelCount).toBeGreaterThan(10_000);
  });
});
