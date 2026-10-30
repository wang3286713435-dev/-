import assert from 'node:assert/strict';
import fs from 'node:fs';
import {createHash} from 'node:crypto';
import {execFileSync} from 'node:child_process';

process.umask(0o077);
const root = process.argv[2];
assert(root && root.startsWith('/Users/vc/.zhuoyu-delivery/acceptance/viewer-cors-v109-'));
const credentials = JSON.parse(fs.readFileSync(`${root}/private/credentials.json`, 'utf8'));
const base = credentials.baseUrl;
assert.equal(base, 'http://127.0.0.1:18184');
const viewer = 'https://viewer.zhuoyusmart.top';
const collab = 'https://collab.zhuoyusmart.top';
const results = [];
async function request(path, options = {}) {
  return fetch(base + path, {...options, signal: AbortSignal.timeout(30000)});
}
function passed(name) { results.push({name, status: 'PASS'}); console.log(`PASS ${name}`); }
const surfaces = {mobile: '/api/mobile/v1', datahub: '/api/data-steward', collaboration: '/api/collaboration'};
for (const [name, prefix] of Object.entries(surfaces)) {
  const session = fs.readFileSync(`${root}/runtime/${name}-session.handle`, 'utf8').trim();
  const path = `${prefix}/projects/505/bim-lw/viewer-session/artifacts`;
  for (const origin of [viewer, collab]) {
    for (const method of ['GET', 'HEAD']) {
      const response = await request(path, {method: 'OPTIONS', headers: {Origin: origin,
        'Access-Control-Request-Method': method, 'Access-Control-Request-Headers': 'X-Zhuoyu-BIM-Viewer-Session,Range'}});
      assert.equal(response.status, 200); assert.equal(response.headers.get('access-control-allow-origin'), origin);
      assert.equal(response.headers.get('access-control-allow-credentials'), null);
    }
    const headers = {Origin: origin, 'X-Zhuoyu-BIM-Viewer-Session': session};
    const catalog = await request(path, {headers}); assert.equal(catalog.status, 200);
    const artifact = (await catalog.json()).data.artifacts.find(item => item.artifactCode === 'FRAGMENTS_MODEL');
    assert(artifact);
    const content = `${path}/${artifact.artifactHandle}/content`;
    const range = await request(content, {headers: {...headers, Range: 'bytes=0-63'}});
    assert.equal(range.status, 206); assert.equal((await range.arrayBuffer()).byteLength, 64);
    assert.equal(range.headers.get('access-control-allow-origin'), origin);
    const head = await request(content, {method: 'HEAD', headers}); assert.equal(head.status, 200);
    passed(`${name}: ${origin === viewer ? 'embedded' : 'same-site'} preflight/catalog/HEAD/Range`);
  }
  for (const origin of [`${viewer}.evil.example`, 'https://evil.example', 'null']) {
    const response = await request(path, {method: 'OPTIONS', headers: {Origin: origin, 'Access-Control-Request-Method': 'GET'}});
    assert.equal(response.status, 403); assert.equal(response.headers.get('access-control-allow-origin'), null);
  }
  for (const [target, handle] of [[path, 'bimsession_invalid'], [path.replace('/505/', '/506/'), session]]) {
    const response = await request(target, {headers: {Origin: viewer, 'X-Zhuoyu-BIM-Viewer-Session': handle}});
    assert(response.status >= 400 && response.status < 500);
  }
  passed(`${name}: malicious origins/invalid session/cross-project denied`);
}
const properties = Object.fromEntries(fs.readFileSync(`${root}/private/candidate.properties`, 'utf8')
  .split(/\r?\n/).filter(line => line.includes('=')).map(line => [line.slice(0, line.indexOf('=')), line.slice(line.indexOf('=') + 1)]));
const db = properties['spring.datasource.url'].match(/\/([^/?]+)\?/)[1];
assert(db.startsWith('preview_v105_'));
const containers = execFileSync('docker', ['ps', '--format', '{{.Names}}\t{{.Ports}}'], {encoding: 'utf8'});
const container = containers.split('\n').find(line => line.includes('127.0.0.1:13328->3306')).split('\t')[0];
assert(container.startsWith('zhuoyu-v105-preview-mysql-'));
const sql = text => execFileSync('docker', ['exec', '-i', '-e', 'MYSQL_PWD', container,
  'mysql', `-u${properties['spring.datasource.username']}`, '-N', '--raw', db], {
  env: {...process.env, MYSQL_PWD: properties['spring.datasource.password']}, input: text,
  encoding: 'utf8', timeout: 30000,
}).trim();
const migration = sql("SELECT CONCAT_WS(':',MAX(CAST(version AS UNSIGNED)),SUM(success=0),COUNT(*)) FROM flyway_schema_history;");
assert.equal(migration, '109:0:106'); passed('fresh MySQL 8.4 reaches V109 without failed migrations');
const session = fs.readFileSync(`${root}/runtime/datahub-session.handle`, 'utf8').trim();
const path = '/api/data-steward/projects/505/bim-lw/viewer-session/artifacts';
const headers = {Origin: viewer, 'X-Zhuoyu-BIM-Viewer-Session': session};
const epoch = sql('SELECT pointer_epoch FROM visualization_bim_lw_ready_pointers WHERE id=1;');
assert(/^\d+$/.test(epoch));
try {
  sql('UPDATE visualization_bim_lw_ready_pointers SET pointer_epoch=pointer_epoch+1 WHERE id=1;');
  const response = await request(path, {headers}); assert([403, 404, 409, 410].includes(response.status));
  passed('fixed READY pointer drift denied');
} finally { sql(`UPDATE visualization_bim_lw_ready_pointers SET pointer_epoch=${epoch} WHERE id=1;`); }
const digest = createHash('sha256').update(session).digest('hex');
assert.equal(sql(`UPDATE visualization_bim_lw_viewer_sessions SET expires_at=DATE_SUB(UTC_TIMESTAMP(),INTERVAL 1 SECOND) WHERE session_handle_hash='${digest}'; SELECT ROW_COUNT();`), '1');
const expired = await request(path, {headers}); assert([401, 403, 404, 410].includes(expired.status));
passed('expired internal session denied');
for (const origin of [collab, viewer]) {
  const response = await request('/api/public/bim-lw/model-preview/shares:exchange', {method: 'OPTIONS',
    headers: {Origin: origin, 'Access-Control-Request-Method': 'POST', 'Access-Control-Request-Headers': 'Content-Type'}});
  assert.equal(response.status, origin === collab ? 200 : 403);
  assert.equal(response.headers.get('access-control-allow-credentials'), origin === collab ? 'true' : null);
}
passed('public Cookie origin remains Collab-only');
const canonical = value => Array.isArray(value) ? value.map(canonical) : value && typeof value === 'object'
  ? Object.fromEntries(Object.keys(value).sort().map(key => [key, canonical(value[key])])) : value;
const hashes = [];
for (const host of [base, 'http://127.0.0.1:8080']) {
  const response = await fetch(host + '/v3/api-docs', {signal: AbortSignal.timeout(30000)});
  assert.equal(response.status, 200); const api = await response.json(); delete api.servers;
  hashes.push(createHash('sha256').update(JSON.stringify(canonical(api))).digest('hex'));
}
assert.equal(hashes[0], hashes[1]); passed('runtime OpenAPI unchanged');
const report = {status: 'PASS', tests: results.length, failures: 0, results,
  migration, openApiCanonicalSha256: hashes[0], formalWrites: 0, tokenValuesRecorded: false};
fs.writeFileSync(`${root}/evidence/cors-matrix.json`, JSON.stringify(report, null, 2) + '\n', {mode: 0o600});
console.log(`PASS=${results.length} FAIL=0`);
