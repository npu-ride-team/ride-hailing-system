<script setup lang="ts">
import { useRouter } from 'vue-router';
import { integrated, useSession } from '../stores/session';
import FinanceEntry from '../../../d/links/FinanceEntry.vue';
import LineIcon from '../../../d/src/brand/LineIcon.vue';
import '../../../d/src/brand/admin.css';

const router = useRouter();
const session = useSession();

function signOut() {
  session.signOut();
  void router.replace('/login');
}
</script>

<template>
  <header v-if="!integrated">
    <div class="page topbar">
      <span class="xj-brand">行间</span>
      <span class="role">管理端</span>
      <span class="account"><span aria-hidden="true">管</span>账号 #{{ session.identity?.userId }}</span>
      <button @click="signOut"><LineIcon name="exit" />退出登录</button>
    </div>
  </header>
  <main class="page" :class="{ 'xj-console': !integrated }">
    <nav v-if="!integrated" aria-label="管理功能">
      <span class="nav-label">运营</span>
      <button
        :aria-current="$route.name === 'dispatch-monitor' ? 'page' : undefined"
        @click="router.push('/dispatch/monitor')"
      >
        <LineIcon name="dispatch" />派单监控
      </button>
      <button
        :aria-current="$route.name === 'driver-review' ? 'page' : undefined"
        @click="router.push('/drivers/review')"
      >
        <LineIcon name="review" />司机审核
      </button>
      <FinanceEntry terminal="admin" :token="session.identity?.token">
        <LineIcon name="pricing" />城市与资金
      </FinanceEntry>
    </nav>
    <RouterView />
  </main>
</template>

<style scoped>
.page {
  max-width: 1440px;
  margin-inline: auto;
  padding-inline: clamp(16px, 3vw, 44px);
}
header {
  background: white;
  border-bottom: 1px solid var(--rh-line);
}
.topbar {
  display: flex;
  align-items: center;
  height: 64px;
  gap: 18px;
}
.role {
  border-left: 1px solid var(--rh-line);
  padding-left: 18px;
  font-size: 14px;
}
.account {
  margin-left: auto;
  color: var(--rh-text-2);
  font-size: 13px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.account span {
  display: inline-block;
  margin-right: 9px;
  width: 32px;
  line-height: 32px;
  border-radius: 50%;
  text-align: center;
  font-weight: 600;
  background: #f8dfcf;
  color: #813928;
}
.topbar button {
  display: flex;
  align-items: center;
  gap: 7px;
  min-height: 42px;
  white-space: nowrap;
  color: var(--rh-text-2);
  font-size: 13px;
}
.topbar button:hover {
  color: var(--rh-primary);
}
main {
  padding-block: 22px 40px;
}
@media (max-width: 560px) {
  .topbar {
    height: 56px;
    gap: 10px;
  }
  .account span {
    display: none;
  }
  .role {
    padding-left: 10px;
    font-size: 13px;
  }
  main {
    padding-top: 12px;
  }
}
@media (max-width: 390px) {
  .topbar button {
    margin-left: auto;
  }
  .account {
    display: none;
  }
}
</style>
