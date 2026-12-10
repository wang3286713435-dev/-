/** Keep Float32 GPU vertices near zero; world origin stays in the double precision transform. */
export function viewerMeasurementCoordinates(points){
 if(!Array.isArray(points)||!points.length)throw new TypeError('At least one measurement point required');
 const values=points.map(point=>{if(!Array.isArray(point)||point.length!==3||Array.from(point).some(value=>!Number.isFinite(value)))throw new TypeError('Finite point required');return Array.from(point);});
 const origin=values[0];const relative=new Float32Array(values.flatMap(point=>point.map((v,i)=>v-origin[i])));
 if(!relative.every(Number.isFinite))throw new RangeError('Measurement extent exceeds drawing range');return {origin,relative};
}
