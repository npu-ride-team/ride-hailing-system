import { createRouter, createWebHistory, type RouteRecordRaw } from 'vue-router';

const routes: RouteRecordRaw[] = [
  { path: '/', name: 'home', component: () => import('../views/HomePage.vue'), meta: { title: '叫车' } },
  { path: '/orders', component: () => import('../../../orders/OrderHistory.vue'), meta: { title: '我的行程' } },
  { path: '/:pathMatch(.*)*', redirect: '/' },
];

const router = createRouter({ history: createWebHistory(), routes });

router.beforeEach((to) => {
  document.title = to.meta.title ? `${to.meta.title} · 乘客端` : '乘客端';
  return true;
});

export default router;
