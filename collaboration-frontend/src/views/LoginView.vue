<template>
  <main class="auth-page">
    <section class="auth-intro" aria-labelledby="product-name">
      <ZhuoyuBrandMark />
      <p class="eyebrow">卓羽智能</p>
      <h1 id="product-name">卓羽项目协同</h1>
      <p>围绕一个项目协同处理模型、团队与交付事项。进入项目后，工作区会始终锁定当前项目。</p>
      <dl class="auth-principles">
        <div><dt>项目隔离</dt><dd>每个标签页只保留一个项目会话</dd></div>
        <div><dt>真实资产</dt><dd>文件与 BIM 继续由项目管理平台统一管理</dd></div>
      </dl>
    </section>

    <section class="auth-panel" aria-labelledby="login-title">
      <div class="auth-panel__heading">
        <p class="eyebrow">协同账号</p>
        <h2 id="login-title">登录项目大厅</h2>
        <p>内部员工使用公司账号，外部参建方使用已激活的邀请账号。</p>
      </div>

      <form class="form-stack" :aria-busy="submitting" @submit.prevent="submitLogin">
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

      <p class="auth-footnote">尚未拿到账号？请联系当前项目负责人发起邀请。</p>
    </section>
  </main>
</template>

<script setup lang="ts">
import { ref } from 'vue';
import { useRouter } from 'vue-router';

import { passwordLogin } from '@/api/auth';
import { friendlyCollaborationError } from '@/api/collaboration';
import ZhuoyuBrandMark from '@/components/ZhuoyuBrandMark.vue';
import { clearActiveProjectSession } from '@/lib/session';

const router = useRouter();
const loginName = ref('');
const password = ref('');
const submitting = ref(false);
const errorMessage = ref('');

async function submitLogin() {
  if (submitting.value) return;
  errorMessage.value = '';
  submitting.value = true;
  try {
    await passwordLogin({ loginName: loginName.value, password: password.value });
    password.value = '';
    clearActiveProjectSession(window.sessionStorage);
    await router.replace('/projects');
  } catch (error) {
    password.value = '';
    errorMessage.value = friendlyCollaborationError(error);
  } finally {
    submitting.value = false;
  }
}
</script>
