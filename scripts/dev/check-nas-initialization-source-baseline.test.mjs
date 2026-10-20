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

async function withAdoptedReconstruction(run) {
  const temporary = fs.mkdtempSync(path.join(os.tmpdir(), 'nas-adoption-test-'));
  try {
    const repo = path.join(temporary, 'repo');
    const packaged = path.join(temporary, 'packaged');
    const sqlPath = 'backend/delivery-app/src/main/resources/db/migration/V1__fixture.sql';
    const sql = 'CREATE TABLE fixture (id BIGINT PRIMARY KEY);\n';
    fs.mkdirSync(path.dirname(path.join(repo, sqlPath)), { recursive: true });
    fs.mkdirSync(path.join(packaged, 'BOOT-INF/classes/db/migration'), { recursive: true });
    fs.writeFileSync(path.join(repo, sqlPath), sql);
    fs.writeFileSync(path.join(packaged, 'BOOT-INF/classes/db/migration/V1__fixture.sql'), sql);
    const git = args => execFileSync('git', ['-C', repo, ...args], { encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'] }).trim();
    git(['init']);
    git(['add', '.']);
    git(['-c', 'user.name=Fixture', '-c', 'user.email=fixture@example.invalid', 'commit', '-m', 'reconstructed fixture']);
    const sourceCommit = git(['rev-parse', 'HEAD']);
    const jarPath = path.join(temporary, 'fixture.jar');
    execFileSync('zip', ['-qr', jarPath, 'BOOT-INF'], { cwd: packaged });
    const hash = value => createHash('sha256').update(value).digest('hex');
    const jarSha256 = hash(fs.readFileSync(jarPath));
    const receiptPath = path.join(temporary, 'receipt.json');
    const receipt = {
      status: 'VERIFIED_BACKEND_EQUIVALENCE_PENDING_BASELINE_ADOPTION',
      historicalGitAncestryRestored: false,
      sourceCommit, formalCommit: sha, formalJarSha256: jarSha256,
      reconstructedJar: { path: jarPath, sha256: jarSha256 },
      classComparison: { entries: 1, differences: 0 },
      resourceComparison: { entries: 1, differences: [] },
      externalDependencyComparison: { entries: 1, differences: [] },
      sourceFiles: [{ path: sqlPath, sha256: hash(sql) }],
    };
    fs.writeFileSync(receiptPath, JSON.stringify(receipt));
    const adoption = {
      schemaVersion: 1,
      decision: 'ADOPT_VERIFIED_RECONSTRUCTION_FOR_DEVELOPMENT',
      approvedBy: 'USER_IN_CURRENT_CONVERSATION', approvedOn: '2026-10-20',
      sourceCommit, sourceTree: git(['rev-parse', 'HEAD^{tree}']),
      historicalGitAncestryRestored: false, releaseAuthorized: false,
      receipt: { path: receiptPath, sha256: hash(fs.readFileSync(receiptPath)) },
      source: { formalIntegrationSha: sha },
      runtime: { jarPath, jarSha256, flywayVersion: 1 },
    };
    const adoptionPath = path.join(temporary, 'adoption.json');
    fs.writeFileSync(adoptionPath, JSON.stringify(adoption));
    await run({ repo, git, receipt, receiptPath, adoption, adoptionPath, hash,
      options: { repo, manifestPath: adoptionPath, adoptionPath,
        adoptionSha256: hash(fs.readFileSync(adoptionPath)) } });
  } finally {
    fs.rmSync(temporary, { recursive: true, force: true });
  }
}

test('explicitly pinned adoption verifies reconstructed ancestry without claiming historical ancestry', async () => {
  await withAdoptedReconstruction(async ({ options }) => {
    const result = await gate.inspectSourceBaseline(options);
    assert.equal(result.status, 'SOURCE_BASELINE_VERIFIED');
    assert.equal(result.baselineKind, 'USER_ADOPTED_RECONSTRUCTION');
    assert.equal(result.historicalGitAncestryRestored, false);
  });
});

test('missing adoption pin or modified receipt cannot authorize recovered source', async () => {
  await withAdoptedReconstruction(async ({ options, receiptPath }) => {
    const unpinned = await gate.inspectSourceBaseline({ ...options, adoptionSha256: undefined });
    assert.ok(unpinned.blockers.includes('ADOPTION_PIN_REQUIRED'));
    fs.appendFileSync(receiptPath, ' ');
    const modified = await gate.inspectSourceBaseline(options);
    assert.ok(modified.blockers.includes('RECOVERY_RECEIPT_SHA_MISMATCH'));
  });
});

test('even a pinned receipt must match the adopted source-file inventory', async () => {
  await withAdoptedReconstruction(async ({ options, receipt, receiptPath, adoption, adoptionPath, hash }) => {
    receipt.sourceFiles[0].sha256 = 'f'.repeat(64);
    fs.writeFileSync(receiptPath, JSON.stringify(receipt));
    adoption.receipt.sha256 = hash(fs.readFileSync(receiptPath));
    fs.writeFileSync(adoptionPath, JSON.stringify(adoption));
    const result = await gate.inspectSourceBaseline({ ...options, adoptionSha256: hash(fs.readFileSync(adoptionPath)) });
    assert.ok(result.blockers.includes('RECOVERY_SOURCE_INVENTORY_MISMATCH'));
  });
});

test('adoption cannot authorize an unrelated branch or an uncommitted worktree', async () => {
  await withAdoptedReconstruction(async ({ options, git, repo }) => {
    fs.writeFileSync(path.join(repo, 'uncommitted.txt'), 'not adopted');
    assert.ok((await gate.inspectSourceBaseline(options)).blockers.includes('WORKTREE_DIRTY'));
    fs.unlinkSync(path.join(repo, 'uncommitted.txt'));
    git(['checkout', '--orphan', 'unrelated']);
    git(['-c', 'user.name=Fixture', '-c', 'user.email=fixture@example.invalid', 'commit', '-m', 'unrelated root']);
    const result = await gate.inspectSourceBaseline(options);
    assert.ok(result.blockers.includes('ADOPTED_SOURCE_NOT_ANCESTOR'));
  });
});
