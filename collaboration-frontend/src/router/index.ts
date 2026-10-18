import { createRouter, createWebHistory } from 'vue-router';

import ActivateView from '@/views/ActivateView.vue';
import LaunchView from '@/views/LaunchView.vue';
import LoginView from '@/views/LoginView.vue';
import ProjectLobbyView from '@/views/ProjectLobbyView.vue';
import ProjectFilesView from '@/views/ProjectFilesView.vue';
import ProjectFileModelPreviewView from '@/views/ProjectFileModelPreviewView.vue';
import ProjectMessagesView from '@/views/ProjectMessagesView.vue';
import ProjectModelDetailView from '@/views/ProjectModelDetailView.vue';
import ProjectModelsView from '@/views/ProjectModelsView.vue';
import ProjectOverviewView from '@/views/ProjectOverviewView.vue';
import ProjectPendingFeatureView from '@/views/ProjectPendingFeatureView.vue';
import ProjectTeamView from '@/views/ProjectTeamView.vue';
import WeComEntryView from '@/views/WeComEntryView.vue';
import WeComErrorView from '@/views/WeComErrorView.vue';
import { buildCollaborationRoutes } from './routes';

export const router = createRouter({
  history: createWebHistory(),
  routes: buildCollaborationRoutes({
    loginView: LoginView,
    activateView: ActivateView,
    projectLobbyView: ProjectLobbyView,
    launchView: LaunchView,
    projectOverviewView: ProjectOverviewView,
    projectFilesView: ProjectFilesView,
    projectFileModelPreviewView: ProjectFileModelPreviewView,
    projectTeamView: ProjectTeamView,
    projectMessagesView: ProjectMessagesView,
    projectModelsView: ProjectModelsView,
    projectModelDetailView: ProjectModelDetailView,
    pendingFeatureView: ProjectPendingFeatureView,
    weComEntryView: WeComEntryView,
    weComErrorView: WeComErrorView
  }, {
    weComEnabled: import.meta.env.VITE_ENABLE_WECOM === 'true',
    externalMembersEnabled:
      import.meta.env.VITE_ENABLE_EXTERNAL_MEMBERS === 'true',
    bimLwV2ViewerEnabled:
      import.meta.env.VITE_ENABLE_BIM_LW_V2_VIEWER === 'true'
  }),
  scrollBehavior: () => ({ top: 0 })
});
