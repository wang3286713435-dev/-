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

test('BIM V1A mobile navigation remains one scrollable row with safe content clearance', () => {
  const source = readFileSync(new URL('./main.css', import.meta.url), 'utf8');

  assert.match(source, /\.project-bottom-nav\s*\{[\s\S]*overflow-x:\s*auto/);
  assert.match(source, /\.project-bottom-nav\s*\{[\s\S]*grid-auto-flow:\s*column/);
  assert.match(source, /\.project-bottom-nav a\s*\{[\s\S]*min-width:\s*72px/);
  assert.match(source, /\.project-main\s*\{[\s\S]*calc\(82px \+ env\(safe-area-inset-bottom\)\)/);
});
