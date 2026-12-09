// Executed inside the pinned conversion image; two source units must produce metres.
import { createRequire } from 'node:module';
import { readFileSync } from 'node:fs';
import { sha256 } from './mac-native-preview-core.mjs';
import { convertIfcToFragments } from '/app/dist/src/fragments-converter.js';
import { inspectFragments } from '/app/dist/src/fragments-inspector.js';
const require=createRequire('/app/package.json');

export function unitProbeIfc(millimetres=false){
  const k=millimetres?1000:1;
  return Buffer.from(`ISO-10303-21;
HEADER;
FILE_DESCRIPTION(('ViewDefinition [CoordinationView]'),'2;1');
FILE_NAME('unit-probe.ifc','2026-11-05T00:00:00',('Local probe'),('Local probe'),'Probe','Probe','');
FILE_SCHEMA(('IFC4'));
ENDSEC;
DATA;
#1=IFCSIUNIT(*,.LENGTHUNIT.,${millimetres?'.MILLI.':'$'},.METRE.);
#2=IFCUNITASSIGNMENT((#1));
#3=IFCCARTESIANPOINT((0.,0.,0.));
#4=IFCDIRECTION((0.,0.,1.));
#5=IFCDIRECTION((1.,0.,0.));
#6=IFCAXIS2PLACEMENT3D(#3,#4,#5);
#7=IFCGEOMETRICREPRESENTATIONCONTEXT($,'Model',3,1.E-05,#6,$);
#8=IFCPROJECT('0YvctVUK5A9uCtEqgw4Gxa',$,'Unit Probe',$,$,$,$,(#7),#2);
#9=IFCLOCALPLACEMENT($,#6);
#10=IFCCARTESIANPOINT((0.,0.));
#11=IFCAXIS2PLACEMENT2D(#10,$);
#12=IFCRECTANGLEPROFILEDEF(.AREA.,$,#11,${2*k}.,${3*k}.);
#13=IFCEXTRUDEDAREASOLID(#12,#6,#4,${4*k}.);
#14=IFCSHAPEREPRESENTATION(#7,'Body','SweptSolid',(#13));
#15=IFCPRODUCTDEFINITIONSHAPE($,$,(#14));
#16=IFCBUILDINGELEMENTPROXY('1YvctVUK5A9uCtEqgw4Gxb',$,'Unit Probe Box',$,$,#9,#15,$,.ELEMENT.);
#17=IFCRELAGGREGATES('2YvctVUK5A9uCtEqgw4Gxc',$,$,$,#8,(#16));
ENDSEC;
END-ISO-10303-21;`);
}

export async function probeGeometryFrame(){
  const paths=['/app/dist/src/fragments-converter.js','/app/dist/src/fragments-inspector.js',require.resolve('@thatopen/fragments'),require.resolve('web-ifc'),require.resolve('web-ifc/web-ifc-node.wasm')];
  const codeEvidence=paths.map(path=>({path,sha256:sha256(readFileSync(path)),sizeBytes:readFileSync(path).byteLength}));
  const sdk=readFileSync(paths[2],'utf8');
  const markers=['static getUnitsFactor(ifcApi)','pos.x = x.value * unitsFactor','position[i] *= units.x'];
  if(markers.some(x=>!sdk.includes(x)))throw new Error('Pinned SI conversion code evidence not found');
  const probes=[];
  for(const millimetres of [false,true]){
    const source=unitProbeIfc(millimetres),id='bimmodel_'+sha256(source);
    const fragments=await convertIfcToFragments(source,{modelId:id});
    const inspection=inspectFragments(id,fragments),bounds=inspection.modelMetadata.bounds;
    const extents=bounds.maximum.map((v,i)=>v-bounds.minimum[i]).sort((a,b)=>a-b);
    if(extents.some((v,i)=>Math.abs(v-[2,3,4][i])>0.00001))throw new Error('Actual pinned converter SI frame probe failed: '+JSON.stringify(extents));
    probes.push({sourceLengthUnit:millimetres?'MILLI_METRE':'METRE',sourceSha256:sha256(source),fragmentSha256:sha256(fragments),
      expectedSortedExtentsMeters:[2,3,4],observedSortedExtents:extents,bounds,triangleCount:inspection.modelMetadata.triangleCount,passed:true});
  }
  return {schemaVersion:'bim-lw-converter-frame-evidence/1',symbol:'m',metersPerUnit:1,codeEvidence,
    codeMarkers:markers,actualGeometryProbes:probes,independentGeometryValidation:'NOT_COMPLETED',
    note:'Known synthetic metre/millimetre boxes verify this pinned converter frame. This is not independent source-model tessellation.'};
}
