import { ref } from 'vue';
export function useAction() {
  const busy = ref(false),
    message = ref(''),
    failed = ref(false);
  async function run(task, success = '') {
    if (busy.value) return;
    busy.value = true;
    message.value = '';
    failed.value = false;
    try {
      const result = await task();
      message.value = success;
      return result;
    } catch (error) {
      failed.value = true;
      message.value = error.message || '操作未完成';
    } finally {
      busy.value = false;
    }
  }
  return { busy, message, failed, run };
}
