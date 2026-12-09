const owned=new WeakSet(),claimed=new WeakSet();
const fail=code=>{const error=new Error(code);error.code=code;throw error;};
const checkLimit=(value,name,max)=>{if(!Number.isSafeInteger(value)||value<=0||value>max)fail(`INVALID_${name}`);return value;};
const matrixOf=value=>{
  const values=Array.from(value?.elements??value??[]);
  if(values.length!==16||!values.every(Number.isFinite)||Math.max(Math.abs(values[3]),Math.abs(values[7]),Math.abs(values[11]),Math.abs(values[15]-1))>1e-12)fail('INVALID_AFFINE_TRANSFORM');
  const determinant=values[0]*(values[5]*values[10]-values[9]*values[6])-values[4]*(values[1]*values[10]-values[9]*values[2])+values[8]*(values[1]*values[6]-values[5]*values[2]);
  if(!Number.isFinite(determinant)||determinant===0)fail('SINGULAR_TRANSFORM');
  return values;
};
const multiply=(a,b)=>{
  const output=new Array(16).fill(0);
  for(let column=0;column<4;column++)for(let row=0;row<4;row++)for(let k=0;k<4;k++)output[column*4+row]+=a[k*4+row]*b[column*4+k];
  return matrixOf(output);
};
const abortable=(promise,signal)=>{
  if(!signal)return promise;
  signal.throwIfAborted();
  return new Promise((resolve,reject)=>{
    const abort=()=>reject(signal.reason??new DOMException('Cancelled','AbortError'));
    signal.addEventListener('abort',abort,{once:true});
    Promise.resolve(promise).then(value=>{signal.removeEventListener('abort',abort);resolve(value);},error=>{signal.removeEventListener('abort',abort);reject(error);});
  });
};

/** All original semantic parts, copied into one common world frame. No view mask or IFC units are applied. */
export async function readViewerSurfaceGeometry({model,localIds,geometryLocalIds,signal,isCurrent=()=>true,
  maxLocalIds=512,maxParts=4096,maxTriangles=50_000,maxBytes=48*1024*1024,yieldEveryTriangles=512,
  yieldControl=()=>new Promise(resolve=>setTimeout(resolve,0))}={}){
  checkLimit(maxLocalIds,'ID_LIMIT',50_000);checkLimit(maxParts,'PART_LIMIT',50_000);checkLimit(maxTriangles,'TRIANGLE_LIMIT',500_000);checkLimit(maxBytes,'BYTE_LIMIT',512*1024*1024);checkLimit(yieldEveryTriangles,'YIELD_INTERVAL',4096);
  const check=()=>{signal?.throwIfAborted();if(!isCurrent())fail('GEOMETRY_CHANGED');};
  if(!model?.getItemsGeometry||!model.object?.matrixWorld||!Array.isArray(localIds)||!localIds.length||localIds.length>maxLocalIds
    ||new Set(localIds).size!==localIds.length||localIds.some(id=>!Number.isSafeInteger(id)||id<=0||!geometryLocalIds?.has(id)))fail('INVALID_COMPONENT_GEOMETRY_IDS');
  check();model.object.updateWorldMatrix?.(true,false);const rootMatrix=matrixOf(model.object.matrixWorld);
  const rows=await abortable(model.getItemsGeometry([...localIds],0),signal);check();
  if(!Array.isArray(rows)||rows.length!==localIds.length)fail('INCOMPLETE_GEOMETRY_ROWS');
  const parts=[];let triangleCount=0,sourceBytes=0;
  for(let row=0;row<rows.length;row++){
    if(!Array.isArray(rows[row])||!rows[row].length)fail('MISSING_COMPONENT_GEOMETRY');
    if(parts.length+rows[row].length>maxParts)fail('PART_BUDGET');
    for(let partIndex=0;partIndex<rows[row].length;partIndex++){
      check();const part=rows[row][partIndex],positions=part?.positions,indices=part?.indices;
      if(part?.localId!==localIds[row]||!positions?.length||positions.length%3||!indices?.length||indices.length%3)fail('INVALID_COMPONENT_TRIANGLES');
      const count=indices.length/3;triangleCount+=count;
      sourceBytes+=(positions.byteLength??positions.length*8)+(indices.byteLength??indices.length*8);
      if(triangleCount>maxTriangles)fail('TRIANGLE_BUDGET');
      if(sourceBytes+triangleCount*9*8>maxBytes)fail('GEOMETRY_BYTE_BUDGET');
      parts.push({part,positions,indices,vertices:positions.length/3,count,partIndex,localId:localIds[row],matrix:multiply(rootMatrix,matrixOf(part.transform))});
      if(parts.length%128===0){check();await yieldControl();check();}
    }
  }
  const trianglePositions=new Float64Array(triangleCount*9),partRanges=[];let offset=0,processed=0;
  for(const entry of parts){
    const {positions,indices,matrix,count,vertices}=entry,start=offset/9;
    if(indices.length!==count*3||positions.length!==vertices*3)fail('GEOMETRY_BUFFER_CHANGED');
    for(let index=0;index<count*3;index++){
      const vertex=indices[index];if(!Number.isSafeInteger(vertex)||vertex<0||vertex>=vertices)fail('INVALID_TRIANGLE_INDEX');
      const base=vertex*3,x=positions[base],y=positions[base+1],z=positions[base+2];if(![x,y,z].every(Number.isFinite))fail('NONFINITE_GEOMETRY');
      const world=[matrix[0]*x+matrix[4]*y+matrix[8]*z+matrix[12],matrix[1]*x+matrix[5]*y+matrix[9]*z+matrix[13],matrix[2]*x+matrix[6]*y+matrix[10]*z+matrix[14]];
      if(!world.every(Number.isFinite))fail('NONFINITE_WORLD_GEOMETRY');trianglePositions.set(world,offset);offset+=3;
      if(index%3===2&&++processed%yieldEveryTriangles===0){check();await yieldControl();check();}
    }
    partRanges.push(Object.freeze({localId:entry.localId,partIndex:entry.partIndex,triangleStart:start,triangleCount:count}));
  }
  check();model.object.updateWorldMatrix?.(true,false);
  if(matrixOf(model.object.matrixWorld).some((value,index)=>value!==rootMatrix[index]))fail('GEOMETRY_PLACEMENT_CHANGED');
  if(offset!==trianglePositions.length)fail('INCOMPLETE_WORLD_GEOMETRY');
  const result=Object.freeze({schemaVersion:'viewer-surface-geometry/1',complete:true,trianglePositions,
    triangleCount,partCount:parts.length,localIds:Object.freeze([...localIds]),partRanges:Object.freeze(partRanges),
    diagnostics:Object.freeze({sourceLod:0,frame:'WORLD',matrixOrder:'ROOT_TIMES_PART',units:'NOT_INFERRED',sourceBytes,ownedBytes:trianglePositions.byteLength})});
  owned.add(result);return result;
}

/** Linear ownership: only buffers copied by this reader may be transferred. SDK-owned data is never detached. */
export function takeViewerSurfaceForWorker(surface){
  if(!owned.has(surface)||claimed.has(surface)||surface.trianglePositions.length!==surface.triangleCount*9)fail('SURFACE_NOT_OWNED_OR_ALREADY_CONSUMED');
  claimed.add(surface);
  return {payload:{schemaVersion:surface.schemaVersion,complete:true,trianglePositions:surface.trianglePositions,
    triangleCount:surface.triangleCount,partCount:surface.partCount,partRanges:surface.partRanges},transfer:[surface.trianglePositions.buffer]};
}
