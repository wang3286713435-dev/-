<template>
  <main ref="pageRef" class="auth-page">
    <div class="apple-ambient-orb apple-ambient-orb--primary" aria-hidden="true" />
    <div class="apple-ambient-orb apple-ambient-orb--secondary" aria-hidden="true" />
    <section ref="introRef" class="auth-intro" aria-labelledby="product-name">
      <ZhuoyuBrandMark />
      <p class="eyebrow">卓羽智能</p>
      <h1 id="product-name">卓羽项目协同</h1>
      <p>围绕一个项目协同处理模型、团队与交付事项。进入项目后，工作区会始终锁定当前项目。</p>
      <dl class="auth-principles">
        <div><dt>项目隔离</dt><dd>每个标签页只保留一个项目会话</dd></div>
        <div><dt>真实资产</dt><dd>文件与 BIM 继续由项目管理平台统一管理</dd></div>
      </dl>
    </section>

    <section ref="panelRef" class="auth-panel" aria-labelledby="login-title">
      <div class="auth-panel__heading">
        <p class="eyebrow">协同账号</p>
        <h2 id="login-title">登录项目大厅</h2>
        <p>内部员工使用与项目管理平台相同的公司账号。</p>
      </div>

      <form v-if="!loggedIn" class="form-stack" :aria-busy="submitting" @submit.prevent="submitLogin">
        <div class="field-group">
          <label for="login-name">账号或手机号</label>
          <input
            id="login-name"
            v-model.trim="loginName"
            name="username"
            type="text"
            autocomplete="username"
            inputmode="text"
            :aria-invalid="Boolean(errorMessage)"
            aria-describedby="login-error"
            :disabled="submitting"
            required
          />
        </div>

        <div class="field-group">
          <label for="login-password">密码</label>
          <input
            id="login-password"
            v-model="password"
            name="password"
            type="password"
            autocomplete="current-password"
            :aria-invalid="Boolean(errorMessage)"
            aria-describedby="login-error"
            :disabled="submitting"
            required
          />
        </div>

        <p id="login-error" class="form-message form-message--error" role="alert" aria-live="assertive">
          {{ errorMessage }}
        </p>

        <button class="primary-button primary-button--wide" type="submit" :disabled="submitting">
          {{ submitting ? '正在登录…' : '登录' }}
        </button>
      </form>

      <div v-else class="form-stack" :aria-busy="submitting" aria-live="polite">
        <p v-if="submitting" role="status">已登录，正在恢复项目…</p>
        <template v-else>
          <p>已登录，原项目暂时无法进入。</p>
          <p class="form-message form-message--error" role="alert">{{ errorMessage }}</p>
          <button class="primary-button primary-button--wide" type="button" @click="goToLobby">进入项目大厅</button>
        </template>
      </div>

      <p class="auth-footnote">无法登录？请联系公司管理员检查账号状态和项目权限。</p>
    </section>
  </main>
</template>

<script setup lang="ts">
import { onBeforeUnmount, onMounted, onUnmounted, ref } from 'vue';
import { useRoute, useRouter } from 'vue-router';

import { passwordLogin } from '@/api/auth';
import { friendlyCollaborationError } from '@/api/collaboration';
import { enterCollaborationProject } from '@/api/projects';
import ZhuoyuBrandMark from '@/components/ZhuoyuBrandMark.vue';
import {
  animateAmbientOrbs,
  animateGlassReveal,
  bindTactilePress,
  createMotionScope
} from '@/lib/apple-motion';
import { prepareCollaborationLoginReturn } from '@/lib/collaboration-login-recovery';
import { clearActiveProjectSession, saveProjectSession } from '@/lib/session';

const router = useRouter();
const route = useRoute();
const pageRef = ref<HTMLElement | null>(null);
const introRef = ref<HTMLElement | null>(null);
const panelRef = ref<HTMLElement | null>(null);
const motionScope = createMotionScope(() => pageRef.value);
let stopOrbs: (() => void) | null = null;
let stopGlassReveal: (() => void) | null = null;
let stopTactilePress: (() => void) | null = null;
const loginName = ref('');
const password = ref('');
const submitting = ref(false);
const errorMessage = ref('');
const loggedIn = ref(false);
let loginRequestVersion = 0;

onMounted(() => {
  motionScope.run((gsap) => {
    const items = introRef.value?.children;
    if (items?.length) {
      gsap.from(Array.from(items), {
        y: 18,
        opacity: 0,
        duration: 0.56,
        stagger: 0.06,
        ease: 'expo.out',
        clearProps: 'transform,opacity'
      });
    }
  });
  stopGlassReveal = animateGlassReveal(panelRef.value);
  stopOrbs = animateAmbientOrbs(pageRef.value, '.apple-ambient-orb');
  stopTactilePress = bindTactilePress(pageRef.value);
});

onBeforeUnmount(() => {
  motionScope.revert();
  stopGlassReveal?.();
  stopOrbs?.();
  stopTactilePress?.();
  stopGlassReveal = null;
  stopOrbs = null;
  stopTactilePress = null;
});

onUnmounted(() => { loginRequestVersion += 1; });

async function submitLogin() {
  if (submitting.value) return;
  const requestVersion = ++loginRequestVersion;
  const returnTo = route.query.returnTo;
  errorMessage.value = '';
  submitting.value = true;
  try {
    await passwordLogin({ loginName: loginName.value, password: password.value });
    if (requestVersion !== loginRequestVersion) return;
    password.value = '';
    loggedIn.value = true;
    clearActiveProjectSession(window.sessionStorage);
    const prepared = await prepareCollaborationLoginReturn(returnTo, enterCollaborationProject);
    if (requestVersion !== loginRequestVersion) return;
    if (!prepared.ok) {
      errorMessage.value = friendlyCollaborationError(prepared.error.cause);
      return;
    }
    if (prepared.value.workspace) saveProjectSession(window.sessionStorage, prepared.value.workspace);
    const navigationFailure = await router.replace(prepared.value.path);
    if (navigationFailure && requestVersion === loginRequestVersion) {
      errorMessage.value = '页面暂未切换，请进入项目大厅重试。';
    }
  } catch (error) {
    if (requestVersion !== loginRequestVersion) return;
    password.value = '';
    errorMessage.value = friendlyCollaborationError(error);
  } finally {
    if (requestVersion === loginRequestVersion) submitting.value = false;
  }
}

async function goToLobby() {
  try {
    await router.replace('/projects');
  } catch (error) {
    errorMessage.value = friendlyCollaborationError(error);
  }
}
</script>
