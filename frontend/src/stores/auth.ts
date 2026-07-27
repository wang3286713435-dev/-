import { computed, ref } from 'vue';
import { defineStore } from 'pinia';

import { readSession, writeSession, type SessionTokens } from '@/app/session';
import { fetchCurrentUser, login, logout, switchProject } from '@/modules/auth/api/auth';
import type { CurrentUser } from '@/modules/core/api/types';

export const useAuthStore = defineStore('auth', () => {
  const session = ref<SessionTokens | null>(readSession());
  const currentUser = ref<CurrentUser | null>(null);
  const bootstrapped = ref(false);
  const profileBootstrapPending = ref(false);
  const hermesContextVersion = ref(0);
  let hydrated = false;
  let authGeneration = 0;
  let profileBootstrapPromise: Promise<CurrentUser | null> | null = null;

  const isAuthenticated = computed(() => Boolean(session.value?.accessToken));
  const currentProjectId = computed(() => currentUser.value?.currentProject?.id ?? session.value?.currentProjectId ?? null);

  function saveSession(nextSession: SessionTokens | null) {
    session.value = nextSession;
    writeSession(nextSession);
  }

  async function signIn(username: string, password: string) {
    const tokenResponse = await login({ username, password });
    authGeneration += 1;
    profileBootstrapPromise = null;
    profileBootstrapPending.value = false;
    currentUser.value = null;
    bootstrapped.value = false;
    saveSession({
      accessToken: tokenResponse.accessToken,
      refreshToken: tokenResponse.refreshToken,
      currentProjectId: tokenResponse.currentProjectId
    });
    return tokenResponse;
  }

  function beginProfileBootstrap() {
    if (currentUser.value) return Promise.resolve(currentUser.value);
    if (!session.value?.accessToken) {
      currentUser.value = null;
      bootstrapped.value = true;
      return Promise.resolve(null);
    }
    if (profileBootstrapPromise) return profileBootstrapPromise;

    const generation = authGeneration;
    profileBootstrapPending.value = true;
    profileBootstrapPromise = fetchAndApplyCurrentUser(generation).finally(() => {
      if (generation === authGeneration) {
        profileBootstrapPending.value = false;
        bootstrapped.value = true;
      }
      profileBootstrapPromise = null;
    });
    return profileBootstrapPromise;
  }

  async function fetchAndApplyCurrentUser(generation: number) {
    const user = await fetchCurrentUser();
    if (generation !== authGeneration || !session.value?.accessToken) return null;
    currentUser.value = user;
    saveSession({
      accessToken: session.value.accessToken,
      refreshToken: session.value.refreshToken,
      currentProjectId: user.currentProject?.id ?? null
    });
    bootstrapped.value = true;
    return user;
  }

  async function loadCurrentUser() {
    return beginProfileBootstrap();
  }

  async function changeProject(projectId: number) {
    const tokenResponse = await switchProject(projectId);
    saveSession({
      accessToken: tokenResponse.accessToken,
      refreshToken: tokenResponse.refreshToken,
      currentProjectId: tokenResponse.currentProjectId
    });
    authGeneration += 1;
    profileBootstrapPromise = null;
    profileBootstrapPending.value = false;
    currentUser.value = null;
    bootstrapped.value = false;
    invalidateHermesContext(projectId);
    return loadCurrentUser();
  }

  async function signOut() {
    try {
      if (session.value?.accessToken) {
        await logout();
      }
    } finally {
      reset();
    }
  }

  function reset() {
    authGeneration += 1;
    profileBootstrapPromise = null;
    profileBootstrapPending.value = false;
    saveSession(null);
    currentUser.value = null;
    bootstrapped.value = true;
  }

  function hydrate() {
    if (hydrated) return;
    session.value = readSession();
    bootstrapped.value = !session.value?.accessToken;
    hydrated = true;
  }

  function invalidateHermesContext(projectId: number | null) {
    hermesContextVersion.value += 1;
    if (typeof window !== 'undefined') {
      window.dispatchEvent(new CustomEvent('hermes-context-invalidated', {
        detail: {
          projectId,
          reason: 'project_switch'
        }
      }));
    }
  }

  return {
    session,
    currentUser,
    bootstrapped,
    profileBootstrapPending,
    hermesContextVersion,
    isAuthenticated,
    currentProjectId,
    hydrate,
    signIn,
    beginProfileBootstrap,
    loadCurrentUser,
    changeProject,
    signOut,
    reset
  };
});
