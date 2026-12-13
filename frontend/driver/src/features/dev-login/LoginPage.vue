<script setup lang="ts">
import { ref } from 'vue';
import { useRouter, useRoute } from 'vue-router';
import { RhButton, RhIcon, toast } from '@rh/ui-mobile';
import { http } from '@rh/api';
import { useSession } from '../../stores/session';

/**
 * 司机登录。统一后端沿用 A 的账号体系，不再接受任意 D001 假身份。
 * “注册并进入”会创建司机账号并调用仅本地演示开启的审核入口。
 */
const router = useRouter();
const route = useRoute();
const session = useSession();
const username = ref('');
const password = ref('');
const busy = ref(false);
const visible = ref(false);

async function login() {
  await authenticate(false);
}

async function registerAndEnter() {
  await authenticate(true);
}

async function authenticate(register: boolean) {
  if (!username.value.trim() || password.value.length < 8) {
    toast('请输入账号，密码至少 8 位', 'error');
    return;
  }
  busy.value = true;
  try {
    if (register) {
      await http.post('/api/auth/register', {
        username: username.value.trim(),
        password: password.value,
        role: 'DRIVER',
      });
    }
    const response = await http.post('/api/auth/login', {
      username: username.value.trim(),
      password: password.value,
    });
    const data = response.data as { token: string; user: { id: number; role: string } };
    session.signIn(String(data.user.id), data.token, 'DRIVER');

    if (register) {
      try {
        await http.post('/api/integration/demo-driver');
      } catch {
        toast('账号已创建，但演示审核未开启；请让管理员审核后再出车', 'info', 5000);
      }
    }

    const redirect = typeof route.query.redirect === 'string' ? route.query.redirect : '/workbench';
    toast('登录成功', 'success');
    void router.replace(redirect);
  } catch (error: any) {
    toast(error?.response?.data?.message ?? error?.message ?? '登录失败', 'error');
  } finally {
    busy.value = false;
  }
}
</script>

<template>
  <main class="login">
    <section>
      <header><span class="xj-brand">行间</span><span class="terminal">司机端</span></header>
      <div class="scene" />
      <form @submit.prevent="login">
        <h1>司机登录</h1>
        <label>
          司机账号
          <input v-model="username" autocomplete="username" placeholder="3–40 位字母、数字或下划线" />
        </label>
        <label>
          密码
          <input v-model="password" :type="visible ? 'text' : 'password'" autocomplete="current-password" placeholder="至少 8 位" />
          <button type="button" class="eye" :aria-label="visible ? '隐藏密码' : '显示密码'" @click="visible = !visible">
            <RhIcon :name="visible ? 'hidden' : 'eye'" />
          </button>
        </label>
        <RhButton :loading="busy">登录并进入工作台 <RhIcon name="arrow" /></RhButton>
        <button type="button" class="register" :disabled="busy" @click="registerAndEnter">注册新司机并进入</button>
        <p class="muted">出车前需通过资质审核，本地演示可开启自动审核。</p>
      </form>
    </section>
  </main>
</template>

<style scoped>
.login { margin: auto; display: grid; place-items: center; }
section {
  width: min(100%, 1120px);
  display: grid;
  background: white;
  overflow: hidden;
}
header {
  display: flex;
  align-items: center;
  gap: 20px;
  height: 62px;
  padding: 0 24px;
  border-bottom: 1px solid var(--rh-line);
}
.terminal { font-size: 13px; color: var(--rh-text-2); padding-left: 16px; border-left: 1px solid var(--rh-line); }
.scene { background: 67% center / cover url('../../../../d/src/brand/xian.webp'); height: 46vw; }
form { display: flex; flex-direction: column; gap: 18px; padding: 24px 26px; }
h1 { margin: 0 0 4px; font-size: 19px; }
label { display: grid; gap: 8px; position: relative; font-size: 14px; }
input {
  min-width: 0;
  height: 46px;
  padding: 0 44px 0 14px;
  background: var(--rh-bg-page);
  color: var(--rh-text-1);
  border: 1px solid var(--rh-line);
  border-radius: 9px;
}
.eye { position: absolute; right: 0; bottom: 0; width: 44px; height: 46px; color: var(--rh-text-2); }
.register { color: var(--rh-primary-press); font-size: 14px; }
.muted { margin: 0; padding-top: 14px; border-top: 1px dashed var(--rh-line); font-size: 12px; line-height: 1.7; }
@media (max-width: 819px) {
  .login, section { min-height: 100%; }
  section { align-content: start; padding-bottom: var(--rh-safe-bottom); }
}
@media (min-width: 820px) {
  section {
    grid-template-columns: minmax(352px,39%) 1fr;
    border: 1px solid var(--rh-line);
    border-radius: 16px;
    box-shadow: var(--rh-shadow-card);
  }
  header { grid-column: span 2; padding: 0 34px; height: 68px; }
  form { grid-area: 2/1; padding: 32px 34px; }
  .scene { height: auto; }
}
</style>
