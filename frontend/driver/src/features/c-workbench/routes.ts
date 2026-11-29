import type { RouteRecordRaw } from 'vue-router';

export default [
  {
    path: 'workbench',
    name: 'workbench',
    component: () => import('./WorkbenchPage.vue'),
    meta: { title: '工作台', owner: 'C' },
  },
] as RouteRecordRaw[];
