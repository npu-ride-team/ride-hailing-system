<script>
const shapes = {
  dispatch: 'M3 12h4l3-8 4 16 3-8h4',
  orders: 'M6 3h12v18l-3-2-3 2-3-2-3 2zM9 8h6m-6 5h4',
  drivers: 'M3 11l3-6h12l3 6v6H3v-6zm0 0h18M5 17v2m14-2v2M6 14h1m10 0h1',
  pricing: 'M3 21V7l10-4v18m0-12h7v12M2 21h20M7 10h2m-2 4h2m-2 4h2m7-5h1m-1 4h1',
  finance: 'M4 6h14a2 2 0 012 2v11H5a2 2 0 01-2-2V7a2 2 0 012-2l11-2v3m4 5h-5a2 2 0 000 4h5',
  review: 'M10 19a8 8 0 100-16 8 8 0 000 16zm6-2 5 5M7 11l2 2 4-4',
  dashboard: 'M4 3v17h17M9 16v-5m5 5V5m5 11V8',
  incidents: 'M11 4a1.2 1.2 0 012 0l9 15a1 1 0 01-1 1H3a1 1 0 01-1-1zM12 9v4m0 3v.2',
  exit: 'M10 4H4v16h6m6-13 5 5-5 5m-7-5h11',
  lock: 'M5 10h14v11H5zm3 0V7a4 4 0 018 0v3m-4 4v3',
  locate: 'M12 2v4m10 6h-4m-6 10v-4M2 12h4m-2 0a8 8 0 1 0 16 0 8 8 0 1 0-16 0m6 0a2 2 0 1 0 4 0 2 2 0 1 0-4 0',
  swap: 'M7 4v16m-4-4 4 4 4-4M17 20V4m-4 4 4-4 4 4',
  pin: 'M20 10c0 5-8 12-8 12S4 15 4 10a8 8 0 1 1 16 0M9 10a3 3 0 1 0 6 0 3 3 0 1 0-6 0',
  route:
    'M2 19a3 3 0 1 0 6 0 3 3 0 1 0-6 0m6 0h9a3.5 3.5 0 0 0 0-7H7a3.5 3.5 0 0 1 0-7h9m0 0a3 3 0 1 0 6 0 3 3 0 1 0-6 0',
  map: 'm3 5 6-2 6 2 6-2v16l-6 2-6-2-6 2zm6-2v16m6-14v16',
  pulse: 'M2 12h5l3-8 4 16 3-8h5',
  chevron: 'm9 5 7 7-7 7',
  check: 'm4 12 5 5L20 6',
  arrow: 'M4 12h16m-7-7 7 7-7 7',
  navigate: 'M3 10 21 3l-7 18-3-8-8-3Z',
  search: 'M17 10a7 7 0 1 1-14 0 7 7 0 1 1 14 0Zm-2 5 6 6',
  clock: 'M20 14a8 8 0 1 1-16 0 8 8 0 0 1 16 0ZM10 2h4m-2 12 3-4m2-3 2-2',
  shield: 'M12 2 4 5v6c0 5 3 8 8 11 5-3 8-6 8-11V5l-8-3Zm-4 9 3 3 5-5',
  refresh: 'M20 10a8 8 0 1 0-1 7M20 4v6h-6',
  wallet: 'M20 8V5H5a3 3 0 0 0 0 6h16v9H5a3 3 0 0 1-3-3V8m18 7h-5v2h5',
  refund: 'M4 10h10a6 6 0 0 1 0 12h-3M9 5l-5 5 5 5',
  card: 'M4 5h16a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V7a2 2 0 0 1 2-2ZM2 10h20M6 15h4',
  car: 'M4 10 6 5h12l2 5 2 2v6H2v-6l2-2Zm0 0h16M5 14h2m10 0h2M5 18v2m14-2v2',
  bill: 'M5 3h14v18l-4-2-3 2-3-2-4 2ZM9 8h6m-6 5h5',
  eye: 'M2 12Q12-3 22 12 12 27 2 12ZM15 12a3 3 0 1 1-6 0 3 3 0 0 1 6 0Z',
  hidden: 'M3 3l18 18M7 7q-3 2-5 5 6 9 14 6m4-3 2-3Q16 4 11 5',
};
</script>
<script setup>
const paths = shapes;
defineProps({ name: { type: String, required: true }, size: { type: Number, default: 18 } });
</script>
<template>
  <svg
    :width="size"
    :height="size"
    aria-hidden="true"
    viewBox="0 0 24 24"
    fill="none"
    stroke="currentColor"
    stroke-width="1.7"
    stroke-linecap="round"
    stroke-linejoin="round"
  >
    <path :d="paths[name]" />
  </svg>
</template>
