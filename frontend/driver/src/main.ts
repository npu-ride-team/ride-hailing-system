import { createApp } from 'vue';
import { createPinia } from 'pinia';
import { setIdentityProvider } from '@rh/api';
import '@rh/tokens/tokens.css';
import './styles/app.css';
import App from './App.vue';
import router from './router';
import { useSession } from './stores/session';

const app = createApp(App);
app.use(createPinia());
app.use(router);

// 身份只在 store 里维护，HTTP 层通过 provider 读取，避免各处手写请求头
const session = useSession();
setIdentityProvider(() => session.identity);

app.mount('#app');
