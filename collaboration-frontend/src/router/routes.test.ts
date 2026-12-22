import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import { createMemoryHistory, createRouter } from 'vue-router';

import { buildCollaborationRoutes } from './routes';

const stubView = (name: string) => ({ name });

function makeBaseComponents() {
  return {
    loginView: stubView('LoginView'),
    projectLobbyView: stubView('ProjectLobbyView'),
    launchView: stubView('LaunchView'),
    projectFilesView: stubView('ProjectFilesView'),
    projectFileTransferView: stubView('ProjectFileTransferView'),
    projectFileModelPreviewView: stubView('ProjectFileModelPreviewView'),
    projectTeamView: stubView('ProjectTeamView'),
    projectMessagesView: stubView('ProjectMessagesView'),
    projectModelsView: stubView('ProjectModelsView'),
    fixedModelViewerView: stubView('FixedModelViewerView'),
    sharedBimViewerView: stubView('SharedBimViewerView')
  };
}

test('all project workspace menus share one resident transfer owner', () => {
  const components = makeBaseComponents();
  const router = createRouter({
    history: createMemoryHistory(),
    routes: buildCollaborationRoutes(components, { bimLwV2ViewerEnabled: true })
  });
  const files = router.resolve('/p/505/files');
  const preview = router.resolve({ name: 'project-file-model-preview', params: { projectId: 505, fileId: 'f-1' } });
  const models = router.resolve('/p/505/models');
  const fixedViewer = router.resolve('/p/505/models/12/viewer/34');
  const team = router.resolve('/p/505/team');
  const messages = router.resolve('/p/505/messages');
  assert.equal(files.name, 'project-files');
  assert.equal(preview.path, '/p/505/files/f-1/model-preview');
  assert.equal(models.name, 'project-models');
  assert.equal(fixedViewer.name, 'project-model-shared-viewer');
  assert.equal(team.name, 'project-team');
  assert.equal(messages.name, 'project-messages');
  assert.equal(files.matched[0]?.components?.default, components.projectFileTransferView);
  for (const sibling of [preview, models, fixedViewer, team, messages]) {
    assert.equal(sibling.matched[0], files.matched[0]);
  }
  assert.ok(!router.resolve('/public/model-preview').matched.includes(files.matched[0]!));
  assert.ok(!router.resolve('/projects').matched.includes(files.matched[0]!));
});

test('keeps the published mobile, public and fixed-revision viewer routes available', () => {
  const components = makeBaseComponents();
  const routes = buildCollaborationRoutes(components, { bimLwV2ViewerEnabled: true });
  for (const path of ['/viewer/mobile', '/public/model-preview']) {
    assert.equal(routes.find((route) => route.path === path)?.component, components.sharedBimViewerView);
  }
  const projectRoute = routes.find((route) => route.path === '/p/:projectId');
  assert.equal(
    projectRoute?.children?.find((route) => route.path === 'models/:modelId/viewer/:revisionId')?.component,
    components.fixedModelViewerView
  );
});

test('overview and unknown project subpaths redirect to project files and retired routes are absent', async () => {
  const components = makeBaseComponents();
  const router = createRouter({
    history: createMemoryHistory(),
    routes: buildCollaborationRoutes(components, { bimLwV2ViewerEnabled: false })
  });

  await router.push('/');
  assert.equal(router.currentRoute.value.path, '/login');
  assert.equal(router.currentRoute.value.redirectedFrom?.path, '/');

  await router.push('/p/503/overview');
  assert.equal(router.currentRoute.value.name, 'project-files');
  assert.equal(router.currentRoute.value.path, '/p/503/files');

  await router.push('/p/503/unknown-tab');
  assert.equal(router.currentRoute.value.name, 'project-files');
  assert.equal(router.currentRoute.value.path, '/p/503/files');

  assert.equal(router.resolve('/p/503/team').name, 'project-team');
  assert.equal(router.resolve('/p/503/messages').name, 'project-messages');

  const routes = buildCollaborationRoutes(components, { bimLwV2ViewerEnabled: false });
  const projectRoute = routes.find((route) => route.path === '/p/:projectId');
  const registeredPaths = new Set([
    ...routes.map((route) => route.path),
    ...(projectRoute?.children ?? []).map((child) => `/p/:projectId/${child.path}`)
  ]);
  for (const retiredPath of [
    '/activate',
    '/wecom-entry',
    '/wecom-error',
    '/p/:projectId/resources',
    '/p/:projectId/models',
    '/p/:projectId/models/:modelId',
    '/p/:projectId/business',
    '/p/:projectId/bim'
  ]) {
    assert.equal(registeredPaths.has(retiredPath), false, `retired path ${retiredPath} must not exist`);
  }
});

test('navigation registry stays flat with files, models, team and messages', () => {
  const navigation = readFileSync(
    new URL('../components/workspace-navigation.ts', import.meta.url),
    'utf8'
  );
  assert.match(navigation, /project-files/);
  assert.match(navigation, /FILE:VIEW:PROJECT/);
  assert.match(navigation, /project-models/);
  assert.match(navigation, /BIM:VIEW:PROJECT/);
  assert.doesNotMatch(navigation, /project-overview|project-resources|project-bim/);
});

test('V2 Viewer flag registers model routes and file model preview route', () => {
  const components = makeBaseComponents();
  const routes = buildCollaborationRoutes(components, { bimLwV2ViewerEnabled: true });
  const projectRoute = routes.find((route) => route.path === '/p/:projectId');
  assert.equal(
    projectRoute?.children?.find((child) => child.name === 'project-models')?.component,
    components.projectModelsView
  );
  assert.equal(
    projectRoute?.children?.find((child) => child.name === 'project-file-model-preview')?.component,
    components.projectFileModelPreviewView
  );
});
