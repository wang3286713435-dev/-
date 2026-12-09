const test=require('node:test'),assert=require('node:assert/strict');
const {sectionPlanes,clipSample}=require('./clipping.cjs');
const I=[1,0,0,0,0,1,0,0,0,0,1,0,0,0,0,1];
const tri=(p)=>({positions:Float32Array.from(p.flat()),indices:Uint16Array.of(0,1,2),transform:{elements:I}});
test('cuts a triangle at its actual world intersection with positive half-space',()=>{
 const planes=sectionPlanes([{kind:'plane',normal:[1,0,0],position:[1,0,0],flipped:true}]);
 const result=clipSample(tri([[0,0,0],[2,0,0],[2,2,0]]),planes,I);
 assert.equal(result.kind,'cut');
 assert.deepEqual(result.triangles,[[[1,1,0],[1,0,0],[2,0,0]],[[1,1,0],[2,0,0],[2,2,0]]]);
});
test('boxes intersect all six halfspaces after instance placement, including triangles with every original vertex outside',()=>{
 const planes=sectionPlanes([{kind:'box',bounds:{min:[10,-1,-1],max:[11,1,1]}}]);
 const trans=[...I];trans[12]=10;
 const mesh=tri([[-3,-2,0],[4,-2,0],[0,4,0]]);
 const result=clipSample(mesh,planes,trans);
 assert.equal(result.kind,'cut');assert.ok(result.triangles.length);
 for(const p of result.triangles.flat())assert.ok(p[0]>=-1e-7&&p[0]<=1.0000001&&Math.abs(p[1])<=1.0000001);
});
test('inside instances remain whole, outside and mere tangency have no surface',()=>{
 const [p]=sectionPlanes([{kind:'line',normal:[1,0,0],start:[0,0,0],end:[0,1,0]}]);
 assert.equal(clipSample(tri([[1,0,0],[2,0,0],[1,1,0]]),[p],I).kind,'inside');
 assert.equal(clipSample(tri([[0,0,0],[-2,0,0],[-1,1,0]]),[p],I).kind,'outside');
});
