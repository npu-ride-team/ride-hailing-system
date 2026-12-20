import { ref } from 'vue';
import { defineStore } from 'pinia';
import { ApiError, http, humanize, type Identity } from '@rh/api';

export const integrated = import.meta.env.BASE_URL === '/admin/';
const KEY = integrated ? 'ride.token' : 'rh.admin.identity';

/** 管理端身份：使用统一后端的真实管理员令牌。 */
export const useSession = defineStore('admin-session', () => {
  const identity = ref<Identity | null>(null);
  const message = ref('');
  // 旧版把账号与令牌长期保存在本地。新版本按标签页保留令牌，升级后须重新登录。
  localStorage.removeItem('rh.admin.identity');

  function signIn(userId: string, token: string) {
    identity.value = { userId, token, role: 'ADMIN', terminal: 'admin' };
    sessionStorage.setItem(KEY, token);
    message.value = '';
  }

  // 刷新和直接访问后台地址都只接受服务端确认的管理员身份。
  async function restore() {
    const saved = sessionStorage.getItem(KEY);
    if (!saved) {
      if (integrated) window.location.replace('/login.html');
      return false;
    }
    try {
      const { data } = await http.get('/api/auth/me', {
        headers: { Authorization: `Bearer ${saved}` },
      });
      if (sessionStorage.getItem(KEY) !== saved) return false;
      if (!data?.id || data.role !== 'ADMIN' || (identity.value && identity.value.userId !== String(data.id))) {
        if (integrated) window.location.replace('/');
        else clear('管理员身份无效，请重新登录');
        return false;
      }
      signIn(String(data.id), saved);
      return true;
    } catch (error) {
      if (integrated) {
        if (sessionStorage.getItem(KEY) !== saved) return false;
        if (error instanceof ApiError && error.httpStatus === 401) {
          clear();
          window.location.replace('/login.html?reason=expired');
        } else message.value = humanize(error);
        return false;
      }
      throw error;
    }
  }

  function clear(reason = '') {
    identity.value = null;
    sessionStorage.removeItem(KEY);
    message.value = reason;
  }

  async function revoke(token: string) {
    try {
      await http.post('/api/auth/logout', null, { headers: { Authorization: `Bearer ${token}` } });
    } catch {
      if (!identity.value) message.value = '已退出本机登录，未能确认服务端会话已注销';
    }
  }

  function signOut() {
    const token = identity.value?.token;
    clear();
    if (token) void revoke(token);
  }

  return { identity, message, signIn, restore, clear, signOut, revoke };
});
