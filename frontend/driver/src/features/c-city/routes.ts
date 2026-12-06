import type { RouteRecordRaw } from 'vue-router';

export default [
  {
    path: 'cities',
    name: 'city-setting',
    component: () => import('./CitySettingPage.vue'),
    meta: { title: '运营城市', owner: 'C' },
  },
] as RouteRecordRaw[];
