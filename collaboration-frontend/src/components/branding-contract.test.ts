import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';
import test from 'node:test';

const brandedViews = [
  '../views/LoginView.vue',
  '../views/ActivateView.vue',
  '../views/LaunchView.vue',
  '../views/WeComEntryView.vue',
  '../views/WeComErrorView.vue',
  '../views/ProjectLobbyView.vue',
  './WorkspaceShell.vue'
] as const;

function source(path: string): string {
  return readFileSync(new URL(path, import.meta.url), 'utf8');
}

function sha256(path: string): string {
  return createHash('sha256').update(readFileSync(new URL(path, import.meta.url))).digest('hex');
}

test('all collaboration brand positions use the official reusable mark without the ZY placeholder', () => {
  for (const path of brandedViews) {
    const content = source(path);
    assert.match(content, /<ZhuoyuBrandMark(?:\s|\/?>)/, `${path} must render ZhuoyuBrandMark`);
    assert.doesNotMatch(content, />\s*ZY\s*</, `${path} still contains the ZY placeholder`);
    assert.match(content, /import ZhuoyuBrandMark from ['"]@\/components\/ZhuoyuBrandMark\.vue['"]/, `${path} must import the shared mark`);
  }
});

test('the shared brand component uses the official transparent mark as a decorative image', () => {
  const content = source('./ZhuoyuBrandMark.vue');

  assert.match(content, /src="\/zhuoyusmart\/logo-mark\.png"/);
  assert.match(content, /alt=""/);
  assert.match(content, /aria-hidden="true"/);
  assert.match(content, /@error="hideBrokenImage"/);
});

test('workspace brand uses the official mark at the fixed 40 by 40 navigation size', () => {
  const shell = source('./WorkspaceShell.vue');
  const styles = source('../styles/main.css');

  assert.match(shell, /<ZhuoyuBrandMark class="project-brand__logo"\s*\/>/);
  assert.match(styles, /\.project-brand__logo\s*\{[^}]*height:\s*40px[^}]*width:\s*40px/s);
  assert.match(shell, /卓羽项目协同/);
});

test('official brand assets retain their source bytes and are wired as browser icons', () => {
  assert.equal(
    sha256('../../public/zhuoyusmart/logo-mark.png'),
    'a45494d60c509f8eba4621aa20cbef272f9c789d5428689143448091c7379b8e'
  );
  assert.equal(
    sha256('../../public/zhuoyusmart/favicon.svg'),
    'e4fa2356f2b957162c809db9c8d30921ebd7d4f54635391f60bcc20738933b1e'
  );
  assert.equal(
    sha256('../../public/zhuoyusmart/favicon-32.png'),
    'd58973ea0460c4944bbe867743651a3d64e03c596dd2382b25d957a3ce733b6c'
  );

  const index = source('../../index.html');
  assert.match(index, /href="\/zhuoyusmart\/favicon\.svg"[^>]*type="image\/svg\+xml"/);
  assert.match(index, /href="\/zhuoyusmart\/favicon-32\.png"[^>]*sizes="32x32"/);
});
