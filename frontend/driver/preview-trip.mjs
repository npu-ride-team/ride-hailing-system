import { once } from 'node:events';
import { createServer, request } from 'node:http';
import { extname } from 'node:path';
import { fileURLToPath } from 'node:url';
import { build } from 'vite';
import { readFileSync } from 'node:fs';
import { buildHorse } from '../assistant/build.mjs';
import { customerDesk } from '../assistant/desk.mjs';
import { createCloud } from '../assistant/cloud.mjs';

import { checkSeparators } from '../../tools/quality/check-separators.mjs';

checkSeparators();
const host = '127.0.0.1';
const types = {
  '.html': 'text/html; charset=utf-8',
  '.js': 'text/javascript; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.svg': 'image/svg+xml',
  '.png': 'image/png',
  '.woff2': 'font/woff2',
};

// Mirror build-unified.mjs without writing to the running application's static directory.
async function buildDriver() {
  const { output } = await build({
    root: fileURLToPath(new URL('.', import.meta.url)),
    base: '/driver/',
    mode: 'trip-demo',
    configLoader: 'runner',
    logLevel: 'warn',
    build: { write: false },
  });
  const files = new Map(
    output.map((file) => ['/driver/' + file.fileName, file.type === 'chunk' ? file.code : file.source]),
  );
  const html = files.get('/driver/index.html');
  const entry = html?.match(/<script type="module"[^>]* src="(\/driver\/[^"]+)"[^>]*><\/script>/);
  const mount = '<div id="app"></div>';
  if (!entry || !files.has(entry[1]) || !html.includes(mount)) throw Error('司机端页面构建失败');
  files.set(
    '/driver/index.html',
    html
      .replace(entry[0], '')
      .replace(
        mount,
        [
          '<header id="appHeader" hidden></header>',
          '<div id="notice" role="status"></div>',
          '<div id="workspace" hidden>' + mount + '</div>',
          '<script src="/ui.js"></script>',
          '<script src="/portal.js" data-page="driver" data-entry="' + entry[1] + '"></script>',
        ].join('\n    '),
      ),
  );
  return files;
}

function forward(req, res, port) {
  const headers = { ...req.headers, host: host + ':' + port };
  const shell = req.url.split('?')[0] === '/ui.js';
  if (shell) {
    headers['accept-encoding'] = 'identity';
    delete headers['if-none-match'];
    delete headers['if-modified-since'];
  }
  if (headers.origin) headers.origin = 'http://' + headers.host;
  delete headers.connection;
  const upstream = request({ hostname: host, port, method: req.method, path: req.url, headers }, (reply) => {
    const location = reply.headers.location;
    const base = 'http://' + headers.host;
    if (location?.startsWith(base + '/')) reply.headers.location = location.slice(base.length);
    delete reply.headers.connection;
    if (shell && reply.statusCode === 200 && !reply.headers['content-encoding']) {
      delete reply.headers['content-length'];
      delete reply.headers.etag;
      reply.headers['cache-control'] = 'no-store';
      res.writeHead(200, reply.headers);
      reply.on('error', () => res.destroy());
      reply.pipe(res, { end: false });
      reply.on('end', () => res.end("\n;import('/tang/start.js').then(m=>m.mount(ui,true))\n"));
      return;
    }
    res.writeHead(reply.statusCode, reply.headers);
    res.flushHeaders();
    reply.on('error', () => res.destroy());
    reply.pipe(res); // Stream SSE events as they arrive.
  });
  res.on('close', () => upstream.destroy());
  upstream.on('error', () => {
    if (res.headersSent) return res.destroy();
    res
      .writeHead(502, { 'Content-Type': types['.html'] })
      .end('请先启动本机 ' + port + ' 端口的网约车服务，再刷新页面。');
  });
  req.pipe(upstream);
}

export async function startPreview({ backendPort = 8083, port = 8084 } = {}) {
  if (
    !Number.isInteger(backendPort) ||
    backendPort < 1 ||
    backendPort > 65535 ||
    !Number.isInteger(port) ||
    port < 0 ||
    port > 65535 ||
    port === backendPort
  ) {
    throw Error('请使用不同的本机端口');
  }
  const files = await buildDriver();
  files.set('/tang/horse.js', await buildHorse());
  for (const file of [
    'panel.css',
    'tang.png',
    'start.js',
    'support.js',
    'answers.js',
    'page-help.js',
    'intent.js',
    'THREE-LICENSE.txt',
  ]) {
    files.set(
      '/tang/' + file,
      readFileSync(new URL('../../backend/src/main/resources/static/tang/' + file, import.meta.url)),
    );
  }
  // Only the previous packaged service needs the local compatibility store.
  const manifest = await fetch('http://127.0.0.1:' + backendPort + '/api/ui/manifest', {
    signal: AbortSignal.timeout(5000),
  }).then((r) => r.json());
  const desk = manifest.tangDesk ? null : customerDesk(backendPort, backendPort === 8083 && port === 8084);
  // Never enable the user's paid service inside a disposable integration test.
  const cloud = createCloud({
    backendPort,
    ...(backendPort === 8083 && port === 8084 ? {} : { readKey: async () => '' }),
  });
  const server = createServer((req, res) => {
    const authority = host + ':' + server.address().port;
    if (req.headers.host !== authority || (req.headers.origin && req.headers.origin !== 'http://' + authority)) {
      return res.writeHead(403).end();
    }
    const [path] = req.url.split('?', 1);
    if (!path.startsWith('/') || path.startsWith('//') || /\\|%2f|%5c|%2e|\/\.{1,2}(\/|$)/i.test(path)) {
      return res.writeHead(400).end();
    }
    if (path === '/api/tang/cloud') return void cloud(req, res);
    if (desk && path.startsWith('/api/tang/')) return void desk.handle(req, res);
    if (path !== '/driver' && !path.startsWith('/driver/') && !path.startsWith('/tang/'))
      return forward(req, res, backendPort);
    if (!['GET', 'HEAD'].includes(req.method)) return res.writeHead(405).end();
    if ((path.startsWith('/driver/assets/') || path.startsWith('/tang/')) && !files.has(path))
      return res.writeHead(404).end();
    const file = files.has(path) ? path : '/driver/index.html';
    res
      .writeHead(200, {
        'Content-Type': types[extname(file)] || 'application/octet-stream',
        'Cache-Control': 'no-store',
      })
      .end(files.get(file));
  });
  server.listen(port, host);
  await once(server, 'listening');
  return {
    origin: 'http://' + host + ':' + server.address().port,
    close: () =>
      new Promise((resolve) => {
        server.close(() => {
          desk?.close();
          resolve();
        });
        server.closeAllConnections();
      }),
  };
}

if (process.argv[1] === import.meta.filename) {
  try {
    const { origin } = await startPreview();
    console.log('请保持此窗口和原 8083 服务运行。按 Ctrl+C 可结束模拟服务。');
    console.log('请先关闭原司机页面，再用原司机账号重新登录，模拟定位会上报到原订单。');
    console.log('司机入口 ' + origin + '/driver/workbench');
  } catch (error) {
    console.error(
      error.code === 'EADDRINUSE'
        ? '本机 8084 端口已被占用。如已启动模拟服务，请打开 http://127.0.0.1:8084/driver/workbench'
        : error.message,
    );
    process.exitCode = 1;
  }
}
