import { ref } from 'vue';
import { defineStore } from 'pinia';
import type { Identity } from '@rh/api';

const KEY = 'rh.admin.identity';

/** 管理端身份（B 的 `/dev-api/user/login` 就绪后替换为真实登录）。 */
export const useSession = defineStore('admin-session', () => {
  const identity = ref<Identity | null>(read());

  function read(): Identity | null {
    try {
      const raw = localStorage.getItem(KEY);
      return raw ? (JSON.parse(raw) as Identity) : null;
    } catch {
      return null;
    }
  }

  function signIn(userId: string) {
    identity.value = { userId, role: 'ADMIN', terminal: 'admin' };
    localStorage.setItem(KEY, JSON.stringify(identity.value));
  }

  function signOut() {
    identity.value = null;
    localStorage.removeItem(KEY);
  }

  return { identity, signIn, signOut };
});
