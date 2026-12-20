import { createApp } from 'vue';
import { createPinia } from 'pinia';
import { ApiError, http } from '@rh/api';
import '@rh/tokens/tokens.css';
import App from './App.vue';
import router from './router';
import { integrated, useSession } from './stores/session';

const app = createApp(App);
app.use(createPinia());
const session = useSession();
// 只发送服务端令牌，避免令牌失效后派单接口回落到开发模式的身份头。
http.interceptors.request.use((config) => {
  const token = session.identity?.token;
  if (token && !config.headers.Authorization) config.headers.Authorization = `Bearer ${token}`;
  return config;
});
http.interceptors.response.use(undefined, (error) => {
  if (session.identity && error instanceof ApiError && error.httpStatus === 401) {
    session.clear('管理员登录已失效，请重新登录');
    if (integrated) window.location.replace('/login.html?reason=expired');
    else void router.replace('/login');
  }
  return Promise.reject(error);
});

if (integrated) {
  window.addEventListener('focus', () => {
    if (session.identity) void session.restore();
  });
  window.addEventListener('pageshow', (event) => {
    if (event.persisted) window.location.reload();
  });
}
app.use(router);
app.mount('#app');
