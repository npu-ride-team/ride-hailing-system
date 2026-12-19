import { useSession } from '../stores/session';
import { createRouter, createWebHistory, type RouteRecordRaw } from 'vue-router';

const routes: RouteRecordRaw[] = [
  { path: '/', name: 'home', component: () => import('../views/HomePage.vue'), meta: { title: '叫车' } },
  { path: '/orders', component: () => import('../../../orders/OrderHistory.vue'), meta: { title: '我的行程' } },
  { path: '/login', name: 'login', component: () => import('../views/LoginPage.vue'), meta: { title: '乘客登录' } },
  {
    path: '/order/:orderId',
    name: 'order-track',
    component: () => import('../views/OrderTrackPage.vue'),
    meta: { title: '行程进度' },
  },
  { path: '/:pathMatch(.*)*', redirect: '/' },
];

const router = createRouter({ history: createWebHistory(), routes });

router.beforeEach((to) => {
  document.title = to.meta.title ? `${to.meta.title} · 乘客端` : '乘客端';
  if ((to.path === '/orders' || to.name === 'order-track') && !useSession().isLoggedIn) {
    return { path: '/login', query: { redirect: to.fullPath } };
  }
  return true;
});

export default router;
