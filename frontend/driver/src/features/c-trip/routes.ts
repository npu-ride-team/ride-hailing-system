import type { RouteRecordRaw } from 'vue-router';

export default [
  {
    path: 'trip/pickup',
    name: 'trip-pickup',
    component: () => import('./PickupPage.vue'),
    meta: { title: '接驾', owner: 'C' },
  },
  {
    path: 'trip/onboard',
    name: 'trip-onboard',
    component: () => import('./OnboardPage.vue'),
    meta: { title: '行程中', owner: 'C' },
  },
] as RouteRecordRaw[];
