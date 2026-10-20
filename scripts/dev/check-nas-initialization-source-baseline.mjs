import { execFileSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { createReadStream } from 'node:fs';
import { readFile, readdir } from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const SHA1 = /^[a-f0-9]{40}$/;
const SHA256 = /^[a-f0-9]{64}$/;
const MIGRATION = /^V([1-9][0-9]*)__[^/]+\.sql$/;
const MIGRATION_DIRECTORY = 'backend/delivery-app/src/main/resources/db/migration';
const JAR_MIGRATION_DIRECTORY = 'BOOT-INF/classes/db/migration/';

function command(executable, args, encoding = 'utf8') {
  const env = { ...process.env, GIT_OPTIONAL_LOCKS: '0' };
  for (const key of ['GIT_DIR', 'GIT_WORK_TREE', 'GIT_COMMON_DIR', 'GIT_INDEX_FILE',
    'GIT_OBJECT_DIRECTORY', 'GIT_ALTERNATE_OBJECT_DIRECTORIES']) delete env[key];
  return execFileSync(executable, args, {
    env,
    encoding,
    timeout: 15000,
    maxBuffer: 16 * 1024 * 1024,
    stdio: ['ignore', 'pipe', 'pipe'],
  });
}

function digest(bytes) {
  return createHash('sha256').update(bytes).digest('hex');
}

async function fileDigest(file) {
  const hash = createHash('sha256');
  for await (const chunk of createReadStream(file)) hash.update(chunk);
  return hash.digest('hex');
}

function migration(name, bytes) {
  const match = name.match(MIGRATION);
  if (!match || !Number.isSafeInteger(Number(match[1]))) throw new Error('MIGRATION_NAME_INVALID');
  return { name, version: Number(match[1]), sha256: digest(bytes) };
}

function blocked(code) {
  return { status: 'BLOCKED_SOURCE_BASELINE', readOnly: true, blockers: [code] };
}

export async function inspectSourceBaseline({ repo, manifestPath }) {
  let manifest;
  try {
    manifest = JSON.parse(await readFile(manifestPath, 'utf8'));
  } catch {
    return blocked('MANIFEST_UNREADABLE');
  }
  if (!SHA1.test(manifest?.source?.formalIntegrationSha ?? '')
      || !SHA256.test(manifest?.runtime?.jarSha256 ?? '')
      || typeof manifest?.runtime?.jarPath !== 'string'
      || !path.isAbsolute(manifest.runtime.jarPath)
      || !Number.isSafeInteger(manifest?.runtime?.flywayVersion)
      || manifest.runtime.flywayVersion < 1) {
    return blocked('MANIFEST_INVALID');
  }
  const formalSha = manifest.source.formalIntegrationSha;
  const formalFlywayVersion = manifest.runtime.flywayVersion;
  const git = args => command('git', ['-c', 'core.fsmonitor=false', '-C', repo, ...args]).trim();
  let headSha;
  let dirty;
  let formalCommitAvailable = false;
  let formalIsAncestor = false;
  try {
    headSha = git(['rev-parse', '--verify', 'HEAD']);
    if (!SHA1.test(headSha)) return blocked('SOURCE_HEAD_INVALID');
    dirty = git(['status', '--porcelain', '--untracked-files=all']).length > 0;
  } catch {
    return blocked('SOURCE_REPOSITORY_UNREADABLE');
  }
  try {
    git(['cat-file', '-e', `${formalSha}^{commit}`]);
    formalCommitAvailable = true;
  } catch {
    // Unreadable, missing, or corrupt source objects cannot authorize a new build.
  }
  if (formalCommitAvailable) {
    try {
      git(['merge-base', '--is-ancestor', formalSha, headSha]);
      formalIsAncestor = true;
    } catch {
      // This includes shallow/incomplete ancestry, which also fails closed.
    }
  }
  let actualJarSha256;
  try {
    actualJarSha256 = await fileDigest(manifest.runtime.jarPath);
  } catch {
    return blocked('FORMAL_JAR_UNREADABLE');
  }
  if (actualJarSha256 !== manifest.runtime.jarSha256) return blocked('FORMAL_JAR_SHA_MISMATCH');
  let formalMigrations;
  let candidateMigrations;
  try {
    const entries = command('unzip', ['-Z1', manifest.runtime.jarPath]).split('\n')
      .filter(entry => entry.startsWith(JAR_MIGRATION_DIRECTORY) && entry.endsWith('.sql'));
    formalMigrations = entries.map(entry => migration(entry.slice(JAR_MIGRATION_DIRECTORY.length),
      command('unzip', ['-p', manifest.runtime.jarPath, entry], null)));
    const directory = path.join(repo, MIGRATION_DIRECTORY);
    candidateMigrations = [];
    for (const name of await readdir(directory)) {
      if (name.startsWith('V') && name.endsWith('.sql')) {
        candidateMigrations.push(migration(name, await readFile(path.join(directory, name))));
      }
    }
  } catch {
    return blocked('MIGRATION_INVENTORY_UNREADABLE');
  }
  const result = evaluateSourceBaseline({
    formalSha, headSha, formalCommitAvailable, formalIsAncestor, dirty,
    expectedJarSha256: manifest.runtime.jarSha256, actualJarSha256,
    formalFlywayVersion, formalMigrations, candidateMigrations,
  });
  const candidates = new Map(candidateMigrations.map(item => [item.name, item]));
  return {
    ...result,
    formalFlywayVersion,
    actualJarSha256,
    formalMigrationCount: formalMigrations.length,
    candidateMigrationCount: candidateMigrations.length,
    candidateMaxVersion: Math.max(0, ...candidateMigrations.map(item => item.version)),
    missingMigrations: formalMigrations.filter(item => !candidates.has(item.name)).map(item => item.name),
    changedMigrations: formalMigrations.filter(item => candidates.has(item.name)
      && candidates.get(item.name).sha256 !== item.sha256).map(item => item.name),
  };
}

export function evaluateSourceBaseline(input) {
  const blockers = [];
  if (!input.formalCommitAvailable) blockers.push('FORMAL_COMMIT_MISSING');
  else if (!input.formalIsAncestor) blockers.push('FORMAL_NOT_ANCESTOR');
  if (input.dirty) blockers.push('WORKTREE_DIRTY');
  if (input.actualJarSha256 !== input.expectedJarSha256) blockers.push('FORMAL_JAR_SHA_MISMATCH');
  if (Math.max(0, ...input.formalMigrations.map(migration => migration.version)) !== input.formalFlywayVersion) {
    blockers.push('FORMAL_MIGRATION_VERSION_MISMATCH');
  }
  for (const migrations of [input.formalMigrations, input.candidateMigrations]) {
    if (new Set(migrations.map(migration => migration.version)).size !== migrations.length) {
      blockers.push('DUPLICATE_MIGRATION_VERSION');
    }
  }
  for (const migration of input.formalMigrations) {
    const candidate = input.candidateMigrations.find(candidate => candidate.name === migration.name);
    if (!candidate) {
      blockers.push('HISTORICAL_MIGRATION_MISSING');
    } else if (candidate.version !== migration.version || candidate.sha256 !== migration.sha256) {
      blockers.push('HISTORICAL_MIGRATION_CHANGED');
    }
  }
  const formalNames = new Set(input.formalMigrations.map(migration => migration.name));
  if (input.candidateMigrations.some(migration => migration.version <= input.formalFlywayVersion && !formalNames.has(migration.name))) {
    blockers.push('HISTORICAL_MIGRATION_ADDED');
  }
  const futureVersions = input.candidateMigrations.map(migration => migration.version)
    .filter(version => version > input.formalFlywayVersion).sort((a, b) => a - b);
  if (futureVersions.some((version, index) => version !== input.formalFlywayVersion + index + 1)) {
    blockers.push('FUTURE_MIGRATION_GAP');
  }
  return {
    status: blockers.length ? 'BLOCKED_SOURCE_BASELINE' : 'SOURCE_BASELINE_VERIFIED',
    readOnly: true,
    formalSha: input.formalSha,
    headSha: input.headSha,
    blockers: [...new Set(blockers)],
  };
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const args = process.argv.slice(2);
  let result;
  if (args.length !== 4 || args[0] !== '--repo' || args[2] !== '--manifest') {
    result = blocked('ARGUMENTS_INVALID');
  } else {
    try {
      result = await inspectSourceBaseline({ repo: path.resolve(args[1]), manifestPath: path.resolve(args[3]) });
    } catch {
      result = blocked('SOURCE_INSPECTION_FAILED');
    }
  }
  process.stdout.write(`${JSON.stringify(result, null, 2)}\n`);
  process.exitCode = result.status === 'SOURCE_BASELINE_VERIFIED' ? 0 : 1;
}
