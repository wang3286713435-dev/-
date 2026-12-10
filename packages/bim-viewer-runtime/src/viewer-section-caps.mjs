import { Group, Mesh, MeshBasicMaterial, BufferGeometry, PlaneGeometry, Box3, Sphere, Vector3, Matrix4, Quaternion,
  BackSide, FrontSide, DoubleSide, AlwaysStencilFunc, NotEqualStencilFunc,
  IncrementWrapStencilOp, DecrementWrapStencilOp, ReplaceStencilOp } from 'three';

const scope='LOADED_SHELLS_ONLY';
const finiteVector=value=>value?.isVector3&&value.toArray().every(Number.isFinite);
function boxOf(value) {
  const tuple=vector=>Array.isArray(vector)&&vector.length===3&&vector.every(Number.isFinite);
  if(!value?.isBox3&&(!tuple(value?.min)||!tuple(value?.max)))return null;
  const box=value.isBox3?value.clone():new Box3(new Vector3(...value.min),new Vector3(...value.max));
  return finiteVector(box.min)&&finiteVector(box.max)&&!box.isEmpty()?box:null;
}
function inVisibleTree(object) {for(let item=object;item;item=item.parent)if(item.visible===false)return false;return true;}

function visibleDrawRanges(source,total) {
  const geometry=source.geometry,{start,count}=geometry.drawRange;
  const validCount=value=>value===Infinity||Number.isSafeInteger(value)&&value>=0;
  if(!Number.isSafeInteger(start)||!validCount(count))return null;
  const first=Math.max(0,start),last=Math.min(total,count===Infinity?total:start+count),ranges=[];
  if(last<=first)return ranges;
  let invalid=false;
  const include=(rangeStart,rangeCount)=>{
    if(!Number.isSafeInteger(rangeStart)||!validCount(rangeCount)){invalid=true;return;}
    const left=Math.max(first,rangeStart),right=Math.min(last,rangeCount===Infinity?total:rangeStart+rangeCount);
    const length=Math.floor((right-left)/3)*3;
    if(length<=0)return;
    // Only complete, source-aligned triangles may be united. A malformed group
    // must not turn a different index phase into invented winding triangles.
    if(left%3!==0){invalid=true;return;}
    ranges.push({start:left,end:left+length});
  };
  if(Array.isArray(source.material))for(const group of geometry.groups) {
    const material=source.material[group.materialIndex];
    if(material&&material.visible!==false&&material.opacity!==0)include(group.start,group.count);
  }
  else include(first,last-first);
  if(invalid)return null;
  ranges.sort((a,b)=>a.start-b.start||a.end-b.end);
  const union=[];
  for(const range of ranges) {
    const previous=union.at(-1);
    if(previous&&range.start<=previous.end)previous.end=Math.max(previous.end,range.end);
    else union.push({...range});
  }
  return union;
}

/** Stencil configuration for already-loaded, closed Shell meshes. It neither
 * reads source vertex arrays nor claims GPU/closed-manifold verification.
 * Renderer must enable stencil and global clipping using getPlanes() order. */
export function createViewerSectionCaps({scene,getModel,getPlanes,getBounds,requestRender=()=>{},maxPlanes=12,maxDrawMeshes=5000}) {
  if(!scene?.isObject3D||![getModel,getPlanes,getBounds,requestRender].every(value=>typeof value==='function')
    ||!Number.isSafeInteger(maxPlanes)||maxPlanes<1||maxPlanes>12||!Number.isSafeInteger(maxDrawMeshes)||maxDrawMeshes<1)throw new TypeError('Invalid section cap dependencies or budgets');
  let current=null,disposed=false;const disposedSources=new WeakSet();
  let state=Object.freeze({status:'CLEARED',active:false,drawCount:0,meshCount:0,planes:0,capScope:scope,pendingGPUVerification:true});
  function release() {
    if(!current)return false;const previous=current;current=null;previous.root.removeFromParent();
    previous.wrappers.forEach(releaseWrapper);
    previous.geometries.forEach(geometry=>geometry.dispose());previous.materials.forEach(material=>material.dispose());return true;
  }
  function releaseWrapper(record) {
    if(record.released)return;record.released=true;
    record.source.removeEventListener('dispose',record.onSourceDispose);
    for(const mesh of record.meshes)mesh.removeFromParent();
    // WebGLGeometries disposes every buffer still referenced by this geometry.
    // Detach shared buffers first; dispose then releases only this wrapper's VAO.
    record.geometry.setIndex(null);
    for(const key of Object.keys(record.geometry.attributes))record.geometry.deleteAttribute(key);
    record.geometry.dispose();
  }
  function wrapGeometry(source,ranges,bounds) {
    const original=source.geometry,geometry=new BufferGeometry();
    for(const [name,attribute]of Object.entries(original.attributes))geometry.setAttribute(name,attribute);
    geometry.setIndex(original.index);
    geometry.boundingBox=boxOf(original.boundingBox)??bounds.clone().applyMatrix4(source.matrixWorld.clone().invert());
    const sphere=original.boundingSphere;
    geometry.boundingSphere=sphere?.isSphere&&finiteVector(sphere.center)&&Number.isFinite(sphere.radius)&&sphere.radius>=0
      ?sphere.clone():geometry.boundingBox.getBoundingSphere(new Sphere());
    if(ranges.length===1)geometry.setDrawRange(ranges[0].start,ranges[0].end-ranges[0].start);
    else {
      geometry.setDrawRange(0,original.index?.count??original.getAttribute('position').count);
      for(const range of ranges)geometry.addGroup(range.start,range.end-range.start,0);
    }
    const record={source:original,geometry,meshes:new Set(),released:false,onSourceDispose:null};
    record.onSourceDispose=()=>{
      disposedSources.add(original);
      if(current?.wrappers.has(record))stop('SOURCE_DISPOSED',{planes:state.planes,meshCount:state.meshCount});
      else releaseWrapper(record);
    };
    original.addEventListener('dispose',record.onSourceDispose);return record;
  }
  function publish(status,details={}) {
    state=Object.freeze({status,active:false,drawCount:0,meshCount:0,planes:0,capScope:scope,pendingGPUVerification:true,...details});return state;
  }
  function stop(status,details={}) { const changed=release();publish(status,details);if(changed)requestRender();return state; }
  function stencilMaterial(side,operation,planeIndex,source) {
    // Masks and their translucent hatch must share a render queue so multiple
    // planes remain back/front/hatch/clear, rather than all masks then all caps.
    const material = new MeshBasicMaterial({side,transparent:true,colorWrite:false,depthWrite:false,depthTest:false,stencilWrite:true,
      stencilFunc:AlwaysStencilFunc,stencilRef:0,stencilFail:operation,stencilZFail:operation,stencilZPass:operation});
    material.onBeforeCompile=shader=>{
      source?.userData?.viewerPatchSemanticShader?.(shader);
      if(!shader.fragmentShader.includes('#include <clipping_planes_fragment>'))throw new Error('Unsupported stencil clipping shader');
      shader.fragmentShader=shader.fragmentShader.replace('#include <clipping_planes_fragment>',`
#if NUM_CLIPPING_PLANES > ${planeIndex}
  vec4 sectionClipPlane = clippingPlanes[${planeIndex}];
  if ( dot( vClipPosition, sectionClipPlane.xyz ) > sectionClipPlane.w ) discard;
#else
  discard;
#endif`);
    };
    material.customProgramCacheKey=()=>`viewer-section-stencil-${planeIndex}${source?.userData?.viewerPatchSemanticShader?'|semantic-live':''}`;
    return material;
  }
  return {
    update() {
      if(disposed)return state;
      const model=getModel(),planes=getPlanes();const rootObject=model?.object??model;
      if(!Array.isArray(planes))return stop('INVALID_PLANES');
      if(planes.length>maxPlanes)return stop('PLANE_LIMIT',{planes:planes.length});
      if(!planes.length)return stop('CLEARED');
      if(planes.some(plane=>!plane?.isPlane||!finiteVector(plane.normal)||!Number.isFinite(plane.constant)
        ||!Number.isFinite(plane.normal.lengthSq())||plane.normal.lengthSq()===0))return stop('INVALID_PLANES',{planes:planes.length});
      if(!rootObject?.isObject3D&&!model?.tiles?.values)return stop('NO_MODEL',{planes:planes.length});
      const sources=[],candidates=[],owned=new Set();let unsupportedLODCount=0,unsupportedMeshCount=0;
      current?.root.traverse(object=>owned.add(object));
      if(model?.tiles?.values) candidates.push(...model.tiles.values());
      else if(rootObject?.isObject3D)rootObject.traverse(object=>{if(object.isMesh||object.isLine||object.isPoints)candidates.push(object);});
      for(const object of candidates){
        if(owned.has(object)||!inVisibleTree(object))continue;
        const geometry=object.geometry,rawMaterials=Array.isArray(object.material)?object.material:[object.material];
        if(geometry?.getAttribute('itemFirst')||object.isLine||object.isPoints){unsupportedLODCount++;continue;}
        if(!object.isMesh||object.isSkinnedMesh||object.isInstancedMesh||!geometry?.getAttribute('position')||disposedSources.has(geometry)
          ||!rawMaterials.length||rawMaterials.some(material=>!material?.isMeshLambertMaterial)){unsupportedMeshCount++;continue;}
        if(rawMaterials.every(material=>material.visible===false||material.opacity===0))continue;
        const count=geometry.index?.count??geometry.getAttribute('position').count;
        if(!Number.isSafeInteger(count)||count<3||count%3!==0){unsupportedMeshCount++;continue;}
        object.updateWorldMatrix(true,false);
        if(!object.matrixWorld.elements.every(Number.isFinite)){unsupportedMeshCount++;continue;}
        const ranges=visibleDrawRanges(object,count);
        if(ranges===null){unsupportedMeshCount++;continue;}
        if(ranges.length)sources.push({source:object,ranges});
      }
      const details={planes:Array.isArray(planes)?planes.length:0,meshCount:sources.length,unsupportedLODCount,unsupportedMeshCount};
      const bounds=boxOf(getBounds(model));
      if(!bounds)return stop('INVALID_BOUNDS',details);
      if(!sources.length){
        const changed=release();publish(!sources.length&&unsupportedLODCount?'UNSUPPORTED_LOD':!sources.length&&unsupportedMeshCount?'UNSUPPORTED_GEOMETRY':'CLEARED',details);
        if(changed)requestRender();return state;
      }
      const diagonal=bounds.getSize(new Vector3()).length();
      if(!Number.isFinite(diagonal)||diagonal<=0)return stop('INVALID_BOUNDS',details);
      // Winding only marks a real cut when the plane reaches the source extent.
      // In particular an open imported sheet entirely on the kept side must not
      // cast an invented section in a different, bounds-sized plane.
      const intersections=planes.map((rawPlane,planeIndex)=>({rawPlane,planeIndex})).filter(({rawPlane})=>rawPlane.intersectsBox(bounds));
      if(!intersections.length)return stop('NO_INTERSECTION',details);
      const requiredDrawCount=intersections.length*(sources.reduce((sum,{ranges})=>sum+2*ranges.length,0)+1);
      if(requiredDrawCount>maxDrawMeshes)return stop('BUDGET_EXCEEDED',{...details,requiredDrawCount});
      scene.updateWorldMatrix(true,false);
      if(!Number.isFinite(scene.matrixWorld.determinant())||scene.matrixWorld.determinant()===0)return stop('INVALID_TRANSFORM',details);
      const signature=[model,...bounds.min.toArray(),...bounds.max.toArray(),...scene.matrixWorld.elements,unsupportedLODCount,unsupportedMeshCount,
        ...planes.flatMap(plane=>[...plane.normal.toArray(),plane.constant]),...sources.flatMap(({source,ranges})=>{
          const geometry=source.geometry,rawMaterials=Array.isArray(source.material)?source.material:[source.material];
          return [source,geometry,source.material,geometry.index,geometry.index?.version,
            ...Object.entries(geometry.attributes).flatMap(([name,attribute])=>[name,attribute,attribute.version]),
            ...(geometry.boundingBox?[...geometry.boundingBox.min.toArray(),...geometry.boundingBox.max.toArray()]:[null]),
            ...(geometry.boundingSphere?[...geometry.boundingSphere.center.toArray(),geometry.boundingSphere.radius]:[null]),
            ...ranges.flatMap(range=>[range.start,range.end]),
            ...source.matrixWorld.elements,geometry.drawRange.start,geometry.drawRange.count,
            ...geometry.groups.flatMap(group=>[group.start,group.count,group.materialIndex]),
            source.userData.viewerPatchSemanticShader,
            ...rawMaterials.flatMap(material=>[material,material.visible,material.opacity,material.side])];
        })];
      if(current&&current.signature.length===signature.length&&signature.every((value,index)=>Object.is(value,current.signature[index])))return state;
      const root=new Group();root.name='viewer-section-caps';const geometries=new Set(),materials=new Set(),wrappers=new Set();
      const drawSources=sources.map(({source,ranges})=>{const wrapper=wrapGeometry(source,ranges,bounds);wrappers.add(wrapper);return {source,ranges,wrapper};});
      const quad=new PlaneGeometry(1,1);geometries.add(quad);
      scene.updateWorldMatrix(true,false);const inverse=scene.matrixWorld.clone().invert();
      intersections.forEach(({rawPlane,planeIndex})=>{
        const plane=rawPlane.clone().normalize();
        drawSources.forEach(({source,ranges,wrapper},meshIndex)=>{
          source.updateWorldMatrix(true,false);
          for(const [name,side,operation,order] of [['back',BackSide,IncrementWrapStencilOp,0],['front',FrontSide,DecrementWrapStencilOp,1]]){
            const material=stencilMaterial(side,operation,planeIndex,source);materials.add(material);
            const mesh=new Mesh(wrapper.geometry,ranges.length>1?[material]:material);wrapper.meshes.add(mesh);
            mesh.matrixAutoUpdate=false;mesh.matrix.multiplyMatrices(inverse,source.matrixWorld);
            mesh.frustumCulled=false;mesh.renderOrder=100+planeIndex*3+order;mesh.userData.sectionCapPass=name;
            mesh.name=`viewer-section-${name}-${planeIndex}-${meshIndex}`;root.add(mesh);
          }
        });
        // A section marker is not a replacement wall. Imported open shells can
        // produce broad winding masks; never let those masks become an opaque
        // bounds-sized surface or write depth over the interior being inspected.
        const material=new MeshBasicMaterial({color:0x60788c,side:DoubleSide,transparent:true,opacity:.32,
          depthWrite:false,depthTest:true,forceSinglePass:true,stencilWrite:true,
          stencilRef:0,stencilFunc:NotEqualStencilFunc,stencilFail:ReplaceStencilOp,stencilZFail:ReplaceStencilOp,stencilZPass:ReplaceStencilOp,
          polygonOffset:true,polygonOffsetFactor:-1,polygonOffsetUnits:-1,toneMapped:false});materials.add(material);
        material.onBeforeCompile=shader=>{
          if(!shader.fragmentShader.includes('#include <opaque_fragment>'))throw new Error('Unsupported cap shading shader');
          shader.fragmentShader=shader.fragmentShader.replace('#include <opaque_fragment>',`
  float sectionHatch = fract((gl_FragCoord.x + gl_FragCoord.y) / 12.0);
  if (sectionHatch < 0.84) discard;
  #include <opaque_fragment>`);
        };
        material.customProgramCacheKey=()=> 'viewer-section-cap-transparent-hatch-v2';
        const epsilon=Math.max(diagonal*1e-6,Math.max(...bounds.min.toArray().map(Math.abs),...bounds.max.toArray().map(Math.abs))*Number.EPSILON*32,Number.MIN_VALUE*1024);
        const center=plane.projectPoint(bounds.getCenter(new Vector3()),new Vector3()).addScaledVector(plane.normal,epsilon);
        const rotation=new Quaternion().setFromUnitVectors(new Vector3(0,0,1),plane.normal);
        const world=new Matrix4().compose(center,rotation,new Vector3(diagonal*2,diagonal*2,1));
        const cap=new Mesh(quad,material);cap.matrixAutoUpdate=false;cap.matrix.multiplyMatrices(inverse,world);cap.frustumCulled=false;
        cap.renderOrder=102+planeIndex*3;cap.userData.sectionCapPass='cap';cap.name=`viewer-section-cap-${planeIndex}`;
        cap.onAfterRender=renderer=>renderer.clearStencil();root.add(cap);
      });
      release();current={root,geometries,materials,wrappers,signature};scene.add(root);root.updateWorldMatrix(true,true);
      publish(unsupportedLODCount||unsupportedMeshCount?'PARTIAL':'READY',{...details,active:true,drawCount:requiredDrawCount});requestRender();return state;
    },
    clear(){const changed=release();if(!disposed)publish('CLEARED');if(changed)requestRender();return state;},
    dispose(){if(disposed)return;const changed=release();disposed=true;publish('DISPOSED');if(changed)requestRender();},
    getState:()=>state,
  };
}
