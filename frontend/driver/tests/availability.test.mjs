import test from 'node:test';
import assert from 'node:assert/strict';
import { fileURLToPath } from 'node:url';
import { createServer } from 'vite';

test('运营城市在保存前取车辆资格、城市服务和自愿兼接的交集', async (t) => {
  const vite = await createServer({
    root: fileURLToPath(new URL('../', import.meta.url)),
    configFile: false,
    envFile: false,
    resolve: { alias: { '@rh/api': fileURLToPath(new URL('../../packages/api/src/index.ts', import.meta.url)) } },
    server: { middlewareMode: true, hmr: false, ws: false, watch: null },
    optimizeDeps: { noDiscovery: true },
    logLevel: 'error',
  });
  t.after(() => vite.close());
  const { availableTypes, availabilityLabel, optionalTypes } = await vite.ssrLoadModule(
    '/src/features/c-city/availability.ts',
  );
  assert.deepEqual(optionalTypes('PREMIUM'), ['ECONOMY', 'STANDARD']);
  assert.deepEqual(optionalTypes('STANDARD'), ['ECONOMY']);
  assert.deepEqual(optionalTypes('ECONOMY'), []);

  const city = { cityCode: 'XIAN', opened: true, carTypes: ['ECONOMY'] };
  const car = { cityCode: 'XIAN', eligible: true, vehicleType: 'PREMIUM' };
  assert.deepEqual(availableTypes(city, car), []);
  assert.match(availabilityLabel(city, car), /未开通舒适型.*兼接经济型/);
  const optedIn = { ...car, additionalServiceTypes: ['ECONOMY', 'STANDARD'] };
  assert.deepEqual(availableTypes(city, optedIn), ['ECONOMY']);
  assert.deepEqual(availableTypes({ ...city, opened: false }, optedIn), []);
  assert.deepEqual(availableTypes({ ...city, cityCode: 'BEIJING' }, optedIn), []);
  assert.deepEqual(availableTypes(city, { ...optedIn, eligible: false }), []);

  const all = { ...city, carTypes: ['ECONOMY', 'STANDARD', 'PREMIUM'] };
  assert.deepEqual(availableTypes(all, optedIn), all.carTypes);
  assert.deepEqual(availableTypes(all, { ...optedIn, additionalServiceTypes: ['STANDARD'] }), ['STANDARD', 'PREMIUM']);
  assert.deepEqual(availableTypes(all, { ...optedIn, vehicleType: 'ECONOMY' }), ['ECONOMY']);
});
