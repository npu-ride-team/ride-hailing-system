import type { RouteRecordRaw } from 'vue-router';

export default [
  {
    path: 'realtime',
    name: 'realtime-debug',
    component: () => import('./RealtimeDebugPage.vue'),
    meta: { title: '实时链路', owner: 'C' },
  },
] as RouteRecordRaw[];
