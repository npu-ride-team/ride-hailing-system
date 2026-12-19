import type { RouteRecordRaw } from 'vue-router';

export default [
  { path: '/orders', name: 'orders', component: () => import('../../../../orders/OrderHistory.vue'),
    props: { driver: true }, meta: { title: '我的行程', owner: 'A' } },
] satisfies RouteRecordRaw[];
