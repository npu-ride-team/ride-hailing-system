import { computed, ref } from 'vue';
import { defineStore } from 'pinia';
import { http, type Identity } from '@rh/api';

const STORAGE_KEY = 'rh.passenger.identity';

function load(): Identity | null {
  try {
    const raw = localStorage.getItem(STORAGE_KEY);
    if (!raw) return null;
    const parsed = JSON.parse(raw) as Identity;
    return parsed?.role === 'PASSENGER' && parsed.userId && parsed.token ? parsed : null;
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

  async function signIn(username: string, password: string, register: boolean) {
    const credentials = { username: username.trim(), password };
    if (register) await http.post('/api/auth/register', { ...credentials, role: 'PASSENGER' });
    const { data } = await http.post('/api/auth/login', credentials);
    if (!data?.token || data.user?.role !== 'PASSENGER') throw new Error('请使用乘客账号登录');
    identity.value = { userId: String(data.user.id), token: data.token, role: 'PASSENGER', terminal: 'passenger' };
    localStorage.setItem(STORAGE_KEY, JSON.stringify(identity.value));
  }

  async function signOut() {
    try { await http.post('/api/auth/logout'); } catch { /* 过期会话仍需清除 */ }
    identity.value = null;
    localStorage.removeItem(STORAGE_KEY);
  }

  return { identity, isLoggedIn, signIn, signOut };
});
