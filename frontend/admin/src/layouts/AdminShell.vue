<script setup lang="ts">
import { useRouter } from 'vue-router';
import { useSession } from '../stores/session';
import FinanceEntry from '../../../d/links/FinanceEntry.vue';

/**
 * 管理端公共布局（C 负责的骨架）。
 *
 * 约定：其他成员在 `src/views/` 下新增页面，并在 `router/index.ts` 的 AdminShell children
 * 里追加一条路由即可；左侧菜单里的"待接入"就是留给他们的位置。
 */
const router = useRouter();
const session = useSession();

const menus = [
  { path: '/dispatch/monitor', label: '派单监控', owner: 'C', enabled: true },
  { path: '/orders', label: '订单管理', owner: 'A', enabled: false },
  { path: '/drivers', label: '司机与车辆', owner: 'B', enabled: false },
  ...(import.meta.env.VITE_D_PORTAL === 'true' ? [] : [{ path: '/cities', label: '城市与价格', owner: 'D', enabled: false }]),
];

function go(path: string, enabled: boolean) {
  if (enabled) void router.push(path);
}

function signOut() {
  session.signOut();
  void router.replace('/login');
}
</script>

<template>
  <div class="shell">
    <aside class="side">
      <h1 class="side__brand">网约车 · 管理端</h1>
      <nav class="side__nav">
        <button
          v-for="menu in menus"
          :key="menu.path"
          class="side__item"
          :class="{ 'side__item--disabled': !menu.enabled }"
          @click="go(menu.path, menu.enabled)"
        >
          <span>{{ menu.label }}</span>
          <small>{{ menu.enabled ? menu.owner : `${menu.owner} 待接入` }}</small>
        </button>
      </nav>
      <FinanceEntry class="side__item" terminal="admin" :token="session.identity?.token">城市与资金</FinanceEntry>
      <button class="side__signout" @click="signOut">退出登录</button>
    </aside>

    <main class="main">
      <RouterView />
    </main>
  </div>
</template>

<style scoped>
.shell {
  display: grid;
  grid-template-columns: 220px 1fr;
  height: 100%;
  background: var(--rh-bg-page);
}
.side {
  background: #1f2126;
  color: #fff;
  display: flex;
  flex-direction: column;
  padding: var(--rh-space-4) var(--rh-space-3);
  gap: var(--rh-space-4);
}
.side__brand {
  margin: 0;
  font-size: 15px;
  letter-spacing: 0.5px;
}
.side__nav {
  display: flex;
  flex-direction: column;
  gap: 4px;
  flex: 1;
}
.side__item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 10px 12px;
  border-radius: var(--rh-radius-s);
  color: rgba(255, 255, 255, 0.86);
  font-size: 14px;
  text-align: left;
}
.side__item:hover {
  background: rgba(255, 255, 255, 0.08);
}
.side__item--disabled {
  color: rgba(255, 255, 255, 0.38);
  cursor: not-allowed;
}
.side__item small {
  font-size: 11px;
  opacity: 0.6;
}
.side__signout {
  color: rgba(255, 255, 255, 0.6);
  font-size: 13px;
  text-align: left;
  padding: 8px 12px;
}
.main {
  overflow-y: auto;
  padding: var(--rh-space-5);
}
</style>
