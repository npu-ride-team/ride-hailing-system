import { ref } from 'vue';
import { http, type Identity } from '@rh/api';

const key = 'rh.passenger.identity';
function read(): Identity | null {
  try {
    const value = JSON.parse(sessionStorage.getItem(key) || 'null');
    return value?.token && value.role === 'PASSENGER' ? value : null;
  } catch { return null; }
}
export const identity = ref<Identity | null>(read());
export async function signIn(username: string, password: string, register: boolean) {
  const credentials = { username: username.trim(), password };
  if (register) await http.post('/api/auth/register', { ...credentials, role: 'PASSENGER' });
  const { data } = await http.post('/api/auth/login', credentials);
  if (data.user.role !== 'PASSENGER') throw new Error('请使用乘客账号');
  identity.value = { userId: String(data.user.id), token: data.token, role: 'PASSENGER', terminal: 'passenger' };
  sessionStorage.setItem(key, JSON.stringify(identity.value));
}
export async function signOut() {
  try { await http.post('/api/auth/logout'); } catch { /* 过期会话仍需清除 */ }
  identity.value = null;
  sessionStorage.removeItem(key);
}
