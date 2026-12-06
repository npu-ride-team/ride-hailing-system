<script setup lang="ts">
import { ref } from 'vue';
import { useRouter, useRoute } from 'vue-router';
import { RhButton, toast } from '@rh/ui-mobile';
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
  <div class="login">
    <header class="login__head">
      <h1>司机端</h1>
      <p class="muted">使用统一账号登录，订单、计价与实时链路共用一套后端</p>
    </header>

    <div class="form">
      <label class="field">
        <span>司机账号</span>
        <input v-model="username" autocomplete="username" placeholder="3–40 位字母、数字或下划线" />
      </label>
      <label class="field">
        <span>密码</span>
        <input v-model="password" type="password" autocomplete="current-password" placeholder="至少 8 位" />
      </label>
      <RhButton :loading="busy" @click="login">登录并进入工作台</RhButton>
      <button class="register" :disabled="busy" @click="registerAndEnter">注册新司机并进入</button>
      <p class="hint">
        本地演示会自动把新司机标记为审核通过。生产环境关闭
        <code>RH_DEMO_ENABLED</code> 后必须走管理端审核。
      </p>
    </div>
  </div>
</template>

<style scoped>
.login {
  min-height: 100%;
  padding: var(--rh-space-6) var(--rh-space-4) calc(var(--rh-space-6) + var(--rh-safe-bottom));
  display: flex;
  flex-direction: column;
  gap: var(--rh-space-5);
  background: linear-gradient(180deg, var(--rh-primary-weak), var(--rh-bg-page) 40%);
}
.login__head h1 {
  margin: 0;
  font-size: var(--rh-font-display);
}
.login__head p {
  margin: 6px 0 0;
}
.form {
  display: flex;
  flex-direction: column;
  gap: var(--rh-space-3);
}
.field {
  display: flex;
  flex-direction: column;
  gap: 6px;
  font-size: var(--rh-font-caption);
  color: var(--rh-text-2);
}
.field input {
  height: 44px;
  border: 1px solid var(--rh-line);
  border-radius: var(--rh-radius-m);
  padding: 0 var(--rh-space-3);
  background: #fff;
  outline: none;
}
.field input:focus {
  border-color: var(--rh-primary);
}
.register {
  height: 44px;
  border: 1px solid var(--rh-primary);
  border-radius: var(--rh-radius-m);
  color: var(--rh-primary);
  background: #fff;
  font-weight: 600;
}
.hint {
  margin: 0;
  font-size: var(--rh-font-caption);
  color: var(--rh-text-2);
  line-height: 1.6;
}
code {
  padding: 1px 4px;
  border-radius: 4px;
  background: var(--rh-bg-page);
}
</style>
