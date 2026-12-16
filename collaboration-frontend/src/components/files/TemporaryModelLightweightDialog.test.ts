import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { compileScript, parse } from 'vue/compiler-sfc';

test('TemporaryModelLightweightDialog defines 1/3/7/30 presets, 1..30 validation, QR option and all modes', () => {
  const sfcPath = resolve(import.meta.dirname, 'TemporaryModelLightweightDialog.vue');
  const source = readFileSync(sfcPath, 'utf8');
  const parsed = parse(source, { filename: sfcPath });
  assert.equal(parsed.errors.length, 0);

  const compiled = compileScript(parsed.descriptor, { id: 'temp-lw-dialog-test' });
  assert.match(compiled.content, /const PRESET_DAYS = \[1, 3, 7, 30\] as const/);
  assert.match(compiled.content, /value < 1 \|\| value > 30/);
  assert.match(compiled.content, /mode === 'extend'/);
  assert.match(compiled.content, /mode === 'republish'/);
  assert.ok(source.includes('同时生成预览 QR 码'));
  assert.ok(source.includes('role="dialog"'));
  assert.ok(source.includes('aria-modal="true"'));
});
