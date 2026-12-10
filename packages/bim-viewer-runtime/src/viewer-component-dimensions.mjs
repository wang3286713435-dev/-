import {Box3,Matrix4,Vector3} from 'three';

const units=new Map([
  ['m',{symbol:'m',factor:1}],['METRE',{symbol:'m',factor:1}],['METER',{symbol:'m',factor:1}],
  ['mm',{symbol:'mm',factor:.001}],['MILLI_METRE',{symbol:'mm',factor:.001}],['MILLIMETRE',{symbol:'mm',factor:.001}],
  ['cm',{symbol:'cm',factor:.01}],['CENTI_METRE',{symbol:'cm',factor:.01}],
  ['ft',{symbol:'ft',factor:.3048}],['FOOT',{symbol:'ft',factor:.3048}],['in',{symbol:'in',factor:.0254}],
]);
const number=value=>Number(value.toPrecision(6)).toString();

/** A design parameter is never silently assigned to an unrelated geometric axis.
 * IFC project units apply only to length fields from that IFC's detail payload.
 * A missing final geometry unit cannot be inferred from a matching number. */
export function buildComponentDimensionLabels({bounds,unit,detail,metadata}={}) {
  if(!unit||!Number.isFinite(unit.metersPerUnit)||unit.metersPerUnit<=0)return null;
  const inherited=/^IFC[24]/.test(metadata?.ifcSchema??'')?units.get(metadata?.lengthUnit):null;
  const candidates=[],seen=new Set();
  for(const group of detail?.groups??[])for(const item of group.items??[]){
    if(!/^(length|width|height|depth|长度|宽度|高度|深度)$/i.test(item.name??''))continue;
    const value=typeof item.value==='number'?item.value:typeof item.value==='string'&&item.value.trim()!==''?Number(item.value):NaN;
    const fieldUnit=item.unit?units.get(item.unit):inherited;
    if(!Number.isFinite(value)||value<=0||!fieldUnit)continue;
    const key=JSON.stringify([item.name,value,fieldUnit.symbol]);if(seen.has(key))continue;seen.add(key);
    candidates.push({name:item.name,value,unit:fieldUnit,meters:value*fieldUnit.factor,group:group.name});
  }
  const frame=bounds.frame??new Matrix4().toArray(),axes={},used=new Set();
  for(const [index,axis]of ['x','y','z'].entries()){
    const scale=Math.hypot(frame[index*4],frame[index*4+1],frame[index*4+2]);
    const meters=(bounds.max[index]-bounds.min[index])*scale*unit.metersPerUnit;
    const matches=candidates.map(candidate=>({candidate,error:Math.abs(candidate.meters-meters)/Math.max(meters,1e-12)}))
      .filter(match=>match.error<=.01&&!used.has(match.candidate)).sort((a,b)=>a.error-b.error);
    if(matches.length){const match=matches[0].candidate;used.add(match);
      axes[axis]=`${match.name} ${number(match.value)} ${match.unit.symbol}`;}
  }
  const conflicts=candidates.filter(candidate=>!used.has(candidate)
    &&!Object.values(axes).includes(`${candidate.name} ${number(candidate.value)} ${candidate.unit.symbol}`));
  const note=conflicts.length?`源属性 ${conflicts.slice(0,4).map(field=>`${field.name} ${number(field.value)} ${field.unit.symbol}`).join('、')} 与当前几何范围不同`:'属性值已与当前几何核对';
  return Object.keys(axes).length||conflicts.length?{axes,note}:null;
}

/** Exact, un-exploded geometry in the first actual component part's frame.
 * The frame is affine (including converter scale), never a camera/world AABB.
 * Locator bounds remain a separate cheap operation. No geometry is mutated. */
export async function readComponentDimensionBounds({model,localIds,geometryLocalIds,signal,
  maxLocalIds=256,maxVertices=2_000_000,isCurrent=()=>true}={}) {
  const check=()=>{signal?.throwIfAborted();if(!isCurrent())throw new Error('构件已变化，请重新选择');};
  if(!model?.getItemsGeometry||!Array.isArray(localIds)||!localIds.length||localIds.length>maxLocalIds
    ||new Set(localIds).size!==localIds.length||localIds.some(id=>!Number.isSafeInteger(id)||id<=0||!geometryLocalIds?.has(id)))throw new Error('所选构件超出尺寸读取范围');
  check();model.object.updateWorldMatrix(true,false);
  const objectMatrix=model.object.matrixWorld.clone();
  const rows=await model.getItemsGeometry(localIds,0);check();
  if(!Array.isArray(rows)||rows.length!==localIds.length)throw new Error('构件实体几何不完整');
  let frame=null,inverse=null,vertices=0;const box=new Box3(),point=new Vector3();
  for(const [index,parts]of rows.entries()) {
    if(!Array.isArray(parts)||!parts.length)throw new Error('构件缺少实体几何');
    for(const part of parts) {
      check();
      if(part.localId!==localIds[index]||!part.positions?.length||part.positions.length%3
        ||!part.transform?.elements||part.transform.elements.length!==16)throw new Error('构件几何身份或变换无效');
      vertices+=part.positions.length/3;if(vertices>maxVertices)throw new Error('所选构件实体过大，无法生成完整尺寸');
      const world=new Matrix4().multiplyMatrices(objectMatrix,new Matrix4().fromArray(part.transform.elements));
      if(!world.elements.every(Number.isFinite)||Math.abs(world.determinant())<1e-18)throw new Error('构件几何变换无效');
      if(!frame){frame=world;inverse=frame.clone().invert();}
      const relative=new Matrix4().multiplyMatrices(inverse,world);
      for(let offset=0;offset<part.positions.length;offset+=3){
        point.fromArray(part.positions,offset).applyMatrix4(relative);
        if(!point.toArray().every(Number.isFinite))throw new Error('构件几何坐标无效');box.expandByPoint(point);
      }
    }
  }
  check();if(box.isEmpty()||box.min.equals(box.max))throw new Error('所选构件没有可用实体尺寸');
  return {min:box.min.toArray(),max:box.max.toArray(),frame:frame.toArray(),source:'EXACT_COMPONENT_VERTICES',vertexCount:vertices};
}
