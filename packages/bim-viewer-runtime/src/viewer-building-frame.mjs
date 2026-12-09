// Explicit, source-bound building frames. Never derive placement from boxes,
// filenames, source IDs or unverified map-conversion metadata.
const digest=v=>typeof v==='string'&&/^[a-f0-9]{64}$/.test(v);
const guid=v=>typeof v==='string'&&/^[0-3][0-9A-Za-z_$]{21}$/.test(v);
const fail=()=>{throw new Error('建筑参考系证据不一致或包含未支持的旋转/缩放，已停止叠合');};
const building=value=>{
 const m=value?.matrixMeters;if(!guid(value?.globalId)||!Array.isArray(m)||m.length!==16||!m.every(Number.isFinite))fail();
 for(let i=0;i<16;i++)if([3,7,11].includes(i)){if(Math.abs(m[i])>1e6)fail();}else if(Math.abs(m[i]-([0,5,10,15].includes(i)?1:0))>1e-10)fail();
 return Object.freeze({globalId:value.globalId,matrixMeters:Object.freeze([...m])});
};
function normalized(frame,binding){
 if(frame?.schemaVersion!=='viewer-building-frame/1'||frame.evidence!=='SOURCE_IFC_BUILDING_PLACEMENT'||frame.axisConvention!=='IFC_Z_UP_TO_VIEWER_Y_UP'
  ||!['sourceSha256','fragmentSha256','referenceSourceSha256','auditSha256'].every(k=>digest(frame[k]))
  ||binding&&(frame.sourceSha256!==binding.sourceSha256||frame.fragmentSha256!==binding.fragmentSha256))fail();
 return Object.freeze({...frame,sourceBuilding:building(frame.sourceBuilding),referenceBuilding:building(frame.referenceBuilding)});
}
export function buildingFrameTranslation(frame,binding){
 if(frame===undefined)return [0,0,0];const f=normalized(frame,binding),s=f.sourceBuilding.matrixMeters,r=f.referenceBuilding.matrixMeters;
 return [r[3]-s[3],r[11]-s[11],s[7]-r[7]].map(v=>v===0?0:v);
}
export function validateBuildingFrameSet(members){
 if(!members.some(m=>m.sourceFrame!==undefined))return undefined;
 const frames=members.map(m=>{
  if(m.geometryUnit?.metersPerUnit!==1)fail();
  return normalized(m.sourceFrame,{sourceSha256:m.sourceSha256,fragmentSha256:m.geometryUnit.fragmentSha256});
 });
 const reference=frames.find(f=>f.sourceSha256===frames[0].referenceSourceSha256);if(!reference)fail();
 for(const f of frames)if(f.referenceSourceSha256!==reference.sourceSha256||f.referenceBuilding.globalId!==reference.sourceBuilding.globalId
  ||f.referenceBuilding.matrixMeters.some((v,i)=>Math.abs(v-reference.sourceBuilding.matrixMeters[i])>1e-10))fail();
 return Object.freeze(frames);
}
