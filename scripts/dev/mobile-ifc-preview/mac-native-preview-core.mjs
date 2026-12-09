// Pure local packaging checks; no standard Worker pipeline is imported or changed.
import { createHash } from 'node:crypto';
export const PROFILE = 'MAC_NATIVE_PREVIEW';
export const sha256 = bytes => createHash('sha256').update(bytes).digest('hex');

export function shardProperties(properties, components, jsonBytes, write) {
  const byId=new Map(components.map(c=>[c.localId,c]));
  if(byId.size!==components.length || properties.records.length!==components.length) throw new Error('Property identity coverage mismatch');
  const shards=[],records=[],seen=new Set();
  let maxShardSizeBytes=0,totalShardBytes=0;
  // Hash the exact canonical collection a record at a time. Whole-model JSON can
  // exceed V8's string limit even when each complete component record is small.
  const originalHash=createHash('sha256');let originalPropertiesJsonBytes=0,ending;
  const append=bytes=>{originalHash.update(bytes);originalPropertiesJsonBytes+=Buffer.byteLength(bytes);};
  for(const record of properties.records){
    const component=byId.get(record.localId);
    if(!component || component.sourceStableId!==record.sourceStableId || !Number.isSafeInteger(record.localId)
        || record.localId<=0 || seen.has(record.localId))throw new Error('Property identity mismatch');
    seen.add(record.localId);
    const single=Buffer.from(jsonBytes({...properties,records:[record]})).toString('utf8');
    const marker=single.indexOf('"records"'),start=single.indexOf('[',marker),end=single.lastIndexOf(']');
    if(marker<0||start<0||end<=start)throw new Error('Unsupported canonical properties encoding');
    const inside=single.slice(start+1,end),leading=inside.match(/^\s*/)[0],trailing=inside.match(/\s*$/)[0];
    if(!shards.length)append(single.slice(0,start+1));else append(',');
    append(leading);append(inside.slice(leading.length,inside.length-trailing.length));
    ending=trailing+single.slice(end);
    const path=`properties/component-${record.localId}.json`;
    const content=jsonBytes({schemaVersion:'bim-lw-local-component-properties/1',record});
    write(path,content);
    shards.push({localId:record.localId,sourceStableId:record.sourceStableId,path,checksum:sha256(content),sizeBytes:content.byteLength});
    maxShardSizeBytes=Math.max(maxShardSizeBytes,content.byteLength);totalShardBytes+=content.byteLength;
    const attributes=Object.fromEntries(Object.entries(record.attributes).filter(([,value])=>value===null||['string','number','boolean'].includes(typeof value)));
    records.push({localId:record.localId,sourceStableId:record.sourceStableId,ifcType:component.ifcClass,attributes,propertySets:[]});
  }
  if(ending===undefined)append(jsonBytes(properties));else append(ending);
  return {shards,maxShardSizeBytes,totalShardBytes,originalPropertiesJsonBytes,
    originalPropertiesJsonSha256:originalHash.digest('hex'),
    summary:{schemaVersion:'bim-lw-properties/1',profile:PROFILE,contentScope:'SUMMARY_ONLY',complete:false,records}};
}

export function compareSemanticCoverage(inventory, components) {
  const byGuid = new Map(), byExpress = new Map();
  for (const product of inventory.products) {
    if (!Number.isSafeInteger(product.expressId) || product.expressId <= 0 || !product.globalId
        || byGuid.has(product.globalId) || byExpress.has(product.expressId)) throw new Error('Invalid source product identity');
    byGuid.set(product.globalId,product); byExpress.set(product.expressId,product);
  }
  const seen = new Set(), extraGeometry = [];
  for (const component of components) {
    const product = byGuid.get(component.sourceStableId);
    if (!product || product.expressId !== component.localId || product.ifcClass.toUpperCase() !== component.ifcClass.toUpperCase()
        || seen.has(product.globalId)) throw new Error('Fragments geometry/source identity join mismatch');
    seen.add(product.globalId);
    if (!product.pickableCandidate) extraGeometry.push({...product,reason:'NOT_IN_SEMANTIC_PICKABLE_CANDIDATE_SET'});
  }
  const candidates = inventory.products.filter(x=>x.pickableCandidate);
  return {
    validationProfile:'SEMANTIC_REPRESENTATION_COVERAGE',semanticOnly:true,
    independentGeometryValidation:'NOT_COMPLETED',independentTessellationVerified:false,
    sourceRepresentationCoverage:'NOT_VERIFIED_BY_INDEPENDENT_TESSELLATION',
    sourceProductCount:inventory.products.length,sourceRepresentationCount:inventory.products.filter(x=>x.hasRepresentation).length,
    semanticCandidateCount:candidates.length,actualGeometryCount:components.length,
    matchedCandidateCount:candidates.filter(x=>seen.has(x.globalId)).length,
    missingCandidates:candidates.filter(x=>!seen.has(x.globalId)).map(x=>({...x,reason:'NO_FRAGMENTS_GEOMETRY_FOR_SEMANTIC_CANDIDATE'})),
    extraGeometry,sourceIdentityJoinsVerified:true,
  };
}
