import { ref } from 'vue';
import { defineStore } from 'pinia';
import { ApiError, http, humanize, type Identity } from '@rh/api';

export const integrated = import.meta.env.BASE_URL === '/driver/';
const STORAGE_KEY = integrated ? 'ride.token' : 'rh.driver.identity';
const NOTICE_KEY = 'rh.driver.logout';

/** 每个标签页只保存令牌。司机身份和出车资格由服务端确认。 */
export const useSession = defineStore('session', () => {
  const identity = ref<Identity | null>(null);
  const message = ref(sessionStorage.getItem(NOTICE_KEY) || '');
  sessionStorage.removeItem(NOTICE_KEY);
  localStorage.removeItem('rh.driver.identity'); // 清理旧版跨标签共享的凭据

  function signIn(userId: string, token: string) {
    identity.value = { userId, token, role: 'DRIVER', terminal: 'driver' };
    sessionStorage.setItem(STORAGE_KEY, token);
    message.value = '';
  }

  function clear(reason = '') {
    identity.value = null;
    sessionStorage.removeItem(STORAGE_KEY);
    message.value = reason;
  }

  async function restore() {
    const token = sessionStorage.getItem(STORAGE_KEY);
    if (!token) {
      if (integrated || identity.value) returnToLogin();
      return false;
    }
    try {
      const { data } = await http.get('/api/auth/me', { headers: { Authorization: `Bearer ${token}` } });
      if (sessionStorage.getItem(STORAGE_KEY) !== token) return false;
      if (!data?.id || data.role !== 'DRIVER' || (identity.value && identity.value.userId !== String(data.id))) {
        // 同源页面误入其他角色路由时，保留原有会话，交给统一入口分流。
        if (integrated) window.location.replace('/');
        else if (identity.value) expire();
        else clear('司机身份无效，请重新登录');
        return false;
      }
      signIn(String(data.id), token);
      return true;
    } catch (error) {
      if (integrated) {
        if (sessionStorage.getItem(STORAGE_KEY) !== token) return false;
        if (error instanceof ApiError && error.httpStatus === 401) expire();
        else message.value = humanize(error);
        return false;
      }
      throw error;
    }
  }

  // 换号时销毁旧工作台的订单、轨迹和实时连接，避免把上位司机的状态带入新会话。
  function returnToLogin(reason = '') {
    if (integrated) {
      window.location.replace(reason ? '/login.html?reason=expired' : '/login.html');
      return;
    }
    if (reason) sessionStorage.setItem(NOTICE_KEY, reason);
    window.location.replace('/login');
  }

  function expire() {
    clear();
    returnToLogin('登录已失效，请重新登录');
  }

  async function signOut() {
    const token = identity.value?.token;
    clear();
    try {
      if (token)
        await http.post('/api/auth/logout', null, {
          headers: { Authorization: `Bearer ${token}` },
          timeout: 4000,
        });
      returnToLogin();
    } catch {
      returnToLogin('已退出本机登录，未能确认服务端会话已注销');
    }
  }

  return { identity, message, signIn, restore, clear, expire, signOut };
});
