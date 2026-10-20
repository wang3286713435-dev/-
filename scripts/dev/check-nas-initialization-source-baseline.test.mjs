import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import test from 'node:test';
import { evaluateSourceBaseline } from './check-nas-initialization-source-baseline.mjs';
import * as gate from './check-nas-initialization-source-baseline.mjs';

const sha = 'a'.repeat(40);
const jarSha = 'b'.repeat(64);
const sqlSha = 'c'.repeat(64);

function baseline(overrides = {}) {
  return {
    formalSha: sha,
    headSha: sha,
    formalCommitAvailable: true,
    formalIsAncestor: true,
    dirty: false,
    expectedJarSha256: jarSha,
    actualJarSha256: jarSha,
    formalFlywayVersion: 106,
    formalMigrations: [{ name: 'V106__attempt_progress.sql', version: 106, sha256: sqlSha }],
    candidateMigrations: [{ name: 'V106__attempt_progress.sql', version: 106, sha256: sqlSha }],
    ...overrides,
  };
}

test('missing formal commit blocks product integration', () => {
  const result = evaluateSourceBaseline(baseline({ formalCommitAvailable: false, formalIsAncestor: false }));
  assert.equal(result.status, 'BLOCKED_SOURCE_BASELINE');
  assert.ok(result.blockers.includes('FORMAL_COMMIT_MISSING'));
});

test('a readable but unrelated formal commit is not a compatible baseline', () => {
  const result = evaluateSourceBaseline(baseline({ formalIsAncestor: false }));
  assert.ok(result.blockers.includes('FORMAL_NOT_ANCESTOR'));
});

test('uncommitted source cannot pass the baseline gate', () => {
  assert.ok(evaluateSourceBaseline(baseline({ dirty: true })).blockers.includes('WORKTREE_DIRTY'));
});

test('a changed release JAR blocks verification', () => {
  assert.ok(evaluateSourceBaseline(baseline({ actualJarSha256: 'd'.repeat(64) })).blockers.includes('FORMAL_JAR_SHA_MISMATCH'));
});

test('missing executed migration blocks verification', () => {
  assert.ok(evaluateSourceBaseline(baseline({ candidateMigrations: [] })).blockers.includes('HISTORICAL_MIGRATION_MISSING'));
});

test('changed historical SQL blocks verification', () => {
  const candidateMigrations = [{ name: 'V106__attempt_progress.sql', version: 106, sha256: 'e'.repeat(64) }];
  assert.ok(evaluateSourceBaseline(baseline({ candidateMigrations })).blockers.includes('HISTORICAL_MIGRATION_CHANGED'));
});

test('duplicate migration versions cannot pass even if one SQL matches', () => {
  const candidateMigrations = [...baseline().candidateMigrations, { name: 'V106__other.sql', version: 106, sha256: sqlSha }];
  assert.ok(evaluateSourceBaseline(baseline({ candidateMigrations })).blockers.includes('DUPLICATE_MIGRATION_VERSION'));
});

test('unapproved lower-version additions cannot be backfilled after formal migration', () => {
  const candidateMigrations = [...baseline().candidateMigrations, { name: 'V105__unexpected.sql', version: 105, sha256: sqlSha }];
  assert.ok(evaluateSourceBaseline(baseline({ candidateMigrations })).blockers.includes('HISTORICAL_MIGRATION_ADDED'));
});

test('future migrations must start immediately after the formal version', () => {
  const candidateMigrations = [...baseline().candidateMigrations, { name: 'V108__new.sql', version: 108, sha256: sqlSha }];
  assert.ok(evaluateSourceBaseline(baseline({ candidateMigrations })).blockers.includes('FUTURE_MIGRATION_GAP'));
});

test('matching evidence reports a read-only source verdict, not release readiness', () => {
  const result = evaluateSourceBaseline(baseline());
  assert.equal(result.status, 'SOURCE_BASELINE_VERIFIED');
  assert.deepEqual(result.blockers, []);
  assert.equal(result.readOnly, true);
  assert.equal(result.formalSha, sha);
  assert.equal(result.headSha, sha);
});

test('manifest Flyway version must equal the highest migration in the formal JAR', () => {
  const result = evaluateSourceBaseline(baseline({ formalFlywayVersion: 107 }));
  assert.ok(result.blockers.includes('FORMAL_MIGRATION_VERSION_MISMATCH'));
});

test('invalid release manifest fails closed without echoing its contents', async () => {
  const temporary = fs.mkdtempSync(path.join(os.tmpdir(), 'nas-baseline-test-'));
  try {
    const manifestPath = path.join(temporary, 'manifest.json');
    fs.writeFileSync(manifestPath, JSON.stringify({ source: { formalIntegrationSha: 'secret-fixture-do-not-echo' } }));
    const result = await gate.inspectSourceBaseline({ repo: temporary, manifestPath });
    assert.equal(result.status, 'BLOCKED_SOURCE_BASELINE');
    assert.deepEqual(result.blockers, ['MANIFEST_INVALID']);
    assert.ok(!JSON.stringify(result).includes('secret-fixture-do-not-echo'));
  } finally {
    fs.rmSync(temporary, { recursive: true, force: true });
  }
});

test('collector verifies real Git ancestry and SQL bytes in a synthetic release JAR', async () => {
  const temporary = fs.mkdtempSync(path.join(os.tmpdir(), 'nas-baseline-test-'));
  try {
    const repo = path.join(temporary, 'repo');
    const packaged = path.join(temporary, 'packaged');
    const migrations = path.join(repo, 'backend/delivery-app/src/main/resources/db/migration');
    const jarDirectory = path.join(packaged, 'BOOT-INF/classes/db/migration');
    fs.mkdirSync(migrations, { recursive: true });
    fs.mkdirSync(jarDirectory, { recursive: true });
    const sql = 'CREATE TABLE fixture (id BIGINT PRIMARY KEY);\n';
    fs.writeFileSync(path.join(migrations, 'V1__fixture.sql'), sql);
    fs.writeFileSync(path.join(jarDirectory, 'V1__fixture.sql'), sql);
    const git = args => execFileSync('git', ['-C', repo, ...args], { encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'] }).trim();
    git(['init']);
    git(['add', '.']);
    git(['-c', 'user.name=Fixture', '-c', 'user.email=fixture@example.invalid', 'commit', '-m', 'isolated fixture']);
    const formalSha = git(['rev-parse', 'HEAD']);
    const jarPath = path.join(temporary, 'fixture.jar');
    execFileSync('zip', ['-qr', jarPath, 'BOOT-INF'], { cwd: packaged });
    const jarSha256 = createHash('sha256').update(fs.readFileSync(jarPath)).digest('hex');
    const manifestPath = path.join(temporary, 'manifest.json');
    fs.writeFileSync(manifestPath, JSON.stringify({
      source: { formalIntegrationSha: formalSha },
      runtime: { jarPath, jarSha256, flywayVersion: 1 },
    }));
    const result = await gate.inspectSourceBaseline({ repo, manifestPath });
    assert.equal(result.status, 'SOURCE_BASELINE_VERIFIED');
    assert.equal(result.formalMigrationCount, 1);
    assert.equal(result.actualJarSha256, jarSha256);
    assert.equal(git(['status', '--porcelain']), '');
    const originalIndex = process.env.GIT_INDEX_FILE;
    try {
      process.env.GIT_INDEX_FILE = path.join(temporary, 'unrelated-index');
      const scoped = await gate.inspectSourceBaseline({ repo, manifestPath });
      assert.equal(scoped.status, 'SOURCE_BASELINE_VERIFIED');
    } finally {
      if (originalIndex === undefined) delete process.env.GIT_INDEX_FILE;
      else process.env.GIT_INDEX_FILE = originalIndex;
    }
  } finally {
    fs.rmSync(temporary, { recursive: true, force: true });
  }
});
