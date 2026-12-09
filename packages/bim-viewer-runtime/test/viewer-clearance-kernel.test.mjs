import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync } from 'node:fs';
const url=new URL('../src/viewer-clearance-kernel.mjs',import.meta.url);
const api=existsSync(url)?await import(url):{};
function cube(min=[0,0,0],max=[1,1,1]){
  const v=[[0,0,0],[1,0,0],[1,1,0],[0,1,0],[0,0,1],[1,0,1],[1,1,1],[0,1,1]].map(p=>p.map((x,i)=>min[i]+x*(max[i]-min[i])));
  const faces=[[0,2,1],[0,3,2],[4,5,6],[4,6,7],[0,1,5],[0,5,4],[3,7,6],[3,6,2],[0,4,7],[0,7,3],[1,2,6],[1,6,5]];
  return {complete:true,trianglePositions:new Float64Array(faces.flatMap(face=>face.flatMap(i=>v[i])))};
}

test('parallel overlapping triangular faces use surface distance, not nearest vertices',()=>{
  assert.equal(typeof api.closestPointsBetweenTriangles,'function');
  const result=api.closestPointsBetweenTriangles([0,0,0,4,0,0,0,4,0],[1,1,2,5,1,2,1,5,2]);
  assert(Math.abs(result.distanceWorld-2)<1e-12);
  assert(Math.abs(result.points[0][2])<1e-12);assert(Math.abs(result.points[1][2]-2)<1e-12);
});

test('complete separated solids return the true nearest surface segment with a proven fixed numerical tolerance',()=>{
  assert.equal(typeof api.computeViewerClearance,'function');
  const result=api.computeViewerClearance({a:cube(),b:cube([3,.25,.25],[4,.75,.75])});
  assert.equal(result.status,'CLEAR');assert(Math.abs(result.distanceWorld-2)<1e-9);
  assert(Math.abs(result.points[0][0]-1)<1e-9);assert(Math.abs(result.points[1][0]-3)<1e-9);
  assert(result.diagnostics.toleranceWorld>0);assert.equal(result.diagnostics.complete,true);
});

test('two closed boxes sharing a face are contact at zero rather than penetration or positive clearance',()=>{
  const result=api.computeViewerClearance({a:cube(),b:cube([1,0,0],[2,1,1])});
  assert.equal(result.status,'CONTACT');assert.equal(result.distanceWorld,0);
});

test('contained and penetrating solids never become a usable positive gap',()=>{
  const contained=api.computeViewerClearance({a:cube([.2,.2,.2],[.8,.8,.8]),b:cube()});
  assert.equal(contained.status,'CONTAINMENT');assert.equal(contained.distanceWorld,null);assert(contained.diagnostics.surfaceDistanceWorld>0);
  for(const other of [cube([.5,.25,.25],[1.5,.75,.75]),cube()]){
    const overlap=api.computeViewerClearance({a:cube(),b:other});
    assert.equal(overlap.status,'INTERSECTION');assert.equal(overlap.distanceWorld,0);
  }
});

test('contact is invariant under a shared non-axis-aligned placement',()=>{
  const rotate=surface=>({complete:true,trianglePositions:Float64Array.from(surface.trianglePositions,(_,i)=>{
    const offset=i-i%3,x=surface.trianglePositions[offset],y=surface.trianglePositions[offset+1],z=surface.trianglePositions[offset+2],angle=.37;
    return i%3===0?100+Math.cos(angle)*x-Math.sin(angle)*y:i%3===1?-43+Math.sin(angle)*x+Math.cos(angle)*y:7+z;
  })});
  const result=api.computeViewerClearance({a:rotate(cube()),b:rotate(cube([1,0,0],[2,1,1]))});
  assert.equal(result.status,'CONTACT');assert.equal(result.distanceWorld,0);
});

test('closed edge topology alone cannot authorize a positive gap from self-intersecting multipart geometry',()=>{
  const first=cube(),second=cube([.5,.25,.25],[1.5,.75,.75]);
  const a={complete:true,trianglePositions:new Float64Array([...first.trianglePositions,...second.trianglePositions])};
  const result=api.computeViewerClearance({a,b:cube([4,0,0],[5,1,1])});
  assert.equal(result.status,'UNRELIABLE');assert.equal(result.distanceWorld,null);
  assert.equal(result.diagnostics.reason,'SELF_INTERSECTION_OR_UNION_UNVERIFIED');
});

test('nested shells cannot masquerade as empty space through even-odd cancellation',()=>{
  const outer=cube([0,0,0],[3,3,3]),inner=cube([1,1,1],[2,2,2]);
  const a={complete:true,trianglePositions:new Float64Array([...outer.trianglePositions,...inner.trianglePositions])};
  const result=api.computeViewerClearance({a,b:cube([1.2,1.2,1.2],[1.8,1.8,1.8])});
  assert.equal(result.status,'UNRELIABLE');assert.equal(result.distanceWorld,null);assert.equal(result.diagnostics.reason,'NESTED_SHELLS_UNVERIFIED');
  // Exact independently reviewed counterexample, including an opposite-winding cavity boundary.
  const outerTen=cube([0,0,0],[10,10,10]),innerSix=cube([2,2,2],[8,8,8]),inside=cube([3,3,3],[4,4,4]);
  const reversed=new Float64Array(innerSix.trianglePositions);
  for(let offset=0;offset<reversed.length;offset+=9)for(let k=0;k<3;k++)[reversed[offset+3+k],reversed[offset+6+k]]=[reversed[offset+6+k],reversed[offset+3+k]];
  for(const innerPositions of [innerSix.trianglePositions,reversed]){
    const checked=api.computeViewerClearance({a:{complete:true,trianglePositions:new Float64Array([...outerTen.trianglePositions,...innerPositions])},b:inside});
    assert.equal(checked.status,'UNRELIABLE');assert.equal(checked.distanceWorld,null);assert.equal(checked.diagnostics.reason,'NESTED_SHELLS_UNVERIFIED');
  }
});

test('a pinched nonmanifold vertex is unavailable even when every edge has two faces',()=>{
  const one=cube(),two=cube([1,1,1],[2,2,2]);
  const a={complete:true,trianglePositions:new Float64Array([...one.trianglePositions,...two.trianglePositions])};
  const result=api.computeViewerClearance({a,b:cube([4,0,0],[5,1,1])});
  assert.equal(result.status,'UNRELIABLE');assert.equal(result.distanceWorld,null);assert.equal(result.diagnostics.topologyA.manifoldVertices,false);
});

test('the nearest pair may be in the middle of two edges with no nearest vertex',()=>{
  const result=api.closestPointsBetweenTriangles([0,-2,0,0,2,0,-1,-1,0],[-2,0,2,2,0,2,0,0,3]);
  assert(Math.abs(result.distanceWorld-2)<1e-12);
  assert.deepEqual(result.points,[[0,0,0],[0,0,2]]);
});

test('world distance remains correct at tiny scale and after rotated scaled billion-unit placement',()=>{
  const transform=(surface,scale,shift)=>({complete:true,trianglePositions:Float64Array.from(surface.trianglePositions,(_,i)=>{
    const start=i-i%3,x=surface.trianglePositions[start]*scale,y=surface.trianglePositions[start+1]*scale,z=surface.trianglePositions[start+2]*scale;
    return i%3===0?shift+Math.cos(.37)*x-Math.sin(.37)*y:i%3===1?-shift+Math.sin(.37)*x+Math.cos(.37)*y:shift+z;
  })});
  for(const [scale,shift,tolerance]of [[1e-6,0,1e-11],[3,1e9,1e-5]]){
    const result=api.computeViewerClearance({a:transform(cube(),scale,shift),b:transform(cube([3,.25,.25],[4,.75,.75]),scale,shift)});
    assert.equal(result.status,'CLEAR');assert(Math.abs(result.distanceWorld-2*scale)<tolerance);
    assert(Math.abs(Math.hypot(...result.points[0].map((v,k)=>v-result.points[1][k]))-result.distanceWorld)<tolerance);
  }
});

test('open or degenerate geometry and exhausted budgets never return a usable positive clearance',()=>{
  const open={complete:true,trianglePositions:new Float64Array([0,0,0,1,0,0,0,1,0])};
  const above={complete:true,trianglePositions:new Float64Array([0,0,2,1,0,2,0,1,2])};
  const incomplete=api.computeViewerClearance({a:{...open,complete:false},b:above});assert.equal(incomplete.status,'UNRELIABLE');assert.equal(incomplete.distanceWorld,null);
  const result=api.computeViewerClearance({a:open,b:above});assert.equal(result.status,'UNRELIABLE');assert.equal(result.distanceWorld,null);assert.equal(result.diagnostics.surfaceDistanceWorld,2);
  const bad=api.computeViewerClearance({a:{complete:true,trianglePositions:new Float64Array([0,0,0,1,0,0,2,0,0])},b:above});assert.equal(bad.status,'UNRELIABLE');assert.equal(bad.distanceWorld,null);
  for(const budget of [{maxTriangles:10},{maxBytes:1000},{maxNodePairs:1},{maxTrianglePairs:1},{maxMilliseconds:.000001}]){
    const limited=api.computeViewerClearance({a:cube(),b:cube([3,0,0],[4,1,1]),budget});assert.equal(limited.status,'BUDGET_EXCEEDED');assert.equal(limited.distanceWorld,null);
  }
  assert.equal(api.computeViewerClearance({a:cube(),b:cube(),budget:{shouldCancel:()=>true}}).status,'CANCELLED');
});

test('floating-point overflow is unavailable rather than a certified solid or an infinite gap',()=>{
  const scaled=surface=>({complete:true,trianglePositions:Float64Array.from(surface.trianglePositions,value=>value*1e110)});
  const result=api.computeViewerClearance({a:scaled(cube()),b:scaled(cube([3,0,0],[4,1,1]))});
  assert.equal(result.status,'UNRELIABLE');assert.equal(result.distanceWorld,null);assert.equal(result.diagnostics.topologyA.nonzeroVolume,false);
});

test('nearly parallel skew edges retain the interior closest pair despite cancellation in dot-product determinants',()=>{
  const result=api.closestPointsBetweenTriangles([0,0,0,1,0,0,0,-1,0],[-1,1e-9,-5e-9,2,1e-9,5e-9,-1,1,-5e-9],{toleranceWorld:1e-12});
  assert(Math.abs(result.distanceWorld-1e-9)<1e-14);assert(Math.abs(result.points[0][0]-.5)<1e-7);
});
