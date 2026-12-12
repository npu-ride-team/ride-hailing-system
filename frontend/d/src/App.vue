<script setup>
import { ref, shallowRef, onMounted } from 'vue'
import Passenger from './Passenger.vue'
import Driver from './Driver.vue'
import Admin from './Admin.vue'
import { createClient } from './api.js'
import { useAction } from './action.js'
const roles = {
  PASSENGER: { title: '乘客行程账单', component: Passenger },
  DRIVER: { title: '司机钱包', component: Driver },
  ADMIN: { title: '城市与资金管理', component: Admin },
}
const query = new URLSearchParams(location.search)
const expectedRole = query.get('terminal')?.toUpperCase()
const orderId = query.get('orderId') || ''
const token = ref(''),
  identity = ref(null),
  client = shallowRef(null)
const { busy, failed, message, run } = useAction()
function signOut() {
  sessionStorage.removeItem('ride.d.session')
  token.value = ''
  identity.value = null
  client.value = null
  message.value = ''
}
async function signIn(value) {
  const result = await createClient(value, 'session').request('/api/session')
  if (!Object.hasOwn(roles, result?.role) || result.id == null)
    throw new Error('登录身份无效，请重新登录')
  if (expectedRole && result.role !== expectedRole)
    throw new Error('当前令牌与所选终端身份不一致')
  client.value = createClient(value, result.role + ':' + result.id)
  identity.value = result
  sessionStorage.setItem('ride.d.session', value)
  token.value = ''
}
onMounted(() => {
  const incoming = sessionStorage.getItem('ride.d.handoff')
  sessionStorage.removeItem('ride.d.handoff')
  const previous = incoming || sessionStorage.getItem('ride.d.session')
  if (previous)
    run(async () => {
      try {
        await signIn(previous)
      } catch (error) {
        signOut()
        throw error
      }
    })
})
</script>
<template>
  <main>
    <header>
      <div>
        <p class="brand">网约车 · 城市与资金</p>
        <h1>{{ identity ? roles[identity.role].title : '登录业务工作台' }}</h1>
      </div>
      <div v-if="identity" class="session">
        <span>账号 #{{ identity.id }}</span
        ><button class="secondary" @click="signOut">退出</button>
      </div>
    </header>
    <section v-if="!identity" class="card login">
      <h2>验证身份</h2>
      <form @submit.prevent="run(() => signIn(token.trim()))">
        <label
          >访问令牌<input
            v-model="token"
            type="password"
            placeholder="输入当前环境签发的令牌"
            autocomplete="off"
            required /></label
        ><button :disabled="busy">
          {{ busy ? '正在验证…' : '进入工作台' }}
        </button>
      </form>
      <p role="status" :class="{ error: failed }">{{ message }}</p>
    </section>
    <component
      v-else
      :is="roles[identity.role].component"
      :client="client"
      :order-id="orderId"
    />
  </main>
</template>
