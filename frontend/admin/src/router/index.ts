import { createRouter, createWebHistory, type RouteRecordRaw } from 'vue-router';
import { useSession } from '../stores/session';

const routes: RouteRecordRaw[] = [
  {
    path: '/login',
    name: 'admin-login',
    component: () => import('../views/LoginPage.vue'),
    meta: { public: true, title: '管理员登录' },
  },
  {
    path: '/',
    component: () => import('../layouts/AdminShell.vue'),
    children: [
      { path: 'orders', name: 'orders', component: () => import('../../../orders/OrderHistory.vue'), props: { admin: true }, meta: { title: '订单管理' } },
      { path: '', redirect: '/dispatch/monitor' },
      {
        path: 'dispatch/monitor',
        name: 'dispatch-monitor',
        component: () => import('../views/DispatchMonitorPage.vue'),
        meta: { title: '派单监控', owner: 'C' },
      },
    ],
  },
  { path: '/:pathMatch(.*)*', redirect: '/dispatch/monitor' },
];

const router = createRouter({ history: createWebHistory(), routes });

router.beforeEach((to) => {
  document.title = to.meta.title ? `${to.meta.title} · 管理端` : '管理端';
  const session = useSession();
  if (!to.meta.public && !session.identity) {
    return { path: '/login' };
  }
  return true;
});

export default router;
