<template>
  <div ref="shellRef" class="login-shell">
    <div class="apple-ambient-bg" aria-hidden="true">
      <span class="apple-ambient-orb apple-ambient-orb--sky"></span>
      <span class="apple-ambient-orb apple-ambient-orb--mist"></span>
      <span class="apple-ambient-orb apple-ambient-orb--pearl"></span>
    </div>
    <section ref="panelRef" class="login-panel zy-glass">
      <div class="login-brand login-stagger">
        <div class="login-brand__head">
          <ZhuoyuBrandMark class="login-brand__logo" />
          <div class="login-brand__identity">
            <span class="login-brand__eyebrow">卓羽数据中台</span>
            <h1>卓羽智能</h1>
          </div>
        </div>
        <p>公司级项目总控台 · 统一管理 NAS 接入、数据治理与协同调度</p>
      </div>

      <p class="login-notice login-stagger">请使用管理员下发的手机号或用户名登录。</p>

      <el-form
        :model="form"
        :rules="rules"
        label-position="top"
        class="login-form login-stagger"
        @submit.prevent="handleSubmit"
      >
        <el-form-item label="手机号 / 用户名" prop="username">
          <el-input v-model="form.username" size="large" placeholder="请输入手机号或用户名" />
        </el-form-item>
        <el-form-item label="密码" prop="password">
          <el-input
            v-model="form.password"
            size="large"
            type="password"
            show-password
            placeholder="请输入密码"
            @keyup.enter="handleSubmit"
          />
        </el-form-item>
        <el-button
          type="primary"
          size="large"
          class="login-form__submit"
          :loading="submitting"
          @click="handleSubmit"
        >
          登录
        </el-button>
      </el-form>

      <div class="login-helper login-stagger">
        <span>还没有账号？</span>
        <el-button text type="primary" @click="router.push({ name: 'register' })">账号注册</el-button>
      </div>
    </section>
  </div>
</template>

<script setup lang="ts">
import { onBeforeUnmount, onMounted, reactive, ref } from 'vue';
import { ElMessage } from 'element-plus';
import { useRoute, useRouter } from 'vue-router';

import ZhuoyuBrandMark from '@/modules/core/components/ZhuoyuBrandMark.vue';
import {
  animateAmbientOrbs,
  animateAppleEntrance,
  animateGlassCardReveal,
  attachApplePressFeedback
} from '@/modules/core/motion/appleMotion';
import { useAuthStore } from '@/stores/auth';

const authStore = useAuthStore();
const route = useRoute();
const router = useRouter();
const submitting = ref(false);
const shellRef = ref<HTMLElement | null>(null);
const panelRef = ref<HTMLElement | null>(null);
const motionCleanups: Array<() => void> = [];

onMounted(() => {
  if (route.query.fresh === '1' || route.query.fresh === 'true') {
    authStore.reset();
  }
  motionCleanups.push(
    animateAmbientOrbs(shellRef.value),
    animateGlassCardReveal(panelRef.value),
    animateAppleEntrance(panelRef.value, '.login-stagger', {
      stagger: 0.065,
      y: 12,
      scale: 0.99,
      duration: 0.48,
      delay: 0.1
    }),
    attachApplePressFeedback(panelRef.value, '.login-form__submit')
  );
});

onBeforeUnmount(() => {
  while (motionCleanups.length) {
    motionCleanups.pop()?.();
  }
});

const form = reactive({
  username: '',
  password: ''
});

const rules = {
  username: [{ required: true, message: '请输入手机号或用户名', trigger: 'blur' }],
  password: [{ required: true, message: '请输入密码', trigger: 'blur' }]
};

async function handleSubmit() {
  submitting.value = true;
  try {
    authStore.reset();
    await authStore.signIn(form.username, form.password);
    const profilePromise = authStore.beginProfileBootstrap();
    ElMessage.success('登录成功');
    await router.replace({ name: 'data-steward-catalog' });
    void profilePromise
      .then((user) => {
        if (user?.projects.length === 0) {
          return router.replace({ name: 'access-pending' });
        }
        return undefined;
      })
      .catch((error) => {
        authStore.reset();
        ElMessage.error(error instanceof Error ? error.message : '用户资料加载失败');
        return router.replace({ name: 'login' });
      });
  } catch (error) {
    const message = error instanceof Error ? error.message : '登录失败';
    ElMessage.error(message);
  } finally {
    submitting.value = false;
  }
}
</script>

<style scoped>
.login-notice {
  margin: 0;
  padding: 10px 14px;
  border-radius: 12px;
  background: rgba(0, 113, 227, 0.065);
  color: #424245;
  font-size: 13px;
  line-height: 1.5;
}
</style>
