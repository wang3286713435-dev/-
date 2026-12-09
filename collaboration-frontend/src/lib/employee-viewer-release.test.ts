import test from 'node:test';
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';
import type { ViewerAction } from '@zhuoyu/platform-contracts';
import { bindEmployeeViewerRelease } from './employee-viewer-release';
import { employeeViewerReleaseInput } from './employee-viewer-release-input';
import { connectViewerFrame, receiveViewerBootstrap } from './employee-viewer-channel.mjs';
import { projectSingleViewerBootstrap, validateProjectSingleViewerSession } from '../api/project-single-viewer-bootstrap';
import { matchesResolvedBimId } from '../api/bim-lw-viewer-reference';

const collab = 'https://collab.zhuoyusmart.top';
const testPair = employeeViewerReleaseInput;
test('the existing 844 overlay uses the exact single release and the actual private sender without granting other projects or sources', async () => {
  const bound = bindEmployeeViewerRelease(testPair, collab, 844, 'overlay')!;
  assert.equal(bound?.frameUrl, bindEmployeeViewerRelease(testPair, collab, 844)?.frameUrl);
  assert.equal(bindEmployeeViewerRelease(testPair, collab, 971, 'overlay'), null);
  const slot = (digit: string) => 'bimart_' + digit.repeat(64);
  const labelled = (key: string) => ({key, name:key, fileName:key+'.ifc', discipline:'test'});
  const a = {surface:'collaboration',projectId:'844',modelId:'4',revisionId:'6',session:'bimsession_A',
    fragment:slot('1'),fragmentSizeBytes:8,componentIndex:slot('2'),relations:slot('3'),allowedActions:['VIEW_MODEL','VIEW_COMPONENT_LIST','VIEW_COMPONENT_PROPERTIES'],
    properties:slot('4'),propertiesSizeBytes:200,propertyRecordProof:{manifest:slot('5'),manifestSizeBytes:27,manifestSha256:'6'.repeat(64),
    fragmentSha256:'7'.repeat(64),propertiesSha256:'8'.repeat(64),artifactSetDigest:'9'.repeat(64)}} as const;
  const b = {surface:'collaboration',projectId:'844',modelId:'7',revisionId:'9',session:'bimsession_B',
    fragment:slot('a'),fragmentSizeBytes:6,componentIndex:slot('b'),relations:slot('c'),allowedActions:['VIEW_MODEL','VIEW_COMPONENT_LIST']} as const;
  const payload = {...a, modelSources:[{...labelled('ref'),bootstrap:a},{...labelled('leaf'),bootstrap:b}]};
  let actual: unknown, initial: unknown;
  const target = {postMessage(msg: unknown, origin: string, ports: MessagePort[]) {
    assert.equal(origin,bound.origin);initial=msg;
    const port=ports[0]!;
    port.onmessage=({data})=>{actual=data.payload;port.postMessage({type:'zhuoyu:bim-viewer:accepted'});port.close();};
    port.postMessage({type:'zhuoyu:bim-viewer:ready'});
  }} as unknown as Window;
  const options={targetOrigin:bound.origin,targetWindow:target,signal:AbortSignal.timeout(2000),payload};
  assert.throws(()=>bindEmployeeViewerRelease(testPair,collab,844)!.connect(options));
  assert.throws(()=>bound.connect({...options,payload:b}));
  assert.throws(()=>bound.connect({...options,payload:{...payload,modelSources:[...payload.modelSources].reverse()}}));
  assert.throws(()=>bound.connect({...options,payload:{...payload,modelSources:[payload.modelSources[0]!,
    {...labelled('wrong'),bootstrap:{...b,projectId:'971'}}]}}));
  assert.throws(()=>bound.connect({...options,payload:{...payload,modelSources:[payload.modelSources[0]!,
    {...labelled('reused'),bootstrap:{...b,session:a.session}}]}}));
  await bound.connect(options);
  assert.deepEqual(initial,{type:'zhuoyu:bim-viewer:connect',protocolVersion:1});
  assert.deepEqual(actual,payload);
});
test('the employee proof channel is bound only to the exact sealed receiver', () => {
  assert.ok(testPair);
  assert.equal(testPair.buildId, 'viewer-0.4.0-d54dde42b949209d');
  assert.equal(testPair.frameUrl, 'https://viewer.zhuoyusmart.top/employee-viewer/viewer-0.4.0-d54dde42b949209d/bim-viewer.html');
  assert.equal(testPair.receiverReceiptSha256, '742e154db3c094a19bc35ee2534b7413c8a66de896fa37efafa2d9515fc47087');
  assert.equal(testPair.receiverTreeSha256, '89b540b92c73c6a626b7d8fb1a4c862b293aa176c2116e89d466a186ca4887e3');
  assert.equal(testPair.channelSha256, '42e8761fe73ce98c5900c708c855d964c5ee331a0282c75550bc4e6e3cb8f462');
  assert.equal(testPair.connect, connectViewerFrame);
  assert.equal(bindEmployeeViewerRelease(null, collab, 951), null);
});
test('both READY launch issuance and exchange may echo the exact authorized opaque reference', async () => {
  const revision = 'bmr_' + 'd'.repeat(64);
  assert.equal(await matchesResolvedBimId(revision, revision, 'revision'), true);
  assert.equal(await matchesResolvedBimId(revision, revision, 'model'), false);
  assert.equal(await matchesResolvedBimId(revision + '/', revision + '/', 'revision'), false);
});
test('the sealed pairing binds the locally copied proof channel and only its exact endpoint and parent', () => {
  const input = testPair;
  assert.ok(input);
  assert.equal(createHash('sha256').update(readFileSync(new URL('./employee-viewer-channel.mjs', import.meta.url))).digest('hex'), input.channelSha256);
  const bound = bindEmployeeViewerRelease(input, collab, 951);
  assert.ok(bound);
  assert.equal(bound.frameUrl, input.frameUrl);
  for (const frameUrl of ['https://viewer.zhuoyusmart.top/bim-viewer.html', bound.frameUrl + '?project=951', bound.frameUrl.replace('viewer.', 'unknown.')]) {
    assert.equal(bindEmployeeViewerRelease({ ...input, frameUrl }, collab, 951), null);
  }
  assert.equal(bindEmployeeViewerRelease(input, collab + '.test', 951), null);
});

test('the employee channel delivers only the fixed geometry grant on its one-time private port', async () => {
  const bound = bindEmployeeViewerRelease(testPair, collab, 951)!;
  const payload = { surface:'collaboration', projectId:'951', modelId:'bmm_'+'a'.repeat(64),
    revisionId:'bmr_'+'b'.repeat(64), session:'bimsession_fixture', fragment:'bimart_'+'c'.repeat(64),
    fragmentSizeBytes:256, allowedActions:['VIEW_MODEL'] } as const;
  let delivered: unknown;
  let publicEnvelope: unknown;
  const target = { postMessage(message: unknown, origin: string, ports: MessagePort[]) {
    assert.equal(origin, bound.origin);
    publicEnvelope = message;
    const port = ports[0]!;
    port.onmessage = ({data}) => {
      delivered = data.payload;
      port.postMessage({type:'zhuoyu:bim-viewer:accepted'});
      port.close();
    };
    port.postMessage({type:'zhuoyu:bim-viewer:ready'});
  } } as unknown as Window;
  const options = { targetWindow:target,targetOrigin:bound.origin,payload,signal:AbortSignal.timeout(2000) };
  assert.throws(() => bound.connect({ ...options, payload: { ...payload,projectId:'952' } }));
  await bound.connect(options);
  assert.deepEqual(publicEnvelope, {type:'zhuoyu:bim-viewer:connect',protocolVersion:1});
  assert.deepEqual(delivered, payload);
});

test('the ordinary fixed launch/session/catalog proof reaches the paired receiver on the local private port', async () => {
  const scope = { projectId: '951', modelId: '14', revisionId: '21', artifactSetDigest: '8'.repeat(64) };
  const launch = { ...scope, allowedActions: ['VIEW_MODEL','VIEW_COMPONENT_PROPERTIES'] as ViewerAction[] };
  const session = await validateProjectSingleViewerSession('951', launch, { ...launch, sessionHandle: 'bimsession_test_only',
    expiresAt: new Date(Date.now() + 60_000).toISOString() });
  const slot = (artifactCode: 'FRAGMENTS_MODEL'|'PROPERTIES'|'MANIFEST', digit: string) => ({
    artifactCode, artifactHandle: 'bimart_' + digit.repeat(64), sizeBytes: 25, checksum: digit.repeat(64),
    contentType: 'application/octet-stream', rangeSupported: true,
  });
  const [fragment, properties, manifest] = [slot('FRAGMENTS_MODEL','1'), slot('PROPERTIES','2'), slot('MANIFEST','3')];
  const payload = projectSingleViewerBootstrap(session, { ...scope, artifacts: [fragment,properties,manifest] });
  const bound = bindEmployeeViewerRelease(testPair, collab, 951)!;
  const parent = {};
  const events = new EventTarget();
  const target = Object.assign(events, { parent, postMessage(data: unknown, origin: string, ports: MessagePort[]) {
    assert.equal(origin,bound.origin);
    assert.deepEqual(data,{type:'zhuoyu:bim-viewer:connect',protocolVersion:1});
    events.dispatchEvent(Object.assign(new Event('message'), { data, origin: collab, source: parent, ports }));
  } }) as unknown as Window;
  const received = receiveViewerBootstrap({ windowObject: target, allowedParentOrigins: [collab], timeoutMs: 2_000 });
  const sent = bound.connect({ targetWindow: target, targetOrigin: bound.origin, signal: AbortSignal.timeout(2_000), payload });
  const [actual] = await Promise.all([received, sent]);
  assert.equal(actual.fragmentSha256, fragment.checksum);
  assert.deepEqual(actual.propertyRecordProof, { manifest: manifest.artifactHandle, manifestSizeBytes: manifest.sizeBytes,
    manifestSha256: manifest.checksum, fragmentSha256: fragment.checksum, propertiesSha256: properties.checksum,
    artifactSetDigest: scope.artifactSetDigest });
  assert.deepEqual(actual, payload);
});

test('fixed opaque identifiers are accepted unchanged only for the matching project, model, revision and digest', async () => {
  const selected = {projectId:'951',modelId:'bmm_'+ 'a'.repeat(64),revisionId:'bmr_'+ 'b'.repeat(64),
    artifactSetDigest:'c'.repeat(64), allowedActions:['VIEW_MODEL'] as ViewerAction[]};
  const session = { ...selected,sessionHandle:'bimsession_synthetic',expiresAt:'2099-01-01T00:00:00Z' };
  const validated = await validateProjectSingleViewerSession('951', selected, session);
  assert.equal(validated.revisionId, selected.revisionId);
  for (const change of [{projectId:'952'}, {modelId:'bmm_'+ 'b'.repeat(64)}, {revisionId:'bmr_'+ 'f'.repeat(64)},
    {revisionId:'bmm_'+'b'.repeat(64)}, {artifactSetDigest:'e'.repeat(64)}]) {
    await assert.rejects(validateProjectSingleViewerSession('951', selected, { ...session, ...change }));
  }
});
