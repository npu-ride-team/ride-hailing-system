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

const session = useSession();
setIdentityProvider(() => session.identity);

app.mount('#app');
