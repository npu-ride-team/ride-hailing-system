<script setup lang="ts">
import { RouterView } from 'vue-router';
import { integrated, useSession } from './stores/session';

const session = useSession();
function retry() {
  window.location.reload();
}
</script>

<template>
  <p v-if="integrated && !session.identity && session.message" role="alert">
    {{ session.message }} <button @click="retry">重新连接</button>
  </p>
  <RouterView v-else />
</template>
