import { computed, onScopeDispose, ref } from 'vue';
import { defineStore } from 'pinia';

import { runProjectSwitchSessionMutation } from '@/app/http';
import {
  advanceSessionGeneration,
  readSession,
  sameSessionIdentity,
  sessionAuthContext,
  sessionTokensFromResponse,
  subscribeSession,
  writeSession,
  type SessionTokens
} from '@/app/session';
import {
  fetchCurrentUser,
  login,
  logout,
  revokeAllSessions,
  switchProject
} from '@/modules/auth/api/auth';
import { changeCurrentUserPassword } from '@/modules/core/api/profile';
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

  const unsubscribeSession = subscribeSession((nextSession, source) => {
    const previousProjectId = session.value?.currentProjectId ?? null;
    const sessionWasActive = Boolean(session.value?.accessToken);
    session.value = nextSession;
    if (!nextSession && sessionWasActive) {
      authGeneration += 1;
      profileBootstrapPromise = null;
      profileBootstrapPending.value = false;
      currentUser.value = null;
      bootstrapped.value = true;
      return;
    }
    if (
      nextSession
      && (
        previousProjectId !== nextSession.currentProjectId
        || source === 'STORAGE'
      )
    ) {
      authGeneration += 1;
      profileBootstrapPromise = null;
      profileBootstrapPending.value = false;
      currentUser.value = null;
      bootstrapped.value = false;
      if (source === 'STORAGE') {
        invalidateHermesContext(nextSession.currentProjectId);
      }
    }
  });
  onScopeDispose(unsubscribeSession);

  const isAuthenticated = computed(() => Boolean(session.value?.accessToken));
  const currentProjectId = computed(() => currentUser.value?.currentProject?.id ?? session.value?.currentProjectId ?? null);

  function saveSession(nextSession: SessionTokens | null) {
    writeSession(nextSession);
  }

  async function signIn(username: string, password: string) {
    advanceSessionGeneration();
    const tokenResponse = await login({ username, password });
    authGeneration += 1;
    profileBootstrapPromise = null;
    profileBootstrapPending.value = false;
    currentUser.value = null;
    bootstrapped.value = false;
    saveSession(sessionTokensFromResponse(tokenResponse));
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
      accessTokenExpiresAt: session.value.accessTokenExpiresAt,
      refreshToken: session.value.refreshToken,
      refreshTokenExpiresAt: session.value.refreshTokenExpiresAt,
      currentProjectId: user.currentProject?.id ?? null
    });
    bootstrapped.value = true;
    return user;
  }

  async function loadCurrentUser() {
    return beginProfileBootstrap();
  }

  async function changeProject(projectId: number) {
    const queuedSession = session.value;
    const queuedIdentity = queuedSession
      ? sessionAuthContext(queuedSession)
      : null;
    if (!queuedSession?.refreshToken || !queuedIdentity) {
      throw new Error('登录上下文无效，请重新登录');
    }
    await runProjectSwitchSessionMutation(async () => {
      const currentSession = readSession();
      const currentIdentity = currentSession
        ? sessionAuthContext(currentSession)
        : null;
      if (!currentSession?.refreshToken || !sameSessionIdentity(
        queuedIdentity,
        currentIdentity
      )) {
        throw new Error('登录或项目上下文已变更，请重新发起项目切换');
      }
      advanceSessionGeneration();
      const switchResult = await switchProject(
        projectId,
        currentSession.refreshToken
      );
      const latestSession = readSession();
      if (
        !latestSession
        || latestSession.refreshToken !== switchResult.consumedRefreshToken
      ) {
        throw new Error('登录状态已变更，请重新登录');
      }
      saveSession(sessionTokensFromResponse(switchResult.session));
      authGeneration += 1;
      profileBootstrapPromise = null;
      profileBootstrapPending.value = false;
      currentUser.value = null;
      bootstrapped.value = false;
      invalidateHermesContext(projectId);
    });
    return loadCurrentUser();
  }

  async function signOut() {
    advanceSessionGeneration();
    try {
      if (session.value?.accessToken) {
        await logout();
      }
    } finally {
      reset();
    }
  }

  async function revokeEverySession() {
    advanceSessionGeneration();
    try {
      await revokeAllSessions();
    } finally {
      reset();
    }
  }

  async function changePassword(
    currentPassword: string,
    newPassword: string
  ) {
    advanceSessionGeneration();
    await changeCurrentUserPassword({ currentPassword, newPassword });
    reset();
  }

  function reset() {
    advanceSessionGeneration();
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
    revokeEverySession,
    changePassword,
    reset
  };
});
