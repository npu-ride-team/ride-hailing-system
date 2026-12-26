import { ref } from 'vue';

export function useCityPages(client, passenger = false) {
  const cities = ref([]);
  const page = ref(0);
  const sort = ref('code');
  let search = '';
  async function load(next = page.value, query = search) {
    const params = new URLSearchParams({ page: next, size: 20, sort: sort.value });
    if (query) params.set('q', query);
    const first = passenger && !next && !query;
    const items = await client.price(first ? '/cities' : '/cities?' + params);
    cities.value = passenger ? items.filter((item) => item.enabled) : items;
    page.value = next;
    search = query;
  }
  return { cities, page, sort, load };
}
