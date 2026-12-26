import { createServer } from 'node:http';
import { once } from 'node:events';
import { randomUUID } from 'node:crypto';

// 仅用于 browser-accounts 的临时进程。测试只替代两个外部 HTTP 响应，无法连接真实库。
export async function contractFixture() {
  const points = new Map([
    ['西安钟楼', '108.94708,34.26105'],
    ['西安大雁塔', '108.96434,34.21801'],
  ]);
  const key = randomUUID();
  const server = createServer((req, res) => {
    const { searchParams: query, pathname } = new URL(req.url, 'http://127.0.0.1');
    if (query.get('key') !== key) return res.writeHead(403).end();
    res.setHeader('content-type', 'application/json');
    const name = query.get('keywords');
    if (pathname === '/v3/assistant/inputtips' && points.has(name)) {
      res.end(JSON.stringify({ status: '1', tips: [{ name, location: points.get(name), adcode: '610100' }] }));
    } else if (pathname === '/v3/direction/driving' && query.get('origin') && query.get('destination')) {
      res.end(JSON.stringify({ status: '1', route: { paths: [{ distance: '5800', duration: '1040' }] } }));
    } else res.writeHead(404).end();
  });
  server.listen(0, '127.0.0.1');
  await once(server, 'listening');
  return {
    env: { AMAP_WEB_KEY: key, AMAP_SIGN_PRIVATE_KEY: '', AMAP_BASE_URL: 'http://127.0.0.1:' + server.address().port },
    close() {
      server.close();
      server.closeAllConnections();
    },
  };
}
