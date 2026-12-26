import { createApp } from 'vue';

async function start() {
  if (import.meta.env.BASE_URL === '/funds/') {
    const { default: FundsPortal } = await import('./FundsPortal.vue');
    createApp(FundsPortal).mount('#app');
    return;
  }
  const [{ default: App }] = await Promise.all([import('./App.vue'), import('./style.css')]);
  createApp(App).mount('#app');
}

start();
