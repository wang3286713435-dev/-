<template>
  <div class="lobby-page">
    <header class="lobby-header">
      <div class="lobby-brand">
        <ZhuoyuBrandMark class="brand-mark--small" />
        <span><small>卓羽智能</small><strong>项目协同</strong></span>
      </div>
      <button class="text-button" type="button" :disabled="loggingOut" @click="logout">
        {{ loggingOut ? '正在退出…' : '退出登录' }}
      </button>
    </header>

    <main class="lobby-main">
      <header class="page-heading page-heading--lobby">
        <div>
          <p class="eyebrow">项目大厅</p>
          <h1>选择要进入的项目</h1>
          <p>只展示当前账号已获授权的项目。进入后，该标签页将锁定到所选项目。</p>
        </div>
        <button class="secondary-button" type="button" :disabled="pageState === 'loading'" @click="loadProjects">刷新项目</button>
      </header>

      <section class="lobby-content" aria-live="polite" :aria-busy="pageState === 'loading'">
        <div v-if="pageState === 'loading'" class="project-list project-list--loading" role="status">
          <article v-for="index in 3" :key="index" class="project-row project-row--skeleton"><span /><span /><span /></article>
          <p class="sr-only">正在读取项目列表…</p>
        </div>

        <div v-else-if="pageState === 'error'" class="inline-state inline-state--bordered">
          <h2>项目列表加载失败</h2>
          <p>{{ errorMessage }}</p>
          <button class="primary-button" type="button" @click="loadProjects">重新加载</button>
        </div>

        <div v-else-if="projects.length === 0" class="inline-state inline-state--bordered">
          <h2>暂无可访问项目</h2>
          <p>当项目负责人为你添加成员或邀请后，项目会出现在这里。</p>
          <button class="secondary-button" type="button" @click="loadProjects">重新检查</button>
        </div>

        <ul v-else class="project-list" aria-label="已授权项目">
          <li v-for="project in projects" :key="project.projectId">
            <article class="project-row">
              <div class="project-row__identity">
                <span class="project-monogram" aria-hidden="true">{{ project.projectName.slice(0, 1) }}</span>
                <div>
                  <p v-if="project.projectCode">{{ project.projectCode }}</p>
                  <h2>{{ project.projectName }}</h2>
                </div>
              </div>
              <div class="project-row__roles">
                <span v-for="role in project.roleNames" :key="role">{{ role }}</span>
                <span v-if="project.roleNames.length === 0">项目成员</span>
              </div>
              <button
                class="primary-button"
                type="button"
                :disabled="enteringProjectId !== null"
                :aria-label="`进入项目：${project.projectName}`"
                @click="enterProject(project.projectId)"
              >
                {{ enteringProjectId === project.projectId ? '正在进入…' : '进入项目' }}
              </button>
            </article>
          </li>
        </ul>

        <p v-if="enterError" class="form-message form-message--error lobby-enter-error" role="alert">{{ enterError }}</p>
      </section>
    </main>
  </div>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue';
import { useRouter } from 'vue-router';

import { friendlyCollaborationError } from '@/api/collaboration';
import { logoutCollaboration } from '@/api/auth';
import { enterCollaborationProject, listMyCollaborationProjects } from '@/api/projects';
import ZhuoyuBrandMark from '@/components/ZhuoyuBrandMark.vue';
import { normalizeProjectTargetPath } from '@/lib/launch';
import { clearActiveProjectSession, saveProjectSession } from '@/lib/session';
import type { CollaborationProjectSummary } from '@/types/collaboration';

const router = useRouter();
const pageState = ref<'loading' | 'ready' | 'error'>('loading');
const projects = ref<CollaborationProjectSummary[]>([]);
const errorMessage = ref('');
const enterError = ref('');
const enteringProjectId = ref<number | null>(null);
const loggingOut = ref(false);

onMounted(loadProjects);

async function loadProjects() {
  pageState.value = 'loading';
  errorMessage.value = '';
  enterError.value = '';
  try {
    projects.value = await listMyCollaborationProjects();
    pageState.value = 'ready';
  } catch (error) {
    projects.value = [];
    pageState.value = 'error';
    errorMessage.value = friendlyCollaborationError(error);
  }
}

async function enterProject(projectId: number) {
  if (enteringProjectId.value !== null) return;
  enteringProjectId.value = projectId;
  enterError.value = '';
  try {
    const workspace = await enterCollaborationProject(projectId);
    if (workspace.projectId !== projectId) {
      throw new Error('服务返回的项目与当前选择不一致。');
    }
    saveProjectSession(window.sessionStorage, workspace);
    await router.push(normalizeProjectTargetPath(workspace.targetPath, projectId));
  } catch (error) {
    enterError.value = friendlyCollaborationError(error);
  } finally {
    enteringProjectId.value = null;
  }
}

async function logout() {
  if (loggingOut.value) return;
  loggingOut.value = true;
  enterError.value = '';
  try {
    await logoutCollaboration();
    clearActiveProjectSession(window.sessionStorage);
    await router.replace('/login');
  } catch (error) {
    enterError.value = `退出失败：${friendlyCollaborationError(error)}`;
  } finally {
    loggingOut.value = false;
  }
}
</script>
