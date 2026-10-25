import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import fs from 'node:fs';
import { createHash } from 'node:crypto';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import test from 'node:test';

const script = fileURLToPath(new URL('./check-nas-v106-query-isolated.sh', import.meta.url));

test('invalid options fail before infrastructure and retain an honest cleanup receipt', () => {
  const temporary = fs.mkdtempSync(path.join(os.tmpdir(), 'nas-v106-query-guard-'));
  try {
    const result = spawnSync('/bin/bash', [script, '--invalid'], {
      env: { ...process.env, TMPDIR: temporary }, encoding: 'utf8', timeout: 10000,
    });
    assert.equal(result.status, 2, result.stderr);
    assert.match(result.stderr, /Usage:/);
    const evidence = /Evidence: (.+)/.exec(result.stdout)?.[1];
    assert.ok(evidence?.startsWith(`${temporary}/`));
    const receipt = JSON.parse(fs.readFileSync(path.join(evidence, 'cleanup.json'), 'utf8'));
    assert.equal(receipt.exitCode, 2);
    assert.equal(receipt.ownedContainersRemoved, true);
    assert.equal(receipt.formalTouched, false);
  } finally { fs.rmSync(temporary, { recursive: true, force: true }); }
});

for (const mode of ['remote-docker', 'wrong-snapshot-sha']) {
  test(`${mode} is refused without a Docker request or an unbound cleanup failure`, () => {
    const temporary = fs.mkdtempSync(path.join(os.tmpdir(), 'nas-v106-query-guard-'));
    try {
      const snapshot = path.join(temporary, 'deidentified.jsonl');
      fs.writeFileSync(snapshot, 'isolated fixture');
      const bin = path.join(temporary, 'bin');
      fs.mkdirSync(bin);
      const called = path.join(temporary, 'docker-called');
      fs.writeFileSync(path.join(bin, 'docker'), `#!/bin/sh\ntouch '${called}'\nexit 99\n`, { mode: 0o700 });
      const digest = mode === 'wrong-snapshot-sha' ? '0'.repeat(64) : createHash('sha256').update('isolated fixture').digest('hex');
      const env = { ...process.env, TMPDIR: temporary, PATH: `${bin}:${process.env.PATH}` };
      if (mode === 'remote-docker') env.DOCKER_HOST = 'tcp://192.0.2.1:2375';
      else delete env.DOCKER_HOST;
      const result = spawnSync('/bin/bash', [script, '--candidate-snapshot', snapshot, '--snapshot-sha256', digest], {
        env, encoding: 'utf8', timeout: 10000,
      });
      assert.equal(result.status, 1, result.stderr);
      assert.match(result.stderr, mode === 'remote-docker' ? /DOCKER_HOST override is forbidden/ : /snapshot SHA mismatch/);
      assert.doesNotMatch(result.stderr, /unbound variable/);
      assert.equal(fs.existsSync(called), false);
      const evidence = /Evidence: (.+)/.exec(result.stdout)?.[1];
      assert.ok(evidence?.startsWith(`${temporary}/`));
      const receipt = JSON.parse(fs.readFileSync(path.join(evidence, 'cleanup.json'), 'utf8'));
      assert.equal(receipt.exitCode, 1);
      assert.equal(receipt.ownedContainersRemoved, true);
      assert.equal(receipt.formalTouched, false);
    } finally { fs.rmSync(temporary, { recursive: true, force: true }); }
  });
}
