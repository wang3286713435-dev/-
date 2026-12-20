import test from 'node:test';
import assert from 'node:assert/strict';
import {createHash} from 'node:crypto';
import {readSampleFederation} from '../src/viewer-federation-source.mjs';
const hash=value=>createHash('sha256').update(value).digest('hex');
function fixture(keys=['A','S']){
 const requests=[],files=new Map();
 const members=keys.map((key,index)=>{
  const sourceSha256=String(index+1).repeat(64),fragmentSha256=String(index+3).repeat(64);
  const body=JSON.stringify({profile:'BIM_VIEW',publicationState:'CANDIDATE_UNBOUND',source:{checksum:sourceSha256,sizeBytes:100+index,ifcSchema:'IFC4'},artifacts:[['FRAGMENTS_MODEL','model.frag'],['COMPONENT_INDEX','component-index.json'],['RELATIONS','relations.json'],['PROPERTIES','properties.json'],['MODEL_METADATA','model-metadata.json']].map(([slot,path])=>({slot,path,sizeBytes:1,checksum:slot==='FRAGMENTS_MODEL'?fragmentSha256:'f'.repeat(64)}))});
  files.set(`/models/${key}/assets/manifest.json`,body);
  return {key,name:key==='A'?'建筑':'结构',discipline:key,fileName:key+'.ifc',resourcePrefix:'/models/'+key,sourceSha256,manifestSha256:hash(body),geometryUnit:{evidence:'CONVERTER_GEOMETRY_FRAME',symbol:'m',metersPerUnit:1,fragmentSha256}};
 });
 const catalog={schemaVersion:'bim-viewer-federation-preview/1',publicationState:'LOCAL_PREVIEW_ONLY',coordinateSystemKey:'test-shared-project',members};
 const fetch=async(path,options)=>{requests.push({path,options});return path==='/assets/federation.json'?Response.json(catalog):new Response(files.get(path)??'x');};
 return {catalog,members,requests,files,fetch};
}
test('separate fixed-revision sample sources retain their own resource boundaries and facts',async()=>{
 const f=fixture(),result=await readSampleFederation(f.fetch);
 assert.equal(result.members.length,2);
 assert.notEqual(result.members[0].request.modelId,result.members[1].request.modelId);
 assert.equal(result.members[0].request.fragment,'/assets/model.frag');
 await result.members[1].fetchArtifact('/assets/model.frag');
 assert.equal(f.requests.at(-1).path,'/models/S/assets/model.frag');
 assert.equal(f.requests.at(-1).options.credentials,'omit');
 assert.equal(result.members[0].geometryUnit.fragmentSha256,'3'.repeat(64));
 assert(Object.isFrozen(result.members[0]));
});

test('fresh catalogs and manifests authorize cacheable bound payloads without relaxing resource scope',async()=>{
 const f=fixture(),result=await readSampleFederation(f.fetch);
 assert(f.requests.filter(r=>r.path.endsWith('manifest.json')||r.path==='/assets/federation.json').every(r=>r.options.cache==='no-store'));
 await result.members[0].fetchArtifact('/assets/model.frag');
 assert.equal(f.requests.at(-1).options.cache,'default');assert.equal(f.requests.at(-1).options.credentials,'omit');
 await result.members[0].fetchArtifact('/assets/model.frag',{cache:'no-store'});
 assert.equal(f.requests.at(-1).options.cache,'no-store','an explicit network-only read is retained');
 assert.throws(()=>result.members[0].fetchArtifact('/assets/unbound.json'),/不受支持/);
});

test('a member cannot redirect its files or claim another conversion snapshot',async()=>{
 const f=fixture();f.members[1].resourcePrefix='/models/S/../../api';
 await assert.rejects(readSampleFederation(f.fetch),/资源路径无效/);
 assert.deepEqual(f.requests.map(r=>r.path),['/assets/federation.json']);
 const g=fixture();g.members[1].manifestSha256='e'.repeat(64);
 await assert.rejects(readSampleFederation(g.fetch),/校验不一致/);
 const h=fixture();h.members[1].geometryUnit.fragmentSha256='e'.repeat(64);
 await assert.rejects(readSampleFederation(h.fetch),/校验不一致/);
});

const deferred=()=>{let resolve;const promise=new Promise(done=>{resolve=done;});return {promise,resolve};};
const flush=async()=>{for(let index=0;index<40;index++)await Promise.resolve();};
test('manifest validation keeps at most two complete body tasks in flight and preserves catalog order',async()=>{
 const f=fixture(['A','E','M','P','S']),opened=[],controllers=new Map();let active=0,maximum=0;
 const fetching=async(path,options)=>{
  if(path==='/assets/federation.json')return f.fetch(path,options);
  const key=path.split('/')[2];opened.push(key);active++;maximum=Math.max(maximum,active);
  return new Response(new ReadableStream({start(controller){controllers.set(key,controller);}}));
 };
 const pending=readSampleFederation(fetching);await flush();
 assert.deepEqual(opened,['A','E'],'second fetch must start without waiting for first full manifest');
 assert.equal(active,2);assert.equal(maximum,2);
 const finish=async key=>{const controller=controllers.get(key);controller.enqueue(new TextEncoder().encode(f.files.get(`/models/${key}/assets/manifest.json`)));active--;controller.close();await flush();};
 await finish('E');assert.deepEqual(opened,['A','E','M']);assert.equal(maximum,2);
 await finish('M');assert.deepEqual(opened,['A','E','M','P']);
 await finish('P');assert.deepEqual(opened,['A','E','M','P','S']);
 await finish('S');await finish('A');const result=await pending;
 assert.deepEqual(result.members.map(member=>member.key),['A','E','M','P','S']);assert.equal(maximum,2);assert.equal(active,0);
});

test('a failed manifest aborts another open body and never starts a later catalog member',async()=>{
 const f=fixture(['A','E','M']),opened=[],signals=new Map();let finishFirst,cancelled=false;
 const observed=readSampleFederation(async(path,options)=>{
  if(path==='/assets/federation.json')return f.fetch(path,options);
  const key=path.split('/')[2];opened.push(key);signals.set(key,options.signal);
  return new Response(new ReadableStream({start(controller){if(key==='A')finishFirst=()=>{controller.enqueue(new TextEncoder().encode('{broken'));controller.close();};},cancel(){if(key==='E')cancelled=true;}}));
 }).catch(error=>error);
 await flush();assert.deepEqual(opened,['A','E']);finishFirst();const error=await observed;await flush();
 assert(error instanceof SyntaxError);assert.equal(signals.get('E').aborted,true);assert.equal(cancelled,true);assert.deepEqual(opened,['A','E']);
});

test('caller cancellation closes both manifest bodies promptly without scheduling another source',async()=>{
 const f=fixture(['A','E','M']),controller=new AbortController(),opened=[],cancelled=[];
 const observed=readSampleFederation(async(path,options)=>{
  if(path==='/assets/federation.json')return f.fetch(path,options);
  const key=path.split('/')[2];opened.push(key);
  return new Response(new ReadableStream({cancel(){cancelled.push(key);}}));
 },controller.signal).catch(error=>error);
 await flush();controller.abort();const error=await observed;await flush();
 assert.equal(error.name,'AbortError');assert.deepEqual(opened,['A','E']);assert.deepEqual(cancelled.sort(),['A','E']);
});

test('each complete manifest task has a finite 120-second deadline and cancels its sibling',async t=>{
 t.mock.timers.enable({apis:['setTimeout']});
 const f=fixture(['A','E','M']),signals=[],cancelled=[];let state='pending';
 const observed=readSampleFederation(async(path,options)=>{
  if(path==='/assets/federation.json')return f.fetch(path,options);
  const key=path.split('/')[2];signals.push(options.signal);
  return new Response(new ReadableStream({cancel(){cancelled.push(key);}}));
 }).then(value=>{state='resolved';return value;},error=>{state='rejected';return error;});
 await flush();t.mock.timers.tick(119_999);await flush();assert.equal(state,'pending');
 t.mock.timers.tick(1);const error=await observed;await flush();
 assert.equal(error.code,'FEDERATION_MANIFEST_TIMEOUT');assert.match(error.message,/专业 A/);
 assert(signals.every(signal=>signal.aborted));assert.deepEqual(cancelled.sort(),['A','E']);
});

test('successful manifest deadlines are cleared and later member reads follow only the original caller signal',async t=>{
 t.mock.timers.enable({apis:['setTimeout']});
 const f=fixture(),controller=new AbortController(),result=await readSampleFederation(f.fetch,controller.signal);
 t.mock.timers.tick(120_001);await flush();
 await result.members[0].fetchArtifact('/assets/model.frag');assert.equal(f.requests.at(-1).options.signal.aborted,false);
 const before=f.requests.length;controller.abort();
 assert.throws(()=>result.members[0].fetchArtifact('/assets/model.frag'),{name:'AbortError'});
 assert.equal(f.requests.length,before,'a cancelled caller cannot begin another artifact request');
});

test('each source keeps its host grants and the injected transport for initial and later artifact reads',async()=>{
 const f=fixture(),sidecar='{}',descriptor={path:'/assets/engineering-classification.json',sizeBytes:2,checksum:hash(sidecar)},identities=[];
 for(const member of f.members){member.sidecars={classification:descriptor};f.files.set(`${member.resourcePrefix}${descriptor.path}`,sidecar);}
 const member=f.members[1],manifestPath=member.resourcePrefix+'/assets/manifest.json',manifest=JSON.parse(f.files.get(manifestPath)),geometry='model-only geometry';
 const artifact=manifest.artifacts.find(value=>value.slot==='FRAGMENTS_MODEL');artifact.sizeBytes=Buffer.byteLength(geometry);artifact.checksum=hash(geometry);member.geometryUnit.fragmentSha256=artifact.checksum;
 f.files.set(manifestPath,JSON.stringify(manifest));member.manifestSha256=hash(f.files.get(manifestPath));f.files.set(member.resourcePrefix+'/assets/model.frag',geometry);
 const marker='fixture-session-header-only';
 const result=await readSampleFederation((path,options)=>f.fetch(path,{...options,headers:{...options.headers,'X-Collaboration-Session':marker}}),undefined,{getAllowedActions:identity=>{identities.push(identity);return identity.modelId==='sample-'+'1'.repeat(64)?Object.freeze(['VIEW_MODEL','VIEW_COMPONENT_LIST','VIEW_COMPONENT_PROPERTIES']):Object.freeze(['VIEW_MODEL']);}});
 const [full,limited]=result.members;assert.deepEqual(limited.request.allowedActions,['VIEW_MODEL']);assert.equal(identities.length,2);assert(identities.every(Object.isFrozen));
 assert(f.requests.some(value=>value.path==='/models/A/assets/engineering-classification.json'));assert(!f.requests.some(value=>value.path==='/models/S/assets/engineering-classification.json'));
 for(const path of ['/assets/model.frag','/assets/component-index.json','/assets/relations.json','/assets/properties.json','/assets/model-metadata.json',descriptor.path])await full.fetchArtifact(path);
 const before=f.requests.length;
 for(const path of ['/assets/component-index.json','/assets/relations.json','/assets/properties.json','/assets/model-metadata.json',descriptor.path])assert.throws(()=>limited.fetchArtifact(path),/权限/);
 assert.equal(f.requests.length,before);
 const {prepareFederationMember}=await import('../src/viewer-federation-loading.mjs');
 const prepared=await prepareFederationMember({member:limited});assert.equal(prepared.sourceBytes.byteLength,Buffer.byteLength(geometry));assert.equal(prepared.componentIndex,null);
 assert.deepEqual(f.requests.slice(before).map(value=>value.path),['/models/S/assets/model.frag']);
 assert(f.requests.every(value=>value.options.headers?.['X-Collaboration-Session']===marker));
 assert(!JSON.stringify(result.members.map(value=>value.request)).includes(marker));
});

test('authorized per-component property shards retain the member transport while sources without property grants expose no summary capability',async()=>{
 const f=fixture();
 for(const member of f.members){
  const stableId=`guid-${member.key}`,summary=JSON.stringify({schemaVersion:'bim-lw-properties/1',contentScope:'SUMMARY_ONLY',complete:false,records:[{localId:7,sourceStableId:stableId,ifcType:'IfcWall',attributes:{Name:`${member.key}墙`},propertySets:[]}]}),shard=JSON.stringify({schemaVersion:'bim-lw-local-component-properties/1',record:{localId:7,sourceStableId:stableId,attributes:{Name:`${member.key}墙`},propertySets:[]}});
  const manifestPath=member.resourcePrefix+'/assets/manifest.json',manifest=JSON.parse(f.files.get(manifestPath));
  Object.assign(manifest,{manifestSchemaVersion:'bim-lw-local-preview-artifact-set/1',profile:'MAC_NATIVE_PREVIEW',publicationState:'LOCAL_PREVIEW_ONLY',readyForBimView:false,standardCandidateCompliant:false});
  Object.assign(manifest.artifacts.find(item=>item.slot==='PROPERTIES'),{slot:'LOCAL_PROPERTIES_SUMMARY',sizeBytes:Buffer.byteLength(summary),checksum:hash(summary)});
  manifest.localPreview={independentGeometryValidation:'NOT_COMPLETED',validationProfile:'SEMANTIC_REPRESENTATION_COVERAGE',properties:{layout:'PER_COMPONENT',shardSchemaVersion:'bim-lw-local-component-properties/1',standardPropertiesBudgetBytes:134217728,originalPropertiesJsonBytes:10,recordCount:1,totalShardBytes:Buffer.byteLength(shard),maxShardSizeBytes:Buffer.byteLength(shard),summary:{path:'properties.json',sizeBytes:Buffer.byteLength(summary),checksum:hash(summary)},shards:[{localId:7,sourceStableId:stableId,path:'properties/component-7.json',sizeBytes:Buffer.byteLength(shard),checksum:hash(shard)}]}};
  f.files.set(manifestPath,JSON.stringify(manifest));member.manifestSha256=hash(f.files.get(manifestPath));f.files.set(member.resourcePrefix+'/assets/properties.json',summary);f.files.set(member.resourcePrefix+'/assets/properties/component-7.json',shard);
 }
 const marker='fixture-property-header-only',result=await readSampleFederation((path,options)=>f.fetch(path,{...options,headers:{'X-Collaboration-Session':marker}}),undefined,{getAllowedActions:identity=>identity.modelId==='sample-'+'1'.repeat(64)?['VIEW_MODEL','VIEW_COMPONENT_LIST','VIEW_COMPONENT_PROPERTIES']:['VIEW_MODEL','VIEW_COMPONENT_LIST']});
 const [full,limited]=result.members,{readSamplePropertySummary,readSampleComponentRecords}=await import('../src/viewer-sample-properties.mjs');
 const summary=await readSamplePropertySummary(full.request,{fetchArtifact:full.fetchArtifact});assert.equal(summary.records[0].attributes.Name,'A墙');
 const detail=await readSampleComponentRecords(full.request,{stableId:'guid-A',localIds:[7]},{fetchArtifact:full.fetchArtifact});assert.equal(JSON.parse(new TextDecoder().decode(detail.buffer)).records[0].attributes.Name,'A墙');
 const before=f.requests.length;assert.equal(await readSamplePropertySummary(limited.request,{fetchArtifact:limited.fetchArtifact}),null);assert.throws(()=>limited.fetchArtifact('/assets/properties.json'),/权限/);assert.throws(()=>limited.fetchArtifact('/assets/properties/component-7.json'),/不受支持|权限/);assert.equal(f.requests.length,before);
 assert(f.requests.some(value=>value.path==='/models/A/assets/properties/component-7.json'));assert(f.requests.every(value=>value.options.headers?.['X-Collaboration-Session']===marker));assert(!JSON.stringify(result.members.map(value=>value.request)).includes(marker));
});

test('initial federation catalog has a finite deadline before any model fetch starts', async (t) => {
  t.mock.timers.enable({ apis: ['setTimeout'] });
  const requests = [];
  let error;
  const pending = readSampleFederation((path, options) => {
    requests.push({ path, options });
    return new Promise(() => {});
  }).catch((caught) => { error = caught; });
  await flush();
  t.mock.timers.tick(29_999);
  await flush();
  assert.equal(error, undefined);
  t.mock.timers.tick(1);
  await flush();
  assert.equal(error?.code, 'FEDERATION_CATALOG_TIMEOUT');
  await pending;
  assert.deepEqual(requests.map(({ path }) => path), ['/assets/federation.json']);
  assert.equal(requests[0].options.signal.aborted, true);
});

test('a partial federation catalog body is cancelled at the same read deadline', async (t) => {
  t.mock.timers.enable({ apis: ['setTimeout'] });
  let cancelled = 0;
  const requests = [];
  const pending = readSampleFederation((path) => {
    requests.push(path);
    return new Response(new ReadableStream({
      start(controller) { controller.enqueue(new TextEncoder().encode('{"members":')); },
      cancel() { cancelled++; },
    }));
  });
  const rejected = assert.rejects(pending, { code: 'FEDERATION_CATALOG_TIMEOUT' });
  await flush();
  t.mock.timers.tick(30_000);
  await rejected;
  assert.equal(cancelled, 1);
  assert.deepEqual(requests, ['/assets/federation.json']);
});

test('unmount while reading the initial catalog preserves the caller abort and cancels its body', async () => {
  const controller = new AbortController();
  const abortReason = new DOMException('Viewer disposed', 'AbortError');
  let cancelled = 0;
  const pending = readSampleFederation(() => new Response(new ReadableStream({
    cancel() { cancelled++; },
  })), controller.signal);
  const rejected = assert.rejects(pending, (error) => error === abortReason);
  await flush();
  controller.abort(abortReason);
  await rejected;
  assert.equal(cancelled, 1);
});

const overlayPath = '/assets/federation-system-membership-overlay.json';
const membershipPath = '/assets/ifc-system-membership.json';
function overlayFixture() {
  const f = fixture();
  const rawCatalog = JSON.stringify(f.catalog, null, 2) + '\n';
  const sidecar = JSON.stringify({ systems: [{ key: 'fixture-system' }] });
  const overlay = {
    schemaVersion: 'bim-viewer-ifc-system-overlay/1',
    baseCatalogSha256: hash(rawCatalog),
    members: f.members.map(({ key, sourceSha256, manifestSha256 }) => ({
      key, sourceSha256, manifestSha256, componentIndexSha256: 'f'.repeat(64),
      systemMembership: { path: membershipPath, sizeBytes: Buffer.byteLength(sidecar), checksum: hash(sidecar) },
    })),
  };
  const fetch = async (path, options) => {
    if (path === '/assets/federation.json' || path === overlayPath || path.endsWith(membershipPath)) {
      f.requests.push({ path, options });
      if (path === '/assets/federation.json') return new Response(rawCatalog);
      return path === overlayPath ? Response.json(overlay) : new Response(sidecar);
    }
    return f.fetch(path, options);
  };
  return { ...f, overlay, fetch, sidecar, rawCatalog };
}

test('system overlay remains off by default and is never probed for model-only sources', async () => {
  const f = overlayFixture();
  const base = await readSampleFederation(f.fetch);
  assert.equal(base.checksum, hash(f.rawCatalog));
  assert.equal(base.key, 'federation-' + hash(f.rawCatalog));
  const limited = await readSampleFederation(f.fetch, undefined, {
    enableSystemMembershipOverlay: true, getAllowedActions: () => ['VIEW_MODEL'],
  });
  assert.equal(limited.key, base.key);
  assert(f.requests.every(({ path }) => path !== overlayPath && !path.endsWith(membershipPath)));
});

test('a failed system file is recoverable per source without reopening another member or reading geometry', async () => {
  const f = overlayFixture();
  let failed = true, allowed = true;
  const sourcePath = '/models/A' + membershipPath;
  const fetch = async (path, options) => {
    if (path === sourcePath && failed) {
      f.requests.push({path, options});
      return new Response('temporary', {status:503});
    }
    return f.fetch(path, options);
  };
  const result = await readSampleFederation(fetch, undefined, {
    enableSystemMembershipOverlay:true,
    getAllowedActions:({modelId}) => allowed || modelId !== 'sample-'+'1'.repeat(64)
      ? ['VIEW_MODEL','VIEW_COMPONENT_LIST'] : ['VIEW_MODEL'],
  });
  const [affected, available] = result.members;
  assert.equal(affected.systemMembershipError.kind,'network');
  assert.equal(affected.systemMembershipError.action,'retry');
  assert.equal(available.systemMembershipError,undefined);
  assert(available.request.sampleSidecars.systemMembership);
  const first = f.requests.length;
  failed = false;
  assert.deepEqual(await affected.retrySystemMembership(),JSON.parse(f.sidecar));
  assert.deepEqual(f.requests.slice(first).map(r=>r.path),[
    '/assets/federation.json','/models/A/assets/manifest.json',overlayPath,sourcePath,
  ]);
  const second = f.requests.length;
  allowed = false;
  await assert.rejects(affected.retrySystemMembership(),{code:'VIEWER_PERMISSION_DENIED'});
  assert.deepEqual(f.requests.slice(second).map(r=>r.path),['/assets/federation.json','/models/A/assets/manifest.json']);
});

test('initial catalogue preserves share expiration without reading any model manifest', async () => {
  const requests=[];
  await assert.rejects(readSampleFederation(path=>{
    requests.push(path);
    return new Response('expired', {status:410});
  }),{status:410,code:'VIEWER_HTTP_READ_FAILED'});
  assert.deepEqual(requests,['/assets/federation.json']);
});

test('system overlay binds the exact catalog and authorized source without changing artifact cache or route scope', async () => {
  const f = overlayFixture();
  const granted = new Set();
  const result = await readSampleFederation((path, options) => {
    if (path === overlayPath || path.endsWith(membershipPath)) {
      assert(granted.has('sample-' + '1'.repeat(64)));
      assert.equal(options.cache, 'no-store');
      assert.equal(options.redirect, 'error');
    }
    return f.fetch(path, options);
  }, undefined, {
    enableSystemMembershipOverlay: true,
    getAllowedActions: ({ modelId }) => {
      if (modelId !== 'sample-' + '1'.repeat(64)) return ['VIEW_MODEL'];
      granted.add(modelId);
      return ['VIEW_MODEL', 'VIEW_COMPONENT_LIST'];
    },
  });
  assert.equal(result.key, 'federation-' + hash(f.rawCatalog));
  assert.deepEqual(result.members[0].request.sampleSidecars.systemMembership, JSON.parse(f.sidecar));
  assert.equal(result.members[1].request.sampleSidecars, undefined);
  assert.deepEqual(f.requests.filter(({ path }) => path === overlayPath || path.endsWith(membershipPath)).map(({ path }) => path),
    [overlayPath, '/models/A' + membershipPath]);
  assert.throws(() => result.members[1].fetchArtifact(membershipPath), /不受支持/);
  await result.members[0].fetchArtifact('/assets/model.frag');
  assert.equal(f.requests.at(-1).options.cache, 'default');
});

test('the shared overlay is loaded once for multiple separately authorized sources', async () => {
  const f = overlayFixture();
  const result = await readSampleFederation(f.fetch, undefined, { enableSystemMembershipOverlay: true });
  assert(result.members.every(member => member.request.sampleSidecars?.systemMembership));
  assert.deepEqual(f.requests.filter(({ path }) => path === overlayPath).length, 1);
  assert.deepEqual(f.requests.filter(({ path }) => path.endsWith(membershipPath)).map(({ path }) => path).sort(),
    ['/models/A' + membershipPath, '/models/S' + membershipPath]);
});

test('stale or unrecognized overlay bindings cannot trigger a sidecar request', async t => {
  const maliciousBindings = {
    'schema': f => { f.overlay.schemaVersion = 'bim-viewer-ifc-system-overlay/2'; },
    'base catalog': f => { f.overlay.baseCatalogSha256 = hash(JSON.stringify(f.catalog)); },
    'foreign member': f => { f.overlay.members[0].key = 'other'; },
    'duplicate member': f => { f.overlay.members.push(f.overlay.members[0]); },
    'manifest digest': f => { f.overlay.members[0].manifestSha256 = 'a'.repeat(64); },
    'source digest': f => { f.overlay.members[0].sourceSha256 = 'a'.repeat(64); },
    'component index digest': f => { f.overlay.members[0].componentIndexSha256 = 'a'.repeat(64); },
    'external sidecar path': f => { f.overlay.members[0].systemMembership.path = 'https://example.invalid/file.json'; },
    'other member sidecar path': f => { f.overlay.members[0].systemMembership.path = '/models/S' + membershipPath; },
    'unknown descriptor': f => { f.overlay.members[0].classification = f.overlay.members[0].systemMembership; },
    'unknown descriptor field': f => { f.overlay.members[0].systemMembership.url = membershipPath; },
    'oversized declared body': f => { f.overlay.members[0].systemMembership.sizeBytes = 2_097_153; },
  };
  for (const [variant, mutate] of Object.entries(maliciousBindings)) {
    await t.test(variant, async () => {
      const f = overlayFixture();
      f.overlay.members.pop();
      mutate(f);
      const result = await readSampleFederation(f.fetch, undefined, { enableSystemMembershipOverlay: true });
      assert.equal(f.requests.filter(({ path }) => path === overlayPath).length, 1);
      assert(!f.requests.some(({ path }) => path.endsWith(membershipPath)));
      assert(result.members.every(member => member.request.sampleSidecars === undefined));
    });
  }
});

test('optional overlay and sidecar errors preserve the base source and do not retry', async t => {
  for (const [failurePath, status, body] of [
    [overlayPath, 403, 'denied'],
    [overlayPath, 404, 'missing'],
    [overlayPath, 200, ' '.repeat(16_385)],
    ['/models/A' + membershipPath, 403, 'denied'],
    ['/models/A' + membershipPath, 200, '{"systems":[{"key":"wrong!-system"}]}'],
    ['/models/A' + membershipPath, 200, '{"systems":[{"key":"fixture-syste!"}]}'],
  ]) {
    await t.test(failurePath + ' ' + status + ' ' + body.length, async () => {
      const f = overlayFixture();
      f.overlay.members.pop();
      let failures = 0;
      const result = await readSampleFederation((path, options) => {
        if (path !== failurePath) return f.fetch(path, options);
        failures++;
        return new Response(body, { status });
      }, undefined, { enableSystemMembershipOverlay: true });
      assert.equal(failures, 1);
      assert.equal(result.key, 'federation-' + hash(f.rawCatalog));
      assert(result.members.every(member => member.request.sampleSidecars === undefined));
    });
  }
});

test('the optional overlay header and sidecar bodies each have a finite read deadline', async t => {
  t.mock.timers.enable({ apis: ['setTimeout'] });
  for (const hungPath of [overlayPath, '/models/A' + membershipPath]) {
    const f = overlayFixture();
    f.overlay.members.pop();
    let requestSignal;
    const requested = deferred();
    const pending = readSampleFederation((path, options) => {
      if (path !== hungPath) return f.fetch(path, options);
      requestSignal = options.signal;
      requested.resolve();
      return new Promise(() => {});
    }, undefined, { enableSystemMembershipOverlay: true });
    const first = await Promise.race([requested.promise.then(() => 'requested'), pending.then(() => 'completed')]);
    assert.equal(first, 'requested');
    t.mock.timers.tick(9999);
    assert.equal(requestSignal.aborted, false);
    t.mock.timers.tick(1);
    const result = await pending;
    assert.equal(requestSignal.aborted, true);
    assert(result.members.every(member => member.request.sampleSidecars === undefined));
  }
});

test('disposing a federation aborts optional streams immediately', async () => {
  for (const hungPath of [overlayPath, '/models/A' + membershipPath]) {
    const f = overlayFixture();
    const controller = new AbortController();
    const opened = deferred();
    let cancelled = false;
    f.overlay.members.pop();
    const pending = readSampleFederation((path, options) => {
      if (path !== hungPath) return f.fetch(path, options);
      return new Response(new ReadableStream({
        pull() { opened.resolve(); },
        cancel() { cancelled = true; },
      }));
    }, controller.signal, { enableSystemMembershipOverlay: true });
    const first = await Promise.race([opened.promise.then(() => 'opened'), pending.then(() => 'completed')]);
    assert.equal(first, 'opened');
    controller.abort();
    await assert.rejects(pending, { name: 'AbortError' });
    assert.equal(cancelled, true);
  }
});

test('federation manifest cache verifies against fresh no-store catalog digest and skips repeat manifest downloads', async () => {
  const { createVerifiedGeometryCache } = await import('../src/viewer-geometry-cache.mjs');
  const rows = new Map();
  const store = {
    async get(k) { return rows.get(k); },
    async put(v) { rows.set(v.key, v); },
    async delete(k) { rows.delete(k); },
    async list() { return [...rows.values()]; },
    close() {},
  };
  const cache = createVerifiedGeometryCache({ store, now: () => 1000, expiresAt: 10_000 });
  const f = fixture(['A', 'S']);
  const first = await readSampleFederation(f.fetch, undefined, { artifactCache: cache });
  assert.equal(first.members.length, 2);
  assert.equal(f.requests.filter((r) => r.path.endsWith('/assets/manifest.json')).length, 2);

  f.requests.length = 0;
  const second = await readSampleFederation(f.fetch, undefined, { artifactCache: cache });
  assert.equal(second.members.length, 2);
  assert.deepEqual(f.requests.map((r) => r.path), ['/assets/federation.json']);
  assert.equal(f.requests[0].options.cache, 'no-store');
  assert.equal(cache.getState().hits, 2);
  cache.dispose();
});
