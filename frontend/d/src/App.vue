<script setup>
import { ref, shallowRef, onMounted } from 'vue';
import Passenger from './Passenger.vue';
import Driver from './Driver.vue';
import Admin from './Admin.vue';
import { createClient } from './api.js';
import { useAction } from './action.js';
const roles = {
  PASSENGER: { title: '乘客端', component: Passenger },
  DRIVER: { title: '司机钱包', component: Driver },
  ADMIN: { title: '管理端', component: Admin },
};
const query = new URLSearchParams(location.search);
const expectedRole = query.get('terminal')?.toUpperCase();
const orderId = query.get('orderId') || '';
const tabs = { quote: '车费试算', bill: '行程账单', settings: '支付设置' };
const active = ref(orderId ? 'bill' : 'quote');
const token = ref(''),
  identity = ref(null),
  client = shallowRef(null);
const { busy, failed, message, run } = useAction();
function signOut() {
  sessionStorage.removeItem('ride.d.session');
  active.value = orderId ? 'bill' : 'quote';
  token.value = '';
  identity.value = null;
  client.value = null;
  message.value = '';
}
async function signIn(value) {
  const result = await createClient(value, 'session').request('/api/session');
  if (!Object.hasOwn(roles, result?.role) || result.id == null) throw new Error('登录身份无效，请重新登录');
  if (expectedRole && result.role !== expectedRole) throw new Error('当前令牌与所选终端身份不一致');
  client.value = createClient(value, result.role + ':' + result.id);
  identity.value = result;
  sessionStorage.setItem('ride.d.session', value);
  token.value = '';
}
onMounted(() => {
  const incoming = sessionStorage.getItem('ride.d.handoff');
  sessionStorage.removeItem('ride.d.handoff');
  const previous = incoming || sessionStorage.getItem('ride.d.session');
  if (previous)
    run(async () => {
      try {
        await signIn(previous);
      } catch (error) {
        signOut();
        throw error;
      }
    });
});
</script>
<template>
  <main :class="identity?.role.toLowerCase() || 'signed-out'">
    <header class="masthead">
      <h1>
        <span class="xj-brand">行间</span>
        <span class="terminal">{{ identity ? roles[identity.role].title : '城市与资金' }}</span>
      </h1>
      <nav v-if="identity?.role === 'PASSENGER'" aria-label="乘客功能">
        <button
          v-for="(name, key) in tabs"
          :key="key"
          :aria-current="active === key ? 'page' : undefined"
          @click="active = key"
          >{{ name }}</button
        >
      </nav>
      <div v-if="identity" class="session">
        <span class="avatar" aria-hidden="true">{{ roles[identity.role].title[0] }}</span>
        <span>账号 #{{ identity.id }}</span>
        <button class="text" @click="signOut">退出</button>
      </div>
    </header>
    <section v-if="!identity" class="login">
      <img src="./brand/xian.webp" alt="" />
      <form @submit.prevent="run(() => signIn(token.trim()))">
        <h2>验证身份</h2>
        <label
          >访问令牌<input
            v-model="token"
            type="password"
            placeholder="输入当前环境签发的令牌"
            autocomplete="off"
            required
        /></label>
        <button :disabled="busy || !token.trim()">{{ busy ? '正在验证…' : '进入工作台' }}</button>
        <p role="status" :class="{ error: failed }">{{ message }}</p>
      </form>
    </section>
    <component
      v-else
      :is="roles[identity.role].component"
      :client="client"
      :order-id="orderId"
      v-bind="identity.role === 'PASSENGER' ? { active } : {}"
    />
  </main>
</template>
