import { computed, ref } from 'vue';
import { defineStore } from 'pinia';
import type { Identity } from '@rh/api';

const STORAGE_KEY = 'rh.driver.identity';

function load(): Identity | null {
  try {
    const raw = localStorage.getItem(STORAGE_KEY);
    if (!raw) return null;
    const parsed = JSON.parse(raw) as Identity;
    return parsed?.userId ? parsed : null;
  } catch {
    return null;
  }
}

/**
 * 司机端身份。
 *
 * 当前 B 的 auth-service 未交付，使用 dev 身份（写 X-Dev-* 头）；
 * 令牌方案就绪后只需把 identity 换成 accessToken，其余代码不动。
 */
export const useSession = defineStore('session', () => {
  const identity = ref<Identity | null>(load());
  const isLoggedIn = computed(() => Boolean(identity.value?.userId));

  function signIn(userId: string, role: Identity['role'] = 'DRIVER') {
    identity.value = { userId, role, terminal: 'driver' };
    localStorage.setItem(STORAGE_KEY, JSON.stringify(identity.value));
  }

  function signOut() {
    identity.value = null;
    localStorage.removeItem(STORAGE_KEY);
  }

  return { identity, isLoggedIn, signIn, signOut };
});
