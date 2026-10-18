import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

const config = readFileSync(
  new URL('../../../../../infra/nginx/download.zhuoyusmart.top.conf.template', import.meta.url),
  'utf8'
);

test('keeps the public share page and API on the dedicated download host', () => {
  assert.match(config, /server_name\s+download\.zhuoyusmart\.top/);
  assert.match(config, /location \^~ \/api\/public\/file-shares\//);
  assert.match(config, /proxy_pass\s+http:\/\/127\.0\.0\.1:18080/);
  assert.match(config, /location ~ "\^\/s\/\[A-Za-z0-9_-\]\{32,128\}\$"/);
  assert.match(config, /try_files \/index\.html =404/);
});

test('turns upstream failures into no-store JSON without logging opaque tokens', () => {
  assert.match(config, /proxy_intercept_errors\s+on/);
  assert.match(config, /error_page\s+502 503 504 = @public_share_gateway_unavailable/);
  assert.match(config, /location @public_share_gateway_unavailable/);
  assert.match(config, /default_type\s+application\/json/);
  assert.match(config, /PUBLIC_FILE_SHARE_UNAVAILABLE/);
  assert.match(config, /Cache-Control "no-store/);

  const tokenBearingLocations = config.match(
    /location (?:\^~ \/api\/public\/file-shares\/|~ "\^\/s\/\[A-Za-z0-9_-\]\{32,128\}\$")[\s\S]*?\n    }/g
  ) ?? [];
  assert.equal(tokenBearingLocations.length, 2);
  for (const location of tokenBearingLocations) {
    assert.match(location, /access_log\s+off/);
    assert.match(location, /error_log\s+\/dev\/null crit/);
  }
});
