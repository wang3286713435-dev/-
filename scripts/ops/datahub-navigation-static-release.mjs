import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { createHash } from 'node:crypto';
import { execFileSync } from 'node:child_process';
import { pathToFileURL } from 'node:url';

process.umask(0o077);
export const ROOT = '/Users/vc/.zhuoyu-delivery/releases/datahub-navigation-isolation-20261030';
const REPO = '/Users/vc/.codex/worktrees/existing-project-usability-20261029/数字化交付平台';
const HOST = 'root@134.175.238.186';
const OLD_ROOT = '/opt/zhuoyu-datahub/releases/unified-download-on-demand-bimlw-v102-20260825-162659';
const NEW_ROOT = '/opt/zhuoyu-datahub/releases/navigation-isolation-a5e7efe-20261030';
const LIVE = '/etc/nginx/sites-enabled/datahub.zhuoyusmart.top';
const OLD_CONFIG = '/etc/nginx/sites-available/datahub.zhuoyusmart.top.unified-download-on-demand-bimlw-v102-20260825-162659';
const CANARY_CONFIG = '/etc/nginx/sites-available/datahub.zhuoyusmart.top.navigation-isolation-a5e7efe.canary';
const NEW_CONFIG = '/etc/nginx/sites-available/datahub.zhuoyusmart.top.navigation-isolation-a5e7efe';
const APPROVAL = 'APPROVED_DATAHUB_FRONTEND_NAVIGATION_20261030';
const cp = (bin, args, options = {}) => execFileSync(bin, args, {
  encoding: 'utf8', timeout: 30000, maxBuffer: 16 * 1024 * 1024,
  stdio: ['pipe', 'pipe', 'pipe'], ...options
});
const hash = value => createHash('sha256').update(value).digest('hex');
const fileHash = file => hash(fs.readFileSync(file));
const save = (name, value) => fs.writeFileSync(`${ROOT}/evidence/${name}.json`, JSON.stringify(value, null, 2) + '\n', { mode: 0o600 });
const load = name => JSON.parse(fs.readFileSync(`${ROOT}/evidence/${name}.json`, 'utf8'));
const ssh = script => cp('ssh', ['-o', 'BatchMode=yes', '-o', 'ConnectTimeout=8', '-o', 'StrictHostKeyChecking=yes', HOST, 'bash -seu'], { input: script });
const sql = query => cp('docker', ['exec', '-i', 'delivery-mysql', 'sh', '-c',
  'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql -uroot -N --raw delivery_platform'], {
  input: `SET SESSION TRANSACTION READ ONLY; SET SESSION MAX_EXECUTION_TIME=30000;\n${query}`
}).trim();

export function renderConfig(original, mode) {
  assert(['canary', 'final'].includes(mode));
  assert.equal(original.split(`root ${OLD_ROOT};`).length, 2);
  const root = mode === 'canary'
    ? `set $datahub_static_root ${OLD_ROOT};\n    if ($arg___datahub_candidate = "nav-a5e7efe") { set $datahub_static_root ${NEW_ROOT}; }\n    root $datahub_static_root;`
    : `root ${NEW_ROOT};`;
  return original.replace(`root ${OLD_ROOT};`, root).replace('    location / {',
    `    location /assets/ {\n        root ${NEW_ROOT};\n        try_files $uri =404;\n    }\n\n    location = /index.html {\n        add_header Cache-Control "no-store" always;\n    }\n\n    location / {`);
}

export function assertSwitch(current, expected, requested) {
  assert.equal(current, expected, 'Unexpected current DataHub site; refusing switch');
  assert([OLD_CONFIG, CANARY_CONFIG, NEW_CONFIG].includes(requested), 'Unowned configuration');
}

function files(directory, prefix = '') {
  return fs.readdirSync(directory, { withFileTypes: true }).flatMap(entry => {
    if (entry.name.startsWith('._')) return [];
    const relative = path.posix.join(prefix, entry.name);
    const full = path.join(directory, entry.name);
    assert(!entry.isSymbolicLink(), 'Static symlinks forbidden');
    return entry.isDirectory() ? files(full, relative) : [{ path: relative, sha256: fileHash(full), bytes: fs.statSync(full).size }];
  }).sort((a, b) => a.path.localeCompare(b.path, 'en'));
}

async function backend() {
  const pid = Number(cp('lsof', ['-nP', '-tiTCP:8080', '-sTCP:LISTEN']).trim());
  assert(Number.isSafeInteger(pid) && pid > 0);
  const command = cp('ps', ['-ww', '-p', String(pid), '-o', 'command=']);
  const jar = command.trim().split(/\s+-jar\s+/)[1]?.split(/\s+/)[0];
  assert(jar?.endsWith('/delivery-app-v109-1d8d290.jar'));
  const label = 'com.zhuoyu.datahub.backend.v109.readpaths.1d8d290.20261030';
  assert.equal(Number(cp('launchctl', ['print', `gui/${process.getuid()}/${label}`]).match(/^\s*pid = (\d+)/m)?.[1]), pid);
  const plist = JSON.parse(cp('plutil', ['-convert', 'json', '-o', '-', `/Users/vc/Library/LaunchAgents/${label}.plist`]));
  const configArg = plist.ProgramArguments.find(value => value.startsWith('--spring.config.additional-location='));
  assert(configArg);
  const configs = configArg.slice(configArg.indexOf('=') + 1).split(',').map(value => {
    const file = value.replace(/^optional:/, '').replace(/^file:/, '');
    return { path: file, sha256: fileHash(file) };
  });
  const response = await fetch('http://127.0.0.1:8080/actuator/health', { signal: AbortSignal.timeout(15000) });
  assert.equal(response.status, 200);
  assert.equal((await response.json()).status, 'UP');
  const flyway = sql("SELECT CONCAT_WS(':',MAX(CAST(version AS UNSIGNED)),SUM(success=0),COUNT(*)) FROM flyway_schema_history");
  assert.equal(flyway, '109:0:106');
  const bim = sql("SELECT CONCAT_WS('/',(SELECT COUNT(*) FROM visualization_bim_lw_jobs),(SELECT COUNT(*) FROM visualization_bim_lw_attempts),(SELECT COUNT(*) FROM visualization_bim_lw_artifact_sets),(SELECT COUNT(*) FROM visualization_bim_lw_ready_pointers),(SELECT COUNT(*) FROM visualization_bim_worker_attempt_bindings WHERE state='ACTIVE'))");
  assert.equal(bim, '4/11/4/4/0');
  const autopilot = sql('SELECT autopilot_status FROM data_objectification_autopilot WHERE id=1');
  assert.equal(autopilot, 'RUNNING');
  return { pid, label, jar, jarSha256: fileHash(jar), commandSha256: hash(command), flyway, bim, autopilot,
    flagsSha256: hash(JSON.stringify(plist.EnvironmentVariables)), configs };
}

async function stage() {
  assert.equal(cp('git', ['status', '--porcelain'], { cwd: REPO }).trim(), '', 'Clean source required');
  const source = cp('git', ['rev-parse', 'HEAD'], { cwd: REPO }).trim();
  assert.equal(cp('git', ['merge-base', '--is-ancestor', 'a5e7efe', source], { cwd: REPO }), '');
  const before = await backend();
  const staticBackup = load('static-before');
  assert(staticBackup);
  const original = fs.readFileSync(`${ROOT}/backup/datahub.nginx.conf`, 'utf8');
  assert.equal(ssh(`readlink '${LIVE}'\n`).trim(), OLD_CONFIG);
  assert.equal(ssh(`sha256sum '${OLD_CONFIG}'\n`).split(/\s+/)[0], fileHash(`${ROOT}/backup/datahub.nginx.conf`));
  const staged = `${ROOT}/staged/static`;
  fs.mkdirSync(staged, { recursive: true });
  const dist = `${REPO}/frontend/dist`;
  assert(fs.existsSync(`${dist}/index.html`));
  fs.cpSync(dist, staged, { recursive: true });
  for (const item of files(`${ROOT}/backup/static-before/assets`)) {
    const target = `${staged}/assets/${item.path}`;
    if (fs.existsSync(target)) assert.equal(fileHash(target), item.sha256, 'Content-addressed asset collision');
    else fs.copyFileSync(`${ROOT}/backup/static-before/assets/${item.path}`, target, fs.constants.COPYFILE_EXCL);
  }
  const candidateFiles = files(dist);
  const deployedFiles = files(staged);
  const treeSha256 = hash(candidateFiles.map(item => `${item.sha256}  ${item.path}\n`).join(''));
  for (const mode of ['canary', 'final']) fs.writeFileSync(`${ROOT}/staged/datahub-${mode}.conf`, renderConfig(original, mode));
  cp('tar', ['-czf', `${ROOT}/staged/static.tar.gz`, '-C', staged, '.'], { env: { ...process.env, COPYFILE_DISABLE: '1' } });
  save('before', { checkedAt: new Date().toISOString(), backend: before });
  const manifest = { status: 'STAGED_NOT_RELEASED', source, product: cp('git', ['rev-parse', 'a5e7efe'], { cwd: REPO }).trim(),
    scope: 'DATAHUB_FRONTEND_ONLY', oldRoot: OLD_ROOT, newRoot: NEW_ROOT, oldConfig: OLD_CONFIG,
    canaryConfig: CANARY_CONFIG, finalConfig: NEW_CONFIG, candidateParameter: '__datahub_candidate=nav-a5e7efe',
    treeSha256, indexSha256: fileHash(`${dist}/index.html`), archiveSha256: fileHash(`${ROOT}/staged/static.tar.gz`),
    canaryConfigSha256: fileHash(`${ROOT}/staged/datahub-canary.conf`), finalConfigSha256: fileHash(`${ROOT}/staged/datahub-final.conf`),
    candidateFiles, deployedFiles, oldChunksRetained: true, databaseMigration: 'NONE', backendRestart: false };
  fs.writeFileSync(`${ROOT}/release-manifest.json`, JSON.stringify(manifest, null, 2) + '\n', { mode: 0o600 });
  console.log(JSON.stringify({ status: manifest.status, source, treeSha256, indexSha256: manifest.indexSha256 }));
}

async function switchTo(mode, approval) {
  assert.equal(approval, APPROVAL, 'Explicit batch approval required');
  const manifest = JSON.parse(fs.readFileSync(`${ROOT}/release-manifest.json`, 'utf8'));
  assert.deepEqual(await backend(), load('before').backend, 'Backend/config drift');
  const expected = mode === 'canary' ? OLD_CONFIG : CANARY_CONFIG;
  const destination = mode === 'canary' ? CANARY_CONFIG : NEW_CONFIG;
  const current = ssh(`readlink '${LIVE}'\n`).trim();
  assertSwitch(current, expected, destination);
  if (mode === 'final') {
    const browser = load('canary-browser');
    assert.equal(browser.status, 'PASS');
    assert.equal(browser.indexSha256, manifest.indexSha256);
  }
  if (mode === 'canary') {
    ssh(`test ! -e '${NEW_ROOT}'\nmkdir -p '${NEW_ROOT}'\n`);
    cp('scp', ['-q', `${ROOT}/staged/static.tar.gz`, `${HOST}:${NEW_ROOT}/static.tar.gz`]);
    ssh(`test "$(sha256sum '${NEW_ROOT}/static.tar.gz' | awk '{print $1}')" = '${manifest.archiveSha256}'\ntar -xzf '${NEW_ROOT}/static.tar.gz' -C '${NEW_ROOT}'\nrm '${NEW_ROOT}/static.tar.gz'\nfind '${NEW_ROOT}' -type d -exec chmod 755 {} +\nfind '${NEW_ROOT}' -type f -exec chmod 644 {} +\n`);
  }
  cp('scp', ['-q', `${ROOT}/staged/datahub-${mode}.conf`, `${HOST}:${destination}`]);
  const output = ssh(`test "$(readlink '${LIVE}')" = '${expected}'\ntest "$(sha256sum '${NEW_ROOT}/index.html' | awk '{print $1}')" = '${manifest.indexSha256}'\nln -s '${destination}' '${LIVE}.navigation-next'\nmv -Tf '${LIVE}.navigation-next' '${LIVE}'\nif ! nginx -t 2>&1; then ln -sfn '${expected}' '${LIVE}'; exit 1; fi\nif ! systemctl reload nginx; then ln -sfn '${expected}' '${LIVE}'; nginx -t; systemctl reload nginx; exit 1; fi\nreadlink '${LIVE}'\nsha256sum '${destination}'\n`);
  assert.deepEqual(await backend(), load('before').backend);
  save(`${mode}-switch`, { at: new Date().toISOString(), output, backendUnchanged: true });
  console.log(mode === 'canary' ? 'CANARY_READY_DEFAULT_ENTRY_UNCHANGED' : 'FORMAL_STATIC_SWITCHED_PENDING_SMOKE');
}

async function rollback(approval) {
  assert.equal(approval, APPROVAL, 'Explicit batch approval required');
  const current = ssh(`readlink '${LIVE}'\n`).trim();
  assert([OLD_CONFIG, CANARY_CONFIG, NEW_CONFIG].includes(current), 'Unknown live configuration');
  assert.equal(ssh(`sha256sum '${OLD_CONFIG}'\n`).split(/\s+/)[0], fileHash(`${ROOT}/backup/datahub.nginx.conf`));
  if (current !== OLD_CONFIG) ssh(`ln -s '${OLD_CONFIG}' '${LIVE}.navigation-next'\nmv -Tf '${LIVE}.navigation-next' '${LIVE}'\nnginx -t\nsystemctl reload nginx\n`);
  assert.equal(ssh(`readlink '${LIVE}'\n`).trim(), OLD_CONFIG);
  assert.deepEqual(await backend(), load('before').backend);
  save('rollback', { status: 'ROLLED_BACK_STATIC_ONLY', checkedAt: new Date().toISOString(), backendUnchanged: true });
  console.log('ROLLED_BACK_STATIC_ONLY');
}

async function verify() {
  const manifest = JSON.parse(fs.readFileSync(`${ROOT}/release-manifest.json`, 'utf8'));
  assert.equal(ssh(`readlink '${LIVE}'\n`).trim(), NEW_CONFIG);
  assert.equal(ssh(`sha256sum '${NEW_CONFIG}'\n`).split(/\s+/)[0], manifest.finalConfigSha256);
  const remote = ssh(`cd '${NEW_ROOT}'\nfind . -type f -print0 | sort -z | xargs -0 sha256sum\n`);
  const remoteFiles = new Map(remote.trim().split('\n').map(line => [line.slice(66).replace(/^\.\//, ''), line.slice(0, 64)]));
  for (const file of manifest.deployedFiles) assert.equal(remoteFiles.get(file.path), file.sha256, `Remote static mismatch: ${file.path}`);
  const response = await fetch('https://datahub.zhuoyusmart.top/?navigation-release=a5e7efe', { signal: AbortSignal.timeout(20000), cache: 'no-store' });
  assert.equal(response.status, 200);
  assert.equal(hash(Buffer.from(await response.arrayBuffer())), manifest.indexSha256);
  const after = await backend();
  assert.deepEqual(after, load('before').backend);
  save('formal-post', { status: 'RELEASED_STATIC_HASH_GATES_PASS', checkedAt: new Date().toISOString(),
    backend: after, allDeployedFileHashesMatch: true, publicIndexMatches: true, databaseAndBackendUnchanged: true });
  console.log(JSON.stringify({ status: 'RELEASED_STATIC_HASH_GATES_PASS', treeSha256: manifest.treeSha256, backend: after }));
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  try {
    const [mode, approval] = process.argv.slice(2);
    if (mode === 'stage') await stage();
    else if (mode === 'canary' || mode === 'final') await switchTo(mode, approval);
    else if (mode === 'rollback') await rollback(approval);
    else if (mode === 'verify') await verify();
    else throw new Error('Unknown operation');
  } catch (error) {
    console.error(`FAIL_CLOSED: ${error.message}`);
    if (['canary', 'final', 'verify'].includes(process.argv[2]) && fs.existsSync(`${ROOT}/evidence/before.json`)) {
      try { await rollback(APPROVAL); }
      catch (rollbackError) { console.error(`ROLLBACK_REQUIRES_ATTENTION: ${rollbackError.message}`); }
    }
    process.exitCode = 1;
  }
}
