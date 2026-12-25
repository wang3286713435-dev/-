package com.zhuoyu.delivery.visualization.bimlw.overlay;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

class BimOverlayAutoAlignmentServiceTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final BimOverlayAutoAlignmentService solver = new BimOverlayAutoAlignmentService();

    @Test
    void detectsSharedCoordsWhenBoundsAreCloseAndRotationMatches() throws Exception {
        var ref = mapper.readTree("""
            {
              "bounds": {"minimum": [0, 0, 0], "maximum": [60, 12, 40]},
              "coordinateReference": {
                "unitMetersPerUnit": 1.0,
                "fragmentCoordinationMatrix": [1,0,0,0, 0,1,0,0, 0,0,1,0, 0,0,0,1]
              }
            }
            """);
        var mep = mapper.readTree("""
            {
              "bounds": {"minimum": [5, 2, 5], "maximum": [55, 10, 35]},
              "coordinateReference": {
                "unitMetersPerUnit": 1.0,
                "fragmentCoordinationMatrix": [1,0,0,0, 0,1,0,0, 0,0,1,0, 0,0,0,1]
              }
            }
            """);
        var result = solver.solve(ref, mep);
        assertEquals(OverlayDtos.MODE_AUTO_SHARED_COORDS, result.alignmentMode());
        assertEquals(0d, result.autoTransform().dx());
    }

    @Test
    void recoversIfcBuildingTranslationWhenCoordinatesAreOffset() throws Exception {
        var ref = mapper.readTree("""
            {
              "bounds": {"minimum": [0, 0, 0], "maximum": [100, 15, 60]},
              "coordinateReference": {
                "buildings": [{"globalId": "0AAAAAAAAAAAAAAAAAAAAA", "matrixMeters": [1,0,0,280, 0,1,0,10, 0,0,1,5, 0,0,0,1]}]
              }
            }
            """);
        var mep = mapper.readTree("""
            {
              "bounds": {"minimum": [-280, -5, 10], "maximum": [-180, 10, 70]},
              "coordinateReference": {
                "buildings": [{"globalId": "0AAAAAAAAAAAAAAAAAAAAA", "matrixMeters": [1,0,0,0, 0,1,0,0, 0,0,1,0, 0,0,0,1]}]
              }
            }
            """);
        var result = solver.solve(ref, mep);
        assertEquals(OverlayDtos.MODE_AUTO_BUILDING_FRAME, result.alignmentMode());
        assertEquals(280d, result.autoTransform().dx(), 1e-6);
        assertEquals(5d, result.autoTransform().dy(), 1e-6);
        assertEquals(-10d, result.autoTransform().dz(), 1e-6);
    }

    @Test
    void fallsBackToNeedsManualAlignmentWhenDistanceIsHugeOrRotationDiffers() throws Exception {
        var ref = mapper.readTree("""
            {
              "bounds": {"minimum": [0, 0, 0], "maximum": [50, 10, 30]},
              "coordinateReference": {
                "fragmentCoordinationMatrix": [1,0,0,0, 0,1,0,0, 0,0,1,0, 0,0,0,1],
                "storeys": [{"name": "1F", "elevationMeters": 0.0}]
              }
            }
            """);
        var far = mapper.readTree("""
            {
              "bounds": {"minimum": [10000, 4, 20000], "maximum": [10050, 14, 20030]},
              "coordinateReference": {
                "fragmentCoordinationMatrix": [1,0,0,0, 0,1,0,0, 0,0,1,0, 0,0,0,1],
                "storeys": [{"name": "1F", "elevationMeters": 4.0}]
              }
            }
            """);
        var farResult = solver.solve(ref, far);
        assertEquals(OverlayDtos.MODE_NEEDS_MANUAL_ALIGNMENT, farResult.alignmentMode());
        assertEquals("ORIGIN_OFFSET_TOO_LARGE", farResult.diagnostic().reasonCode());
        assertNotNull(farResult.diagnostic().suggestedBringNearOffset());
        assertTrue(farResult.diagnostic().suggestedBringNearOffset()[0] < -9000d);
        assertEquals(-4.0d, farResult.diagnostic().storeyElevationDeltaMeters(), 1e-6);

        var rotated = mapper.readTree("""
            {
              "bounds": {"minimum": [0, 0, 0], "maximum": [50, 10, 30]},
              "coordinateReference": {
                "fragmentCoordinationMatrix": [0,0,1,0, 0,1,0,0, -1,0,0,0, 0,0,0,1]
              }
            }
            """);
        var rotResult = solver.solve(ref, rotated);
        assertEquals(OverlayDtos.MODE_NEEDS_MANUAL_ALIGNMENT, rotResult.alignmentMode());
        assertEquals("ROTATION_MISMATCH", rotResult.diagnostic().reasonCode());
    }
}
