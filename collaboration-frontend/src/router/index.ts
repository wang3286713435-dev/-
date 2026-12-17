import { createRouter, createWebHistory } from 'vue-router';

import LaunchView from '@/views/LaunchView.vue';
import { buildCollaborationRoutes } from './routes';

const LoginView = () => import('@/views/LoginView.vue');
const ProjectLobbyView = () => import('@/views/ProjectLobbyView.vue');
const ProjectFilesView = () => import('@/views/ProjectFilesView.vue');
const ProjectFileTransferView = () => import('@/views/ProjectFileTransferView.vue');
const ProjectFileModelPreviewView = () => import('@/views/ProjectFileModelPreviewView.vue');
const ProjectMessagesView = () => import('@/views/ProjectMessagesView.vue');
const FixedModelViewerView = () => import('@/views/FixedModelViewerView.vue');
const ProjectModelsView = () => import('@/views/ProjectModelsView.vue');
const ProjectTeamView = () => import('@/views/ProjectTeamView.vue');
const SharedBimViewerView = () => import('@/views/SharedBimViewerView.vue');

export const router = createRouter({
  history: createWebHistory(),
  routes: buildCollaborationRoutes({
    loginView: LoginView,
    projectLobbyView: ProjectLobbyView,
    launchView: LaunchView,
    projectFilesView: ProjectFilesView,
    projectFileTransferView: ProjectFileTransferView,
    projectFileModelPreviewView: ProjectFileModelPreviewView,
    projectTeamView: ProjectTeamView,
    projectMessagesView: ProjectMessagesView,
    projectModelsView: ProjectModelsView,
    fixedModelViewerView: FixedModelViewerView,
    sharedBimViewerView: SharedBimViewerView
  }, {
    bimLwV2ViewerEnabled:
      import.meta.env.VITE_ENABLE_BIM_LW_V2_VIEWER === 'true'
  }),
  scrollBehavior: () => ({ top: 0 })
});
