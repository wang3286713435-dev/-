import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import { createMemoryHistory, createRouter } from 'vue-router';

import { buildCollaborationRoutes } from './routes';

test('file browsing and secure IFC preview match one shared transfer owner without changing addresses', () => {
  const view = { name: 'view' };
  const transfer = { name: 'transfer' };
  const router = createRouter({ history: createMemoryHistory(), routes: buildCollaborationRoutes({
    loginView: view, activateView: view, projectLobbyView: view, launchView: view,
    projectOverviewView: view, projectFilesView: view, projectFileTransferView: transfer,
    projectTeamView: view, weComEntryView: view, weComErrorView: view, projectModelsView: view,
    projectModelDetailView: view, projectFileModelPreviewView: view
  }, { bimLwV2ViewerEnabled: true }) });
  const files = router.resolve('/p/505/files');
  const preview = router.resolve({ name: 'project-file-model-preview', params: { projectId: 505, fileId: 'f-1' } });
  assert.equal(files.name, 'project-files');
  assert.equal(preview.path, '/p/505/files/f-1/model-preview');
  assert.equal(files.matched[0]?.components?.default, transfer);
  assert.equal(files.matched[0], preview.matched[0]);
  assert.ok(!router.resolve('/public/model-preview').matched.includes(files.matched[0]!));
});

test('keeps the published mobile, public and fixed-revision viewer routes available', () => {
  const view = { name: 'view' };
  const shared = { name: 'shared' };
  const employee = { name: 'fixed-employee' };
  const routes = buildCollaborationRoutes({
    loginView: view, activateView: view, projectLobbyView: view, launchView: view,
    projectOverviewView: view, projectTeamView: view, weComEntryView: view,
    weComErrorView: view, projectModelsView: view, projectModelDetailView: view,
    projectFileModelPreviewView: view, sharedBimViewerView: shared, fixedModelViewerView: employee
  }, { bimLwV2ViewerEnabled: true });
  for (const path of ['/viewer/mobile', '/public/model-preview']) {
    assert.equal(routes.find(route => route.path === path)?.component, shared);
  }
  assert.equal(routes.find(route => route.path === '/p/:projectId/models/:modelId/viewer/:revisionId')?.component, employee);
});

test('Gate A exposes only internal employee routes by default', () => {
  const components = {
    loginView: { name: 'LoginView' },
    activateView: { name: 'ActivateView' },
    projectLobbyView: { name: 'ProjectLobbyView' },
    launchView: { name: 'LaunchView' },
    projectOverviewView: { name: 'ProjectOverviewView' },
    projectFilesView: { name: 'ProjectFilesView' },
    projectModelsView: { name: 'ProjectModelsView' },
    projectModelDetailView: { name: 'ProjectModelDetailView' },
    projectBusinessView: { name: 'ProjectBusinessView' },
    projectTeamView: { name: 'ProjectTeamView' },
    projectBimView: { name: 'ProjectBimView' },
    weComEntryView: { name: 'WeComEntryView' },
    weComErrorView: { name: 'WeComErrorView' }
  };

  const routes = buildCollaborationRoutes(components);

  assert.equal(routes.find((route) => route.path === '/')?.redirect, '/login');
  assert.equal(routes.find((route) => route.path === '/login')?.component, components.loginView);
  assert.equal(routes.some((route) => route.path === '/activate'), false);
  assert.equal(routes.find((route) => route.path === '/projects')?.component, components.projectLobbyView);
  assert.equal(
    routes.find((route) => route.path === '/p/:projectId/overview')?.component,
    components.projectOverviewView
  );
  assert.equal(
    routes.find((route) => route.path === '/p/:projectId/team')?.component,
    components.projectTeamView
  );
  assert.equal(routes.some((route) => route.path === '/p/:projectId/messages'), true);
  assert.equal(routes.some((route) => route.path === '/p/:projectId/resources'), true);
  assert.equal(
    routes.find((route) => route.path === '/p/:projectId/files')?.component,
    components.projectFilesView
  );
  for (const retiredPath of [
    '/p/:projectId/models',
    '/p/:projectId/models/:modelId',
    '/p/:projectId/business',
    '/p/:projectId/bim'
  ]) {
    assert.equal(routes.some((route) => route.path === retiredPath), false);
  }
  assert.equal(routes.some((route) => route.path.includes('tasks')), false);
  assert.equal(routes.some((route) => route.path.includes('site')), false);
});

test('project files are always registered while V2 Viewer remains behind a build flag', () => {
  const navigation = readFileSync(
    new URL('../components/workspace-navigation.ts', import.meta.url),
    'utf8'
  );

  assert.match(navigation, /project-files/);
  assert.match(navigation, /FILE:VIEW:PROJECT/);
  assert.doesNotMatch(navigation, /project-resources|project-bim/);
  assert.match(navigation, /bimLwV2ViewerEnabled/);
  assert.match(navigation, /BIM:VIEW:PROJECT/);
  assert.match(navigation, /group\.id === 'delivery' && bimLwV2ViewerEnabled/);
});

test('V2 Viewer flag registers model routes and the pure file preview route', () => {
  const projectModelsView = { name: 'ProjectModelsView' };
  const projectModelDetailView = { name: 'ProjectModelDetailView' };
  const projectFileModelPreviewView = { name: 'ProjectFileModelPreviewView' };
  const routes = buildCollaborationRoutes({
    loginView: { name: 'LoginView' },
    activateView: { name: 'ActivateView' },
    projectLobbyView: { name: 'ProjectLobbyView' },
    launchView: { name: 'LaunchView' },
    projectOverviewView: { name: 'ProjectOverviewView' },
    projectTeamView: { name: 'ProjectTeamView' },
    projectModelsView,
    projectModelDetailView,
    projectFileModelPreviewView,
    weComEntryView: { name: 'WeComEntryView' },
    weComErrorView: { name: 'WeComErrorView' }
  }, { bimLwV2ViewerEnabled: true });

  assert.equal(routes.find((route) => route.path === '/p/:projectId/models')?.component,
    projectModelsView);
  assert.equal(routes.find((route) => route.path === '/p/:projectId/models/:modelId')?.component,
    projectModelDetailView);
  assert.equal(
    routes.find((route) => route.path === '/p/:projectId/files/:fileId/model-preview')?.component,
    projectFileModelPreviewView
  );
  assert.equal(routes.some((route) => route.path === '/p/:projectId/bim'), false);
});

test('external activation requires an explicit future build flag', () => {
  const components = {
    loginView: { name: 'LoginView' },
    activateView: { name: 'ActivateView' },
    projectLobbyView: { name: 'ProjectLobbyView' },
    launchView: { name: 'LaunchView' },
    projectOverviewView: { name: 'ProjectOverviewView' },
    projectFilesView: { name: 'ProjectFilesView' },
    projectModelsView: { name: 'ProjectModelsView' },
    projectModelDetailView: { name: 'ProjectModelDetailView' },
    projectBusinessView: { name: 'ProjectBusinessView' },
    projectTeamView: { name: 'ProjectTeamView' },
    projectBimView: { name: 'ProjectBimView' },
    weComEntryView: { name: 'WeComEntryView' },
    weComErrorView: { name: 'WeComErrorView' }
  };

  const routes = buildCollaborationRoutes(components, {
    externalMembersEnabled: true
  });

  assert.equal(
    routes.find((route) => route.path === '/activate')?.component,
    components.activateView
  );
});

test('the production router wires every WEB-G1 page into the route factory', () => {
  const source = readFileSync(new URL('./index.ts', import.meta.url), 'utf8');

  for (const viewName of [
    'LoginView',
    'ActivateView',
    'ProjectLobbyView',
    'ProjectOverviewView',
    'ProjectFilesView',
    'ProjectTeamView'
  ]) {
    assert.match(source, new RegExp(`const ${viewName} = \\(\\) => import\\(['"]@/views/${viewName}\\.vue['"]\\)`));
  }
  assert.match(source, /loginView:\s*LoginView/);
  assert.match(source, /activateView:\s*ActivateView/);
  assert.match(source, /projectLobbyView:\s*ProjectLobbyView/);
  assert.match(source, /projectOverviewView:\s*ProjectOverviewView/);
  assert.match(source, /projectFilesView:\s*ProjectFilesView/);
  assert.match(source, /projectTeamView:\s*ProjectTeamView/);
  assert.match(source, /VITE_ENABLE_EXTERNAL_MEMBERS\s*===\s*['"]true['"]/);
});

test('Gate B wires the real project messages view instead of the pending placeholder', () => {
  const messagesView = { name: 'ProjectMessagesView' };
  const routes = buildCollaborationRoutes({
    loginView: { name: 'LoginView' },
    activateView: { name: 'ActivateView' },
    projectLobbyView: { name: 'ProjectLobbyView' },
    launchView: { name: 'LaunchView' },
    projectOverviewView: { name: 'ProjectOverviewView' },
    projectTeamView: { name: 'ProjectTeamView' },
    projectMessagesView: messagesView,
    weComEntryView: { name: 'WeComEntryView' },
    weComErrorView: { name: 'WeComErrorView' }
  });

  assert.equal(
    routes.find((route) => route.path === '/p/:projectId/messages')?.component,
    messagesView
  );
  const source = readFileSync(new URL('./index.ts', import.meta.url), 'utf8');
  assert.match(source, /const ProjectMessagesView = \(\) => import\(['"]@\/views\/ProjectMessagesView\.vue['"]\)/);
  assert.match(source, /projectMessagesView:\s*ProjectMessagesView/);
});

test('mobile-launch is an explicit route using the same hash-consuming LaunchView', () => {
  const launchView = { name: 'LaunchView' };
  const projectBimView = { name: 'ProjectBimView' };
  const weComEntryView = { name: 'WeComEntryView' };
  const weComErrorView = { name: 'WeComErrorView' };
  const routes = buildCollaborationRoutes({
    loginView: { name: 'LoginView' },
    activateView: { name: 'ActivateView' },
    projectLobbyView: { name: 'ProjectLobbyView' },
    launchView,
    projectOverviewView: { name: 'ProjectOverviewView' },
    projectFilesView: { name: 'ProjectFilesView' },
    projectModelsView: { name: 'ProjectModelsView' },
    projectModelDetailView: { name: 'ProjectModelDetailView' },
    projectBusinessView: { name: 'ProjectBusinessView' },
    projectTeamView: { name: 'ProjectTeamView' },
    projectBimView,
    weComEntryView,
    weComErrorView
  });

  const browserLaunch = routes.find((route) => route.path === '/launch');
  const mobileLaunch = routes.find((route) => route.path === '/mobile-launch');
  assert.ok(browserLaunch);
  assert.ok(mobileLaunch);
  assert.equal(mobileLaunch.name, 'mobile-launch');
  assert.equal(mobileLaunch.component, launchView);
  assert.equal(mobileLaunch.component, browserLaunch.component);
});

test('enterprise WeCom routes are hidden by default', () => {
  const routes = buildCollaborationRoutes({
    loginView: { name: 'LoginView' },
    activateView: { name: 'ActivateView' },
    projectLobbyView: { name: 'ProjectLobbyView' },
    launchView: { name: 'LaunchView' },
    projectOverviewView: { name: 'ProjectOverviewView' },
    projectFilesView: { name: 'ProjectFilesView' },
    projectModelsView: { name: 'ProjectModelsView' },
    projectModelDetailView: { name: 'ProjectModelDetailView' },
    projectBusinessView: { name: 'ProjectBusinessView' },
    projectTeamView: { name: 'ProjectTeamView' },
    projectBimView: { name: 'ProjectBimView' },
    weComEntryView: { name: 'WeComEntryView' },
    weComErrorView: { name: 'WeComErrorView' }
  });

  assert.equal(routes.some((route) => route.path === '/wecom-entry'), false);
  assert.equal(routes.some((route) => route.path === '/wecom-error'), false);
});

test('the production router enables WeCom only through an explicit build flag', () => {
  const source = readFileSync(new URL('./index.ts', import.meta.url), 'utf8');

  assert.match(source, /VITE_ENABLE_WECOM\s*===\s*['"]true['"]/);
  assert.match(source, /weComEnabled/);
});

test('wecom-entry is an explicit route isolated from launch exchange', () => {
  const launchView = { name: 'LaunchView' };
  const projectBimView = { name: 'ProjectBimView' };
  const weComEntryView = { name: 'WeComEntryView' };
  const weComErrorView = { name: 'WeComErrorView' };
  const routes = buildCollaborationRoutes({
    loginView: { name: 'LoginView' },
    activateView: { name: 'ActivateView' },
    projectLobbyView: { name: 'ProjectLobbyView' },
    launchView,
    projectOverviewView: { name: 'ProjectOverviewView' },
    projectFilesView: { name: 'ProjectFilesView' },
    projectModelsView: { name: 'ProjectModelsView' },
    projectModelDetailView: { name: 'ProjectModelDetailView' },
    projectBusinessView: { name: 'ProjectBusinessView' },
    projectTeamView: { name: 'ProjectTeamView' },
    projectBimView,
    weComEntryView,
    weComErrorView
  }, { weComEnabled: true });

  const weComEntry = routes.find((route) => route.path === '/wecom-entry');
  assert.ok(weComEntry);
  assert.equal(weComEntry.name, 'wecom-entry');
  assert.equal(weComEntry.component, weComEntryView);
  assert.notEqual(weComEntry.component, launchView);
});

test('wecom-error is a fixed local error page that does not share the entry component', () => {
  const launchView = { name: 'LaunchView' };
  const projectBimView = { name: 'ProjectBimView' };
  const weComEntryView = { name: 'WeComEntryView' };
  const weComErrorView = { name: 'WeComErrorView' };
  const routes = buildCollaborationRoutes({
    loginView: { name: 'LoginView' },
    activateView: { name: 'ActivateView' },
    projectLobbyView: { name: 'ProjectLobbyView' },
    launchView,
    projectOverviewView: { name: 'ProjectOverviewView' },
    projectFilesView: { name: 'ProjectFilesView' },
    projectModelsView: { name: 'ProjectModelsView' },
    projectModelDetailView: { name: 'ProjectModelDetailView' },
    projectBusinessView: { name: 'ProjectBusinessView' },
    projectTeamView: { name: 'ProjectTeamView' },
    projectBimView,
    weComEntryView,
    weComErrorView
  }, { weComEnabled: true });

  const weComError = routes.find((route) => route.path === '/wecom-error');
  assert.ok(weComError);
  assert.equal(weComError.name, 'wecom-error');
  assert.equal(weComError.component, weComErrorView);
  assert.notEqual(weComError.component, weComEntryView);
});

test('route factory exposes project files and keeps retired business and legacy BIM routes absent', () => {
  const routeSource = readFileSync(new URL('./routes.ts', import.meta.url), 'utf8');

  for (const path of [
    '/p/:projectId/business',
    '/p/:projectId/bim'
  ]) {
    assert.doesNotMatch(routeSource, new RegExp(`path:\\s*['"]${path.replaceAll('/', '\\/')}['"]`));
  }
  assert.match(routeSource, /path:\s*['"]\/p\/:projectId\/files['"]/);
  assert.match(routeSource, /path:\s*['"]\/p\/:projectId\/messages['"]/);
  assert.match(routeSource, /path:\s*['"]\/p\/:projectId\/resources['"]/);
  assert.match(routeSource, /bimLwV2ViewerEnabled/);
  assert.match(routeSource, /path:\s*['"]\/p\/:projectId\/:pathMatch\(\.\*\)\*['"]/);
});
