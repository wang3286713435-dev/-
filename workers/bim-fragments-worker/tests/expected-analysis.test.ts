import { describe, expect, it } from "vitest";

import { verifyExpectedCoverage } from "../src/expected-analysis.js";

describe("verifyExpectedCoverage", () => {
  it("recovers independently mesh-classified IfcOpenShell failures only when Fragments contains them", () => {
    expect(
      verifyExpectedCoverage(
        [
          {
            localId: 16,
            sourceStableId: "wall-guid",
            ifcClass: "IfcWall",
          },
          {
            localId: 17,
            sourceStableId: "covering-guid",
            ifcClass: "IfcCovering",
          },
        ],
        {
          geometricComponentIds: ["wall-guid"],
          geometryFailureIds: ["covering-guid"],
          components: [
            {
              sourceStableId: "wall-guid",
              ifcClass: "IfcWall",
            },
            {
              sourceStableId: "covering-guid",
              ifcClass: "IfcCovering",
            },
          ],
        },
      ),
    ).toMatchObject({
      complete: true,
      verificationMode: "IFCOPENSHELL_PLUS_FRAGMENTS_RECOVERY_V1",
      ifcOpenShellGeometryComplete: false,
      recoveredGeometryComponents: 1,
      recoveredGeometryComponentIds: ["covering-guid"],
      expectedGeometryComponents: 2,
      mappedGeometryComponents: 2,
    });
  });

  it("excludes only independently evidenced IFC opening void features", () => {
    expect(
      verifyExpectedCoverage(
        [
          {
            localId: 16,
            sourceStableId: "wall-guid",
            ifcClass: "IfcWall",
          },
        ],
        {
          geometricComponentIds: ["wall-guid", "opening-guid"],
          components: [
            {
              sourceStableId: "wall-guid",
              ifcClass: "IfcWall",
            },
            {
              sourceStableId: "opening-guid",
              ifcClass: "IfcOpeningElement",
            },
          ],
        },
      ),
    ).toEqual({
      evidenceSource: "IFCOPENSHELL",
      verificationMode: "IFCOPENSHELL_V1",
      ifcOpenShellGeometryComplete: true,
      recoveredGeometryComponents: 0,
      recoveredGeometryComponentIds: [],
      sourceGeometryComponents: 2,
      expectedGeometryComponents: 1,
      mappedGeometryComponents: 1,
      excludedNonPickableComponents: 1,
      exclusionPolicy: "IFC_VOID_FEATURES_V1",
      excludedComponents: [
        {
          sourceStableId: "opening-guid",
          ifcClass: "IfcOpeningElement",
          reason: "VOID_SUBTRACTION_FEATURE",
        },
      ],
      complete: true,
    });
  });

  it("fails closed when Fragments omits an IfcOpenShell geometry GlobalId", () => {
    expect(() =>
      verifyExpectedCoverage(
        [
          {
            localId: 16,
            sourceStableId: "1YvctVUK5A9uCtEqgw4Gxb",
            ifcClass: "IfcBuildingElementProxy",
          },
        ],
        {
          geometricComponentIds: [
            "1YvctVUK5A9uCtEqgw4Gxb",
            "5YvctVUK5A9uCtEqgw4Gxf",
          ],
          components: [
            {
              sourceStableId: "1YvctVUK5A9uCtEqgw4Gxb",
              ifcClass: "IfcBuildingElementProxy",
            },
            {
              sourceStableId: "5YvctVUK5A9uCtEqgw4Gxf",
              ifcClass: "IfcWall",
            },
          ],
        },
      ),
    ).toThrow("Fragments coverage mismatch");
  });

  it("fails closed when the IFC class differs for the same GlobalId", () => {
    expect(() =>
      verifyExpectedCoverage(
        [
          {
            localId: 16,
            sourceStableId: "1YvctVUK5A9uCtEqgw4Gxb",
            ifcClass: "IfcSlab",
          },
        ],
        {
          geometricComponentIds: ["1YvctVUK5A9uCtEqgw4Gxb"],
          components: [
            {
              sourceStableId: "1YvctVUK5A9uCtEqgw4Gxb",
              ifcClass: "IfcWall",
            },
          ],
        },
      ),
    ).toThrow("IFC class mismatch");
  });

  it("fails closed when two Fragments components share one localId", () => {
    expect(() =>
      verifyExpectedCoverage(
        [
          {
            localId: 16,
            sourceStableId: "wall-guid",
            ifcClass: "IfcWall",
          },
          {
            localId: 16,
            sourceStableId: "covering-guid",
            ifcClass: "IfcCovering",
          },
        ],
        {
          geometricComponentIds: ["wall-guid"],
          geometryFailureIds: ["covering-guid"],
          components: [
            {
              sourceStableId: "wall-guid",
              ifcClass: "IfcWall",
            },
            {
              sourceStableId: "covering-guid",
              ifcClass: "IfcCovering",
            },
          ],
        },
      ),
    ).toThrow("duplicate localId");
  });

  it("fails closed when Fragments omits one declared recovery ID", () => {
    expect(() =>
      verifyExpectedCoverage(
        [
          {
            localId: 16,
            sourceStableId: "wall-guid",
            ifcClass: "IfcWall",
          },
        ],
        {
          geometricComponentIds: ["wall-guid"],
          geometryFailureIds: ["covering-guid"],
          components: [
            {
              sourceStableId: "wall-guid",
              ifcClass: "IfcWall",
            },
            {
              sourceStableId: "covering-guid",
              ifcClass: "IfcCovering",
            },
          ],
        },
      ),
    ).toThrow("Fragments coverage mismatch");
  });

  it("fails closed when a recovery ID is absent from the IFC component index", () => {
    expect(() =>
      verifyExpectedCoverage(
        [
          {
            localId: 16,
            sourceStableId: "wall-guid",
            ifcClass: "IfcWall",
          },
        ],
        {
          geometricComponentIds: ["wall-guid"],
          geometryFailureIds: ["missing-covering-guid"],
          components: [
            {
              sourceStableId: "wall-guid",
              ifcClass: "IfcWall",
            },
          ],
        },
      ),
    ).toThrow("geometry ids are absent from its component index");
  });
});
