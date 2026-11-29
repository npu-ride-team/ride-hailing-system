import { createApp } from 'vue';
import { createPinia } from 'pinia';
import { setIdentityProvider } from '@rh/api';
import '@rh/tokens/tokens.css';
import App from './App.vue';
import router from './router';

const app = createApp(App);
app.use(createPinia());
app.use(router);

// 乘客端目前只做地图能力演示，身份固定为测试乘客；接入 B 的真实登录后由登录态替换
setIdentityProvider(() => ({ userId: 'P001', role: 'PASSENGER', terminal: 'passenger' }));

app.mount('#app');
