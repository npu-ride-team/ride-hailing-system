<script setup lang="ts">
import { ref } from 'vue';
import { useRouter } from 'vue-router';
import { useSession } from '../stores/session';

const router = useRouter();
const session = useSession();
const userId = ref('A001');

function signIn() {
  session.signIn(userId.value || 'A001');
  void router.replace('/dispatch/monitor');
}
</script>

<template>
  <div class="login">
    <div class="login__card">
      <h1>管理端登录</h1>
      <p class="muted">B 的 `/dev-api/user/login` 就绪前，先用测试管理员身份进入</p>
      <label class="field">
        <span>管理员账号</span>
        <input v-model="userId" />
      </label>
      <button class="submit" @click="signIn">进入后台</button>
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
.submit {
  height: 44px;
  border-radius: var(--rh-radius-m);
  background: var(--rh-primary);
  color: #fff;
  font-weight: 600;
}
</style>
