import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

import { buildCollaborationRoutes } from './routes';

test('WEB-G1 exposes only the real login, activation, lobby, overview, team and BIM routes', () => {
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
  assert.equal(routes.find((route) => route.path === '/activate')?.component, components.activateView);
  assert.equal(routes.find((route) => route.path === '/projects')?.component, components.projectLobbyView);
  assert.equal(
    routes.find((route) => route.path === '/p/:projectId/overview')?.component,
    components.projectOverviewView
  );
  assert.equal(
    routes.find((route) => route.path === '/p/:projectId/team')?.component,
    components.projectTeamView
  );
  assert.equal(routes.some((route) => route.path.includes('tasks')), false);
  assert.equal(routes.some((route) => route.path.includes('site')), false);
});

test('the production router wires every WEB-G1 page into the route factory', () => {
  const source = readFileSync(new URL('./index.ts', import.meta.url), 'utf8');

  for (const viewName of [
    'LoginView',
    'ActivateView',
    'ProjectLobbyView',
    'ProjectOverviewView',
    'ProjectTeamView'
  ]) {
    assert.match(source, new RegExp(`import ${viewName} from ['"]@/views/${viewName}\\.vue['"]`));
  }
  assert.match(source, /loginView:\s*LoginView/);
  assert.match(source, /activateView:\s*ActivateView/);
  assert.match(source, /projectLobbyView:\s*ProjectLobbyView/);
  assert.match(source, /projectOverviewView:\s*ProjectOverviewView/);
  assert.match(source, /projectTeamView:\s*ProjectTeamView/);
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

test('BIM V1A wires project files, model list, immutable model detail and owner business routes', () => {
  const routeSource = readFileSync(new URL('./routes.ts', import.meta.url), 'utf8');
  const productionSource = readFileSync(new URL('./index.ts', import.meta.url), 'utf8');

  for (const [path, name] of [
    ['/p/:projectId/files', 'project-files'],
    ['/p/:projectId/models', 'project-models'],
    ['/p/:projectId/models/:modelId', 'project-model-detail'],
    ['/p/:projectId/business', 'project-business']
  ]) {
    assert.match(routeSource, new RegExp(`path:\\s*['"]${path.replaceAll('/', '\\/')}['"]`));
    assert.match(routeSource, new RegExp(`name:\\s*['"]${name}['"]`));
  }

  for (const viewName of [
    'ProjectFilesView',
    'ProjectModelsView',
    'ProjectModelDetailView',
    'ProjectBusinessView'
  ]) {
    assert.match(productionSource, new RegExp(`import ${viewName} from ['"]@/views/${viewName}\\.vue['"]`));
  }
  assert.match(routeSource, /path:\s*['"]\/p\/:projectId\/bim['"]/);
});
