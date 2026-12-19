import { computed, ref } from 'vue';
import { defineStore } from 'pinia';
import type { Identity } from '@rh/api';

const STORAGE_KEY = 'rh.passenger.identity';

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
 * 乘客端身份：使用统一后端的真实登录令牌。
 * 未登录时地图匿名可用；下单/跟踪需要登录后携带 Bearer 令牌。
 */
export const useSession = defineStore('passenger-session', () => {
  const identity = ref<Identity | null>(load());
  const isLoggedIn = computed(() => Boolean(identity.value?.userId && identity.value?.token));

  function signIn(userId: string, token: string, role: Identity['role'] = 'PASSENGER') {
    identity.value = { userId, token, role, terminal: 'passenger' };
    localStorage.setItem(STORAGE_KEY, JSON.stringify(identity.value));
  }

  function signOut() {
    identity.value = null;
    localStorage.removeItem(STORAGE_KEY);
  }

  return { identity, isLoggedIn, signIn, signOut };
});
