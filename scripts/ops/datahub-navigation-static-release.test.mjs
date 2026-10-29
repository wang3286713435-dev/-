import assert from 'node:assert/strict';
import test from 'node:test';
import { renderConfig, assertSwitch } from './datahub-navigation-static-release.mjs';

const oldRoot = '/opt/zhuoyu-datahub/releases/unified-download-on-demand-bimlw-v102-20260825-162659';
const oldConfig = '/etc/nginx/sites-available/datahub.zhuoyusmart.top.unified-download-on-demand-bimlw-v102-20260825-162659';
const newConfig = '/etc/nginx/sites-available/datahub.zhuoyusmart.top.navigation-isolation-a5e7efe';
const source = `server {\n    root ${oldRoot};\n    location /api/ { proxy_pass http://127.0.0.1:18080; }\n    location / { try_files $uri $uri/ /index.html; }\n}`;

test('canary keeps the original default root and changes only exact opt-in requests', () => {
  const result = renderConfig(source, 'canary');
  assert(result.includes(`set $datahub_static_root ${oldRoot};`));
  assert(result.includes('$arg___datahub_candidate = "nav-a5e7efe"'));
  assert(result.includes('location /assets/'));
  assert(result.includes('location /api/ { proxy_pass http://127.0.0.1:18080; }'));
});
test('final root changes without changing API proxy or enabling new APIs', () => {
  const result = renderConfig(source, 'final');
  assert(!result.includes(oldRoot));
  assert(!result.includes('$arg_'));
  assert(result.includes('Cache-Control "no-store"'));
  assert(result.includes('proxy_pass http://127.0.0.1:18080;'));
});
test('unexpected or duplicate roots fail closed', () => {
  assert.throws(() => renderConfig('server {}', 'final'));
  assert.throws(() => renderConfig(source + source, 'final'));
});
test('switch refuses drift and unrelated site configurations', () => {
  assert.doesNotThrow(() => assertSwitch(oldConfig, oldConfig, newConfig));
  assert.throws(() => assertSwitch(newConfig, oldConfig, newConfig));
  assert.throws(() => assertSwitch(oldConfig, oldConfig, '/etc/nginx/sites-available/collab'));
});
