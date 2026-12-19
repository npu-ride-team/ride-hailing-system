import { createApp } from 'vue';
import { createPinia } from 'pinia';
import { setIdentityProvider } from '@rh/api';
import '@rh/tokens/tokens.css';
import { identity } from './session';
import App from './App.vue';
import router from './router';

const app = createApp(App);
app.use(createPinia());
app.use(router);

setIdentityProvider(() => identity.value);

app.mount('#app');
