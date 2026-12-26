<script setup lang="ts">
const props = defineProps<{
  terminal: 'passenger' | 'driver' | 'admin';
  token?: string;
  routeId?: string;
}>();
const enabled = import.meta.env.VITE_D_PORTAL === 'true';
function openPortal() {
  const url = new URL('/d-console/', location.origin);
  url.searchParams.set('terminal', props.terminal);
  if (props.routeId) url.searchParams.set('routeId', props.routeId);
  sessionStorage.removeItem('ride.d.handoff');
  if (import.meta.env.VITE_D_SHARE_LOGIN === 'true' && props.token) {
    sessionStorage.setItem('ride.d.handoff', props.token);
  }
  location.assign(url.href);
}
</script>
<template>
  <button type="button" v-if="enabled" @click="openPortal"><slot /></button>
</template>
