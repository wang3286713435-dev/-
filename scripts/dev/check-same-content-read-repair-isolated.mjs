import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import {createHash, randomBytes, randomUUID} from 'node:crypto';
import {execFileSync, spawn, spawnSync} from 'node:child_process';
import {setTimeout as sleep} from 'node:timers/promises';
import net from 'node:net';

process.umask(0o077);
const repo = path.resolve(import.meta.dirname, '../..');
const jar = process.argv[2];
const expectedSha = process.argv[3];
const browserCheck = process.argv[4] === '--browser-check';
assert(!process.argv[4] || browserCheck, 'Unknown isolated option');
const hash = bytes => createHash('sha256').update(bytes).digest('hex');
assert(jar && path.isAbsolute(jar) && /^[0-9a-f]{64}$/.test(expectedSha || ''), 'Absolute JAR and SHA required');
assert.equal(hash(fs.readFileSync(jar)), expectedSha);
assert(!process.env.DOCKER_HOST, 'Docker override forbidden');
const run = `read-repair-${Date.now()}-${randomBytes(3).toString('hex')}`;
const root = `/Users/vc/.zhuoyu-delivery/acceptance/${run}`;
const privateRoot = `${root}/private`;
const sourceRoot = `${privateRoot}/nas-fixture`;
for (const directory of [root, privateRoot, sourceRoot, `${root}/evidence`]) fs.mkdirSync(directory, {recursive: true, mode: 0o700});
const save = (name, value) => fs.writeFileSync(`${root}/evidence/${name}.json`, JSON.stringify(value, null, 2) + '\n', {mode: 0o600});
const command = (file, args, options = {}) => execFileSync(file, args,
  {encoding: 'utf8', timeout: 60000, maxBuffer: 8 * 1024 * 1024, stdio: ['pipe', 'pipe', 'pipe'], ...options});
const containers = [];
const secrets = [];
let app;
let frontend;
let before;
const results = [];
const secret = () => { const value = randomBytes(24).toString('hex'); secrets.push(value); return value; };
const rootPassword = secret();
const password = secret();
const minioAccess = secret();
const minioSecret = secret();
const dbContainer = `${run}-mysql`;
const minioContainer = `${run}-minio`;
const avContainer = `${run}-clamav`;
const db = 'read_repair_isolated';
const bucket = 'read-repair-isolated';
const base = 'http://127.0.0.1:18184';
const escaped = value => value == null ? 'NULL' : typeof value === 'number' ? String(value)
  : "'" + String(value).replaceAll('\\', '\\\\').replaceAll("'", "''") + "'";
const sql = text => command('docker', ['exec', '-i', '-e', 'MYSQL_PWD', dbContainer,
  'mysql', '-uroot', '-N', '--raw', '--default-character-set=utf8mb4'],
  {env: {...process.env, MYSQL_PWD: rootPassword}, input: `USE ${db};\n${text}`}).trim();
const insert = (table, values) => sql(`INSERT INTO ${table}(${Object.keys(values).join(',')}) VALUES(${Object.values(values).map(escaped).join(',')});`);
const listeners = port => {
  const result = spawnSync('lsof', ['-nP', `-tiTCP:${port}`, '-sTCP:LISTEN'], {encoding: 'utf8'});
  assert([0, 1].includes(result.status));
  return result.stdout.trim();
};
async function formal() {
  const pid = listeners(8080); assert(/^\d+$/.test(pid));
  const response = await fetch('http://127.0.0.1:8080/actuator/health', {signal: AbortSignal.timeout(15000)});
  assert.equal(response.status, 200); assert.equal((await response.json()).status, 'UP');
  return {pid, commandSha: hash(command('ps', ['-ww', '-p', pid, '-o', 'command=']))};
}
function ownContainer(name, args) {
  command('docker', ['run', '--detach', '--pull=never', '--name', name,
    '--label', `com.zhuoyu.isolated-run=${run}`, ...args]);
  containers.push(name);
}
const port = (name, target) => Number(command('docker', ['port', name, target]).trim().split(':').at(-1));
async function waitFor(check, label, attempts = 120) {
  for (let index = 0; index < attempts; index++) {
    try { if (await check()) return; } catch (error) { if (error?.fatal) throw error; }
    await sleep(1000);
  }
  throw new Error(`${label} timed out`);
}
async function clamPing(targetPort) {
  return new Promise(resolve => {
    const socket = net.createConnection({host: '127.0.0.1', port: targetPort});
    let settled = false;
    const finish = value => { if (!settled) { settled = true; socket.destroy(); resolve(value); } };
    socket.setTimeout(2000, () => finish(false));
    socket.on('error', () => finish(false));
    socket.on('connect', () => socket.write(Buffer.from('zPING\0')));
    socket.on('data', data => finish(data.toString().startsWith('PONG')));
    socket.on('close', () => finish(false));
  });
}
async function freeLocalPort() {
  return new Promise((resolve, reject) => {
    const server = net.createServer();
    server.once('error', reject);
    server.listen(0, '127.0.0.1', () => {
      const address = server.address();
      server.close(error => error ? reject(error) : resolve(address.port));
    });
  });
}
const mc = args => command('docker', ['run', '--rm', '--pull=never', '--network', `container:${minioContainer}`,
  '--env', 'MC_HOST_isolated', '--mount', `type=bind,src=${sourceRoot},dst=/fixtures,readonly`,
  '--entrypoint', 'mc', 'minio/mc:RELEASE.2025-04-16T18-13-26Z', ...args],
  {env: {...process.env, MC_HOST_isolated: `http://${minioAccess}:${minioSecret}@127.0.0.1:9000`}});
const objectInventory = () => mc(['ls', '--recursive', '--json', `isolated/${bucket}`]).trim().split('\n')
  .filter(Boolean).map(line => {
    const row = JSON.parse(line);
    assert.equal(row.status, 'success');
    return {key: row.key, size: row.size, etag: row.etag, lastModified: row.lastModified};
  }).sort((left, right) => left.key.localeCompare(right.key));
function pass(name) { results.push({name, status: 'PASS'}); console.log(`PASS ${name}`); }
let bearer;
let reader;
async function request(route, body, token = bearer, extra = {}) {
  const response = await fetch(base + route, {method: body === undefined ? 'GET' : 'POST',
    headers: {'Content-Type': 'application/json', ...(token ? {Authorization: `Bearer ${token}`} : {}), ...extra},
    body: body === undefined ? undefined : JSON.stringify(body), signal: AbortSignal.timeout(90000)});
  const text = await response.text();
  let payload;
  try { payload = JSON.parse(text); } catch { payload = {}; }
  return {status: response.status, headers: response.headers, payload, text};
}
const api = '/api/data-steward/projects/505/file-read-repairs';
function bindingState(file) {
  return sql(`SELECT CONCAT_WS(':',f.current_revision_id,f.row_version,f.current_revision_epoch,f.lifecycle_epoch,
    b.id,b.object_version_id,(SELECT COUNT(*) FROM data_file_revision_objects WHERE file_id=f.id))
    FROM data_file_resources f JOIN data_file_revision_objects b ON b.revision_id=f.current_revision_id
      AND b.current_read=1 AND b.retired_at IS NULL WHERE f.id=${file.id};`);
}
function writeSetFingerprint(file) {
  return {
    binding: bindingState(file),
    fileRows: hash(sql(`SELECT * FROM data_file_resources WHERE project_id=505 AND id=${file.id};`)),
    revisionRows: hash(sql(`SELECT * FROM data_file_revisions WHERE project_id=505 AND file_id=${file.id} ORDER BY id;`)),
    bindingRows: hash(sql(`SELECT * FROM data_file_revision_objects WHERE project_id=505 AND file_id=${file.id} ORDER BY id;`)),
    audit: hash(sql(`SELECT * FROM core_audit_logs WHERE module_code='file-maintenance'
      AND project_id=505 AND target_type='FILE' AND target_id='${file.id}' ORDER BY id;`)),
    operations: hash(sql(`SELECT * FROM data_nas_operation_records WHERE project_id=505 AND file_id=${file.id} ORDER BY id;`)),
    fileTickets: hash(sql(`SELECT * FROM data_file_access_tickets WHERE project_id=505 AND file_id=${file.id} ORDER BY id;`)),
    viewerTickets: hash(sql(`SELECT * FROM visualization_artifact_tickets WHERE project_id=505 AND file_id=${file.id} ORDER BY id;`)),
  };
}
function seedMaintenanceTickets(file) {
  const expiry = new Date(Date.now() + 300000).toISOString().slice(0, 19).replace('T', ' ');
  insert('data_file_access_tickets', {ticket: secret(), project_id: 505, file_id: file.id, user_id: 700,
    action: 'DOWNLOAD', status: 'ACTIVE', expires_at: expiry});
  insert('visualization_conversion_jobs', {id: file.id, project_id: 505, file_id: file.id, asset_uuid: file.uuid,
    source_object_version_id: file.newObject, preview_profile: 'ISOLATED', selected_provider: 'NATIVE',
    status: 'SUCCEEDED', idempotency_key: hash(run + ':' + file.id)});
  insert('data_preview_artifacts', {id: file.id, file_id: file.id, conversion_job_id: file.id,
    source_object_version_id: file.newObject, storage_object_id: file.newObject, artifact_type: 'PDF_PREVIEW',
    provider: 'MINIO', content_type: 'application/pdf', checksum: file.checksum, size_bytes: file.content.length,
    preview_status: 'READY', storage_state: 'OBJECT_STORED'});
  const ticket = randomBytes(16).toString('hex'); secrets.push(ticket);
  insert('visualization_artifact_tickets', {ticket, project_id: 505, file_id: file.id, user_id: 700,
    artifact_id: file.id, conversion_job_id: file.id, action: 'PREVIEW', trace_id: randomUUID(),
    status: 'ACTIVE', expires_at: expiry});
}
async function fixture(index, bytes) {
  const id = 800000 + index;
  const uuid = randomUUID();
  const content = bytes || Buffer.from(`%PDF-1.4\nIsolated immutable revision fixture ${index}\n%%EOF\n`);
  const file = `${sourceRoot}/file-${index}.pdf`;
  fs.writeFileSync(file, content, {mode: 0o600});
  const checksum = hash(content);
  const key = `中文/file-${index}.pdf`;
  mc(['cp', `/fixtures/file-${index}.pdf`, `isolated/${bucket}/${key}`]);
  const etag = createHash('md5').update(content).digest('hex');
  const verifiedAt = new Date().toISOString().slice(0, 19).replace('T', ' ');
  const oldObject = id * 2;
  const newObject = id * 2 + 1;
  insert('data_file_resources', {id, project_id: 505, asset_uuid: uuid, original_name: `file-${index}.pdf`,
    file_kind: 'DRAWING', mime_type: 'application/pdf', size_bytes: content.length,
    storage_uri: `nas://${file}`, storage_provider: 'NAS', storage_key: file, checksum,
    logical_directory_id: 800000, logical_path: `file-${index}.pdf`,
    process_status: 'PROCESSED', source_state: 'SOURCE_ACTIVE', row_version: 1, created_by: 1});
  for (const [objectId, active] of [[oldObject, false], [newObject, true]]) {
    insert('data_storage_objects', {id: objectId, provider: 'MINIO', bucket: active ? bucket : 'unaccessed-old-fixture',
      object_key: active ? key : `old-${index}`, etag, checksum, content_type: 'application/pdf', size_bytes: content.length,
      source_provider: 'NAS', storage_state: active ? 'OBJECT_STORED' : 'OBJECT_REPAIR_REQUIRED',
      source_uri_digest: hash(`nas://${file}`), source_path_digest: hash(file),
      migration_status: active ? 'COMPLETED' : 'FAILED', last_verified_at: active ? verifiedAt : null, created_by: 1});
    insert('data_file_object_versions', {id: objectId, file_id: id, storage_object_id: objectId,
      active: active ? 1 : 0, storage_state: active ? 'OBJECT_STORED' : 'OBJECT_REPAIR_REQUIRED',
      migration_status: active ? 'COMPLETED' : 'FAILED', checksum, content_type: 'application/pdf',
      size_bytes: content.length, last_verified_at: active ? verifiedAt : null, created_by: 1});
  }
  insert('data_file_revisions', {id, project_id: 505, file_id: id, revision_no: 1,
    version_label: 'V1', source_upload_session_id: `${run}-${index}`, original_name: `file-${index}.pdf`,
    mime_type: 'application/pdf', size_bytes: content.length, checksum, status: 'READY', uploaded_by: 1});
  sql(`UPDATE data_file_resources SET current_revision_id=${id} WHERE id=${id};`);
  insert('data_file_revision_objects', {project_id: 505, file_id: id, revision_id: id,
    object_version_id: oldObject, binding_type: 'UPLOAD_SOURCE', current_read: 1, created_by: 1});
  insert('data_file_source_bindings', {file_id: id, asset_uuid: uuid, project_id: 505, mapping_id: 800000,
    source_locator: file, source_path_digest: hash(file), size_bytes: content.length,
    source_mtime_millis: Math.trunc(fs.statSync(file).mtimeMs), source_state: 'SOURCE_ACTIVE',
    authority_mode: 'NAS_SOURCE', content_state: 'IN_SYNC', stable_observation_count: 3, checksum,
    objectified_size_bytes: content.length, objectified_source_mtime_millis: Math.trunc(fs.statSync(file).mtimeMs),
    objectified_checksum: checksum, row_version: 2});
  return {id, uuid, content, checksum, oldObject, newObject};
}

try {
  assert.equal(listeners(18184), '', '18184 is owned by another task');
  assert(command('docker', ['context', 'inspect', '--format', '{{.Endpoints.docker.Host}}']).trim().startsWith('unix://'));
  before = await formal(); save('formal-before', before);
  fs.writeFileSync(`${privateRoot}/mysql.env`, `MYSQL_ROOT_PASSWORD=${rootPassword}\nMYSQL_DATABASE=${db}\n`, {mode: 0o600});
  ownContainer(dbContainer, ['--publish', '127.0.0.1::3306', '--env-file', `${privateRoot}/mysql.env`,
    'mysql:8.4', '--performance-schema=OFF', '--skip-log-bin']);
  await waitFor(() => sql('SELECT 1;') === '1', 'MySQL');
  sql(`ALTER DATABASE ${db} CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;`);
  fs.writeFileSync(`${privateRoot}/minio.env`, `MINIO_ROOT_USER=${minioAccess}\nMINIO_ROOT_PASSWORD=${minioSecret}\n`, {mode: 0o600});
  ownContainer(minioContainer, ['--publish', '127.0.0.1::9000', '--env-file', `${privateRoot}/minio.env`,
    'minio/minio:RELEASE.2025-04-22T22-12-26Z', 'server', '/data']);
  await waitFor(async () => (await fetch(`http://127.0.0.1:${port(minioContainer, '9000/tcp')}/minio/health/ready`)).ok, 'MinIO');
  mc(['mb', `isolated/${bucket}`]);
  fs.writeFileSync(`${privateRoot}/clamd.conf`, 'Foreground yes\nTCPSocket 3310\nTCPAddr 0.0.0.0\nDatabaseDirectory /var/lib/clamav\nTemporaryDirectory /tmp\nStreamMaxLength 100M\nMaxScanSize 400M\nMaxFileSize 100M\nReadTimeout 60\n', {mode: 0o600});
  const clamPort = await freeLocalPort();
  ownContainer(avContainer, ['--publish', `127.0.0.1:${clamPort}:3310`, '--mount',
    'type=volume,src=zhuoyu-datahub-clamav-db,dst=/var/lib/clamav,readonly', '--mount',
    `type=bind,src=${privateRoot}/clamd.conf,dst=/etc/clamd-isolated.conf,readonly`, '--entrypoint', '/usr/sbin/clamd',
    'sha256:a73435b0fa51886e9e6dd1881656023ba9dce756e055f23981270badbb8ca3d7', '--config-file=/etc/clamd-isolated.conf']);
  await waitFor(() => clamPing(port(avContainer, '3310/tcp')), 'isolated ClamAV');
  const helper = `${privateRoot}/nas-pinned-read.py`;
  fs.copyFileSync(`${repo}/scripts/ops/native/nas-pinned-read.py`, helper, fs.constants.COPYFILE_EXCL);
  fs.chmodSync(helper, 0o400);
  const isolatedViewerKey = randomBytes(32).toString('base64');
  secrets.push(isolatedViewerKey);
  const configuration = {
    'server.port': 18184, 'server.address': '127.0.0.1',
    'delivery.cors.allowed-origins': 'http://127.0.0.1:15175',
    'spring.datasource.url': `jdbc:mysql://127.0.0.1:${port(dbContainer, '3306/tcp')}/${db}?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&characterEncoding=utf8`,
    'spring.datasource.username': 'root', 'spring.datasource.password': rootPassword,
    'spring.flyway.enabled': true, 'spring.flyway.baseline-on-migrate': false,
    'spring.flyway.clean-disabled': true, 'spring.flyway.validate-on-migrate': true, 'spring.task.scheduling.enabled': false,
    'delivery.security.jwt.secret': secret(), 'delivery.asset.job-worker.enabled': false,
    'delivery.asset.worker.enabled': false, 'delivery.asset.nas-scan-patrol.enabled': false,
    'delivery.asset.nas-auto-mount.enabled': false,
    'delivery.storage.objectification.queue-worker.enabled': false, 'delivery.storage.objectification.autopilot.enabled': false,
    'delivery.storage.objectification.integrity-sweep.enabled': false, 'delivery.notification.data-steward.enabled': false,
    'delivery.storage.minio.enabled': true, 'delivery.storage.minio.endpoint': `http://127.0.0.1:${port(minioContainer, '9000/tcp')}`,
    'delivery.storage.minio.access-key': minioAccess, 'delivery.storage.minio.secret-key': minioSecret,
    'delivery.storage.minio.default-bucket': bucket, 'delivery.storage.governance.read-repair.enabled': true,
    'delivery.storage.governance.allow-local-test-filesystem': true,
    'delivery.storage.governance.secure-source-reader': helper,
    'delivery.storage.governance.secure-source-reader-sha256': hash(fs.readFileSync(helper)),
    'delivery.storage.governance.python-executable': fs.realpathSync('/usr/bin/python3'),
    'delivery.storage.governance.python-executable-sha256': hash(fs.readFileSync(fs.realpathSync('/usr/bin/python3'))),
    'delivery.mobile.enabled': false, 'delivery.mobile.upload.enabled': false,
    'delivery.mobile.upload.scanner-mode': 'CLAMAV', 'delivery.mobile.upload.clamav.host': '127.0.0.1',
    'delivery.mobile.upload.clamav.port': port(avContainer, '3310/tcp'),
    'delivery.bim-lw.worker.enabled': false, 'delivery.bim-lw.retry.enabled': false,
    'delivery.bim-lw.activation.worker.enabled': false, 'delivery.bim-lw.activation.retry.enabled': false,
    'delivery.bim-lw.remote-gateway.enabled': false, 'delivery.bim-lw.submission.enabled': false,
    'delivery.bim-lw.automation.discovery.enabled': false, 'delivery.bim-lw.viewer.enabled': true,
    'delivery.bim-lw.viewer.origin': 'http://127.0.0.1:15174',
    'delivery.bim-lw.public-viewer.enabled': true,
    'delivery.bim-lw.public-viewer.base-url': 'https://collab.zhuoyusmart.top',
    'delivery.bim-lw.public-viewer.token-key': isolatedViewerKey,
    'delivery.collaboration.messaging.enabled': false,
    'delivery.visualization.blender.enabled': false, 'delivery.remote-download.enabled': false,
    'delivery.feishu.bitable.enabled': false, 'delivery.file-delivery.enabled': true,
    'delivery.file-delivery.worker-enabled': false, 'delivery.file-delivery.cos.enabled': false,
  };
  fs.writeFileSync(`${privateRoot}/candidate.properties`, Object.entries(configuration).map(([key, value]) => `${key}=${value}`).join('\n') + '\n', {mode: 0o600});
  fs.writeFileSync(`${privateRoot}/empty-minio.env`, '', {mode: 0o600});
  const environment = Object.fromEntries(Object.entries(process.env).filter(([key]) =>
    !/^(DELIVERY_|SPRING_|SERVER_)/.test(key) && !['JAVA_TOOL_OPTIONS', 'JDK_JAVA_OPTIONS', 'CLASSPATH'].includes(key)));
  const output = fs.openSync(`${root}/evidence/backend.log`, 'wx', 0o600);
  app = spawn('java', [`-Ddelivery.local-minio-env-file=${privateRoot}/empty-minio.env`, '-jar', jar,
    `--spring.config.additional-location=file:${privateRoot}/candidate.properties`], {cwd: privateRoot,
    env: environment, stdio: ['ignore', output, output]});
  await waitFor(async () => {
    if (app.exitCode !== null) throw Object.assign(new Error('Candidate exited before health; see private backend evidence'), {fatal: true});
    return (await fetch(base + '/actuator/health', {signal: AbortSignal.timeout(3000)})).ok;
  }, 'candidate 18184', 180);
  assert.equal(sql("SELECT CONCAT_WS(':',MAX(CAST(version AS UNSIGNED)),SUM(success=0),COUNT(*)) FROM flyway_schema_history;"), '109:0:106');
  pass('fresh MySQL 8.4 V1 through V109 without failed migration');
  const bcrypt = command('htpasswd', ['-inBC', '10', 'fixture'], {input: password + '\n'}).trim().split(':').slice(1).join(':');
  sql(`UPDATE core_users SET username='isolated-admin', password_hash=${escaped('{bcrypt}' + bcrypt)},status='ACTIVE',account_type='COMPANY' WHERE id=1;
    INSERT INTO core_user_system_roles(user_id,system_role_id,created_by) SELECT 1,id,1 FROM core_system_roles
      WHERE code='SUPER_ADMIN' AND NOT EXISTS(SELECT 1 FROM core_user_system_roles a WHERE a.user_id=1 AND a.system_role_id=core_system_roles.id AND a.deleted=0);`);
  insert('core_projects', {id: 505, code: run, name: 'Isolated read repair', industry_type: 'BUILDING'});
  insert('core_projects', {id: 506, code: run + '-other', name: 'Other isolated project', industry_type: 'BUILDING'});
  insert('core_users', {id: 700, username: 'isolated-reader', display_name: 'Isolated employee', password_hash: '{bcrypt}' + bcrypt,
    status: 'ACTIVE', account_type: 'COMPANY'});
  sql("INSERT INTO core_user_project_roles(user_id,project_id,role_id,created_by) SELECT 700,505,id,1 FROM core_roles WHERE code='PROJECT_ADMIN';");
  insert('data_asset_project_path_mappings', {id: 800000, project_id: 505, provider_code: 'NAS', nas_path: sourceRoot,
    enabled: 1, created_by: 1});
  const namespace = randomBytes(16).toString('hex');
  insert('data_nas_directory_records', {id: 800000, project_id: 505, relative_path: '',
    display_name: 'Isolated root', root_node: 1, directory_mode: 'LEGACY_NAS', created_by: 1});
  insert('data_project_storage_workspaces', {project_id: 505, namespace_key: namespace, storage_mode: 'LEGACY_HYBRID',
    workspace_status: 'LEGACY_COMPATIBLE', root_directory_id: 800000, storage_provider: 'MINIO', created_by: 1});
  bearer = (await request('/api/core/auth/login', {username: 'isolated-admin', password}, null)).payload.data?.accessToken;
  reader = (await request('/api/core/auth/login', {username: 'isolated-reader', password}, null)).payload.data?.accessToken;
  assert(bearer && reader, 'Isolated login did not issue both sessions');
  const first = await fixture(1);
  const firstInventory = objectInventory();
  const fixedIdentity = sql(`SELECT f.asset_uuid,f.current_revision_id,r.revision_no,r.checksum,r.size_bytes
    FROM data_file_resources f JOIN data_file_revisions r ON r.id=f.current_revision_id WHERE f.id=${first.id};`);
  const previewId = randomUUID();
  const previewRequest = {requestId: previewId, fileId: first.id, targetObjectVersionId: first.newObject};
  assert.equal((await request(api + ':preview', previewRequest, reader)).status, 403);
  assert.equal((await request(api.replace('/505/', '/506/') + ':preview', previewRequest)).status, 409);
  const original = bindingState(first);
  const preview = await request(api + ':preview', previewRequest);
  assert.equal(preview.status, 200, preview.text); assert.equal(preview.headers.get('cache-control'), 'no-store');
  assert.equal(bindingState(first), original);
  assert(!preview.text.includes(sourceRoot) && !preview.text.includes(bucket));
  pass('real ClamAV/full bytes/Chinese key preview; no binding changes; employee and cross-project denied');
  const execute = {requestId: randomUUID(), previewRequestId: previewId,
    previewHash: preview.payload.data.previewHash, confirmed: true};
  const parallel = await Promise.all(Array.from({length: 10}, () => request(api + ':execute', execute)));
  assert(parallel.every(result => result.status === 200), 'Concurrent same-request execution failed: ' + parallel.map(result => result.status).join(','));
  assert.equal(new Set(parallel.map(result => result.payload.data.bindingId)).size, 1);
  assert.equal(sql(`SELECT COUNT(*) FROM data_file_revision_objects WHERE file_id=${first.id};`), '2');
  assert.equal(sql(`SELECT COUNT(*) FROM data_file_revisions WHERE file_id=${first.id};`), '1');
  assert.equal(sql(`SELECT COUNT(*) FROM data_file_object_versions WHERE file_id=${first.id};`), '2');
  assert.equal(sql(`SELECT COUNT(*) FROM core_audit_logs WHERE project_id=505 AND target_id='${first.id}'
    AND module_code='file-maintenance' AND action_code='READ_REPAIR_EXECUTE';`), '1');
  assert.equal(sql(`SELECT COUNT(*) FROM data_nas_operation_records WHERE project_id=505 AND file_id=${first.id}
    AND operation_type='READ_REPAIR_EXECUTE' AND status='SUCCEEDED';`), '1');
  assert.equal(sql(`SELECT f.asset_uuid,f.current_revision_id,r.revision_no,r.checksum,r.size_bytes
    FROM data_file_resources f JOIN data_file_revisions r ON r.id=f.current_revision_id WHERE f.id=${first.id};`), fixedIdentity);
  pass('ten concurrent identical executions create one binding and no revision/object duplicate');
  const revision = 'lrh_' + hash(`${namespace}:R:${first.id}`);
  const decisionRoute = `/api/data-steward/file-delivery/projects/505/files/${first.id}/revisions/${revision}/download-decisions`;
  const decision = await request(decisionRoute, {}, reader, {'Idempotency-Key': randomUUID()});
  assert.equal(decision.status, 200, decision.text);
  const downloadUrl = decision.payload.data.downloadUrl;
  assert(downloadUrl.startsWith('/api/'));
  const full = await fetch(base + downloadUrl); assert.equal(full.status, 200);
  assert.equal(hash(Buffer.from(await full.arrayBuffer())), first.checksum);
  const range = await fetch(base + downloadUrl, {headers: {Range: 'bytes=0-7'}});
  assert.equal(range.status, 206); assert.equal((await range.arrayBuffer()).byteLength, 8);
  pass('ordinary employee fixed revision full download and Range use repaired binding');
  seedMaintenanceTickets(first);
  const beforeRollbackFailure = writeSetFingerprint(first);
  sql("DELIMITER //\nCREATE TRIGGER isolated_read_rollback_fail BEFORE INSERT ON data_nas_operation_records FOR EACH ROW BEGIN IF NEW.operation_type='READ_REPAIR_ROLLBACK' THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='isolated rollback failure'; END IF; END//\nDELIMITER ;");
  try {
    const failedRollback = await request(api + ':rollback', {requestId: randomUUID(),
      executionRequestId: execute.requestId, confirmed: true});
    assert.equal(failedRollback.status, 500);
    assert.deepEqual(writeSetFingerprint(first), beforeRollbackFailure);
    assert.deepEqual(objectInventory(), firstInventory);
  } finally { sql('DROP TRIGGER isolated_read_rollback_fail;'); }
  pass('rollback interruption atomically preserves bindings, epochs, both ticket types, audit and execution receipt');
  const rollback = {requestId: randomUUID(), executionRequestId: execute.requestId, confirmed: true};
  const rollbacks = await Promise.all(Array.from({length: 10}, () => request(api + ':rollback', rollback)));
  assert(rollbacks.every(result => result.status === 200), 'Concurrent identical rollback failed');
  assert.equal(new Set(rollbacks.map(result => result.payload.data.bindingId)).size, 1);
  const restored = rollbacks[0];
  assert.equal(restored.status, 200, restored.text); assert.equal(restored.payload.data.objectVersionId, first.oldObject);
  assert.equal((await request(api + ':rollback', rollback)).payload.data.reused, true);
  assert.equal((await request(api + ':execute', execute)).status, 409);
  assert.equal((await fetch(base + downloadUrl)).status >= 400, true);
  assert.deepEqual(objectInventory(), firstInventory);
  pass('ten concurrent rollbacks restore once; old execution cannot resurrect; old download ticket revoked');
  const second = await fixture(2);
  const p2 = await request(api + ':preview', {requestId: randomUUID(), fileId: second.id, targetObjectVersionId: second.newObject});
  assert.equal(p2.status, 200, p2.text);
  seedMaintenanceTickets(second);
  const beforeFailure = writeSetFingerprint(second);
  const secondInventory = objectInventory();
  sql("DELIMITER //\nCREATE TRIGGER isolated_read_repair_fail BEFORE INSERT ON data_nas_operation_records FOR EACH ROW BEGIN IF NEW.operation_type='READ_REPAIR_EXECUTE' THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='isolated transactional failure'; END IF; END//\nDELIMITER ;");
  try {
    const failed = await request(api + ':execute', {requestId: randomUUID(), previewRequestId: p2.payload.data.requestId,
      previewHash: p2.payload.data.previewHash, confirmed: true});
    assert.equal(failed.status, 500);
    assert.deepEqual(writeSetFingerprint(second), beforeFailure);
    assert.deepEqual(objectInventory(), secondInventory);
  } finally { sql('DROP TRIGGER isolated_read_repair_fail;'); }
  pass('injected post-binding audit failure rolls binding, epochs, tickets, audit and command receipt back');
  const retryAfterFailure = {requestId: randomUUID(), previewRequestId: p2.payload.data.requestId,
    previewHash: p2.payload.data.previewHash, confirmed: true};
  assert.equal((await request(api + ':execute', retryAfterFailure)).status, 200);
  assert.equal(sql(`SELECT status FROM data_file_access_tickets WHERE file_id=${second.id};`), 'REVOKED');
  assert.equal(sql(`SELECT status FROM visualization_artifact_tickets WHERE file_id=${second.id};`), 'REVOKED');
  sql(`UPDATE data_file_resources SET row_version=row_version+1 WHERE id=${second.id};`);
  const afterInterveningMutation = writeSetFingerprint(second);
  const staleRollback = await request(api + ':rollback', {requestId: randomUUID(),
    executionRequestId: retryAfterFailure.requestId, confirmed: true});
  assert.equal(staleRollback.status, 409); assert.equal(staleRollback.payload.code, 'READ_REPAIR_ROLLBACK_CHANGED');
  assert.deepEqual(writeSetFingerprint(second), afterInterveningMutation);
  pass('rollback refuses intervening file changes and preserves the complete post-state');
  const changed = await fixture(3);
  const changedPreview = await request(api + ':preview', {requestId: randomUUID(), fileId: changed.id,
    targetObjectVersionId: changed.newObject});
  assert.equal(changedPreview.status, 200, changedPreview.text);
  const changedBefore = bindingState(changed);
  sql(`UPDATE data_file_source_bindings SET row_version=row_version+1 WHERE file_id=${changed.id};`);
  const drift = await request(api + ':execute', {requestId: randomUUID(), previewRequestId: changedPreview.payload.data.requestId,
    previewHash: changedPreview.payload.data.previewHash, confirmed: true});
  assert.equal(drift.status, 409); assert.equal(drift.payload.code, 'READ_REPAIR_PREVIEW_CHANGED');
  assert.equal(bindingState(changed), changedBefore);
  pass('source row-version drift rejects execution without a binding change');
  const revoked = await fixture(4);
  const revokedPreview = await request(api + ':preview', {requestId: randomUUID(), fileId: revoked.id,
    targetObjectVersionId: revoked.newObject});
  assert.equal(revokedPreview.status, 200, revokedPreview.text);
  const revokedBefore = bindingState(revoked);
  sql('UPDATE core_user_system_roles SET deleted=1 WHERE user_id=1 AND deleted=0;');
  try {
    const denied = await request(api + ':execute', {requestId: randomUUID(), previewRequestId: revokedPreview.payload.data.requestId,
      previewHash: revokedPreview.payload.data.previewHash, confirmed: true});
    assert.equal(denied.status, 403); assert.equal(bindingState(revoked), revokedBefore);
  } finally { sql("UPDATE core_user_system_roles SET deleted=0 WHERE user_id=1 AND system_role_id=(SELECT id FROM core_system_roles WHERE code='SUPER_ADMIN');"); }
  pass('maintenance role revocation after preview is rechecked at execution');
  const quarantined = await fixture(11);
  sql(`UPDATE data_file_resources SET logical_quarantine_record_id=1 WHERE id=${quarantined.id};`);
  const quarantinedBefore = writeSetFingerprint(quarantined);
  const quarantinedPreview = await request(api + ':preview', {requestId: randomUUID(), fileId: quarantined.id,
    targetObjectVersionId: quarantined.newObject});
  assert.equal(quarantinedPreview.status, 409);
  assert.equal(quarantinedPreview.payload.code, 'READ_REPAIR_IDENTITY_NOT_FOUND_OR_AMBIGUOUS');
  assert.deepEqual(writeSetFingerprint(quarantined), quarantinedBefore);
  pass('logical quarantine rejects maintenance even if legacy process status still says PROCESSED');
  const virus = await fixture(5, Buffer.from('X5O!P%@AP[4\\PZX54(P^)7CC)7}$EICAR-STANDARD-ANTIVIRUS-TEST-FILE!$H+H*'));
  const virusBefore = bindingState(virus);
  const unsafe = await request(api + ':preview', {requestId: randomUUID(), fileId: virus.id, targetObjectVersionId: virus.newObject});
  assert.equal(unsafe.status, 409); assert.equal(unsafe.payload.code, 'READ_REPAIR_SAFETY_NOT_VERIFIED');
  assert.equal(bindingState(virus), virusBefore);
  pass('real ClamAV virus detection rejects preview without a binding change');
  const expired = await fixture(7);
  const expiredPreview = await request(api + ':preview', {requestId: randomUUID(), fileId: expired.id,
    targetObjectVersionId: expired.newObject});
  assert.equal(expiredPreview.status, 200, expiredPreview.text);
  sql(`UPDATE core_audit_logs SET details_json=JSON_SET(details_json,'$.expiresAt','2000-01-01T00:00:00Z')
    WHERE module_code='file-maintenance' AND action_code='READ_REPAIR_PREVIEW' AND target_id='${expired.id}';`);
  const expiredBefore = writeSetFingerprint(expired);
  const expiredExecution = await request(api + ':execute', {requestId: randomUUID(),
    previewRequestId: expiredPreview.payload.data.requestId, previewHash: expiredPreview.payload.data.previewHash, confirmed: true});
  assert.equal(expiredExecution.status, 409); assert.equal(expiredExecution.payload.code, 'READ_REPAIR_PREVIEW_EXPIRED_OR_CHANGED');
  assert.deepEqual(writeSetFingerprint(expired), expiredBefore);
  pass('expired preview cannot execute or leave a command receipt');
  const unavailable = await fixture(6);
  const unavailableBefore = bindingState(unavailable);
  const lastInventory = objectInventory();
  command('docker', ['stop', '--time', '5', avContainer]);
  const noScanner = await request(api + ':preview', {requestId: randomUUID(), fileId: unavailable.id,
    targetObjectVersionId: unavailable.newObject});
  assert.equal(noScanner.status, 409); assert.equal(noScanner.payload.code, 'READ_REPAIR_SAFETY_NOT_VERIFIED');
  assert.equal(bindingState(unavailable), unavailableBefore);
  assert.deepEqual(objectInventory(), lastInventory);
  pass('unavailable ClamAV fails closed without a binding change');
  const apiDocument = await (await fetch(base + '/v3/api-docs')).json();
  assert(apiDocument.paths[api.replace('/505/', '/{projectId}/') + ':preview']);
  const contractCheck = command('corepack', ['pnpm', 'check:generated'], {cwd: `${repo}/packages/platform-contracts`,
    env: {...environment, PLATFORM_OPENAPI_URL: base + '/v3/api-docs'}, timeout: 120000});
  fs.writeFileSync(`${root}/evidence/generated-contract-check.log`, contractCheck, {mode: 0o600});
  pass('generated shared contracts match candidate runtime OpenAPI');
  if (browserCheck) {
    assert.equal(listeners(15175), '', '15175 is owned by another task');
    command('docker', ['start', avContainer]);
    await waitFor(() => clamPing(port(avContainer, '3310/tcp')), 'isolated ClamAV restart');
    assert.equal(port(avContainer, '3310/tcp'), configuration['delivery.mobile.upload.clamav.port'],
      'ClamAV restart changed the ephemeral port; candidate must not use a stale endpoint');
    const files = [await fixture(8), await fixture(9)];
    const other = await fixture(10);
    const otherPreview = await request(api + ':preview', {requestId: randomUUID(), fileId: other.id,
      targetObjectVersionId: other.newObject});
    assert.equal(otherPreview.status, 200, otherPreview.text);
    const otherCommand = {requestId: randomUUID(), previewRequestId: otherPreview.payload.data.requestId,
      previewHash: otherPreview.payload.data.previewHash, confirmed: true};
    assert.equal((await request(api + ':execute', otherCommand)).status, 200);
    const uiInventory = objectInventory();
    const frontendLog = fs.openSync(`${root}/evidence/frontend.log`, 'wx', 0o600);
    frontend = spawn('corepack', ['pnpm', 'dev', '--host', '127.0.0.1'], {cwd: `${repo}/frontend`,
      env: {...environment, VITE_API_PROXY_TARGET: base, VITE_FRONTEND_PORT: '15175'},
      stdio: ['ignore', frontendLog, frontendLog], detached: true});
    await waitFor(async () => (await fetch('http://127.0.0.1:15175/login')).ok, 'isolated frontend');
    const browserFixture = `${privateRoot}/browser-fixture.json`;
    fs.writeFileSync(browserFixture, JSON.stringify({baseUrl: 'http://127.0.0.1:15175',
      adminUsername: 'isolated-admin', readerUsername: 'isolated-reader', password, projectId: 505,
      files: files.map(file => ({id: file.id, oldObject: file.oldObject, newObject: file.newObject})),
      otherRecovery: {fileId: other.id, executionRequestId: otherCommand.requestId},
      evidence: `${root}/evidence`}), {mode: 0o600});
    const browserOutput = command(process.execPath, [`${repo}/scripts/dev/check-same-content-read-repair-browser.mjs`, browserFixture],
      {timeout: 300000});
    fs.writeFileSync(`${root}/evidence/browser.log`, browserOutput, {mode: 0o600});
    for (const file of [...files, other]) assert.equal(bindingState(file).split(':')[5], String(file.oldObject));
    assert.deepEqual(objectInventory(), uiInventory);
    pass('normal-login administrator browser preview/execute/rollback/recovery and employee denial');
  }
  save('result', {status: 'PASS', failures: 0, groups: results.length, results, jarSha256: expectedSha,
    openApiSha256: hash(JSON.stringify(apiDocument)), formalContentWrites: 0, released: false,
    note: 'Separate ClamAV process uses the existing vendor signature volume read-only; no production scan command or business store was changed.'});
} catch (error) {
  let message = String(error?.stack || error);
  for (const value of secrets) message = message.replaceAll(value, '[REDACTED_SECRET]');
  save('failure', {message, groupsPassed: results.length, released: false});
  console.error(message); process.exitCode = 1;
} finally {
  if (frontend && frontend.exitCode === null) {
    process.kill(-frontend.pid, 'SIGTERM');
    await waitFor(() => listeners(15175) === '', 'isolated frontend exit', 15)
      .catch(() => process.kill(-frontend.pid, 'SIGKILL'));
  }
  if (app && app.exitCode === null) {
    app.kill('SIGTERM');
    await waitFor(() => app.exitCode !== null, 'candidate exit', 35).catch(() => app.kill('SIGKILL'));
  }
  for (const container of containers.reverse()) {
    const label = command('docker', ['inspect', '--format', '{{index .Config.Labels "com.zhuoyu.isolated-run"}}', container]).trim();
    assert.equal(label, run); command('docker', ['rm', '--force', '--volumes', container]);
  }
  const after = await formal().catch(() => null);
  if (before) assert.deepEqual(after, before, 'Formal runtime changed during isolation');
  if (app) assert.equal(listeners(18184), '', '18184 was not released');
  if (frontend) assert.equal(listeners(15175), '', '15175 was not released');
  fs.rmSync(privateRoot, {recursive: true, force: true});
  save('cleanup', {ownedContainersRemoved: true, credentialsAndFixturesRemoved: true, candidatePortReleased: true,
    formalBefore: before, formalAfter: after, formalContentWrites: 0, released: false});
  console.log(`Evidence: ${root}`);
}
