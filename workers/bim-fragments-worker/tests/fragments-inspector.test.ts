import { describe, expect, it } from "vitest";

import { convertIfcToFragments } from "../src/fragments-converter.js";
import {
  inspectFragments,
  validateSpatialTree,
} from "../src/fragments-inspector.js";
import {
  MINIMAL_IFC,
  MINIMAL_IFC_WITH_PROPERTY_SET,
} from "./fixtures/minimal-ifc.js";

describe("inspectFragments", () => {
  it("rejects an empty spatial hierarchy as incomplete relations evidence", () => {
    expect(() => validateSpatialTree([])).toThrow(
      "spatial tree must not be empty",
    );
  });

  it("rejects duplicate or cyclic spatial local ids", () => {
    expect(() =>
      validateSpatialTree([
        {
          localId: 8,
          sourceStableId: "project-guid",
          ifcClass: "IfcProject",
          name: "Fixture",
          children: [
            {
              localId: 8,
              sourceStableId: "project-guid",
              ifcClass: "IfcProject",
              name: "Cycle",
              children: [],
            },
          ],
        },
      ])).toThrow("duplicate or cyclic spatial localId 8");
  });

  it("rejects a spatial hierarchy deeper than its validation budget", () => {
    expect(() =>
      validateSpatialTree(
        [
          {
            localId: 1,
            sourceStableId: "project-guid",
            ifcClass: "IfcProject",
            name: "Project",
            children: [
              {
                localId: 2,
                sourceStableId: "site-guid",
                ifcClass: "IfcSite",
                name: "Site",
                children: [
                  {
                    localId: 3,
                    sourceStableId: "building-guid",
                    ifcClass: "IfcBuilding",
                    name: "Building",
                    children: [],
                  },
                ],
              },
            ],
          },
        ],
        { maxDepth: 2, maxNodes: 100 },
      )).toThrow("spatial tree exceeds its depth budget");
  });

  it("rejects a spatial hierarchy larger than its node budget", () => {
    expect(() =>
      validateSpatialTree(
        [
          {
            localId: 1,
            sourceStableId: "project-guid",
            ifcClass: "IfcProject",
            name: "Project",
            children: [
              {
                localId: 2,
                sourceStableId: "site-guid",
                ifcClass: "IfcSite",
                name: "Site",
                children: [],
              },
            ],
          },
        ],
        { maxDepth: 10, maxNodes: 1 },
      )).toThrow("spatial tree exceeds its node budget");
  });

  it("rejects malformed V1 spatial nodes", () => {
    expect(() =>
      validateSpatialTree([
        {
          localId: 1,
          sourceStableId: "project-guid",
          ifcClass: "",
          name: "Project",
          children: [],
        },
      ])).toThrow("invalid spatial tree node");
  });

  it("maps every pickable local id exactly once to its IFC GlobalId", async () => {
    const bytes = await convertIfcToFragments(
      new TextEncoder().encode(MINIMAL_IFC),
      { modelId: "fixture-model" },
    );

    const inspection = inspectFragments("fixture-model", bytes);

    expect(inspection.componentIndex).toEqual({
      schemaVersion: "bim-lw-component-index/1",
      sourceSystem: "IFC_GLOBAL_ID",
      components: [
        {
          localId: 16,
          sourceStableId: "1YvctVUK5A9uCtEqgw4Gxb",
          ifcClass: "IfcBuildingElementProxy",
        },
      ],
    });
    expect(inspection.componentCoverage).toEqual({
      complete: true,
      expectedGeometryComponents: 1,
      mappedGeometryComponents: 1,
    });
  });

  it("exports queryable component attributes using the frozen properties shape", async () => {
    const bytes = await convertIfcToFragments(
      new TextEncoder().encode(MINIMAL_IFC),
      { modelId: "fixture-model" },
    );

    const inspection = inspectFragments("fixture-model", bytes);

    expect(inspection.properties).toEqual({
      schemaVersion: "bim-lw-properties/1",
      records: [
        {
          localId: 16,
          sourceStableId: "1YvctVUK5A9uCtEqgw4Gxb",
          attributes: {
            Name: "Fixture Cube",
            PredefinedType: "ELEMENT",
          },
          propertySets: [],
        },
      ],
    });
  });

  it("exports IFC property sets with their member properties", async () => {
    const bytes = await convertIfcToFragments(
      new TextEncoder().encode(MINIMAL_IFC_WITH_PROPERTY_SET),
      { modelId: "fixture-model-with-properties" },
    );

    const inspection = inspectFragments(
      "fixture-model-with-properties",
      bytes,
    );

    expect(inspection.properties.records[0]?.propertySets).toEqual([
      expect.objectContaining({
        localId: 19,
        name: "Pset_Fixture",
        properties: [
          expect.objectContaining({
            localId: 18,
            name: "FireRating",
            value: "2h",
          }),
        ],
      }),
    ]);
  });

  it("keeps hierarchy in the spatial tree and relations between pickable components only", async () => {
    const bytes = await convertIfcToFragments(
      new TextEncoder().encode(MINIMAL_IFC),
      { modelId: "fixture-model" },
    );

    const inspection = inspectFragments("fixture-model", bytes);

    expect(inspection.relations.schemaVersion).toBe("bim-lw-relations/1");
    expect(inspection.relations.spatialTree).toEqual([
      expect.objectContaining({
        localId: 8,
        sourceStableId: "0YvctVUK5A9uCtEqgw4Gxa",
        ifcClass: "IfcProject",
        children: [
          expect.objectContaining({
            localId: 16,
            sourceStableId: "1YvctVUK5A9uCtEqgw4Gxb",
            ifcClass: "IfcBuildingElementProxy",
          }),
        ],
      }),
    ]);
    const pickable = new Set(
      inspection.componentIndex.components.map((component) => component.localId),
    );
    for (const relation of inspection.relations.relations) {
      expect(pickable.has(relation.fromLocalId)).toBe(true);
      expect(relation.toLocalIds.every((localId) => pickable.has(localId))).toBe(
        true,
      );
    }
    expect(inspection.relations.relations).toEqual([]);
  });

  it("normalizes an empty IFC spatial Name to null", async () => {
    const bytes = await convertIfcToFragments(
      new TextEncoder().encode(
        MINIMAL_IFC.replace("'Fixture Project'", "''"),
      ),
      { modelId: "fixture-model-empty-project-name" },
    );

    const inspection = inspectFragments(
      "fixture-model-empty-project-name",
      bytes,
    );

    expect(inspection.relations.spatialTree[0]?.name).toBeNull();
  });

  it("computes model bounds from transformed Fragments surface geometry", async () => {
    const bytes = await convertIfcToFragments(
      new TextEncoder().encode(MINIMAL_IFC),
      { modelId: "fixture-model" },
    );

    const inspection = inspectFragments("fixture-model", bytes);

    expect(inspection.modelMetadata).toEqual({
      schemaVersion: "bim-lw-model-metadata/1",
      ifcSchema: "IFC4",
      lengthUnit: "METRE",
      componentCount: 1,
      geometricComponentCount: 1,
      triangleCount: 12,
      bounds: {
        minimum: [0, -3, -1],
        maximum: [2, 0, 0],
      },
      coordinateReference: {
        ifcSchema: "IFC4",
        unitMetersPerUnit: 1,
        fragmentCoordinates: [1, -3, -0.5, 1, 0, 0, 0, 1, 0],
        buildings: [],
        storeys: [],
      },
    });
  });
});
