import { createApp } from 'vue';
import { createPinia } from 'pinia';
import { setIdentityProvider } from '@rh/api';
import '@rh/tokens/tokens.css';
import App from './App.vue';
import router from './router';
import { useSession } from './stores/session';

const app = createApp(App);
app.use(createPinia());
app.use(router);

// 身份只在 store 里维护；未登录时地图接口为匿名路径，仍可浏览与规划路线
const session = useSession();
setIdentityProvider(() => session.identity);

app.mount('#app');
