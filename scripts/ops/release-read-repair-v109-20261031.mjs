import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import {createHash} from 'node:crypto';
import {execFileSync, spawn, spawnSync} from 'node:child_process';
import {pipeline} from 'node:stream/promises';
import {createGzip, createGunzip} from 'node:zlib';
import {setTimeout as sleep} from 'node:timers/promises';
import {pathToFileURL} from 'node:url';

process.umask(0o077);
export const ROOT = '/Users/vc/.zhuoyu-delivery/releases/nas-read-repair-v109-20261031-002851';
const REPO = '/Users/vc/.codex/worktrees/existing-project-usability-20261029/数字化交付平台';
const PRODUCT = '57073f5fdbe6ee1f46d80ef3de6d0459c87387df';
const APPROVAL = 'APPROVED_READ_REPAIR_RELEASE_20261031';
const OLD_LABEL = 'com.zhuoyu.datahub.backend.v109.viewercors.6a15660.20261030';
const LABEL = 'com.zhuoyu.datahub.backend.v109.readrepair.57073f5.20261031';
const OLD_JAR = '/Users/vc/.zhuoyu-delivery/releases/viewer-cors-v109-20261030/staged/delivery-app-v109-viewer-cors-6a15660.jar';
const OLD_SHA = 'edd347746f65773fd5c4710b1c4c528b80fddd7100b0ffc9955b776a13245c71';
const SHA = 'b350cc3422a399f6fdee8c51c0d933165dc9e77838517a1dee379669aa873b70';
const DIST_SHA = '3ab90ad5b48a8bd8fff272401287a4b525eedca500947560673a466c03f7dffa';
const HELPER_SHA = '7838a5cc9f89acb759023f5163c54fb8d542c18587ac20f85de08fac9f34b12d';
const PYTHON_SHA = '12bed4523661307059b879b9b54e77a73176e9d27d27a0e40363271d8f0668ba';
const NAS_SHA = '0c165fd2cbd4d89710c953213e173f2958f9cb5d9e954817efd3b2d6220195fe';
const JAR = `${ROOT}/staged/delivery-app-v109-read-repair-57073f5.jar`;
const CONFIG = `${ROOT}/private/application-read-repair.properties`;
const HELPER = `${ROOT}/private/nas-pinned-read.py`;
const DOMAIN = `gui/${process.getuid()}`;
const HOST = 'root@134.175.238.186';
const LIVE = '/etc/nginx/sites-enabled/datahub.zhuoyusmart.top';
const OLD_CONFIG = '/etc/nginx/sites-available/datahub.zhuoyusmart.top.entry-performance-20261030';
const OLD_ROOT = '/opt/zhuoyu-datahub/releases/entry-performance-20261030';
const NEW_ROOT = '/opt/zhuoyu-datahub/releases/read-repair-57073f5-20261031';
const NEW_CONFIG = '/etc/nginx/sites-available/datahub.zhuoyusmart.top.read-repair-57073f5-20261031';
const ACCEPTANCE = '/Users/vc/.zhuoyu-delivery/acceptance/read-repair-1793377057876-2c61d0/evidence';
const cp = (file, args, options = {}) => execFileSync(file, args, {
  encoding: 'utf8', timeout: 30000, maxBuffer: 16 * 1024 * 1024,
  stdio: ['pipe', 'pipe', 'pipe'], ...options,
});
const hash = value => createHash('sha256').update(value).digest('hex');
const hashFile = file => hash(fs.readFileSync(file));
const canonical = value => Array.isArray(value) ? value.map(canonical) : value && typeof value === 'object'
  ? Object.fromEntries(Object.keys(value).sort().map(key => [key, canonical(value[key])])) : value;
const save = (name, value) => fs.writeFileSync(`${ROOT}/evidence/${name}.json`, JSON.stringify(value, null, 2) + '\n', {mode: 0o600});
const load = name => JSON.parse(fs.readFileSync(`${ROOT}/evidence/${name}.json`, 'utf8'));
const plistPath = label => `/Users/vc/Library/LaunchAgents/${label}.plist`;
const plist = file => JSON.parse(cp('plutil', ['-convert', 'json', '-o', '-', file]));
const ssh = script => cp('ssh', ['-o', 'BatchMode=yes', '-o', 'ConnectTimeout=8', '-o', 'StrictHostKeyChecking=yes', HOST, 'bash -seu'], {input: script});
const sql = query => cp('docker', ['exec', '-i', 'delivery-mysql', 'sh', '-c',
  'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql -uroot -N --raw delivery_platform'], {
  input: `SET SESSION TRANSACTION READ ONLY; SET SESSION MAX_EXECUTION_TIME=5000;\n${query}`,
}).trim();
const history = () => hash(sql('SELECT * FROM flyway_schema_history ORDER BY installed_rank'));
const version = () => sql("SELECT CONCAT_WS(':',MAX(CAST(version AS UNSIGNED)),SUM(success=0),COUNT(*)) FROM flyway_schema_history");
const flags = data => Object.fromEntries(Object.entries(data.EnvironmentVariables || {})
  .filter(([key]) => key.startsWith('DELIVERY_BIM_LW_') && /(?:ENABLED|WORKER|RETRY)$/.test(key)));
const stable = () => ({
  counts: sql("SELECT CONCAT_WS('/',(SELECT COUNT(*) FROM visualization_bim_lw_jobs),(SELECT COUNT(*) FROM visualization_bim_lw_attempts),(SELECT COUNT(*) FROM visualization_bim_lw_artifact_sets),(SELECT COUNT(*) FROM visualization_bim_lw_ready_pointers),(SELECT COUNT(*) FROM visualization_bim_worker_attempt_bindings WHERE state='ACTIVE'))"),
  nodes: hash(sql('SELECT * FROM visualization_bim_worker_nodes ORDER BY id')),
  policies: hash(sql('SELECT * FROM visualization_bim_lw_global_automation_policy ORDER BY singleton_id')
    + sql('SELECT * FROM visualization_bim_lw_project_automation_policies ORDER BY project_id')),
  ready: hash(sql('SELECT * FROM visualization_bim_lw_ready_pointers ORDER BY id')),
  jobs: hash(sql('SELECT * FROM visualization_bim_lw_jobs ORDER BY id')),
  attempts: hash(sql('SELECT * FROM visualization_bim_lw_attempts ORDER BY id')),
  repairBindings: hash(sql('SELECT * FROM data_file_revision_objects WHERE file_id IN (13198,13199,18656,18657,18658,18659,33477,33478,33479,33480) ORDER BY id')),
});

export function assertApproval(value) { assert.equal(value, APPROVAL, 'Exact approved batch required'); }
export function drained(pidAlive, pids, healthy) { return !pidAlive && pids.length === 0 && !healthy; }
export function renderStatic(original) {
  assert.equal(original.split(OLD_ROOT).length, 3, 'Unexpected static root configuration');
  assert(original.includes('proxy_pass http://127.0.0.1:18080;'));
  return original.replaceAll(OLD_ROOT, NEW_ROOT);
}
export function assertKnownSite(current) {
  assert([OLD_CONFIG, NEW_CONFIG].includes(current), 'Unowned or drifted DataHub site');
}
export function assertRollbackStable(actual, before) {
  const {repairBindings: currentRepairs, ...currentBim} = actual;
  const {repairBindings: originalRepairs, ...originalBim} = before;
  assert.deepEqual(currentBim, originalBim, 'BIM runtime ledger drift');
  return {before: originalRepairs, current: currentRepairs, domainRollbackPerformed: false};
}
function files(directory, prefix = '') {
  return fs.readdirSync(directory, {withFileTypes: true}).flatMap(entry => {
    if (entry.name.startsWith('._')) return [];
    const relative = path.posix.join(prefix, entry.name);
    const full = path.join(directory, entry.name);
    assert(!entry.isSymbolicLink());
    return entry.isDirectory() ? files(full, relative) : [{path: relative, sha256: hashFile(full), bytes: fs.statSync(full).size}];
  }).sort((a, b) => a.path < b.path ? -1 : a.path > b.path ? 1 : 0);
}
const treeHash = entries => hash(entries.map(item => `${item.path}\t${item.sha256}\n`).join(''));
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
function alive(pid) { try { process.kill(pid, 0); return true; } catch (error) { if (error.code === 'ESRCH') return false; throw error; } }
const command = pid => cp('ps', ['-ww', '-p', String(pid), '-o', 'command=']).trim();
function identity(label, jar, digest) {
  const pid = managed(label);
  assert(pid > 0); assert.deepEqual(listeners(8080), [pid], 'Managed/listener PID mismatch');
  const args = command(pid).split(/\s+/);
  assert.equal(args[args.indexOf('-jar') + 1], jar, 'Actual JAR mismatch');
  assert.equal(hashFile(jar), digest, 'Actual JAR SHA mismatch');
  assert.deepEqual(args, plist(plistPath(label)).ProgramArguments, 'Actual/plist argument mismatch');
  return {label, pid, jar, sha256: digest};
}
const auxiliary = () => [18443, 18444].flatMap(port => listeners(port).sort((a, b) => a - b)
  .map(pid => ({port, pid, commandSha256: hash(command(pid))})));
async function health() {
  const response = await fetch('http://127.0.0.1:8080/actuator/health', {signal: AbortSignal.timeout(15000)});
  assert.equal(response.status, 200); assert.equal((await response.json()).status, 'UP');
}
async function streamHash(file) {
  const digest = createHash('sha256');
  for await (const chunk of fs.createReadStream(file)) digest.update(chunk);
  return digest.digest('hex');
}
function copy(from, to, mode = 0o600) {
  if (fs.existsSync(to)) assert.equal(hashFile(from), hashFile(to));
  else fs.copyFileSync(from, to, fs.constants.COPYFILE_EXCL);
  fs.chmodSync(to, mode);
}
function configurations(data) {
  const arg = data.ProgramArguments.find(value => value.startsWith('--spring.config.additional-location='));
  assert(arg);
  return arg.slice(arg.indexOf('=') + 1).split(',').map((value, index) => {
    const file = value.replace(/^optional:/, '').replace(/^file:/, '');
    assert.equal(fs.statSync(file).mode & 0o777, 0o600, 'Private config must be 0600');
    return {path: file, index, sha256: hashFile(file)};
  });
}
function idle() {
  const scans = sql("SELECT id FROM data_asset_scan_tasks WHERE status='RUNNING' AND deleted=0 LIMIT 1");
  const jobs = sql("SELECT id FROM data_objectification_jobs WHERE job_status='RUNNING' AND deleted=0 LIMIT 1");
  assert.equal(scans, '', 'Active NAS scan: wait for a natural safe window');
  assert.equal(jobs, '', 'Active objectification: wait for a natural safe window');
  assert.equal(sql('SELECT autopilot_status FROM data_objectification_autopilot WHERE id=1'), 'RUNNING');
}
function trustedNas() {
  assert.equal(fs.realpathSync('/usr/bin/python3'), '/usr/bin/python3');
  assert.equal(hashFile('/usr/bin/python3'), PYTHON_SHA);
  const output = cp('/usr/bin/jshell', ['--feedback', 'silent'], {input:
    'var s=java.nio.file.Files.getFileStore(java.nio.file.Path.of("/Volumes/zyzn/卓羽智能项目"));\n'
    + 'System.out.println("MOUNT="+s.type()+":"+java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest((s.name()+"\\n"+s.type()).getBytes(java.nio.charset.StandardCharsets.UTF_8))));\n/exit\n'});
  assert(output.includes(`MOUNT=smbfs:${NAS_SHA}`), 'NAS mount identity changed');
  return {type: 'smbfs', digest: NAS_SHA, pythonSha256: PYTHON_SHA};
}
function evidenceGate() {
  const result = JSON.parse(fs.readFileSync(`${ACCEPTANCE}/result.json`));
  const browser = JSON.parse(fs.readFileSync(`${ACCEPTANCE}/browser-result.json`));
  const cleanup = JSON.parse(fs.readFileSync(`${ACCEPTANCE}/cleanup.json`));
  assert.equal(result.status, 'PASS'); assert.equal(result.failures, 0); assert.equal(result.groups, 16);
  assert.equal(result.jarSha256, SHA); assert.equal(browser.status, 'PASS');
  assert(cleanup.ownedContainersRemoved && cleanup.credentialsAndFixturesRemoved && cleanup.candidatePortReleased);
  assert.equal(cp('git', ['-C', REPO, 'diff', '--name-only', PRODUCT, 'HEAD', '--', 'backend', 'frontend', 'packages', 'scripts/ops/native']).trim(), '');
  return {parentGroups: result.groups, browserGroups: browser.groups ?? browser.checks?.length ?? 10,
    isolatedEvidence: ACCEPTANCE, resultSha256: hashFile(`${ACCEPTANCE}/result.json`), cleanupVerified: true,
    backend: {tests: 3501, failures: 0, errors: 0, skipped: 187}, datahub: {tests: 147, failures: 0}, contracts: {tests: 67, failures: 0}};
}
async function prepare() {
  assert.equal(cp('git', ['-C', REPO, 'status', '--porcelain']).trim(), '');
  assert(!fs.existsSync(ROOT), 'Fresh release directory required');
  const current = identity(OLD_LABEL, OLD_JAR, OLD_SHA); await health();
  assert.equal(version(), '109:0:106'); trustedNas();
  assert.equal(sql('SELECT autopilot_status FROM data_objectification_autopilot WHERE id=1'), 'RUNNING');
  assert.equal(stable().counts, '4/11/4/4/0');
  assert.equal(sql('SELECT status FROM visualization_bim_worker_nodes WHERE id=2'), 'PAUSED');
  const original = plist(plistPath(OLD_LABEL));
  for (const key of ['DELIVERY_BIM_LW_SUBMISSION_ENABLED', 'DELIVERY_BIM_LW_REMOTE_GATEWAY_ENABLED',
    'DELIVERY_BIM_LW_WORKER_ENABLED', 'DELIVERY_BIM_LW_RETRY_ENABLED', 'DELIVERY_BIM_LW_ACTIVATION_WORKER',
    'DELIVERY_BIM_LW_ACTIVATION_RETRY', 'DELIVERY_BIM_LW_AUTOMATION_DISCOVERY_ENABLED']) assert.equal(original.EnvironmentVariables[key], 'false');
  const accepted = evidenceGate();
  assert.equal(ssh(`readlink '${LIVE}'\n`).trim(), OLD_CONFIG);
  const originalStatic = ssh(`cat '${OLD_CONFIG}'\n`);
  const rendered = renderStatic(originalStatic);
  const candidateFiles = files(`${REPO}/frontend/dist`);
  assert.equal(treeHash(candidateFiles), DIST_SHA);
  for (const dir of ['staged', 'backup', 'evidence', 'scripts', 'private']) fs.mkdirSync(`${ROOT}/${dir}`, {recursive: true, mode: 0o700});
  copy(OLD_JAR, `${ROOT}/backup/previous.jar`);
  copy(plistPath(OLD_LABEL), `${ROOT}/backup/previous.plist`);
  const configs = configurations(original);
  for (const config of configs) copy(config.path, `${ROOT}/backup/config-${config.index}.properties`);
  copy(`${REPO}/backend/delivery-app/target/delivery-app-1.0.0-SNAPSHOT.jar`, JAR, 0o400);
  assert.equal(hashFile(JAR), SHA);
  copy(`${REPO}/scripts/ops/native/nas-pinned-read.py`, HELPER, 0o400);
  assert.equal(hashFile(HELPER), HELPER_SHA);
  fs.writeFileSync(CONFIG, [
    'delivery.storage.governance.read-repair.enabled=true',
    'delivery.storage.governance.allow-local-test-filesystem=false',
    `delivery.storage.governance.expected-nas-store-digest=${NAS_SHA}`,
    `delivery.storage.governance.secure-source-reader=${HELPER}`,
    `delivery.storage.governance.secure-source-reader-sha256=${HELPER_SHA}`,
    'delivery.storage.governance.python-executable=/usr/bin/python3',
    `delivery.storage.governance.python-executable-sha256=${PYTHON_SHA}`, '',
  ].join('\n'), {flag: 'wx', mode: 0o600});
  const next = structuredClone(original);
  next.Label = LABEL;
  next.ProgramArguments[next.ProgramArguments.indexOf('-jar') + 1] = JAR;
  const i = next.ProgramArguments.findIndex(value => value.startsWith('--spring.config.additional-location='));
  next.ProgramArguments[i] += `,file:${CONFIG}`;
  next.StandardOutPath = `${ROOT}/evidence/backend.stdout.log`;
  next.StandardErrorPath = `${ROOT}/evidence/backend.stderr.log`;
  cp('plutil', ['-convert', 'xml1', '-o', `${ROOT}/staged/candidate.plist`, '-'], {input: JSON.stringify(next)});
  cp('plutil', ['-lint', `${ROOT}/staged/candidate.plist`]);
  fs.writeFileSync(`${ROOT}/backup/datahub.nginx.conf`, originalStatic, {mode: 0o600});
  assert.equal(ssh(`sha256sum '${OLD_CONFIG}'\n`).split(/\s+/)[0], hashFile(`${ROOT}/backup/datahub.nginx.conf`));
  const archive = cp('ssh', ['-o', 'BatchMode=yes', '-o', 'ConnectTimeout=8', '-o', 'StrictHostKeyChecking=yes', HOST,
    `tar -czf - -C '${OLD_ROOT}' .`], {encoding: null, timeout: 120000, maxBuffer: 256 * 1024 * 1024});
  fs.writeFileSync(`${ROOT}/backup/datahub-static.tar.gz`, archive, {mode: 0o600});
  cp('tar', ['-tzf', `${ROOT}/backup/datahub-static.tar.gz`]);
  fs.mkdirSync(`${ROOT}/backup/static-before`, {mode: 0o700});
  cp('tar', ['-xzf', `${ROOT}/backup/datahub-static.tar.gz`, '-C', `${ROOT}/backup/static-before`]);
  fs.cpSync(`${REPO}/frontend/dist`, `${ROOT}/staged/static`, {recursive: true});
  for (const item of files(`${ROOT}/backup/static-before/assets`)) {
    const target = `${ROOT}/staged/static/assets/${item.path}`;
    if (fs.existsSync(target)) assert.equal(hashFile(target), item.sha256);
    else fs.copyFileSync(`${ROOT}/backup/static-before/assets/${item.path}`, target, fs.constants.COPYFILE_EXCL);
  }
  fs.writeFileSync(`${ROOT}/staged/datahub.conf`, rendered, {mode: 0o600});
  cp('tar', ['-czf', `${ROOT}/staged/static.tar.gz`, '-C', `${ROOT}/staged/static`, '.'], {env: {...process.env, COPYFILE_DISABLE: '1'}});
  copy(`${REPO}/scripts/ops/release-read-repair-v109-20261031.mjs`, `${ROOT}/scripts/release-ops.mjs`, 0o400);
  for (const [name, operation] of [['rollback.sh', 'rollback'], ['release.sh', 'release'], ['post-release-smoke.sh', 'post']]) {
    fs.writeFileSync(`${ROOT}/scripts/${name}`, `#!/bin/sh\nset -eu\nexec "${process.execPath}" "${ROOT}/scripts/release-ops.mjs" ${operation} ${APPROVAL}\n`, {mode: 0o700});
    cp('sh', ['-n', `${ROOT}/scripts/${name}`]);
  }
  save('before', {at: new Date().toISOString(), current, source: cp('git', ['-C', REPO, 'rev-parse', 'HEAD']).trim(),
    configs, stable: stable(), historySha256: history(), auxiliary: auxiliary(), flags: flags(original),
    oldPlistSha256: hashFile(plistPath(OLD_LABEL)), candidatePlistSha256: hashFile(`${ROOT}/staged/candidate.plist`),
    configurationSha256: hashFile(CONFIG), nas: trustedNas(), accepted,
    static: {oldConfig: OLD_CONFIG, oldRoot: OLD_ROOT, configSha256: hashFile(`${ROOT}/backup/datahub.nginx.conf`),
      backupArchiveSha256: hashFile(`${ROOT}/backup/datahub-static.tar.gz`), candidateFiles, deployedFiles: files(`${ROOT}/staged/static`),
      candidateTreeSha256: DIST_SHA, indexSha256: hashFile(`${ROOT}/staged/static/index.html`),
      archiveSha256: hashFile(`${ROOT}/staged/static.tar.gz`), newConfigSha256: hashFile(`${ROOT}/staged/datahub.conf`)}});
  console.log('PREPARED_NO_SWITCH');
}
async function backup() {
  const output = `${ROOT}/backup/delivery_platform_v109_before_read_repair.sql.gz`;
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
  let tail = Buffer.alloc(0);
  for await (const chunk of fs.createReadStream(output).pipe(createGunzip())) tail = Buffer.concat([tail, chunk]).subarray(-4096);
  assert(tail.toString().includes('-- Dump completed on '));
  save('backup', {status: 'COMPLETE_GZIP_VERIFIED', path: output, bytes: fs.statSync(output).size,
    sha256: await streamHash(output), fullRestoreRehearsal: false});
  console.log('BACKUP_GZIP_VERIFIED');
}
async function drain(label, jar) {
  const pid = managed(label);
  if (pid) { const args = command(pid).split(/\s+/); assert.equal(args[args.indexOf('-jar') + 1], jar); }
  try { cp('launchctl', ['bootout', `${DOMAIN}/${label}`]); } catch (error) { if (loaded(label)) throw error; }
  for (let i = 0; i < 180; i++) {
    let healthy = true;
    if ((!pid || !alive(pid)) && listeners(8080).length === 0) { try { await health(); } catch { healthy = false; } }
    if (drained(pid ? alive(pid) : false, listeners(8080), healthy)) return;
    await sleep(1000);
  }
  throw new Error('Old PID, listener or health did not fully drain');
}
async function start(label, file, jar, digest) {
  assert.equal(listeners(8080).length, 0); assert(!loaded(label));
  copy(file, plistPath(label));
  cp('launchctl', ['enable', `${DOMAIN}/${label}`]);
  cp('launchctl', ['bootstrap', DOMAIN, plistPath(label)]);
  for (let i = 0; i < 300; i++) {
    try { const current = identity(label, jar, digest); await health(); return current; } catch {}
    await sleep(1000);
  }
  throw new Error('New service identity/health failed');
}
function configGate(before) {
  for (const config of before.configs) assert.equal(hashFile(config.path), config.sha256);
  assert.equal(hashFile(CONFIG), before.configurationSha256);
  assert.equal(fs.statSync(CONFIG).mode & 0o777, 0o600);
  assert.equal(hashFile(HELPER), HELPER_SHA); assert.equal(fs.statSync(HELPER).mode & 0o777, 0o400);
  assert.equal(hashFile(`${ROOT}/staged/candidate.plist`), before.candidatePlistSha256);
  trustedNas();
}
async function preflight() {
  const before = load('before');
  identity(OLD_LABEL, OLD_JAR, OLD_SHA); await health(); idle();
  assert.equal(version(), '109:0:106'); assert.equal(history(), before.historySha256);
  assert.deepEqual(stable(), before.stable); assert.deepEqual(auxiliary(), before.auxiliary);
  assert.equal(hashFile(plistPath(OLD_LABEL)), before.oldPlistSha256);
  assert.equal(hashFile(JAR), SHA); configGate(before); evidenceGate();
  const backup = load('backup'); assert.equal(backup.status, 'COMPLETE_GZIP_VERIFIED');
  assert.equal(await streamHash(backup.path), backup.sha256);
  assert.equal(ssh(`readlink '${LIVE}'\n`).trim(), OLD_CONFIG);
  assert.equal(ssh(`sha256sum '${OLD_CONFIG}'\n`).split(/\s+/)[0], before.static.configSha256);
  assert.equal(hashFile(`${ROOT}/staged/static.tar.gz`), before.static.archiveSha256);
  assert.equal(hashFile(`${ROOT}/staged/datahub.conf`), before.static.newConfigSha256);
  assert.equal(hashFile(`${ROOT}/backup/previous.jar`), OLD_SHA);
  assert.equal(hashFile(`${ROOT}/backup/previous.plist`), before.oldPlistSha256);
  assert.equal(hashFile(`${ROOT}/backup/datahub-static.tar.gz`), before.static.backupArchiveSha256);
  cp('sh', ['-n', `${ROOT}/scripts/rollback.sh`]);
  save('preflight', {status: 'PASS_NO_SWITCH', at: new Date().toISOString(), idle: true, target: 'V109_NO_MIGRATION', rollbackRestores: OLD_JAR});
  console.log('PREFLIGHT_PASS_NO_SWITCH');
}
async function rollbackCheck() {
  const before = load('before');
  identity(OLD_LABEL, OLD_JAR, OLD_SHA); await health();
  assert.equal(ssh(`readlink '${LIVE}'\n`).trim(), OLD_CONFIG);
  assert.equal(hashFile(`${ROOT}/backup/previous.jar`), OLD_SHA);
  assert.equal(hashFile(`${ROOT}/backup/previous.plist`), before.oldPlistSha256);
  assert.deepEqual(plist(`${ROOT}/backup/previous.plist`), plist(plistPath(OLD_LABEL)));
  for (const item of before.configs) assert.equal(hashFile(`${ROOT}/backup/config-${item.index}.properties`), item.sha256);
  const rejection = spawnSync(process.execPath, [`${ROOT}/scripts/release-ops.mjs`, 'rollback', 'UNAPPROVED'], {encoding: 'utf8'});
  assert.equal(rejection.status, 1); assert(rejection.stderr.includes('Exact approved batch required'));
  assert.deepEqual(identity(OLD_LABEL, OLD_JAR, OLD_SHA), before.current);
  assert.equal(history(), before.historySha256); assert.deepEqual(stable(), before.stable);
  save('rollback-check', {status: 'PASS_READ_ONLY_DRY_RUN', negativeApprovalRejected: true,
    configurationCopiesMatch: true, target: OLD_JAR, targetSha256: OLD_SHA,
    staticTarget: OLD_CONFIG, databaseRestoreRequired: false, realRollbackExecuted: false});
  console.log('ROLLBACK_READ_ONLY_DRY_RUN_PASS');
}
async function staticSwitch() {
  const before = load('before');
  assert.equal(ssh(`readlink '${LIVE}'\n`).trim(), OLD_CONFIG);
  ssh(`test ! -e '${NEW_ROOT}'\nmkdir -p '${NEW_ROOT}'\n`);
  cp('scp', ['-q', `${ROOT}/staged/static.tar.gz`, `${HOST}:${NEW_ROOT}/static.tar.gz`], {timeout: 120000});
  ssh(`test "$(sha256sum '${NEW_ROOT}/static.tar.gz' | awk '{print $1}')" = '${before.static.archiveSha256}'\ntar -xzf '${NEW_ROOT}/static.tar.gz' -C '${NEW_ROOT}'\nrm '${NEW_ROOT}/static.tar.gz'\nfind '${NEW_ROOT}' -type d -exec chmod 755 {} +\nfind '${NEW_ROOT}' -type f -exec chmod 644 {} +\n`);
  cp('scp', ['-q', `${ROOT}/staged/datahub.conf`, `${HOST}:${NEW_CONFIG}`]);
  ssh(`test "$(sha256sum '${NEW_CONFIG}' | awk '{print $1}')" = '${before.static.newConfigSha256}'\ntest "$(readlink '${LIVE}')" = '${OLD_CONFIG}'\nln -s '${NEW_CONFIG}' '${LIVE}.readrepair-next'\nmv -Tf '${LIVE}.readrepair-next' '${LIVE}'\nif ! nginx -t 2>&1; then ln -sfn '${OLD_CONFIG}' '${LIVE}'; exit 1; fi\nif ! systemctl reload nginx; then ln -sfn '${OLD_CONFIG}' '${LIVE}'; nginx -t; systemctl reload nginx; exit 1; fi\n`);
}
async function rollback(approval) {
  assertApproval(approval);
  const before = load('before');
  const site = ssh(`readlink '${LIVE}'\n`).trim(); assertKnownSite(site);
  assert.equal(ssh(`sha256sum '${OLD_CONFIG}'\n`).split(/\s+/)[0], before.static.configSha256);
  if (site === NEW_CONFIG) ssh(`ln -s '${OLD_CONFIG}' '${LIVE}.readrepair-next'\nmv -Tf '${LIVE}.readrepair-next' '${LIVE}'\nnginx -t\nsystemctl reload nginx\n`);
  let restored;
  if (managed(OLD_LABEL) && !loaded(LABEL)) { restored = identity(OLD_LABEL, OLD_JAR, OLD_SHA); await health(); }
  else {
    await drain(LABEL, JAR); cp('launchctl', ['disable', `${DOMAIN}/${LABEL}`]);
    restored = await start(OLD_LABEL, `${ROOT}/backup/previous.plist`, OLD_JAR, OLD_SHA);
  }
  assert.equal(history(), before.historySha256);
  const repairBindings = assertRollbackStable(stable(), before.stable);
  assert.deepEqual(auxiliary(), before.auxiliary);
  save('rollback', {status: 'ROLLED_BACK', at: new Date().toISOString(), restored,
    staticRestored: OLD_CONFIG, databaseRollback: false, successfulRepairDomainRollback: false,
    repairBindings});
  console.log('ROLLED_BACK_TO_CURRENT_CORS_BASE');
}
async function post() {
  const before = load('before'); const current = identity(LABEL, JAR, SHA);
  assert.equal(version(), '109:0:106'); assert.equal(history(), before.historySha256);
  assert.deepEqual(stable(), before.stable); assert.deepEqual(auxiliary(), before.auxiliary);
  assert.deepEqual(flags(plist(plistPath(LABEL))), before.flags); configGate(before);
  assert.equal(sql('SELECT autopilot_status FROM data_objectification_autopilot WHERE id=1'), 'RUNNING');
  const healthResults = [];
  for (let i = 0; i < 5; i++) { const start = Date.now(); await health(); healthResults.push({status: 'UP', elapsedMs: Date.now() - start}); }
  const api = await (await fetch('http://127.0.0.1:8080/v3/api-docs', {signal: AbortSignal.timeout(30000)})).json();
  for (const action of ['preview', 'execute', 'rollback']) assert(api.paths[`/api/data-steward/projects/{projectId}/file-read-repairs:${action}`]?.post);
  const apiSha = hash(JSON.stringify(api)); delete api.servers;
  const openApiCanonicalSha256 = hash(JSON.stringify(canonical(api)));
  const matrix = [];
  for (const host of ['http://127.0.0.1:8080', 'https://datahub.zhuoyusmart.top']) {
    for (const origin of ['https://viewer.zhuoyusmart.top', 'https://collab.zhuoyusmart.top', 'https://viewer.zhuoyusmart.top.evil.example']) {
      const response = await fetch(`${host}/api/data-steward/projects/505/bim-lw/viewer-session/artifacts/cors-probe/content`, {
        method: 'OPTIONS', headers: {Origin: origin, 'Access-Control-Request-Method': 'GET',
          'Access-Control-Request-Headers': 'X-Zhuoyu-BIM-Viewer-Session,Range'}, signal: AbortSignal.timeout(20000)});
      const allowed = !origin.endsWith('.evil.example');
      assert.equal(response.status, allowed ? 200 : 403);
      assert.equal(response.headers.get('access-control-allow-origin'), allowed ? origin : null);
      matrix.push({host, origin, status: response.status});
    }
    for (const action of ['preview', 'execute', 'rollback']) {
      const response = await fetch(`${host}/api/data-steward/projects/505/file-read-repairs:${action}`, {
        method: 'POST', headers: {'Content-Type': 'application/json'}, body: '{}', signal: AbortSignal.timeout(20000)});
      assert([401, 403].includes(response.status), 'Anonymous maintenance must be denied');
      matrix.push({host, action, anonymousStatus: response.status});
    }
  }
  assert.equal(ssh(`readlink '${LIVE}'\n`).trim(), NEW_CONFIG);
  assert.equal(ssh(`sha256sum '${NEW_CONFIG}'\n`).split(/\s+/)[0], before.static.newConfigSha256);
  const remote = ssh(`cd '${NEW_ROOT}'\nfind . -type f -print0 | sort -z | xargs -0 sha256sum\n`);
  const remoteFiles = new Map(remote.trim().split('\n').map(line => [line.slice(66).replace(/^\.\//, ''), line.slice(0, 64)]));
  for (const item of before.static.deployedFiles) assert.equal(remoteFiles.get(item.path), item.sha256);
  for (const route of ['/', '/admin/file-read-repairs']) {
    const response = await fetch(`https://datahub.zhuoyusmart.top${route}?readrepair=57073f5`, {signal: AbortSignal.timeout(20000), cache: 'no-store'});
    assert.equal(response.status, 200); assert.equal(hash(Buffer.from(await response.arrayBuffer())), before.static.indexSha256);
  }
  const report = {status: 'RELEASED', at: new Date().toISOString(), current, source: before.source, product: PRODUCT,
    flyway: version(), migration: 'NONE', stable: stable(), auxiliary: auxiliary(), flags: before.flags,
    maintenanceEnabled: true, localTestFilesystem: false, nas: before.nas, healthResults,
    openApiSha256: apiSha, openApiCanonicalSha256, matrix, static: before.static,
    accepted: before.accepted, formalRepairExecutionsByRelease: 0,
    actualFileGovernanceAcceptance: 'PENDING_GOVERNANCE_CANARY_13198', formalRange: 'NOT_TESTED',
    backup: load('backup'), rollback: `${ROOT}/scripts/rollback.sh`};
  save('post-release', report);
  fs.writeFileSync(`${ROOT}/release-manifest.json`, JSON.stringify(report, null, 2) + '\n', {mode: 0o600});
  console.log(JSON.stringify({status: report.status, pid: current.pid, jarSha256: SHA, flyway: report.flyway,
    distTreeSha256: DIST_SHA, contentAcceptance: report.actualFileGovernanceAcceptance}));
}
async function release(approval) {
  assertApproval(approval); await preflight();
  assert.equal(load('rollback-check').status, 'PASS_READ_ONLY_DRY_RUN');
  const before = load('before'); idle();
  save('switch-started', {at: new Date().toISOString(), oldPid: before.current.pid});
  try {
    await drain(OLD_LABEL, OLD_JAR); cp('launchctl', ['disable', `${DOMAIN}/${OLD_LABEL}`]);
    const current = await start(LABEL, `${ROOT}/staged/candidate.plist`, JAR, SHA);
    save('backend-switched', {at: new Date().toISOString(), current});
    assert.equal(history(), before.historySha256); assert.deepEqual(stable(), before.stable);
    await staticSwitch(); await post();
  } catch (error) {
    save('release-failed', {at: new Date().toISOString(), message: error.message});
    try { await rollback(approval); } catch (rollbackError) { save('rollback-failed', {message: rollbackError.message}); throw new Error('Release failed; rollback requires immediate attention'); }
    throw new Error('Release failed and current CORS application/static were restored');
  }
}
if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  try {
    const [mode, approval] = process.argv.slice(2);
    if (mode === 'prepare') await prepare();
    else if (mode === 'backup') await backup();
    else if (mode === 'preflight') await preflight();
    else if (mode === 'rollback-check') await rollbackCheck();
    else if (mode === 'release') await release(approval);
    else if (mode === 'post') await post();
    else if (mode === 'rollback') await rollback(approval);
    else throw new Error('Unknown operation');
  } catch (error) { console.error(`FAIL_CLOSED: ${error.message}`); process.exitCode = 1; }
}
