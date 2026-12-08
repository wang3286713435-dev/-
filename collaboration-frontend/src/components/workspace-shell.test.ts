import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

const source = readFileSync(new URL('./WorkspaceShell.vue', import.meta.url), 'utf8');
const css = readFileSync(new URL('../styles/main.css', import.meta.url), 'utf8');

test('authorized project activity lives in the shared topbar on desktop and narrow screens', () => {
  const topbar = source.match(/<header[^>]*class="project-topbar"[^>]*>[\s\S]*?<\/header>/)?.[0];
  assert.ok(topbar);
  assert.match(topbar, /<WorkspaceIfcActivity\b[^>]*:project-id="props\.projectId"[^>]*:permissions="props\.permissions"/);
  assert.equal((source.match(/<WorkspaceIfcActivity\b/g) ?? []).length, 1);
  assert.match(css, /@media \(min-width: 1181px\) \{[\s\S]*?\.project-topbar\s*\{[^}]*display:\s*flex;[^}]*position:\s*sticky;/);
  assert.match(css, /@media \(min-width: 761px\) and \(max-width: 1180px\) \{[\s\S]*?\.project-topbar\s*\{[^}]*display:\s*grid;/);
  assert.match(css, /@media \(max-width: 760px\) \{[\s\S]*?\.project-topbar\s*\{[^}]*display:\s*flex;/);
});

test('WorkspaceShell renders all responsive surfaces from the one filtered A2 registry', () => {
  assert.match(source, /visibleWorkspaceNavigation\([\s\S]*props\.permissions,[\s\S]*VITE_ENABLE_BIM_LW_V2_VIEWER/);
  assert.match(source, /navigationGroups/);
  assert.match(source, /class="project-sidebar"/);
  assert.match(source, /class="project-topbar"/);
  assert.match(source, /class="project-bottom-nav"/);
  assert.doesNotMatch(source, /project-resources|project-bim/);
  assert.doesNotMatch(source, /任务|现场|公文/);
});

test('WorkspaceShell provides branded desktop, compact and drawer identities', () => {
  assert.match(source, /project-brand__logo/);
  assert.match(source, /卓羽项目协同/);
  assert.match(source, /to="\/projects"/);
  assert.match(source, /返回项目大厅/);
  assert.doesNotMatch(source, /切换项目/);
});

test('DataHub link is runtime-hidden unless its validated root exists', () => {
  assert.match(source, /buildDataHubCatalogUrl/);
  assert.match(source, /v-if="dataHubCatalogUrl"/);
  assert.match(source, /:href="dataHubCatalogUrl"/);
  assert.doesNotMatch(source, /href="https:\/\/datahub/);
});

test('intermediate drawer is a focus-managed modal and closes on every boundary', () => {
  assert.match(source, /role="dialog"/);
  assert.match(source, /aria-modal="true"/);
  assert.match(source, /aria-controls="project-navigation-drawer"/);
  assert.match(source, /@keydown="handleDrawerKeydown"/);
  assert.match(
    source,
    /function handleDrawerKeydown\(event: KeyboardEvent\): void \{[\s\S]*drawerController\.handleKeydown\(event\)[\s\S]*drawerOpen\.value = drawerController\.isOpen/
  );
  assert.match(source, /drawerController\.routeChanged\(\)/);
  assert.match(source, /drawerController\.wideBreakpointEntered\(\)/);
  assert.match(source, /drawerController\.dispose\(\)/);
  assert.match(source, /\.inert = inert/);
  assert.match(source, /workspace-drawer-open/);
  assert.match(source, /skipLinkElement\.value/);
});

test('the same drawer controller remains available through the mobile breakpoint', () => {
  assert.match(
    source,
    /window\.matchMedia\('\(max-width: 1180px\)'\)/
  );
  assert.match(source, /@click="openDrawer"/);
  assert.match(source, /class="project-bottom-nav"/);
  assert.match(source, /v-if="drawerOpen"/);
});

test('mobile bottom navigation stays mounted while drawer open and close toggles its inert state', () => {
  assert.match(
    source,
    /<nav ref="bottomElement" class="project-bottom-nav"/
  );
  assert.match(
    source,
    /bodyElement\.value,\s*bottomElement\.value/
  );
  assert.match(source, /if \(element\) element\.inert = inert/);
  assert.match(
    source,
    /function openDrawer\(\): void \{[\s\S]*drawerOpen\.value = drawerController\.isOpen/
  );
  assert.match(
    source,
    /function closeDrawer\(reason: DrawerCloseReason\): void \{[\s\S]*drawerOpen\.value = drawerController\.isOpen/
  );
});

test('mobile and tablet mode transitions close an open drawer', () => {
  assert.match(source, /window\.matchMedia\('\(max-width: 760px\)'\)/);
  assert.match(
    source,
    /addEventListener\('change', handleDrawerModeBreakpoint\)/
  );
  assert.match(
    source,
    /function handleDrawerModeBreakpoint\(\): void \{[\s\S]*drawerController\.wideBreakpointEntered\(\)/
  );
});

test('sidebar and drawer navigation groups have instance-prefixed heading ids', () => {
  assert.match(source, /id-prefix="sidebar"/);
  assert.match(source, /id-prefix="drawer"/);
  assert.match(source, /`project-navigation-\$\{navigationProps\.idPrefix\}-\$\{group\.id\}`/);
});

test('unread store follows public lifecycle and exact CHAT project permission', () => {
  assert.match(source, /watch\(projectWorkspaceLifecycleStore\.active/);
  assert.match(source, /active\.permissions\.includes\('CHAT:VIEW:PROJECT'\)/);
  assert.match(source, /projectUnreadStore\.start/);
  assert.match(source, /projectUnreadStore\.stop/);
  assert.match(source, /project-nav-badge/);
  assert.doesNotMatch(source, /aria-live/);
});

test('WorkspaceShell explicitly stops its unread owner before unmount', () => {
  assert.match(
    source,
    /onBeforeUnmount\(\(\) => \{[\s\S]*projectUnreadStore\.stop\(\)[\s\S]*drawerController\.dispose\(\)/
  );
});

test('navigation marks only its exact approved route active', () => {
  assert.match(source, /return route\.name === name/);
  assert.match(source, /:aria-current="isNavigationActive\(item\.name\) \? 'page' : undefined"/);
});

test('file workspace mode collapses the desktop shell without changing other routes', () => {
  assert.match(source, /layoutMode\?: 'standard' \| 'file-workspace'/);
  assert.match(
    source,
    /'project-workspace--file-workspace': props\.layoutMode === 'file-workspace'/
  );
  assert.match(source, /layoutMode: 'standard'/);
});
