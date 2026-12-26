<script setup lang="ts">
import { ref } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { RhButton, RhIcon, toast } from '@rh/ui-mobile';
import { http, humanize } from '@rh/api';
import { useSession } from '../stores/session';

/** 乘客登录/注册（B 的统一账号体系，角色 PASSENGER）。 */
const route = useRoute();
const router = useRouter();
const session = useSession();

const username = ref('');
const password = ref('');
const busy = ref(false);
const showPassword = ref(false);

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
        role: 'PASSENGER',
      });
    }
    const response = await http.post('/api/auth/login', {
      username: username.value.trim(),
      password: password.value,
    });
    const data = response.data as { token?: string; user?: { id: number; role: string }; message?: string };
    if (!data?.token || !data.user) {
      toast(data?.message ?? '登录失败，请重试', 'error');
      return;
    }
    if (data.user.role !== 'PASSENGER') {
      toast('该账号不是乘客账号，请使用乘客账号登录', 'error');
      return;
    }
    session.signIn(String(data.user.id), data.token);
    toast(register ? '注册成功，已登录' : '登录成功', 'success');
    const redirect =
      typeof route.query.redirect === 'string' && route.query.redirect.startsWith('/') ? route.query.redirect : '/';
    void router.replace(redirect);
  } catch (error) {
    toast(humanize(error), 'error');
  } finally {
    busy.value = false;
  }
}
</script>

<template>
  <main class="login">
    <section class="card">
      <header>
        <span class="xj-brand">行间</span>
        <span class="terminal">乘客端</span>
        <router-link class="back" to="/">返回叫车</router-link>
      </header>
      <div class="intro">
        <h1>乘客登录</h1>
        <p>登录后可呼叫车辆、查看司机位置与行程进度。</p>
      </div>
      <form @submit.prevent="authenticate(false)">
        <label
          >账号
          <input v-model="username" autocomplete="username" placeholder="3–40 位字母、数字或下划线" />
        </label>
        <label
          >密码
          <input
            v-model="password"
            :type="showPassword ? 'text' : 'password'"
            autocomplete="current-password"
            placeholder="至少 8 位"
          />
          <button
            type="button"
            class="eye"
            :aria-label="showPassword ? '隐藏密码' : '显示密码'"
            @click="showPassword = !showPassword"
          >
            <RhIcon :name="showPassword ? 'hidden' : 'eye'" />
          </button>
        </label>
        <RhButton :loading="busy">登录并叫车 <RhIcon name="arrow" /></RhButton>
        <button type="button" class="register" :disabled="busy" @click="authenticate(true)">注册新乘客并进入</button>
        <p class="muted">未登录也可以先在地图页查看路线与地址搜索。</p>
      </form>
    </section>
  </main>
</template>

<style scoped>
.login {
  min-height: 100%;
  display: grid;
  place-items: center;
  padding: 24px;
}
.card {
  width: min(100%, 480px);
  background: white;
  border: 1px solid var(--rh-line);
  border-radius: 18px;
  box-shadow: var(--rh-shadow-card);
  overflow: hidden;
}
header {
  display: flex;
  align-items: center;
  gap: 16px;
  height: 62px;
  padding: 0 24px;
  border-bottom: 1px solid var(--rh-line);
}
.terminal {
  font-size: 13px;
  color: var(--rh-text-2);
  padding-left: 16px;
  border-left: 1px solid var(--rh-line);
}
.back {
  margin-left: auto;
  font-size: 13px;
  color: var(--rh-text-2);
  text-decoration: none;
}
.intro {
  padding: 24px 26px 0;
}
h1 {
  margin: 0 0 6px;
  font-size: 20px;
}
.intro p {
  margin: 0;
  font-size: 13px;
  color: var(--rh-text-2);
}
form {
  display: flex;
  flex-direction: column;
  gap: 16px;
  padding: 20px 26px 26px;
}
label {
  display: grid;
  gap: 8px;
  position: relative;
  font-size: 14px;
}
input {
  min-width: 0;
  height: 46px;
  padding: 0 14px;
  background: var(--rh-bg-page);
  color: var(--rh-text-1);
  border: 1px solid var(--rh-line);
  border-radius: 9px;
}
label input {
  padding-right: 44px;
}
.eye {
  position: absolute;
  right: 0;
  bottom: 0;
  width: 44px;
  height: 46px;
  display: grid;
  place-items: center;
  color: var(--rh-text-2);
}
.register {
  color: var(--rh-primary-press);
  font-size: 14px;
}
.muted {
  margin: 0;
  padding-top: 14px;
  border-top: 1px dashed var(--rh-line);
  font-size: 12px;
  color: var(--rh-text-2);
}
</style>
