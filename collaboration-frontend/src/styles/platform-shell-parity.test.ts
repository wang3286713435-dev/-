import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

const collaborationStyles = readFileSync(
  new URL('./main.css', import.meta.url),
  'utf8'
);
const dataHubStyles = readFileSync(
  new URL('../../../frontend/src/styles/index.css', import.meta.url),
  'utf8'
);

test('Collaboration and DataHub share the approved desktop sidebar rhythm contract', () => {
  assert.match(dataHubStyles, /grid-template-columns:\s*236px minmax\(0, 1fr\)/);
  assert.match(dataHubStyles, /\.app-layout__brand\s*\{[^}]*min-height:\s*72px/s);
  assert.match(
    dataHubStyles,
    /\.sidebar-menu \.el-menu-item,[\s\S]*?border-radius:\s*8px[^}]*margin:\s*3px 0[^}]*height:\s*42px/s
  );

  assert.match(collaborationStyles, /\.project-sidebar\s*\{[^}]*width:\s*236px/s);
  assert.match(
    collaborationStyles,
    /\.project-sidebar \.project-brand\s*\{[^}]*min-height:\s*72px/s
  );
  assert.match(
    collaborationStyles,
    /\.project-navigation\s*\{[^}]*gap:\s*16px/s
  );
  assert.match(
    collaborationStyles,
    /\.project-navigation__group h2\s*\{[^}]*padding:\s*0 12px 5px/s
  );
  assert.match(
    collaborationStyles,
    /\.project-navigation a\s*\{[^}]*border-radius:\s*8px[^}]*height:\s*42px[^}]*margin:\s*3px 0/s
  );
});
