<template>
  <main class="auth-page auth-page--activation">
    <section class="auth-intro" aria-labelledby="activation-product-name">
      <ZhuoyuBrandMark />
      <p class="eyebrow">外部参建方入口</p>
      <h1 id="activation-product-name">加入卓羽项目协同</h1>
      <p>这是一次性项目邀请。激活后，账号只能访问项目负责人授权的协同空间。</p>
      <p class="security-note"><strong>安全提示：</strong>平台不会在地址栏保留邀请凭据，也不会通过本页修改公司账号。</p>
    </section>

    <section class="auth-panel" aria-labelledby="activation-title" :aria-busy="pageState === 'loading' || pageState === 'submitting'">
      <div class="auth-panel__heading">
        <p class="eyebrow">邀请激活</p>
        <h2 id="activation-title">{{ pageState === 'success' ? '账号已激活' : '确认你的项目身份' }}</h2>
      </div>

      <div v-if="pageState === 'loading'" class="content-skeleton" role="status">
        <span />
        <span />
        <p>正在校验邀请…</p>
      </div>

      <div v-else-if="pageState === 'error'" class="inline-state" role="alert">
        <h3>无法使用这份邀请</h3>
        <p>{{ errorMessage }}</p>
        <button v-if="activationId" class="secondary-button" type="button" @click="loadPreview">重新校验</button>
        <RouterLink v-else class="primary-button" to="/login">返回登录</RouterLink>
      </div>

      <div v-else-if="pageState === 'success'" class="inline-state inline-state--success" aria-live="polite">
        <h3>已加入{{ activatedProjectName }}</h3>
        <p>现在可以使用手机号和刚才确认的密码登录。</p>
        <RouterLink class="primary-button" to="/login">去登录</RouterLink>
      </div>

      <template v-else-if="preview">
        <dl class="invitation-summary">
          <div><dt>项目</dt><dd>{{ preview.projectName }}</dd></div>
          <div><dt>邀请身份</dt><dd>{{ preview.roleName }}</dd></div>
          <div v-if="preview.unitName"><dt>项目单位</dt><dd>{{ preview.unitName }}</dd></div>
          <div><dt>邀请手机</dt><dd>{{ preview.phoneMasked }}</dd></div>
        </dl>

        <form class="form-stack" :aria-busy="pageState === 'submitting'" @submit.prevent="submitActivation">
          <div class="field-group">
            <label for="activation-phone">邀请手机号</label>
            <input id="activation-phone" v-model.trim="phoneNumber" type="tel" inputmode="numeric" autocomplete="tel" required :disabled="pageState === 'submitting'" :aria-invalid="Boolean(errorMessage)" aria-describedby="activation-helper activation-error" />
            <p id="activation-helper" class="field-helper">需与项目负责人填写的号码一致。</p>
          </div>
          <div class="field-group">
            <label for="activation-name">展示姓名</label>
            <input id="activation-name" v-model.trim="displayName" type="text" autocomplete="name" required :disabled="pageState === 'submitting'" :aria-invalid="Boolean(errorMessage)" aria-describedby="activation-error" />
          </div>
          <div class="field-group">
            <label for="activation-password">设置或验证密码</label>
            <input id="activation-password" v-model="password" type="password" autocomplete="new-password" minlength="8" required :disabled="pageState === 'submitting'" :aria-invalid="Boolean(errorMessage)" aria-describedby="activation-password-helper activation-error" />
            <p id="activation-password-helper" class="field-helper">新账号至少 8 位；如手机号已激活，请输入原密码。</p>
          </div>
          <div class="field-group">
            <label for="activation-password-confirm">再次输入密码</label>
            <input id="activation-password-confirm" v-model="passwordConfirm" type="password" autocomplete="new-password" minlength="8" required :disabled="pageState === 'submitting'" :aria-invalid="Boolean(errorMessage)" aria-describedby="activation-error" />
          </div>

          <p id="activation-error" class="form-message form-message--error" role="alert" aria-live="assertive">{{ errorMessage }}</p>
          <button class="primary-button primary-button--wide" type="submit" :disabled="pageState === 'submitting'">
            {{ pageState === 'submitting' ? '正在激活…' : '确认身份并激活' }}
          </button>
        </form>
      </template>
    </section>
  </main>
</template>

<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from 'vue';

import { activateWebInvitation, previewWebInvitation } from '@/api/auth';
import { friendlyCollaborationError } from '@/api/collaboration';
import ZhuoyuBrandMark from '@/components/ZhuoyuBrandMark.vue';
import { consumeActivationFragment } from '@/lib/fragment-secret';
import type { WebInvitationPreview } from '@/types/collaboration';

const pageState = ref<'loading' | 'ready' | 'submitting' | 'error' | 'success'>('loading');
const preview = ref<WebInvitationPreview | null>(null);
const phoneNumber = ref('');
const displayName = ref('');
const password = ref('');
const passwordConfirm = ref('');
const errorMessage = ref('');
const activatedProjectName = ref('');
let activationId: string | null = null;
let activationRevision = 0;

onMounted(() => {
  window.addEventListener('hashchange', consumeActivationFromLocation);
  consumeActivationFromLocation();
});

onBeforeUnmount(() => {
  window.removeEventListener('hashchange', consumeActivationFromLocation);
  resetActivationAttempt();
});

function consumeActivationFromLocation(): void {
  resetActivationAttempt();
  const consumed = consumeActivationFragment(window.location);
  window.history.replaceState(null, document.title, consumed.clearedUrl);
  activationId = consumed.activationId;
  if (!activationId) {
    pageState.value = 'error';
    errorMessage.value = '邀请凭据缺失或格式不正确，请联系项目负责人重新邀请。';
    return;
  }
  void loadPreview();
}

async function loadPreview(): Promise<void> {
  if (!activationId) return;
  const requestedActivationId = activationId;
  const requestedRevision = activationRevision;
  pageState.value = 'loading';
  errorMessage.value = '';
  try {
    const nextPreview = await previewWebInvitation(requestedActivationId);
    if (requestedRevision !== activationRevision || activationId !== requestedActivationId) return;
    preview.value = nextPreview;
    displayName.value = preview.value.inviteeName;
    pageState.value = 'ready';
  } catch (error) {
    if (requestedRevision !== activationRevision || activationId !== requestedActivationId) return;
    pageState.value = 'error';
    errorMessage.value = friendlyCollaborationError(error);
  }
}

async function submitActivation(): Promise<void> {
  if (!activationId || pageState.value === 'submitting') return;
  const requestedActivationId = activationId;
  const requestedRevision = activationRevision;
  errorMessage.value = '';
  if (password.value !== passwordConfirm.value) {
    errorMessage.value = '两次输入的密码不一致。';
    return;
  }
  pageState.value = 'submitting';
  try {
    const result = await activateWebInvitation({
      activationId: requestedActivationId,
      phoneNumber: phoneNumber.value,
      displayName: displayName.value,
      password: password.value
    });
    if (requestedRevision !== activationRevision || activationId !== requestedActivationId) return;
    activatedProjectName.value = result.projectName;
    clearSensitiveFields();
    pageState.value = 'success';
  } catch (error) {
    if (requestedRevision !== activationRevision || activationId !== requestedActivationId) return;
    clearPasswords();
    pageState.value = 'ready';
    errorMessage.value = friendlyCollaborationError(error);
  }
}

function resetActivationAttempt(): void {
  activationRevision += 1;
  clearSensitiveFields();
  displayName.value = '';
  errorMessage.value = '';
  activatedProjectName.value = '';
  pageState.value = 'loading';
}

function clearPasswords(): void {
  password.value = '';
  passwordConfirm.value = '';
}

function clearSensitiveFields(): void {
  activationId = null;
  preview.value = null;
  phoneNumber.value = '';
  displayName.value = '';
  clearPasswords();
}
</script>
