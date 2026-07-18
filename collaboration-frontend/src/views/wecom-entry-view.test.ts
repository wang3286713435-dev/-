import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

test('WeCom entry delegates one-shot POST form navigation without persisting or logging identity secrets', () => {
  const source = readFileSync(new URL('./WeComEntryView.vue', import.meta.url), 'utf8');

  assert.match(source, /handleWeComEntry/);
  assert.match(source, /window\.history\.replaceState/);
  assert.match(source, /submitWeComStartForm/);
  assert.doesNotMatch(source, /window\.location\.replace/);
  assert.doesNotMatch(source, /localStorage|sessionStorage|console\./);
});

test('WeCom error page is fixed Chinese copy and never reflects URL or provider text', () => {
  const source = readFileSync(new URL('./WeComErrorView.vue', import.meta.url), 'utf8');

  assert.match(source, /企业微信身份验证未完成/);
  assert.match(source, /请从项目管理平台或原项目邀请重新进入/);
  assert.doesNotMatch(source, /useRoute|window\.location|URLSearchParams|v-html/);
});
