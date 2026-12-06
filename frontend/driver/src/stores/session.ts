import { computed, ref } from 'vue';
import { defineStore } from 'pinia';
import type { Identity } from '@rh/api';

const STORAGE_KEY = 'rh.driver.identity';

function load(): Identity | null {
  try {
    const raw = localStorage.getItem(STORAGE_KEY);
    if (!raw) return null;
    const parsed = JSON.parse(raw) as Identity;
    return parsed?.userId && parsed?.token ? parsed : null;
  } catch {
    return null;
  }
}

/**
 * 司机端身份：使用统一后端的真实登录令牌。
 *
 * 旧版 dev 身份页（D001…）已移除；演示司机通过注册/登录 + 一键审核进入工作台。
 */
export const useSession = defineStore('session', () => {
  const identity = ref<Identity | null>(load());
  const isLoggedIn = computed(() => Boolean(identity.value?.userId && identity.value?.token));

  function signIn(userId: string, token: string, role: Identity['role'] = 'DRIVER') {
    identity.value = { userId, token, role, terminal: 'driver' };
    localStorage.setItem(STORAGE_KEY, JSON.stringify(identity.value));
  }

  function signOut() {
    identity.value = null;
    localStorage.removeItem(STORAGE_KEY);
  }

  return { identity, isLoggedIn, signIn, signOut };
});
