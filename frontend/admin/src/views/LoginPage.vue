<script setup lang="ts">
import { ref } from 'vue';
import { useRouter } from 'vue-router';
import { http, humanize } from '@rh/api';
import LineIcon from '../../../d/src/brand/LineIcon.vue';
import { useSession } from '../stores/session';

const router = useRouter();
const session = useSession();
const username = ref('admin');
const password = ref('');
const error = ref('');
const busy = ref(false);

async function signIn() {
  if (busy.value) return;
  session.message = '';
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
      error.value = '请使用管理员账号登录';
      await session.revoke(data.token);
      return;
    }
    session.signIn(String(data.user.id), data.token);
    await router.replace('/dispatch/monitor');
  } catch (err) {
    error.value = humanize(err);
  } finally {
    busy.value = false;
  }
}
</script>

<template>
  <main class="login">
    <div class="entry">
      <form @submit.prevent="signIn">
        <span class="xj-brand">行间</span>
        <h1>管理端登录</h1>
        <label
          >管理员账号
          <input v-model="username" autocomplete="username" placeholder="输入账号" />
        </label>
        <label
          >密码
          <input v-model="password" type="password" autocomplete="current-password" placeholder="输入密码" />
        </label>
        <p v-if="error || session.message" role="alert">{{ error || session.message }}</p>
        <button type="submit" :disabled="busy">{{ busy ? '登录中…' : '进入后台' }}</button>
        <small><LineIcon name="lock" />仅限已授权的管理员使用</small>
      </form>
      <div class="city" aria-hidden="true"></div>
    </div>
  </main>
</template>

<style scoped>
.login {
  min-height: 100%;
  display: grid;
  place-items: center;
  padding: 24px;
}
.entry {
  width: min(1100px, 100%);
  display: grid;
  grid-template-columns: 38% 1fr;
  border-radius: 18px;
  overflow: hidden;
  background: white;
  border: 1px solid var(--rh-line);
  box-shadow: 0 12px 40px rgb(40 34 26 / 7%);
}
.city {
  background: url(../../../d/src/brand/xian.webp) no-repeat 77% center / cover;
}
form {
  padding: clamp(24px, 3.4vw, 50px);
}
h1 {
  margin: 36px 0 22px;
  font-size: 18px;
}
label {
  display: grid;
  gap: 8px;
  font-size: 14px;
  margin-bottom: 18px;
}
input {
  width: 100%;
  min-width: 0;
  height: 44px;
  border-radius: 8px;
  border: 1px solid var(--rh-line);
  padding-inline: 12px;
  color: var(--rh-text-1);
}
input::placeholder {
  color: var(--rh-text-3);
}
p {
  font-size: 13px;
  color: var(--rh-danger);
}
button {
  background: var(--rh-primary);
  color: white;
  font-weight: 600;
  font-size: 15px;
  margin-top: 6px;
  border-radius: 10px;
  width: 100%;
  min-height: 46px;
}
button:hover {
  background: var(--rh-primary-press);
}
button:disabled {
  cursor: progress;
}
small {
  display: flex;
  align-items: center;
  gap: 5px;
  justify-content: center;
  margin-top: 22px;
  font-size: 12px;
  color: var(--rh-text-3);
}
small svg {
  width: 14px;
}
@media (max-width: 800px) {
  .login {
    padding: 16px;
  }
  .entry {
    grid-template-columns: minmax(0, 1fr);
    max-width: 440px;
  }
  .city {
    grid-row: 1;
    aspect-ratio: 2.2;
  }
  h1 {
    display: inline;
    padding-left: 12px;
    margin-left: 12px;
    border-left: 1px solid var(--rh-line);
    font-size: 15px;
  }
  label:first-of-type {
    margin-top: 22px;
  }
}
</style>
