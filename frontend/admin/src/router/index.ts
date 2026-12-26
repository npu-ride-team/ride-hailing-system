import { createRouter, createWebHistory, type RouteRecordRaw } from 'vue-router';
import { humanize } from '@rh/api';
import { integrated, useSession } from '../stores/session';

const home = integrated ? '/drivers/review' : '/dispatch/monitor';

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
      { path: '', redirect: home },
      {
        path: 'dispatch/monitor',
        name: 'dispatch-monitor',
        component: () => import('../views/DispatchMonitorPage.vue'),
        meta: { title: '派单监控', owner: 'C' },
      },
      {
        path: 'drivers/review',
        name: 'driver-review',
        component: () => import('../views/DriverReviewPage.vue'),
        meta: { title: '司机审核', owner: 'B' },
      },
    ],
  },
  { path: '/:pathMatch(.*)*', redirect: home },
];

const router = createRouter({ history: createWebHistory(import.meta.env.BASE_URL), routes });

router.beforeEach(async (to) => {
  document.title = to.meta.title ? `${to.meta.title} - 管理端` : '管理端';
  const session = useSession();
  if (to.meta.public && !integrated) return session.identity ? '/' : true;
  if (!session.identity) {
    try {
      if (!(await session.restore())) return integrated ? false : '/login';
    } catch (error) {
      session.clear(humanize(error));
      return '/login';
    }
  }
  return to.meta.public ? home : true;
});

export default router;
