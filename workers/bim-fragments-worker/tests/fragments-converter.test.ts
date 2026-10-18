import { SingleThreadedFragmentsModel } from "@thatopen/fragments";
import { describe, expect, it, vi } from "vitest";

import { convertIfcToFragments } from "../src/fragments-converter.js";
import { MINIMAL_IFC } from "./fixtures/minimal-ifc.js";

describe("convertIfcToFragments", () => {
  it("uses the bundled local web-ifc WASM and creates readable Fragments", async () => {
    const fetchSpy = vi.spyOn(globalThis, "fetch");

    const fragments = await convertIfcToFragments(
      new TextEncoder().encode(MINIMAL_IFC),
      { modelId: "fixture-model" },
    );

    expect(fetchSpy).not.toHaveBeenCalled();
    expect(fragments.byteLength).toBeGreaterThan(100);

    const model = new SingleThreadedFragmentsModel(
      "fixture-model",
      fragments,
    );
    expect(model.getItemsIdsWithGeometry()).toHaveLength(1);
    expect(
      model.getGuidsByLocalIds(model.getItemsIdsWithGeometry()),
    ).toEqual(["1YvctVUK5A9uCtEqgw4Gxb"]);
    model.dispose();
  }, 30_000);
});
