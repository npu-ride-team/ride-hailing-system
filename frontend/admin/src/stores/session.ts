import { ref } from 'vue';
import { defineStore } from 'pinia';
import type { Identity } from '@rh/api';

const KEY = 'rh.admin.identity';

/** 管理端身份：使用统一后端的真实管理员令牌。 */
export const useSession = defineStore('admin-session', () => {
  const identity = ref<Identity | null>(read());

  function read(): Identity | null {
    try {
      const raw = localStorage.getItem(KEY);
      if (!raw) return null;
      const parsed = JSON.parse(raw) as Identity;
      return parsed?.userId && parsed?.token ? parsed : null;
    } catch {
      return null;
    }
  }

  function signIn(userId: string, token: string) {
    identity.value = { userId, token, role: 'ADMIN', terminal: 'admin' };
    localStorage.setItem(KEY, JSON.stringify(identity.value));
  }

  function signOut() {
    identity.value = null;
    localStorage.removeItem(KEY);
  }

  return { identity, signIn, signOut };
});
