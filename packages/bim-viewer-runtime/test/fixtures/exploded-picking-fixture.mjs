export const identityMatrix = () => [
  1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1,
];

export function translationMatrix(x, y, z) {
  const result = identityMatrix();
  result[12] = x;
  result[13] = y;
  result[14] = z;
  return result;
}

// Two triangles form an L shape; the upper-right area is inside its AABB
// but contains no triangle. IDs are deliberately unrelated to tile IDs.
export function lShapedMesh() {
  return {
    localId: 101,
    sampleId: 12,
    representationId: 120,
    positions: new Float64Array([
      0, 0, 0, 2, 0, 0, 0, 1, 0,
      0, 0, 0, 1, 0, 0, 0, 2, 0,
    ]),
    indices: new Uint16Array([0, 1, 2, 3, 4, 5]),
    transform: { elements: identityMatrix() },
  };
}

export const downwardRay = (x, y, z = 10) => ({
  origin: [x, y, z], direction: [0, 0, -1],
});

export async function createRealSdkGeometryFixture({ multipleParts = false, dimensions = [2,1,3], millimetres = false } = {}) {
  if(!Array.isArray(dimensions) || dimensions.length!==3 || dimensions.some(x=>!Number.isFinite(x)||x<=0))throw new Error('Invalid fixture dimensions');
  // Resolves the independently pinned runtime test dependency; never installs, patches,
  // or silently substitutes a fake SDK. Local synthetic IFC, no business file.
  const { createRequire } = await import('node:module');
  const { dirname, sep } = await import('node:path');
  const consumerRequire = createRequire(new URL(
    '../../package.json', import.meta.url,
  ));
  const sdkPath = consumerRequire.resolve('@thatopen/fragments');
  const sdk = consumerRequire('@thatopen/fragments');
  const sdkRequire = createRequire(sdkPath);
  const wasmPath = sdkRequire.resolve('web-ifc/web-ifc-node.wasm');
  const importer = new sdk.IfcImporter();
  importer.wasm = { path: dirname(wasmPath) + sep, absolute: true };
  let ifc = `ISO-10303-21;
HEADER;
FILE_DESCRIPTION(('ViewDefinition [CoordinationView]'),'2;1');
FILE_NAME('vci2-fixture.ifc','2026-10-30T00:00:00',('Fixture'),('Fixture'),'VCI2','VCI2','');
FILE_SCHEMA(('IFC4'));
ENDSEC;
DATA;
#1=IFCSIUNIT(*,.LENGTHUNIT.,${millimetres ? '.MILLI.' : '$'},.METRE.);
#2=IFCUNITASSIGNMENT((#1));
#3=IFCCARTESIANPOINT((0.,0.,0.));
#4=IFCDIRECTION((0.,0.,1.));
#5=IFCDIRECTION((1.,0.,0.));
#6=IFCAXIS2PLACEMENT3D(#3,#4,#5);
#7=IFCGEOMETRICREPRESENTATIONCONTEXT($,'Model',3,1.E-05,#6,$);
#8=IFCPROJECT('0YvctVUK5A9uCtEqgw4Gxa',$,'VCI2 Fixture',$,$,$,$,(#7),#2);
#9=IFCLOCALPLACEMENT($,#6);
#10=IFCCARTESIANPOINT((0.,0.));
#11=IFCAXIS2PLACEMENT2D(#10,$);
#12=IFCRECTANGLEPROFILEDEF(.AREA.,$,#11,${Number(dimensions[0]).toExponential()},${Number(dimensions[1]).toExponential()});
#13=IFCEXTRUDEDAREASOLID(#12,#6,#4,${Number(dimensions[2]).toExponential()});
#14=IFCSHAPEREPRESENTATION(#7,'Body','SweptSolid',(#13));
#15=IFCPRODUCTDEFINITIONSHAPE($,$,(#14));
#16=IFCBUILDINGELEMENTPROXY('1YvctVUK5A9uCtEqgw4Gxb',$,'Fixture A',$,$,#9,#15,$,.ELEMENT.);
#17=IFCRELAGGREGATES('2YvctVUK5A9uCtEqgw4Gxc',$,$,$,#8,(#16));
ENDSEC;
END-ISO-10303-21;`;
  if (multipleParts) {
    ifc = ifc.replace("#14=IFCSHAPEREPRESENTATION(#7,'Body','SweptSolid',(#13));",
      "#14=IFCSHAPEREPRESENTATION(#7,'Body','SweptSolid',(#13,#23));")
      .replace("#17=IFCRELAGGREGATES('2YvctVUK5A9uCtEqgw4Gxc',$,$,$,#8,(#16));", `
#17=IFCRELAGGREGATES('2YvctVUK5A9uCtEqgw4Gxc',$,$,$,#8,(#16,#27));
#20=IFCCARTESIANPOINT((100.,0.,0.));
#21=IFCAXIS2PLACEMENT3D(#20,#4,#5);
#23=IFCEXTRUDEDAREASOLID(#12,#21,#4,3.);
#24=IFCCARTESIANPOINT((4.,0.,0.));
#25=IFCAXIS2PLACEMENT3D(#24,#4,#5);
#26=IFCLOCALPLACEMENT($,#25);
#27=IFCBUILDINGELEMENTPROXY('3YvctVUK5A9uCtEqgw4Gxd',$,'Fixture B',$,$,#26,#28,$,.ELEMENT.);
#28=IFCPRODUCTDEFINITIONSHAPE($,$,(#29));
#29=IFCSHAPEREPRESENTATION(#7,'Body','SweptSolid',(#35));
#30=IFCCOLOURRGB($,0.2,0.4,0.9);
#31=IFCSURFACESTYLERENDERING(#30,0.,$,$,$,$,$,$,.NOTDEFINED.);
#32=IFCSURFACESTYLE('Second sample blue',.BOTH.,(#31));
#33=IFCPRESENTATIONSTYLEASSIGNMENT((#32));
#34=IFCSTYLEDITEM(#23,(#33),$);
#35=IFCEXTRUDEDAREASOLID(#38,#6,#4,2.5);
#36=IFCCARTESIANPOINT((0.,0.));
#37=IFCAXIS2PLACEMENT2D(#36,$);
#38=IFCRECTANGLEPROFILEDEF(.AREA.,$,#37,1.5,1.25);`);
  }
  const bytes = await importer.process({
    id: 'vci2-public-sdk-fixture', raw: false,
    bytes: new TextEncoder().encode(ifc),
  });
  const model = new sdk.SingleThreadedFragmentsModel('vci2-fixture', bytes);
  return { model, bytes, sdkPath, three: consumerRequire('three'), rawIfcBytes: new TextEncoder().encode(ifc) };
}
