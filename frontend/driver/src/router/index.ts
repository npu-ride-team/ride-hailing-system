import { createRouter, createWebHistory, type RouteRecordRaw } from 'vue-router';
import { humanize } from '@rh/api';
import { integrated, useSession } from '../stores/session';

declare module 'vue-router' {
  interface RouteMeta {
    public?: boolean;
    title?: string;
    owner?: string;
  }
}

/**
 * 路由挂载约定（C 负责的公共入口）：
 * 每个成员只需新增 `src/features/<owner>-<domain>/routes.ts` 并默认导出 RouteRecordRaw[]，
 * 不用改本文件 —— 这样四个人并行开发时不会在 router 上互相冲突。
 */
const modules = import.meta.glob<{ default: RouteRecordRaw[] }>('../features/**/routes.ts', {
  eager: true,
});

const featureRoutes = Object.values(modules).flatMap((mod) => mod.default ?? []);

const routes: RouteRecordRaw[] = [
  {
    path: '/login',
    name: 'login',
    component: () => import('../features/dev-login/LoginPage.vue'),
    meta: { public: true, title: '登录' },
  },
  {
    path: '/',
    component: () => import('../layouts/DriverLayout.vue'),
    children: [{ path: '', redirect: '/workbench' }, ...featureRoutes],
  },
  { path: '/:pathMatch(.*)*', redirect: '/workbench' },
];

const router = createRouter({
  history: createWebHistory(import.meta.env.BASE_URL),
  routes,
});

router.beforeEach(async (to) => {
  document.title = to.meta.title ? `${to.meta.title} - 司机端` : '司机端';
  const session = useSession();
  if (!session.identity) {
    try {
      if (!(await session.restore()) && integrated) return false;
    } catch (error) {
      session.clear(humanize(error));
    }
  }
  if (to.meta.public) return session.identity ? '/workbench' : true;
  if (!session.identity) {
    return { path: '/login', query: { redirect: to.fullPath } };
  }
  return true;
});

export default router;
