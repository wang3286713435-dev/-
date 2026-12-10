import test from 'node:test';
import assert from 'node:assert/strict';
import { sampleArtifactPath, readSampleRequest } from '../src/viewer-sample-source.mjs';

test('sample source rejects external URLs, traversal, and session endpoints', () => {
  for (const input of ['https://example.com/model.frag', '../model.frag', '/api/viewer-session', 'session']) {
    assert.throws(() => sampleArtifactPath(input));
  }
  assert.equal(sampleArtifactPath('model.frag'), '/assets/model.frag');
});


test('sample reports missing conversion output and refuses arbitrary manifest paths', async () => {
  await assert.rejects(readSampleRequest(async () => new Response(null, { status: 404 })), /尚未准备好/);
  const manifest = { profile: 'BIM_VIEW', publicationState: 'CANDIDATE_UNBOUND', source: {checksum: 'a'.repeat(64), sizeBytes: 100}, artifacts: [
    { slot: 'FRAGMENTS_MODEL', path: 'https://elsewhere/model.frag', sizeBytes: 10 },
    { slot: 'COMPONENT_INDEX', path: 'component-index.json', sizeBytes: 10 },
    { slot: 'RELATIONS', path: 'relations.json', sizeBytes: 10 },
    { slot: 'PROPERTIES', path: 'properties.json', sizeBytes: 10 },
    { slot: 'MODEL_METADATA', path: 'model-metadata.json', sizeBytes: 10 },
  ] };
  await assert.rejects(readSampleRequest(async () => Response.json(manifest)), /不完整/);
  manifest.artifacts[0].path = 'model.frag';
  const paths = [];
  const request = await readSampleRequest(async (path) => { paths.push(path); return Response.json(manifest); });
  assert.deepEqual(paths, ['/assets/manifest.json']);
  assert.equal(request.fragment, '/assets/model.frag');
  assert.equal(request.fragmentSizeBytes, 10);
});

test('sample identity is derived from the validated source snapshot', async () => {
  const manifest = { profile: 'BIM_VIEW', publicationState: 'CANDIDATE_UNBOUND', source: {checksum:'b'.repeat(64),sizeBytes:123}, artifacts: [['FRAGMENTS_MODEL','model.frag'],['COMPONENT_INDEX','component-index.json'],['RELATIONS','relations.json'],['PROPERTIES','properties.json'],['MODEL_METADATA','model-metadata.json']].map(([slot,path])=>({slot,path,sizeBytes:1})) };
  const request = await readSampleRequest(async()=>Response.json(manifest));
  assert.equal(request.modelId, 'sample-'+'b'.repeat(64));
  assert.equal(request.revisionId, 'snapshot-'+'b'.repeat(64)+'-123');
  manifest.source.checksum='../../wrong';
  await assert.rejects(readSampleRequest(async()=>Response.json(manifest)), /来源快照标识无效/);
});

test('sample preserves exact manifest bytes for sidecar bindings and reads only configured fixed sidecars', async () => {
  const { createHash } = await import('node:crypto');
  const source = { checksum: 'b'.repeat(64), sizeBytes: 123, ifcSchema: 'IFC2X3' };
  const manifest = { profile: 'BIM_VIEW', publicationState: 'CANDIDATE_UNBOUND', source, artifacts:
    [['FRAGMENTS_MODEL','model.frag'],['COMPONENT_INDEX','component-index.json'],['RELATIONS','relations.json'],['PROPERTIES','properties.json'],['MODEL_METADATA','model-metadata.json']]
      .map(([slot,path])=>({slot,path,sizeBytes:1,checksum:(slot==='FRAGMENTS_MODEL'?'c':'d').repeat(64)})) };
  const raw = JSON.stringify(manifest, null, 2)+'\n';
  const sidecar = JSON.stringify({ actualEvidence: true });
  const checksum = createHash('sha256').update(sidecar).digest('hex');
  const paths=[];
  const request=await readSampleRequest(async path=>{paths.push(path);return new Response(path==='/assets/manifest.json'?raw:sidecar)}, undefined,
    { classification:{path:'/assets/engineering-classification.json',sizeBytes:Buffer.byteLength(sidecar),checksum} });
  assert.equal(request.baseArtifactManifestSha256, createHash('sha256').update(raw).digest('hex'));
  assert.equal(request.sourceSizeBytes,123); assert.equal(request.sourceIfcSchema,'IFC2X3');
  assert.equal(request.fragmentSha256,'c'.repeat(64));assert.equal(request.componentIndexSha256,'d'.repeat(64));
  assert.equal(request.relationsSha256, 'd'.repeat(64));
  assert.deepEqual(request.sampleSidecars.classification,{actualEvidence:true});
  assert.deepEqual(paths,['/assets/manifest.json','/assets/engineering-classification.json']);
});

test('sample rejects sidecar path, byte-size and checksum mismatches before accepting evidence', async () => {
  const { createHash } = await import('node:crypto');
  const manifest={profile:'BIM_VIEW',publicationState:'CANDIDATE_UNBOUND',source:{checksum:'b'.repeat(64),sizeBytes:123,ifcSchema:'IFC2X3'},artifacts:
    [['FRAGMENTS_MODEL','model.frag'],['COMPONENT_INDEX','component-index.json'],['RELATIONS','relations.json'],['PROPERTIES','properties.json'],['MODEL_METADATA','model-metadata.json']].map(([slot,path])=>({slot,path,sizeBytes:1,checksum:'c'.repeat(64)}))};
  const body='{}',checksum=createHash('sha256').update(body).digest('hex');
  const valid={path:'/assets/model-appearance.json',sizeBytes:2,checksum};
  for(const descriptor of [{...valid,path:'https://outside/model-appearance.json'},{...valid,path:'/assets/../model-appearance.json'},{...valid,path:'/api/viewer-session'},{...valid,sizeBytes:3},{...valid,checksum:'0'.repeat(64)}]) {
    await assert.rejects(readSampleRequest(async path=>path==='/assets/manifest.json'?Response.json(manifest):new Response(body),undefined,{material:descriptor}),/侧车/);
  }
});

test('an explicit enriched classification uses only the second fixed path with its own byte binding', async () => {
  const { createHash } = await import('node:crypto');
  const manifest = { profile: 'BIM_VIEW', publicationState: 'CANDIDATE_UNBOUND', source: { checksum: 'b'.repeat(64), sizeBytes: 123, ifcSchema: 'IFC2X3' }, artifacts:
    [['FRAGMENTS_MODEL','model.frag'],['COMPONENT_INDEX','component-index.json'],['RELATIONS','relations.json'],['PROPERTIES','properties.json'],['MODEL_METADATA','model-metadata.json']]
      .map(([slot,path])=>({slot,path,sizeBytes:1,checksum:'c'.repeat(64)})) };
  const body = JSON.stringify({ schemaVersion: 'bim-lw-engineering-classification-evidence/2' });
  const descriptor = { path: '/assets/engineering-classification-v2.json', sizeBytes: Buffer.byteLength(body),
    checksum: createHash('sha256').update(body).digest('hex') };
  const paths = [];
  const request = await readSampleRequest(async path => { paths.push(path); return path === '/assets/manifest.json'
    ? Response.json(manifest) : new Response(body); }, undefined, { classification: descriptor });
  assert.equal(request.sampleSidecars.classification.schemaVersion, 'bim-lw-engineering-classification-evidence/2');
  assert.deepEqual(paths, ['/assets/manifest.json', descriptor.path]);
  for (const path of ['/assets/engineering-classification-v3.json', '/assets/other.json', descriptor.path + '?source=other']) {
    await assert.rejects(readSampleRequest(async () => Response.json(manifest), undefined,
      { classification: { ...descriptor, path } }), /侧车/);
  }
});

test('host source grants are resolved before sidecars and a model-only source performs no inspection reads',async()=>{
 const {createHash}=await import('node:crypto');
 const manifest={profile:'BIM_VIEW',publicationState:'CANDIDATE_UNBOUND',source:{checksum:'b'.repeat(64),sizeBytes:123,ifcSchema:'IFC4'},artifacts:
  [['FRAGMENTS_MODEL','model.frag'],['COMPONENT_INDEX','component-index.json'],['RELATIONS','relations.json'],['PROPERTIES','properties.json'],['MODEL_METADATA','model-metadata.json']].map(([slot,path])=>({slot,path,sizeBytes:1,checksum:'c'.repeat(64)}))};
 const body='{}',checksum=createHash('sha256').update(body).digest('hex'),sidecars={classification:{path:'/assets/engineering-classification.json',sizeBytes:2,checksum},material:{path:'/assets/model-appearance.json',sizeBytes:2,checksum}},paths=[],identities=[];
 const request=await readSampleRequest(async path=>{paths.push(path);return path==='/assets/manifest.json'?Response.json(manifest):new Response(body);},undefined,sidecars,{getAllowedActions:identity=>{identities.push(identity);return Object.freeze(['VIEW_MODEL']);}});
 assert.deepEqual(paths,['/assets/manifest.json']);assert.deepEqual(request.allowedActions,['VIEW_MODEL']);assert(Object.isFrozen(request.allowedActions));
 assert.deepEqual(identities,[{modelId:'sample-'+'b'.repeat(64),revisionId:'snapshot-'+'b'.repeat(64)+'-123',fragmentSha256:'c'.repeat(64)}]);assert(Object.isFrozen(identities[0]));
 assert.equal(request.sampleSidecars,undefined);assert.equal(Object.hasOwn(request,'token'),false);
});

test('sources without property grants do not publish a sharded summary or detail read capability',async()=>{
 const manifest={manifestSchemaVersion:'bim-lw-local-preview-artifact-set/1',profile:'MAC_NATIVE_PREVIEW',publicationState:'LOCAL_PREVIEW_ONLY',readyForBimView:false,standardCandidateCompliant:false,
  source:{checksum:'b'.repeat(64),sizeBytes:123,ifcSchema:'IFC4'},artifacts:[['FRAGMENTS_MODEL','model.frag'],['COMPONENT_INDEX','component-index.json'],['RELATIONS','relations.json'],['LOCAL_PROPERTIES_SUMMARY','properties.json'],['MODEL_METADATA','model-metadata.json']].map(([slot,path])=>({slot,path,sizeBytes:2,checksum:'c'.repeat(64)})),
  localPreview:{independentGeometryValidation:'NOT_COMPLETED',validationProfile:'SEMANTIC_REPRESENTATION_COVERAGE',properties:{layout:'PER_COMPONENT',shardSchemaVersion:'bim-lw-local-component-properties/1',standardPropertiesBudgetBytes:134217728,originalPropertiesJsonBytes:10,recordCount:1,totalShardBytes:2,maxShardSizeBytes:2,summary:{path:'properties.json',sizeBytes:2,checksum:'c'.repeat(64)},shards:[{localId:7,sourceStableId:'source-guid',path:'properties/component-7.json',checksum:'d'.repeat(64),sizeBytes:2}]}}};
 const request=await readSampleRequest(async()=>Response.json(manifest),undefined,undefined,{getAllowedActions:()=>['VIEW_MODEL','VIEW_COMPONENT_LIST']});
 assert.equal(request.localPreviewProperties,undefined);assert.equal(request.profile,'MAC_NATIVE_PREVIEW');
 const {readSamplePropertySummary,readSampleComponentRecords}=await import('../src/viewer-sample-properties.mjs');let reads=0;
 assert.equal(await readSamplePropertySummary(request,{fetchArtifact:()=>{reads++;throw Error('must not read');}}),null);
 await assert.rejects(readSampleComponentRecords(request,{stableId:'source-guid',localIds:[7]},{fetchArtifact:()=>{reads++;throw Error('must not read');}}),/未授权/);assert.equal(reads,0);
});

test('cancellation does not wait for a pending host grant resolver to settle',async()=>{
 const manifest={profile:'BIM_VIEW',publicationState:'CANDIDATE_UNBOUND',source:{checksum:'b'.repeat(64),sizeBytes:123},artifacts:[['FRAGMENTS_MODEL','model.frag'],['COMPONENT_INDEX','component-index.json'],['RELATIONS','relations.json'],['PROPERTIES','properties.json'],['MODEL_METADATA','model-metadata.json']].map(([slot,path])=>({slot,path,sizeBytes:1}))};
 const controller=new AbortController();let resolveGrants,settled='pending';
 const observed=readSampleRequest(async()=>Response.json(manifest),controller.signal,undefined,{getAllowedActions:()=>new Promise(resolve=>resolveGrants=resolve)}).then(value=>{settled='resolved';return value;},error=>{settled='rejected';return error;});
 await new Promise(setImmediate);assert.equal(typeof resolveGrants,'function');controller.abort();await new Promise(setImmediate);const atAbort=settled;
 resolveGrants(['VIEW_MODEL']);const outcome=await observed;assert.equal(atAbort,'rejected');assert.equal(outcome.name,'AbortError');
});

test('unknown, absent, duplicate and model-denied host grants never fall back to the legacy full grant',async()=>{
 const manifest={profile:'BIM_VIEW',publicationState:'CANDIDATE_UNBOUND',source:{checksum:'b'.repeat(64),sizeBytes:123},artifacts:[['FRAGMENTS_MODEL','model.frag'],['COMPONENT_INDEX','component-index.json'],['RELATIONS','relations.json'],['PROPERTIES','properties.json'],['MODEL_METADATA','model-metadata.json']].map(([slot,path])=>({slot,path,sizeBytes:1}))};
 for(const values of [undefined,[],['VIEW_COMPONENT_LIST'],['VIEW_MODEL','ADMIN'],['VIEW_MODEL','VIEW_MODEL'],new Array(1)]){
  const paths=[];
  await assert.rejects(readSampleRequest(async path=>{paths.push(path);return Response.json(manifest);},undefined,undefined,{getAllowedActions:()=>values}),error=>error instanceof TypeError||error.code==='SAMPLE_MODEL_PERMISSION_DENIED');
  assert.deepEqual(paths,['/assets/manifest.json']);
 }
 const request=await readSampleRequest(async()=>Response.json(manifest));assert.deepEqual(request.allowedActions,['VIEW_MODEL','VIEW_COMPONENT_LIST','VIEW_COMPONENT_PROPERTIES']);
});
