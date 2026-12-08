import { createRouter, createWebHistory } from 'vue-router';

import LaunchView from '@/views/LaunchView.vue';
import { buildCollaborationRoutes } from './routes';

const ActivateView = () => import('@/views/ActivateView.vue');
const LoginView = () => import('@/views/LoginView.vue');
const ProjectLobbyView = () => import('@/views/ProjectLobbyView.vue');
const ProjectFilesView = () => import('@/views/ProjectFilesView.vue');
const ProjectFileTransferView = () => import('@/views/ProjectFileTransferView.vue');
const ProjectFileModelPreviewView = () => import('@/views/ProjectFileModelPreviewView.vue');
const ProjectMessagesView = () => import('@/views/ProjectMessagesView.vue');
const ProjectModelDetailView = () => import('@/views/ProjectModelDetailView.vue');
const FixedModelViewerView = () => import('@/views/FixedModelViewerView.vue');
const ProjectModelsView = () => import('@/views/ProjectModelsView.vue');
const ProjectOverviewView = () => import('@/views/ProjectOverviewView.vue');
const ProjectPendingFeatureView = () => import('@/views/ProjectPendingFeatureView.vue');
const ProjectTeamView = () => import('@/views/ProjectTeamView.vue');
const WeComEntryView = () => import('@/views/WeComEntryView.vue');
const WeComErrorView = () => import('@/views/WeComErrorView.vue');
const SharedBimViewerView = () => import('@/views/SharedBimViewerView.vue');

export const router = createRouter({
  history: createWebHistory(),
  routes: buildCollaborationRoutes({
    loginView: LoginView,
    activateView: ActivateView,
    projectLobbyView: ProjectLobbyView,
    launchView: LaunchView,
    projectOverviewView: ProjectOverviewView,
    projectFilesView: ProjectFilesView,
    projectFileTransferView: ProjectFileTransferView,
    projectFileModelPreviewView: ProjectFileModelPreviewView,
    projectTeamView: ProjectTeamView,
    projectMessagesView: ProjectMessagesView,
    projectModelsView: ProjectModelsView,
    projectModelDetailView: ProjectModelDetailView,
    fixedModelViewerView: FixedModelViewerView,
    pendingFeatureView: ProjectPendingFeatureView,
    weComEntryView: WeComEntryView,
    weComErrorView: WeComErrorView,
    sharedBimViewerView: SharedBimViewerView
  }, {
    weComEnabled: import.meta.env.VITE_ENABLE_WECOM === 'true',
    externalMembersEnabled:
      import.meta.env.VITE_ENABLE_EXTERNAL_MEMBERS === 'true',
    bimLwV2ViewerEnabled:
      import.meta.env.VITE_ENABLE_BIM_LW_V2_VIEWER === 'true'
  }),
  scrollBehavior: () => ({ top: 0 })
});
