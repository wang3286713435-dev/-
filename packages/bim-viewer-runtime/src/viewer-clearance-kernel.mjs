const add=(a,b)=>[a[0]+b[0],a[1]+b[1],a[2]+b[2]];
const sub=(a,b)=>[a[0]-b[0],a[1]-b[1],a[2]-b[2]];
const mul=(a,s)=>[a[0]*s,a[1]*s,a[2]*s];
const dot=(a,b)=>a[0]*b[0]+a[1]*b[1]+a[2]*b[2];
const cross=(a,b)=>[a[1]*b[2]-a[2]*b[1],a[2]*b[0]-a[0]*b[2],a[0]*b[1]-a[1]*b[0]];
const length=a=>Math.hypot(...a);
const dist2=(a,b)=>dot(sub(a,b),sub(a,b));
const clamp=(v,min,max)=>Math.max(min,Math.min(max,v));
const triangle=value=>{
  if(!value||value.length!==9||!Array.from(value).every(Number.isFinite))throw new TypeError('A triangle needs nine finite coordinates');
  return [Array.from(value.slice(0,3)),Array.from(value.slice(3,6)),Array.from(value.slice(6,9))];
};
function pointTriangle(p,a,b,c){
  const ab=sub(b,a),ac=sub(c,a),ap=sub(p,a),d1=dot(ab,ap),d2=dot(ac,ap);
  if(d1<=0&&d2<=0)return a;
  const bp=sub(p,b),d3=dot(ab,bp),d4=dot(ac,bp);
  if(d3>=0&&d4<=d3)return b;
  const vc=d1*d4-d3*d2;if(vc<=0&&d1>=0&&d3<=0)return add(a,mul(ab,d1/(d1-d3)));
  const cp=sub(p,c),d5=dot(ab,cp),d6=dot(ac,cp);
  if(d6>=0&&d5<=d6)return c;
  const vb=d5*d2-d1*d6;if(vb<=0&&d2>=0&&d6<=0)return add(a,mul(ac,d2/(d2-d6)));
  const va=d3*d6-d5*d4;if(va<=0&&d4-d3>=0&&d5-d6>=0)return add(b,mul(sub(c,b),(d4-d3)/((d4-d3)+(d5-d6))));
  const denominator=va+vb+vc;if(!Number.isFinite(denominator)||denominator===0)throw new Error('DEGENERATE_TRIANGLE');
  return add(a,add(mul(ab,vb/denominator),mul(ac,vc/denominator)));
}
function segmentSegment(p1,q1,p2,q2){
  const d1=sub(q1,p1),d2=sub(q2,p2),r=sub(p1,p2),a=dot(d1,d1),e=dot(d2,d2),f=dot(d2,r);
  let s=0,t=0;
  if(a===0&&e===0)return [p1,p2];
  if(a===0)t=clamp(f/e,0,1);
  else{
    const c=dot(d1,r);
    if(e===0)s=clamp(-c/a,0,1);
    else{
      const b=dot(d1,d2),normal=cross(d1,d2),denominator=dot(normal,normal);
      // Cross products avoid the a*e-b*b cancellation for almost parallel edges.
      s=denominator>0?clamp(dot(cross(d2,r),normal)/denominator,0,1):0;
      t=(b*s+f)/e;
      if(t<0){t=0;s=clamp(-c/a,0,1);}else if(t>1){t=1;s=clamp((b-c)/a,0,1);}
    }
  }
  return [add(p1,mul(d1,s)),add(p2,mul(d2,t))];
}
function segmentTriangle(p,q,a,b,c,epsilon){
  const ab=sub(b,a),ac=sub(c,a),normal=cross(ab,ac),normalLength=length(normal);
  if(!normalLength)return null;
  const d0=dot(normal,sub(p,a))/normalLength,d1=dot(normal,sub(q,a))/normalLength;
  if(Math.abs(d0)<=epsilon&&Math.abs(d1)<=epsilon)return null;
  if((d0>epsilon&&d1>epsilon)||(d0< -epsilon&&d1< -epsilon))return null;
  const denominator=d0-d1;if(!denominator)return null;
  const t=d0/denominator;if(t<0||t>1)return null;
  const point=add(p,mul(sub(q,p),t)),v=sub(point,a);
  const aa=dot(ab,ab),bb=dot(ab,ac),cc=dot(ac,ac),pa=dot(v,ab),pc=dot(v,ac),den=aa*cc-bb*bb;
  if(den<=0)return null;
  const u=(pa*cc-pc*bb)/den,w=(pc*aa-pa*bb)/den,z=1-u-w;
  const baryEpsilon=epsilon/Math.max(length(ab),length(ac),epsilon);
  if(Math.min(u,w,z)< -baryEpsilon)return null;
  return {point,proper:d0*d1< -epsilon*epsilon&&Math.min(u,w,z)>baryEpsilon};
}

/** Exact Euclidean triangle primitive. It does not assert solid completeness. */
export function closestPointsBetweenTriangles(aValue,bValue,{toleranceWorld=1e-9}={}){
  if(!Number.isFinite(toleranceWorld)||toleranceWorld<=0)throw new TypeError('Positive numerical tolerance required');
  const a=triangle(aValue),b=triangle(bValue),epsilon=toleranceWorld;
  for(const t of [a,b])if(length(cross(sub(t[1],t[0]),sub(t[2],t[0])))<=epsilon*Math.max(length(sub(t[1],t[0])),length(sub(t[2],t[0]))))throw new Error('DEGENERATE_TRIANGLE');
  let best=Infinity,points=null,proper=false,intersection=null;
  const consider=(p,q)=>{const d=dist2(p,q);if(d<best){best=d;points=[p.slice(),q.slice()];}};
  for(let i=0;i<3;i++){
    const hit=segmentTriangle(a[i],a[(i+1)%3],...b,epsilon);if(hit){intersection=hit.point;proper||=hit.proper;}
    const reverse=segmentTriangle(b[i],b[(i+1)%3],...a,epsilon);if(reverse){intersection=reverse.point;proper||=reverse.proper;}
  }
  if(intersection)return {distanceWorld:0,points:[intersection.slice(),intersection.slice()],surfaceRelation:proper?'TRANSVERSE_INTERSECTION':'TOUCHING'};
  for(const p of a)consider(p,pointTriangle(p,...b));
  for(const p of b)consider(pointTriangle(p,...a),p);
  for(let i=0;i<3;i++)for(let j=0;j<3;j++)consider(...segmentSegment(a[i],a[(i+1)%3],b[j],b[(j+1)%3]));
  return {distanceWorld:Math.sqrt(Math.max(0,best)),points,surfaceRelation:best<=epsilon*epsilon?'TOUCHING':'SEPARATED'};
}

export const MOBILE_CLEARANCE_BUDGET=Object.freeze({maxTriangles:50_000,maxBytes:48*1024*1024,maxNodePairs:1_000_000,
  maxTrianglePairs:300_000,maxRayTests:500_000,maxMilliseconds:5_000});
export const DESKTOP_CLEARANCE_BUDGET=Object.freeze({...MOBILE_CLEARANCE_BUDGET,maxTriangles:200_000,maxBytes:192*1024*1024,
  maxTrianglePairs:2_000_000,maxRayTests:2_000_000,maxMilliseconds:15_000});
const EMPTY_POINTS=null;
const bbox=()=>({min:[Infinity,Infinity,Infinity],max:[-Infinity,-Infinity,-Infinity]});
const extend=(box,p)=>{for(let k=0;k<3;k++){box.min[k]=Math.min(box.min[k],p[k]);box.max[k]=Math.max(box.max[k],p[k]);}};
const boxDistance2=(a,b)=>a.min.reduce((sum,value,k)=>sum+Math.max(0,value-b.max[k],b.min[k]-a.max[k])**2,0);
const triAt=(positions,index)=>Array.from(positions.subarray(index*9,index*9+9));
function createBudget(options={}){
  const limits={...MOBILE_CLEARANCE_BUDGET,...options},started=globalThis.performance?.now?.()??Date.now();
  for(const key of Object.keys(MOBILE_CLEARANCE_BUDGET))if(!Number.isFinite(limits[key])||limits[key]<=0)throw new Error('INVALID_BUDGET');
  if(limits.maxTriangles>500_000||limits.maxBytes>512*1024*1024||limits.maxMilliseconds>30_000)throw new Error('INVALID_BUDGET');
  const stats={nodePairs:0,trianglePairs:0,rayTests:0,operations:0};
  const check=()=>{
    if(limits.shouldCancel?.())throw new Error('CANCELLED');
    if((globalThis.performance?.now?.()??Date.now())-started>limits.maxMilliseconds)throw new Error('TIME_BUDGET');
  };
  const tick=key=>{if(key){stats[key]++;const limit={nodePairs:'maxNodePairs',trianglePairs:'maxTrianglePairs',rayTests:'maxRayTests'}[key];if(stats[key]>limits[limit])throw new Error(limit);}
    if((++stats.operations&127)===0)check();};
  check();return {limits,stats,tick,check,elapsed:()=>(globalThis.performance?.now?.()??Date.now())-started};
}
function inputSurface(value,budget){
  const values=value?.trianglePositions;
  if(value?.complete!==true||!(values instanceof Float64Array)||!values.length||values.length%9)throw new Error('INCOMPLETE_GEOMETRY');
  const count=values.length/9;if(count>budget.limits.maxTriangles)throw new Error('maxTriangles');
  const box=bbox();let maximum=0;
  for(let offset=0;offset<values.length;offset+=3){
    const p=[values[offset],values[offset+1],values[offset+2]];
    if(!p.every(Number.isFinite))throw new Error('NONFINITE_GEOMETRY');
    extend(box,p);maximum=Math.max(maximum,...p.map(Math.abs));budget.tick();
  }
  return {positions:values,count,box,maximum};
}
function buildMesh(surface,origin,epsilon,budget){
  const positions=new Float64Array(surface.positions.length),centers=new Float64Array(surface.count*3),ids=Array.from({length:surface.count},(_,i)=>i);
  for(let i=0;i<positions.length;i++)positions[i]=surface.positions[i]-origin[i%3];
  const vertices=[],vertexCells=new Map(),parents=[],triVertices=[],edges=new Map(),vertexFirst=[],vertexFaceCount=[];
  const root=i=>{while(parents[i]!==i){parents[i]=parents[parents[i]];i=parents[i];}return i;};
  const unite=(a,b)=>{a=root(a);b=root(b);if(a!==b)parents[b]=a;};
  const weld=p=>{
    const cell=p.map(v=>Math.floor(v/epsilon));
    for(let x=-1;x<=1;x++)for(let y=-1;y<=1;y++)for(let z=-1;z<=1;z++){
      const list=vertexCells.get(`${cell[0]+x},${cell[1]+y},${cell[2]+z}`);
      for(const id of list??[])if(dist2(vertices[id],p)<=epsilon*epsilon)return id;
    }
    const id=vertices.length;vertices.push(p);parents.push(id);const key=cell.join(',');
    if(!vertexCells.has(key))vertexCells.set(key,[]);vertexCells.get(key).push(id);return id;
  };
  for(let i=0;i<surface.count;i++){
    const tri=triangle(triAt(positions,i)),normal=cross(sub(tri[1],tri[0]),sub(tri[2],tri[0]));
    if(length(normal)<=epsilon*Math.max(length(sub(tri[1],tri[0])),length(sub(tri[2],tri[0]))))throw new Error('DEGENERATE_GEOMETRY');
    const keys=tri.map(weld);triVertices.push(keys);unite(keys[0],keys[1]);unite(keys[0],keys[2]);
    for(const key of keys){vertexFirst[key]??=i;vertexFaceCount[key]=(vertexFaceCount[key]??0)+1;}
    for(let k=0;k<3;k++){
      const a=keys[k],b=keys[(k+1)%3],key=a<b?`${a}:${b}`:`${b}:${a}`,edge=edges.get(key)??{count:0,balance:0,first:i,second:-1};
      if(edge.count===1)edge.second=i;
      edge.count++;edge.balance+=a<b?1:-1;edges.set(key,edge);
      centers[i*3+k]=(tri[0][k]+tri[1][k]+tri[2][k])/3;
    }
    budget.tick();
  }
  const components=new Map(),componentByTriangle=new Uint32Array(surface.count);
  for(let i=0;i<surface.count;i++){
    const key=root(triVertices[i][0]),entry=components.get(key)??{key,representative:vertices[triVertices[i][0]],triangle:i,volume:0,bounds:bbox()};
    componentByTriangle[i]=key;
    const tri=triangle(triAt(positions,i)),local=tri.map(p=>sub(p,entry.representative));entry.volume+=dot(local[0],cross(local[1],local[2]))/6;
    for(const p of tri)extend(entry.bounds,p);components.set(key,entry);budget.tick();
  }
  const watertight=[...edges.values()].every(edge=>edge.count===2),consistent=[...edges.values()].every(edge=>edge.balance===0);
  const nonzeroVolume=[...components.values()].every(entry=>Number.isFinite(entry.volume)&&Math.abs(entry.volume)>epsilon**3);
  let manifoldVertices=watertight;
  if(watertight){
    const neighbors=new Int32Array(surface.count*3),neighborCount=new Uint8Array(surface.count),visited=new Int32Array(surface.count);
    for(const edge of edges.values()){
      neighbors[edge.first*3+neighborCount[edge.first]++]=edge.second;neighbors[edge.second*3+neighborCount[edge.second]++]=edge.first;budget.tick();
    }
    for(let vertex=0;vertex<vertices.length&&manifoldVertices;vertex++){
      const stamp=vertex+1,stack=[vertexFirst[vertex]];let count=0;
      while(stack.length){
        const face=stack.pop();if(visited[face]===stamp)continue;visited[face]=stamp;count++;budget.tick();
        for(let edge=0;edge<3;edge++){const neighbor=neighbors[face*3+edge];if(visited[neighbor]!==stamp&&triVertices[neighbor].includes(vertex))stack.push(neighbor);}
      }
      if(count!==vertexFaceCount[vertex])manifoldVertices=false;
    }
  }
  const compare=(a,b,axis)=>centers[a*3+axis]-centers[b*3+axis]||a-b;
  const median=(start,end,axis)=>{
    const target=(start+end)>>1;let left=start,right=end-1;
    while(left<right){const pivot=ids[(left+right)>>1];let i=left,j=right;
      while(i<=j){while(compare(ids[i],pivot,axis)<0){i++;budget.tick();}while(compare(ids[j],pivot,axis)>0){j--;budget.tick();}if(i<=j){[ids[i],ids[j]]=[ids[j],ids[i]];i++;j--;budget.tick();}}
      if(target<=j)right=j;else if(target>=i)left=i;else break;
    }return target;
  };
  const build=(start,end)=>{
    const bounds=bbox();for(let j=start;j<end;j++){const offset=ids[j]*9;for(let k=0;k<9;k+=3)extend(bounds,[positions[offset+k],positions[offset+k+1],positions[offset+k+2]]);budget.tick();}
    const node={bounds,start,count:end-start,left:null,right:null};
    if(end-start>8){const extents=bounds.max.map((v,k)=>v-bounds.min[k]),axis=extents.indexOf(Math.max(...extents)),middle=median(start,end,axis);
      node.left=build(start,middle);node.right=build(middle,end);}
    return node;
  };
  return {positions,count:surface.count,vertices,triVertices,components:[...components.values()],componentByTriangle,root:build(0,surface.count),ids,
    topology:{watertight,consistent,nonzeroVolume,manifoldVertices,vertices:vertices.length,components:components.size}};
}
function rayBox(point,direction,box,epsilon){
  let near=0,far=Infinity;
  for(let k=0;k<3;k++){
    if(Math.abs(direction[k])<1e-15){if(point[k]<box.min[k]-epsilon||point[k]>box.max[k]+epsilon)return false;continue;}
    let a=(box.min[k]-point[k])/direction[k],b=(box.max[k]-point[k])/direction[k];if(a>b)[a,b]=[b,a];
    near=Math.max(near,a);far=Math.min(far,b);if(far<near)return false;
  }return far>=epsilon;
}
function pointInside(point,mesh,epsilon,budget,onlyComponent){
  const directions=[[1,.371,.529],[-.273,1,.163],[.117,-.463,1]],votes=[];
  for(const raw of directions){
    const direction=mul(raw,1/length(raw)),stack=[mesh.root];let crossings=0,ambiguous=false;
    while(stack.length&&!ambiguous){
      const node=stack.pop();if(!rayBox(point,direction,node.bounds,epsilon))continue;
      if(node.left){stack.push(node.left,node.right);continue;}
      for(let i=node.start;i<node.start+node.count;i++){
        budget.tick('rayTests');const triangleId=mesh.ids[i];if(onlyComponent!==undefined&&mesh.componentByTriangle[triangleId]!==onlyComponent)continue;
        const tri=triangle(triAt(mesh.positions,triangleId));
        const e1=sub(tri[1],tri[0]),e2=sub(tri[2],tri[0]),h=cross(direction,e2),det=dot(e1,h);
        if(Math.abs(det)<=epsilon*Math.max(length(e1),length(e2)))continue;
        const inv=1/det,s=sub(point,tri[0]),u=inv*dot(s,h),q=cross(s,e1),v=inv*dot(direction,q),t=inv*dot(e2,q);
        const bary=epsilon/Math.max(length(e1),length(e2),epsilon);
        if(u< -bary||v< -bary||u+v>1+bary||t< -epsilon)continue;
        if(Math.abs(t)<=epsilon)return 'BOUNDARY';
        if(t>epsilon){if(Math.min(u,v,1-u-v)<=bary){ambiguous=true;break;}crossings++;}
      }
    }
    if(!ambiguous)votes.push(Boolean(crossings%2));
  }
  return votes.length>=2&&votes.every(value=>value===votes[0])?(votes[0]?'INSIDE':'OUTSIDE'):'UNKNOWN';
}
function separatingContact(a,b,normal,epsilon,budget){
  const n=mul(normal,1/length(normal));let minA=Infinity,maxA=-Infinity,minB=Infinity,maxB=-Infinity;
  for(const [mesh,key]of [[a,'a'],[b,'b']])for(const p of mesh.vertices){const projection=dot(p,n);if(key==='a'){minA=Math.min(minA,projection);maxA=Math.max(maxA,projection);}else{minB=Math.min(minB,projection);maxB=Math.max(maxB,projection);}budget.tick();}
  return maxA<=minB+epsilon||maxB<=minA+epsilon;
}
function invalidSharedIntersection(a,b,shared,epsilon){
  const allowed=p=>shared.length===1?dist2(p,shared[0])<=epsilon*epsilon:
    dist2(p,segmentSegment(p,p,shared[0],shared[1])[1])<=epsilon*epsilon;
  for(const [source,target]of [[a,b],[b,a]])for(let i=0;i<3;i++){
    const hit=segmentTriangle(source[i],source[(i+1)%3],...target,epsilon);
    if(hit&&!allowed(hit.point))return true;
    if(dist2(source[i],pointTriangle(source[i],...target))<=epsilon*epsilon&&!allowed(source[i]))return true;
  }
  for(let i=0;i<3;i++)for(let j=0;j<3;j++){
    const pair=segmentSegment(a[i],a[(i+1)%3],b[j],b[(j+1)%3]);
    if(dist2(...pair)<=epsilon*epsilon&&(!allowed(pair[0])||!allowed(pair[1])))return true;
  }
  return false;
}
function verifySelfIntersections(mesh,epsilon,budget){
  const stack=[[mesh.root,mesh.root]];
  while(stack.length){
    const [left,right]=stack.pop();budget.tick('nodePairs');
    if(boxDistance2(left.bounds,right.bounds)>epsilon*epsilon)continue;
    if(left===right&&left.left){stack.push([left.left,left.left],[left.left,left.right],[left.right,left.right]);continue;}
    if(left.left||right.left){
      stack.push(...(left.left&&(!right.left||left.count>=right.count)?[[left.left,right],[left.right,right]]:[[left,right.left],[left,right.right]]));continue;
    }
    for(let i=left.start;i<left.start+left.count;i++)for(let j=right.start;j<right.start+right.count;j++){
      const ai=mesh.ids[i],bi=mesh.ids[j];if(ai===bi||(left===right&&bi<ai))continue;
      budget.tick('trianglePairs');
      const sharedIds=mesh.triVertices[ai].filter(id=>mesh.triVertices[bi].includes(id)),a=triAt(mesh.positions,ai),b=triAt(mesh.positions,bi);
      if(sharedIds.length>2||(sharedIds.length?invalidSharedIntersection(triangle(a),triangle(b),sharedIds.map(id=>mesh.vertices[id]),epsilon):
        closestPointsBetweenTriangles(a,b,{toleranceWorld:epsilon}).distanceWorld<=epsilon))throw new Error('SELF_INTERSECTION_OR_UNION_UNVERIFIED');
    }
  }
  mesh.topology.selfIntersection='CHECKED';
}
function verifyInternalComponents(mesh,epsilon,budget){
  for(const source of mesh.components)for(const target of mesh.components){
    budget.tick();if(source===target||source.representative.some((v,k)=>v<target.bounds.min[k]-epsilon||v>target.bounds.max[k]+epsilon))continue;
    if(pointInside(source.representative,mesh,epsilon,budget,target.key)!=='OUTSIDE')throw new Error('NESTED_SHELLS_UNVERIFIED');
  }
  mesh.topology.nestedShells='EXCLUDED';
}

/** Closed-solid clearance. World units only; no IFC-unit or accuracy inference. */
export function computeViewerClearance({a,b,toleranceWorld,budget:options={}}={}){
  let guard,diagnostics={complete:false};
  const result=(status,distanceWorld=null,points=EMPTY_POINTS,extra={})=>({status,distanceWorld,points,
    diagnostics:{...diagnostics,...extra,...(guard?{...guard.stats,elapsedMilliseconds:guard.elapsed()}: {})}});
  try{
    guard=createBudget(options);const rawA=inputSurface(a,guard),rawB=inputSurface(b,guard),total=rawA.count+rawB.count;
    if(total>guard.limits.maxTriangles)throw new Error('maxTriangles');
    // Includes original+rebased buffers and a conservative allowance for JS BVH/topology maps.
    const estimatedWorkingBytes=(rawA.positions.byteLength+rawB.positions.byteLength)*2+total*2048;
    if(estimatedWorkingBytes>guard.limits.maxBytes)throw new Error('maxBytes');
    const bounds=bbox();extend(bounds,rawA.box.min);extend(bounds,rawA.box.max);extend(bounds,rawB.box.min);extend(bounds,rawB.box.max);
    const extent=Math.max(...bounds.max.map((v,k)=>v-bounds.min[k]));if(!Number.isFinite(extent)||extent<=0)throw new Error('INVALID_EXTENT');
    const epsilon=toleranceWorld??Math.max(1e-10,extent*1e-10,Math.max(rawA.maximum,rawB.maximum)*Number.EPSILON*16);
    if(!Number.isFinite(epsilon)||epsilon<=0)throw new Error('INVALID_TOLERANCE');
    const origin=bounds.min.map((v,k)=>v+(bounds.max[k]-v)/2),meshA=buildMesh(rawA,origin,epsilon,guard),meshB=buildMesh(rawB,origin,epsilon,guard);
    diagnostics={complete:true,toleranceWorld:epsilon,trianglesA:rawA.count,trianglesB:rawB.count,estimatedWorkingBytes,topologyA:meshA.topology,topologyB:meshB.topology,
      inputMeshAccuracy:'NOT_INFERRED_FROM_NUMERICAL_TOLERANCE'};
    let best=Infinity,points=null,proper=false;const stack=[[meshA.root,meshB.root]],contactNormals=new Map([['x',[1,0,0]],['y',[0,1,0]],['z',[0,0,1]]]);
    while(stack.length){
      const [left,right]=stack.pop();guard.tick('nodePairs');
      if(boxDistance2(left.bounds,right.bounds)>best+epsilon*epsilon)continue;
      if(left.left||right.left){
        const pairs=left.left&&(!right.left||left.count>=right.count)?[[left.left,right],[left.right,right]]:[[left,right.left],[left,right.right]];
        pairs.sort((x,y)=>boxDistance2(y[0].bounds,y[1].bounds)-boxDistance2(x[0].bounds,x[1].bounds));stack.push(...pairs);continue;
      }
      for(let i=left.start;i<left.start+left.count;i++)for(let j=right.start;j<right.start+right.count;j++){
        guard.tick('trianglePairs');const ai=meshA.ids[i],bi=meshB.ids[j],ta=triAt(meshA.positions,ai),tb=triAt(meshB.positions,bi);
        const hit=closestPointsBetweenTriangles(ta,tb,{toleranceWorld:epsilon}),squared=hit.distanceWorld**2;
        if(squared<best){best=squared;points=hit.points;}
        if(squared<=epsilon*epsilon&&contactNormals.size<64)for(const packed of [ta,tb]){
          const t=triangle(packed),normal=cross(sub(t[1],t[0]),sub(t[2],t[0])),unit=mul(normal,1/length(normal));
          contactNormals.set(unit.map(value=>Math.round(value*1e9)).join(','),unit);
        }
        if(hit.surfaceRelation==='TRANSVERSE_INTERSECTION'){proper=true;points=hit.points;best=0;break;}
      }
      if(proper)break;
    }
    guard.check();const worldPoints=points?.map(point=>add(point,origin)),surfaceDistanceWorld=Math.sqrt(Math.max(0,best));
    if(!Number.isFinite(surfaceDistanceWorld)||!worldPoints?.every(point=>point.every(Number.isFinite)))throw new Error('NUMERICAL_RANGE_UNSUPPORTED');
    if(proper)return result('INTERSECTION',0,worldPoints,{surfaceDistanceWorld:0});
    if(![meshA,meshB].every(mesh=>mesh.topology.watertight&&mesh.topology.consistent&&mesh.topology.nonzeroVolume&&mesh.topology.manifoldVertices))return result('UNRELIABLE',null,null,{reason:'OPEN_OR_INVALID_SOLID',surfaceDistanceWorld});
    verifySelfIntersections(meshA,epsilon,guard);verifySelfIntersections(meshB,epsilon,guard);
    verifyInternalComponents(meshA,epsilon,guard);verifyInternalComponents(meshB,epsilon,guard);
    if(surfaceDistanceWorld>epsilon){
      for(const [source,target]of [[meshA,meshB],[meshB,meshA]])for(const component of source.components){
        const classification=pointInside(component.representative,target,epsilon,guard);
        if(classification==='INSIDE')return result('CONTAINMENT',null,worldPoints,{surfaceDistanceWorld});
        if(classification!=='OUTSIDE')return result('UNRELIABLE',null,null,{reason:'CONTAINMENT_UNVERIFIED',surfaceDistanceWorld});
      }
      return result('CLEAR',surfaceDistanceWorld,worldPoints,{surfaceDistanceWorld});
    }
    if([...contactNormals.values()].some(normal=>separatingContact(meshA,meshB,normal,epsilon,guard)))return result('CONTACT',0,worldPoints,{surfaceDistanceWorld});
    for(const [source,target]of [[meshA,meshB],[meshB,meshA]]){
      const tri=triangle(triAt(source.positions,source.components[0].triangle)),center=mul(add(add(tri[0],tri[1]),tri[2]),1/3),normal=cross(sub(tri[1],tri[0]),sub(tri[2],tri[0]));
      for(const sign of [-1,1]){const probe=add(center,mul(normal,sign*epsilon*32/length(normal)));
        if(pointInside(probe,source,epsilon,guard)==='INSIDE'&&pointInside(probe,target,epsilon,guard)==='INSIDE')return result('INTERSECTION',0,worldPoints,{surfaceDistanceWorld});}
    }
    return result('UNRELIABLE',null,null,{reason:'CONTACT_CLASSIFICATION_AMBIGUOUS',surfaceDistanceWorld});
  }catch(error){
    const reason=error?.message??'INVALID_GEOMETRY';
    return result(reason==='CANCELLED'?'CANCELLED':/^(max|TIME_BUDGET)/.test(reason)?'BUDGET_EXCEEDED':'UNRELIABLE',null,null,{reason});
  }
}
