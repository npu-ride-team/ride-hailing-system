import { createApp } from 'vue';
import { createPinia } from 'pinia';
import { ApiError, http } from '@rh/api';
import '@rh/tokens/tokens.css';
import './styles/app.css';
import App from './App.vue';
import router from './router';
import { integrated, useSession } from './stores/session';

const app = createApp(App);
app.use(createPinia());
const session = useSession();

// 仅发送真实令牌，避免会话失效后工作状态、派单等接口回落到开发身份头。
http.interceptors.request.use((config) => {
  const token = session.identity?.token;
  if (token && !config.headers.Authorization) config.headers.Authorization = `Bearer ${token}`;
  return config;
});
http.interceptors.response.use(undefined, (error) => {
  if (session.identity && error instanceof ApiError && error.httpStatus === 401) session.expire();
  return Promise.reject(error);
});

// 在其他标签页修改密码后，返回司机端时重新确认会话。断网不清除有效登录。
window.addEventListener('focus', () => {
  if (session.identity) void session.restore().catch(() => {});
});
window.addEventListener('pageshow', (event) => {
  if (event.persisted) window.location.reload();
});
if (integrated) document.getElementById('app')?.classList.add('driver-workspace');
app.use(router);
app.mount('#app');
