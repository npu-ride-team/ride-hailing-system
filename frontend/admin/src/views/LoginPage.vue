<script setup lang="ts">
import { ref } from 'vue';
import { useRouter } from 'vue-router';
import { http } from '@rh/api';
import { useSession } from '../stores/session';

const router = useRouter();
const session = useSession();
const username = ref('admin');
const password = ref('');
const error = ref('');
const busy = ref(false);

async function signIn() {
  if (!username.value.trim() || !password.value) {
    error.value = '请输入管理员账号和密码';
    return;
  }
  busy.value = true;
  error.value = '';
  try {
    const response = await http.post('/api/auth/login', {
      username: username.value.trim(),
      password: password.value,
    });
    const data = response.data as { token: string; user: { id: number; role: string } };
    if (data.user.role !== 'ADMIN') {
      error.value = '该账号不是管理员';
      return;
    }
    session.signIn(String(data.user.id), data.token);
    void router.replace('/dispatch/monitor');
  } catch (err: any) {
    error.value = err?.response?.data?.message ?? '登录失败';
  } finally {
    busy.value = false;
  }
}
</script>

<template>
  <div class="login">
    <div class="login__card">
      <h1>管理端登录</h1>
      <p class="muted">管理员账号由启动环境变量 <code>RIDE_ADMIN_PASSWORD</code> 初始化</p>
      <label class="field">
        <span>管理员账号</span>
        <input v-model="username" autocomplete="username" />
      </label>
      <label class="field">
        <span>密码</span>
        <input v-model="password" type="password" autocomplete="current-password" @keyup.enter="signIn" />
      </label>
      <p v-if="error" class="error">{{ error }}</p>
      <button class="submit" :disabled="busy" @click="signIn">{{ busy ? '登录中…' : '进入后台' }}</button>
    </div>
  </div>
</template>

<style scoped>
.login {
  height: 100%;
  display: grid;
  place-items: center;
  background: linear-gradient(160deg, #23262c, #101216);
}
.login__card {
  width: 340px;
  background: #fff;
  border-radius: var(--rh-radius-m);
  padding: var(--rh-space-6);
  display: flex;
  flex-direction: column;
  gap: var(--rh-space-3);
}
.login__card h1 {
  margin: 0;
  font-size: 20px;
}
.login__card p {
  margin: 0;
  font-size: 12px;
  line-height: 1.6;
}
code {
  padding: 1px 4px;
  border-radius: 4px;
  background: #f2f3f5;
}
.field {
  display: flex;
  flex-direction: column;
  gap: 6px;
  font-size: 13px;
  color: var(--rh-text-2);
}
.field input {
  height: 40px;
  border-radius: var(--rh-radius-s);
  border: 1px solid var(--rh-line);
  padding: 0 12px;
  outline: none;
}
.field input:focus {
  border-color: var(--rh-primary);
}
.error {
  color: #d92d20;
}
.submit {
  height: 44px;
  border-radius: var(--rh-radius-m);
  background: var(--rh-primary);
  color: #fff;
  font-weight: 600;
}
</style>
