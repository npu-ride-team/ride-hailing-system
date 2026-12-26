<script setup>
import { ref } from 'vue';
defineProps({ busy: Boolean });
const emit = defineEmits(['search']);
const query = ref('');
</script>

<template>
  <div class="actions">
    <input
      v-model.trim="query"
      type="search"
      maxlength="60"
      :disabled="busy"
      placeholder="城市名称或编码"
      aria-label="城市名称或编码"
      @keydown.enter.prevent="!$event.isComposing && emit('search', query)"
    />
    <button type="button" class="secondary" :disabled="busy" @click="emit('search', query)"> 搜索城市 </button>
    <button
      v-if="query"
      type="button"
      class="text"
      :disabled="busy"
      @click="
        query = '';
        emit('search', '');
      "
      >全部城市</button
    >
  </div>
</template>

<style scoped>
input {
  flex: 1 1 10rem;
  min-width: 0;
}
</style>
