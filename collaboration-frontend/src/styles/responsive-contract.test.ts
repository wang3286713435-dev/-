import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

test('WEB-G1 stylesheet keeps controls touchable, focus visible and motion optional without decorative effects', () => {
  const source = readFileSync(new URL('./main.css', import.meta.url), 'utf8');
  const teamSource = readFileSync(new URL('./team.css', import.meta.url), 'utf8');
  const messagesSource = readFileSync(new URL('./messages.css', import.meta.url), 'utf8');
  const mainSource = readFileSync(new URL('../main.ts', import.meta.url), 'utf8');

  assert.match(source, /:focus-visible/);
  assert.match(source, /min-height:\s*44px/);
  assert.match(source, /\.project-brand\s*\{[^}]*min-height:\s*44px/s);
  assert.match(source, /@media\s*\(max-width:\s*760px\)/);
  assert.match(source, /env\(safe-area-inset-bottom\)/);
  assert.match(source, /@media\s*\(prefers-reduced-motion:\s*reduce\)[\s\S]*animation:\s*none/);
  assert.doesNotMatch(source, /linear-gradient|radial-gradient|backdrop-filter/);
  assert.match(mainSource, /import ['"]\.\/styles\/team\.css['"]/);
  assert.match(mainSource, /import ['"]\.\/styles\/messages\.css['"]/);
  assert.match(teamSource, /@media\s*\(max-width:\s*760px\)/);
  assert.match(teamSource, /\.team-workspace \.unit-card[\s\S]*flex-direction:\s*column/);
  assert.match(teamSource, /:focus-visible/);
  assert.match(teamSource, /@media\s*\(prefers-reduced-motion:\s*reduce\)/);
  assert.doesNotMatch(teamSource, /linear-gradient|radial-gradient|backdrop-filter/);
  assert.match(messagesSource, /@media\s*\(max-width:\s*560px\)/);
  assert.match(messagesSource, /min-height:\s*44px/);
  assert.match(
    messagesSource,
    /\.message-composer__selected button\s*\{[^}]*min-height:\s*44px/s
  );
  assert.match(
    messagesSource,
    /@media\s*\(prefers-reduced-motion:\s*reduce\)[\s\S]*animation:\s*none/
  );
  assert.doesNotMatch(
    messagesSource,
    /linear-gradient|radial-gradient|backdrop-filter/
  );
});

test('A2 uses the exact desktop, intermediate drawer and mobile navigation breakpoints', () => {
  const source = readFileSync(new URL('./main.css', import.meta.url), 'utf8');

  assert.match(source, /\.project-sidebar\s*\{[\s\S]*width:\s*236px/);
  assert.match(source, /@media\s*\(min-width:\s*761px\)\s*and\s*\(max-width:\s*1180px\)/);
  assert.match(source, /\.project-topbar\s*\{[\s\S]*min-height:\s*64px/);
  assert.match(source, /\.project-drawer\s*\{[\s\S]*max-width:\s*88vw[\s\S]*width:\s*320px/);
  assert.match(source, /\.project-bottom-nav\s*\{[\s\S]*overflow-x:\s*auto/);
  assert.match(source, /\.project-bottom-nav\s*\{[\s\S]*grid-auto-flow:\s*column/);
  assert.match(source, /\.project-bottom-nav a\s*\{[\s\S]*min-width:\s*72px/);
  assert.match(source, /\.project-main\s*\{[\s\S]*calc\(82px \+ env\(safe-area-inset-bottom\)\)/);
  assert.match(source, /transition:\s*transform 180ms ease,\s*opacity 180ms ease/);
  assert.match(
    source,
    /\.project-bottom-nav a,\s*\.workspace-utility-link\s*\{[^}]*min-height:\s*44px/s
  );
  assert.match(
    source,
    /\.project-navigation a\s*\{[^}]*height:\s*42px/s
  );
});

test('file workspace uses a 72px desktop icon rail and releases the content width', () => {
  const source = readFileSync(new URL('./main.css', import.meta.url), 'utf8');

  assert.match(
    source,
    /\.project-workspace--file-workspace \.project-sidebar\s*\{[^}]*width:\s*72px/s
  );
  assert.match(
    source,
    /\.project-workspace--file-workspace \.project-workspace__body\s*\{[^}]*margin-left:\s*72px/s
  );
  assert.match(
    source,
    /\.project-workspace--file-workspace \.project-main\s*\{[^}]*max-width:\s*none/s
  );
  assert.match(
    source,
    /\.project-workspace--file-workspace \.project-sidebar:hover\s*\{[^}]*width:\s*236px/s
  );
});

test('A2 mobile keeps the drawer opener and modal backdrop available beside bottom navigation', () => {
  const source = readFileSync(new URL('./main.css', import.meta.url), 'utf8');
  const mobile = source.match(
    /@media\s*\(max-width:\s*760px\)\s*\{([\s\S]*?)\n\}\n\n@media\s*\(prefers-reduced-motion/
  )?.[1] ?? '';

  assert.match(mobile, /\.project-topbar__menu\s*\{[^}]*display:\s*inline-flex/s);
  assert.match(mobile, /\.project-drawer-backdrop\s*\{[^}]*display:\s*block/s);
  assert.match(mobile, /\.project-bottom-nav\s*\{[^}]*display:\s*grid/s);
});

test('desktop project navigation scrolls independently when viewport height is constrained', () => {
  const source = readFileSync(new URL('./main.css', import.meta.url), 'utf8');

  assert.match(
    source,
    /\.project-navigation\s*\{[^}]*flex:\s*1 1 auto[^}]*min-height:\s*0[^}]*overflow-y:\s*auto/s
  );
});

test('desktop project navigation keeps groups at content height instead of stretching them through the viewport', () => {
  const source = readFileSync(new URL('./main.css', import.meta.url), 'utf8');

  assert.match(
    source,
    /\.project-navigation\s*\{[^}]*align-content:\s*start[^}]*grid-auto-rows:\s*max-content/s
  );
  assert.match(
    source,
    /\.project-navigation__group\s*\{[^}]*align-content:\s*start[^}]*grid-auto-rows:\s*max-content/s
  );
});
