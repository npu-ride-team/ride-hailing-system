<script setup lang="ts">
import { ref } from 'vue';
import { useRouter, useRoute } from 'vue-router';
import { RhButton } from '@rh/ui-mobile';
import { useSession } from '../../stores/session';

/**
 * 开发期身份选择页。
 *
 * B 的 auth-service 就绪后，这个页面会被真实登录取代（B 负责）；
 * 现在它同时充当"资格校验分支"的测试入口：不同司机 ID 对应不同资格状态。
 */
const router = useRouter();
const route = useRoute();
const session = useSession();
const selected = ref('D001');

const drivers = [
  { id: 'D001', label: '张师傅', note: '资质通过 · 已绑车（正常流程）' },
  { id: 'D002', label: '李师傅', note: '未提交证件 → 上线应 409 DRIVER_NOT_APPROVED' },
  { id: 'D003', label: '王师傅', note: '审核中 → 上线应被拒绝' },
  { id: 'D004', label: '赵师傅', note: '资格通过但被禁用 → 409 DRIVER_DISABLED' },
  { id: 'D005', label: '钱师傅', note: '无绑定车辆 → 上线应被拒绝' },
  { id: 'D006', label: '孙师傅', note: '资质通过 · 第二名司机（并发/重派测试）' },
];

function signIn() {
  session.signIn(selected.value);
  const redirect = typeof route.query.redirect === 'string' ? route.query.redirect : '/workbench';
  void router.replace(redirect);
}
</script>

<template>
  <div class="login">
    <header class="login__head">
      <h1>司机端</h1>
      <p class="muted">选择测试身份进入（正式登录由 B 负责接入）</p>
    </header>

    <ul class="drivers">
      <li
        v-for="driver in drivers"
        :key="driver.id"
        class="drivers__item"
        :class="{ 'drivers__item--active': selected === driver.id }"
        @click="selected = driver.id"
      >
        <div class="drivers__avatar">{{ driver.label.slice(0, 1) }}</div>
        <div class="drivers__text">
          <p class="drivers__name">{{ driver.label }} <span class="muted">{{ driver.id }}</span></p>
          <p class="muted">{{ driver.note }}</p>
        </div>
        <i class="drivers__check" />
      </li>
    </ul>

    <RhButton @click="signIn">进入工作台</RhButton>
  </div>
</template>

<style scoped>
.login {
  min-height: 100%;
  padding: var(--rh-space-6) var(--rh-space-4) calc(var(--rh-space-6) + var(--rh-safe-bottom));
  display: flex;
  flex-direction: column;
  gap: var(--rh-space-4);
  background: linear-gradient(180deg, var(--rh-primary-weak), var(--rh-bg-page) 40%);
}
.login__head h1 {
  margin: 0;
  font-size: var(--rh-font-display);
}
.login__head p {
  margin: 6px 0 0;
}
.drivers {
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: var(--rh-space-2);
  flex: 1;
}
.drivers__item {
  display: flex;
  align-items: center;
  gap: var(--rh-space-3);
  padding: var(--rh-space-3);
  background: #fff;
  border-radius: var(--rh-radius-m);
  border: 1.5px solid transparent;
  box-shadow: var(--rh-shadow-card);
}
.drivers__item--active {
  border-color: var(--rh-primary);
  background: #fffaf5;
}
.drivers__avatar {
  width: 40px;
  height: 40px;
  border-radius: 50%;
  background: var(--rh-primary-weak);
  color: var(--rh-primary);
  display: grid;
  place-items: center;
  font-weight: 700;
}
.drivers__text {
  flex: 1;
  min-width: 0;
}
.drivers__name {
  margin: 0;
  font-size: var(--rh-font-body);
  font-weight: 600;
}
.drivers__text p:last-child {
  margin: 2px 0 0;
}
.drivers__check {
  width: 18px;
  height: 18px;
  border-radius: 50%;
  border: 1.5px solid var(--rh-line);
}
.drivers__item--active .drivers__check {
  border-color: var(--rh-primary);
  background: var(--rh-primary);
  box-shadow: inset 0 0 0 3px #fff;
}
</style>
