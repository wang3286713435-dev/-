import assert from 'node:assert/strict';
import fs from 'node:fs';
import {createHash} from 'node:crypto';
import {execFileSync, spawn, spawnSync} from 'node:child_process';
import {pipeline} from 'node:stream/promises';
import {createGzip, createGunzip} from 'node:zlib';
import {setTimeout as sleep} from 'node:timers/promises';

process.umask(0o077);
const ROOT = '/Users/vc/.zhuoyu-delivery/releases/viewer-cors-v109-20261030';
const REPO = '/Users/vc/.codex/worktrees/existing-project-usability-20261029/数字化交付平台';
const OLD_LABEL = 'com.zhuoyu.datahub.backend.v109.readpaths.1d8d290.20261030';
const LABEL = 'com.zhuoyu.datahub.backend.v109.viewercors.6a15660.20261030';
const OLD_JAR = '/Users/vc/.zhuoyu-delivery/releases/existing-project-read-paths-v109-20261030-005421/staged/delivery-app-v109-1d8d290.jar';
const OLD_SHA = '809584ae515f61b0b5349ffd655c5cf87ee93895796c1ca00bdd871507909630';
const JAR = `${ROOT}/staged/delivery-app-v109-viewer-cors-6a15660.jar`;
const DOMAIN = `gui/${process.getuid()}`;
const VIEWER = 'https://viewer.zhuoyusmart.top';
const COLLAB = 'https://collab.zhuoyusmart.top';
const ORIGIN_ARGS = [
  `--delivery.bim-lw.viewer.resource-allowed-origins=${VIEWER},${COLLAB}`,
  `--delivery.bim-lw.public-viewer.origin=${COLLAB}`,
];
const cp = (file, args, options = {}) => execFileSync(file, args, {
  encoding: 'utf8', timeout: 30000, maxBuffer: 8 * 1024 * 1024,
  stdio: ['pipe', 'pipe', 'pipe'], ...options,
});
const sha = value => createHash('sha256').update(value).digest('hex');
const canonical = value => Array.isArray(value) ? value.map(canonical) : value && typeof value === 'object'
  ? Object.fromEntries(Object.keys(value).sort().map(key => [key, canonical(value[key])])) : value;
const hashFile = file => sha(fs.readFileSync(file));
const save = (name, value) => fs.writeFileSync(`${ROOT}/evidence/${name}.json`,
  JSON.stringify(value, null, 2) + '\n', {mode: 0o600});
const load = name => JSON.parse(fs.readFileSync(`${ROOT}/evidence/${name}.json`, 'utf8'));
const plistPath = label => `/Users/vc/Library/LaunchAgents/${label}.plist`;
const plist = file => JSON.parse(cp('plutil', ['-convert', 'json', '-o', '-', file]));
const sql = query => cp('docker', ['exec', '-i', 'delivery-mysql', 'sh', '-c',
  'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql -uroot -N --raw delivery_platform'], {
  input: `SET SESSION TRANSACTION READ ONLY; SET SESSION MAX_EXECUTION_TIME=30000;\n${query}`,
}).trim();
const history = () => sha(sql('SELECT * FROM flyway_schema_history ORDER BY installed_rank'));
const version = () => sql('SELECT CONCAT_WS(\':\',MAX(CAST(version AS UNSIGNED)),SUM(success=0),COUNT(*)) FROM flyway_schema_history');
const flags = data => Object.fromEntries(Object.entries(data.EnvironmentVariables || {})
  .filter(([key]) => key.startsWith('DELIVERY_BIM_LW_')));
const stable = () => ({
  counts: sql("SELECT CONCAT_WS('/',(SELECT COUNT(*) FROM visualization_bim_lw_jobs),(SELECT COUNT(*) FROM visualization_bim_lw_attempts),(SELECT COUNT(*) FROM visualization_bim_lw_artifact_sets),(SELECT COUNT(*) FROM visualization_bim_lw_ready_pointers),(SELECT COUNT(*) FROM visualization_bim_worker_attempt_bindings WHERE state='ACTIVE'))"),
  nodes: sha(sql('SELECT * FROM visualization_bim_worker_nodes ORDER BY id')),
  policies: sha(sql('SELECT * FROM visualization_bim_lw_global_automation_policy ORDER BY singleton_id')
    + sql('SELECT * FROM visualization_bim_lw_project_automation_policies ORDER BY project_id')),
  ready: sha(sql('SELECT * FROM visualization_bim_lw_ready_pointers ORDER BY id')),
  jobs: sha(sql('SELECT * FROM visualization_bim_lw_jobs ORDER BY id')),
  attempts: sha(sql('SELECT * FROM visualization_bim_lw_attempts ORDER BY id')),
});
function listeners(port) {
  const result = spawnSync('lsof', ['-nP', `-tiTCP:${port}`, '-sTCP:LISTEN'], {encoding: 'utf8'});
  assert([0, 1].includes(result.status));
  return result.status === 1 ? [] : [...new Set(result.stdout.trim().split(/\s+/).map(Number))];
}
function managed(label) {
  try { return Number(cp('launchctl', ['print', `${DOMAIN}/${label}`]).match(/^\s*pid = (\d+)/m)?.[1] || 0); }
  catch { return 0; }
}
function loaded(label) {
  try { cp('launchctl', ['print', `${DOMAIN}/${label}`]); return true; } catch { return false; }
}
async function streamHash(file) {
  const digest = createHash('sha256');
  for await (const chunk of fs.createReadStream(file)) digest.update(chunk);
  return digest.digest('hex');
}
function alive(pid) { try { process.kill(pid, 0); return true; } catch (error) { if (error.code === 'ESRCH') return false; throw error; } }
const command = pid => cp('ps', ['-ww', '-p', String(pid), '-o', 'command=']).trim();
function identity(label, jar, digest) {
  const pid = managed(label);
  assert(pid > 0 && JSON.stringify(listeners(8080)) === JSON.stringify([pid]), 'Managed/listener PID mismatch');
  const args = command(pid).split(/\s+/);
  assert.equal(args[args.indexOf('-jar') + 1], jar, 'Actual JAR mismatch');
  assert.equal(hashFile(jar), digest, 'JAR SHA mismatch');
  assert.deepEqual(args, plist(plistPath(label)).ProgramArguments, 'Actual/plist arguments mismatch');
  return {label, pid, jar, sha256: digest};
}
const auxiliary = () => [18443, 18444].flatMap(port => listeners(port).sort((a, b) => a - b)
  .map(pid => ({port, pid, commandSha256: sha(command(pid))})));
async function health() {
  const response = await fetch('http://127.0.0.1:8080/actuator/health', {signal: AbortSignal.timeout(15000)});
  assert.equal(response.status, 200); assert.equal((await response.json()).status, 'UP');
}
function copy(from, to) {
  if (fs.existsSync(to)) assert.equal(hashFile(from), hashFile(to));
  else fs.copyFileSync(from, to, fs.constants.COPYFILE_EXCL);
  fs.chmodSync(to, 0o600);
}
function configurations(data) {
  const arg = data.ProgramArguments.find(value => value.startsWith('--spring.config.additional-location='));
  assert(arg);
  return arg.slice(arg.indexOf('=') + 1).split(',').map((value, index) => {
    const path = value.replace(/^optional:/, '').replace(/^file:/, '');
    return {path, index, sha256: hashFile(path)};
  });
}
async function prepare() {
  assert.equal(cp('git', ['-C', REPO, 'status', '--porcelain']).trim(), '');
  assert.equal(version(), '109:0:106'); await health();
  const current = identity(OLD_LABEL, OLD_JAR, OLD_SHA);
  assert.equal(stable().counts, '4/11/4/4/0');
  assert.equal(sql("SELECT status FROM visualization_bim_worker_nodes WHERE id=2"), 'PAUSED');
  assert(!fs.existsSync(`${ROOT}/evidence/before.json`));
  for (const name of ['staged', 'backup', 'evidence', 'scripts']) fs.mkdirSync(`${ROOT}/${name}`, {recursive: true, mode: 0o700});
  const original = plist(plistPath(OLD_LABEL));
  for (const key of ['DELIVERY_BIM_LW_SUBMISSION_ENABLED', 'DELIVERY_BIM_LW_REMOTE_GATEWAY_ENABLED',
    'DELIVERY_BIM_LW_WORKER_ENABLED', 'DELIVERY_BIM_LW_RETRY_ENABLED', 'DELIVERY_BIM_LW_ACTIVATION_WORKER',
    'DELIVERY_BIM_LW_ACTIVATION_RETRY', 'DELIVERY_BIM_LW_AUTOMATION_DISCOVERY_ENABLED']) {
    assert.equal(original.EnvironmentVariables[key], 'false', `Unexpected enabled BIM switch: ${key}`);
  }
  const configs = configurations(original);
  copy(OLD_JAR, `${ROOT}/backup/previous.jar`);
  copy(plistPath(OLD_LABEL), `${ROOT}/backup/previous.plist`);
  for (const config of configs) copy(config.path, `${ROOT}/backup/config-${config.index}.properties`);
  const candidate = `${REPO}/backend/delivery-app/target/delivery-app-1.0.0-SNAPSHOT.jar`;
  copy(candidate, JAR);
  const next = structuredClone(original);
  next.Label = LABEL;
  next.ProgramArguments[next.ProgramArguments.indexOf('-jar') + 1] = JAR;
  assert(!next.ProgramArguments.some(arg => arg.startsWith('--delivery.bim-lw.viewer.resource-allowed-origins=')
    || arg.startsWith('--delivery.bim-lw.public-viewer.origin=')));
  next.ProgramArguments.push(...ORIGIN_ARGS);
  next.StandardOutPath = `${ROOT}/evidence/backend.stdout.log`;
  next.StandardErrorPath = `${ROOT}/evidence/backend.stderr.log`;
  cp('plutil', ['-convert', 'xml1', '-o', `${ROOT}/staged/candidate.plist`, '-'], {input: JSON.stringify(next)});
  cp('plutil', ['-lint', `${ROOT}/staged/candidate.plist`]);
  save('before', {checkedAt: new Date().toISOString(), current, candidateSha256: hashFile(JAR),
    source: cp('git', ['-C', REPO, 'rev-parse', 'HEAD']).trim(), configs, stable: stable(),
    historySha256: history(), auxiliary: auxiliary(), flags: flags(original), oldPlistSha256: hashFile(plistPath(OLD_LABEL))});
  copy(`${REPO}/scripts/ops/release-viewer-cors-v109-20261030.mjs`, `${ROOT}/scripts/release-ops.mjs`);
  fs.writeFileSync(`${ROOT}/scripts/rollback.sh`, '#!/bin/sh\nset -eu\nexec "' + process.execPath + '" "' + ROOT + '/scripts/release-ops.mjs" rollback --approved-cors-rollback\n', {mode: 0o700});
  cp('sh', ['-n', `${ROOT}/scripts/rollback.sh`]);
  console.log('PREPARED_NO_SWITCH');
}
async function backup() {
  const output = `${ROOT}/backup/delivery_platform_v109_before_viewer_cors.sql.gz`;
  assert(!fs.existsSync(output));
  const disk = fs.statfsSync(ROOT, {bigint: true});
  assert(disk.bavail * disk.bsize > 11n * 1024n ** 3n, 'Insufficient backup space');
  const errorFd = fs.openSync(`${ROOT}/evidence/backup.stderr.log`, 'wx', 0o600);
  const child = spawn('docker', ['exec', 'delivery-mysql', 'sh', '-c',
    'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysqldump -uroot --single-transaction --quick --skip-lock-tables --no-tablespaces --routines --events --triggers --set-gtid-purged=OFF --hex-blob delivery_platform'],
  {stdio: ['ignore', 'pipe', errorFd]});
  const completed = new Promise((resolve, reject) => { child.once('error', reject); child.once('exit', resolve); });
  try {
    await pipeline(child.stdout, createGzip({level: 1}), fs.createWriteStream(output, {flags: 'wx', mode: 0o600}));
    assert.equal(await completed, 0);
  } finally { fs.closeSync(errorFd); }
  let tail = Buffer.alloc(0); const digest = createHash('sha256');
  for await (const chunk of fs.createReadStream(output).pipe(createGunzip())) tail = Buffer.concat([tail, chunk]).subarray(-4096);
  assert(tail.toString().includes('-- Dump completed on '));
  for await (const chunk of fs.createReadStream(output)) digest.update(chunk);
  save('backup', {status: 'COMPLETE_GZIP_VERIFIED', path: output, bytes: fs.statSync(output).size,
    sha256: digest.digest('hex'), fullRestoreRehearsal: false});
  console.log('BACKUP_GZIP_VERIFIED');
}
async function drain(label, jar) {
  const pid = managed(label);
  if (pid) assert.equal(command(pid).split(/\s+/)[command(pid).split(/\s+/).indexOf('-jar') + 1], jar);
  try { cp('launchctl', ['bootout', `${DOMAIN}/${label}`]); } catch (error) { if (managed(label)) throw error; }
  for (let i = 0; i < 180; i++) {
    if ((!pid || !alive(pid)) && listeners(8080).length === 0) {
      try { await health(); } catch { return; }
    }
    await sleep(1000);
  }
  throw new Error('Old PID/listener/health did not fully drain');
}
async function start(label, file, jar, digest) {
  assert.equal(listeners(8080).length, 0);
  copy(file, plistPath(label));
  cp('launchctl', ['enable', `${DOMAIN}/${label}`]);
  cp('launchctl', ['bootstrap', DOMAIN, plistPath(label)]);
  for (let i = 0; i < 600; i++) {
    try { const current = identity(label, jar, digest); await health(); return current; } catch {}
    await sleep(1000);
  }
  throw new Error('New process identity/health failed');
}
async function rollback(approval) {
  assert.equal(approval, '--approved-cors-rollback');
  const before = load('before');
  if (managed(OLD_LABEL) && !loaded(LABEL)) { identity(OLD_LABEL, OLD_JAR, OLD_SHA); await health(); return; }
  await drain(LABEL, JAR);
  cp('launchctl', ['disable', `${DOMAIN}/${LABEL}`]);
  const restored = await start(OLD_LABEL, `${ROOT}/backup/previous.plist`, OLD_JAR, OLD_SHA);
  assert.equal(history(), before.historySha256);
  save('rollback', {status: 'ROLLED_BACK', restored, databaseRollback: false});
  console.log('ROLLED_BACK');
}
async function post() {
  const before = load('before');
  const current = identity(LABEL, JAR, before.candidateSha256);
  await health(); assert.equal(version(), '109:0:106');
  assert.equal(history(), before.historySha256); assert.deepEqual(stable(), before.stable);
  assert.deepEqual(auxiliary(), before.auxiliary);
  assert.deepEqual(flags(plist(plistPath(LABEL))), before.flags);
  for (const config of before.configs) assert.equal(hashFile(config.path), config.sha256);
  assert.equal(sql('SELECT autopilot_status FROM data_objectification_autopilot WHERE id=1'), 'RUNNING');
  const matrix = [];
  for (const host of ['http://127.0.0.1:8080', COLLAB]) {
    for (const prefix of ['/api/data-steward', '/api/collaboration', '/api/mobile/v1']) {
      for (const origin of [VIEWER, COLLAB, `${VIEWER}.evil.example`]) {
        const response = await fetch(`${host}${prefix}/projects/505/bim-lw/viewer-session/artifacts/cors-probe/content`, {
          method: 'OPTIONS', headers: {Origin: origin, 'Access-Control-Request-Method': 'GET',
            'Access-Control-Request-Headers': 'X-Zhuoyu-BIM-Viewer-Session,Range'}, signal: AbortSignal.timeout(15000)});
        const allowed = origin === VIEWER || origin === COLLAB;
        assert.equal(response.status, allowed ? 200 : 403);
        assert.equal(response.headers.get('access-control-allow-origin'), allowed ? origin : null);
        assert.equal(response.headers.get('access-control-allow-credentials'), null);
        matrix.push({host, prefix, origin, status: response.status});
      }
    }
  }
  for (const origin of [COLLAB, VIEWER]) {
    const response = await fetch(`${COLLAB}/api/public/bim-lw/model-preview/shares:exchange`, {
      method: 'OPTIONS', headers: {Origin: origin, 'Access-Control-Request-Method': 'POST',
        'Access-Control-Request-Headers': 'Content-Type'}, signal: AbortSignal.timeout(15000)});
    assert.equal(response.status, origin === COLLAB ? 200 : 403);
    assert.equal(response.headers.get('access-control-allow-origin'), origin === COLLAB ? COLLAB : null);
    assert.equal(response.headers.get('access-control-allow-credentials'), origin === COLLAB ? 'true' : null);
    matrix.push({publicViewer: true, origin, status: response.status});
  }
  for (let i = 0; i < 5; i++) await health();
  const api = await (await fetch('http://127.0.0.1:8080/v3/api-docs', {signal: AbortSignal.timeout(30000)})).json();
  delete api.servers;
  const openApiCanonicalSha256 = sha(JSON.stringify(canonical(api)));
  assert.equal(openApiCanonicalSha256, load('isolated-cors').openApiCanonicalSha256);
  const report = {status: 'RELEASED_CORS_BACKEND_GATES_PASS', checkedAt: new Date().toISOString(),
    current, flyway: version(), stable: stable(), matrix, auxiliary: auxiliary(), flags: before.flags,
    openApiCanonicalSha256, newJobs: 0, modelObjectWrites: 0, staticPublished: false,
    realBrowserAcceptance: 'COLLAB_OWNER_TO_VERIFY'};
  save('post-release', report);
  fs.writeFileSync(`${ROOT}/release-manifest.json`, JSON.stringify({...report,
    source: cp('git', ['-C', REPO, 'rev-parse', 'HEAD']).trim(), preparedSource: before.source,
    productSource: '6a15660', releaseScriptSha256: hashFile(`${ROOT}/scripts/release-ops.mjs`), backup: load('backup'),
    rollback: `${ROOT}/scripts/rollback.sh`}, null, 2) + '\n', {mode: 0o600});
  console.log('RELEASED_CORS_BACKEND_GATES_PASS');
}
async function release(approval) {
  assert.equal(approval, '--approved-cors-release');
  const before = load('before'); identity(OLD_LABEL, OLD_JAR, OLD_SHA); await health();
  assert.equal(cp('git', ['-C', REPO, 'status', '--porcelain']).trim(), '');
  assert.equal(cp('git', ['-C', REPO, 'diff', '--name-only', '6a15660', 'HEAD', '--', 'backend']).trim(), '');
  assert.equal(version(), '109:0:106'); assert.equal(history(), before.historySha256);
  assert.deepEqual(stable(), before.stable); assert.deepEqual(auxiliary(), before.auxiliary);
  assert.equal(hashFile(JAR), before.candidateSha256);
  assert.equal(load('backup').status, 'COMPLETE_GZIP_VERIFIED');
  assert.equal(await streamHash(load('backup').path), load('backup').sha256);
  assert.equal(load('isolated-cors').status, 'PASS');
  assert.equal(load('isolated-cors').jarSha256, before.candidateSha256);
  assert(load('isolated-cors').resourcesCleaned);
  assert.equal(load('full-tests').failures + load('full-tests').errors, 0);
  assert(load('full-tests').tests >= 3459);
  assert.equal(load('artifact-comparison').candidateSha256, before.candidateSha256);
  assert(load('artifact-comparison').allOtherEntriesIdentical);
  const expected = plist(`${ROOT}/backup/previous.plist`);
  expected.Label = LABEL;
  expected.ProgramArguments[expected.ProgramArguments.indexOf('-jar') + 1] = JAR;
  expected.ProgramArguments.push(...ORIGIN_ARGS);
  expected.StandardOutPath = `${ROOT}/evidence/backend.stdout.log`;
  expected.StandardErrorPath = `${ROOT}/evidence/backend.stderr.log`;
  assert.equal(sha(JSON.stringify(canonical(plist(`${ROOT}/staged/candidate.plist`)))),
    sha(JSON.stringify(canonical(expected))), 'Candidate launch configuration drift');
  assert.equal(listeners(18184).length, 0, 'Isolated server must be released');
  assert.equal(hashFile(plistPath(OLD_LABEL)), before.oldPlistSha256);
  for (const config of before.configs) assert.equal(hashFile(config.path), config.sha256);
  try {
    await drain(OLD_LABEL, OLD_JAR); cp('launchctl', ['disable', `${DOMAIN}/${OLD_LABEL}`]);
    await start(LABEL, `${ROOT}/staged/candidate.plist`, JAR, before.candidateSha256);
    await post();
  } catch (error) {
    save('release-failure', {message: error.message, checkedAt: new Date().toISOString()});
    await rollback('--approved-cors-rollback'); throw error;
  }
}
const [mode, approval] = process.argv.slice(2);
assert(['prepare', 'backup', 'release', 'rollback', 'post'].includes(mode));
await ({prepare, backup, release, rollback, post})[mode](approval);
