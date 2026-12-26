import { execFile } from 'node:child_process';
import { randomBytes, timingSafeEqual, X509Certificate } from 'node:crypto';
import { mkdtemp, readFile, rm } from 'node:fs/promises';
import http from 'node:http';
import https from 'node:https';
import { BlockList, isIPv4 } from 'node:net';
import { networkInterfaces, tmpdir } from 'node:os';
import { join } from 'node:path';
import { parseArgs, promisify } from 'node:util';
import { pathToFileURL } from 'node:url';

const lan = new BlockList();
lan.addSubnet('10.0.0.0', 8);
lan.addSubnet('172.16.0.0', 12);
lan.addSubnet('192.168.0.0', 16);
const tail = new BlockList();
tail.addSubnet('100.64.0.0', 10);

// Only share one interface. VPNs with /32 addresses must be selected explicitly.
export function selectNetwork(host, interfaces = networkInterfaces()) {
  const choices = Object.values(interfaces)
    .flat()
    .filter(
      (i) =>
        i.family === 'IPv4' &&
        !i.internal &&
        (host ? i.address === host && (lan.check(host) || tail.check(host)) : lan.check(i.address)),
    );
  if (choices.length !== 1) throw Error('请使用 -LanAddress 指定本机的局域网或 Tailscale IPv4 地址。');
  const { address, cidr } = choices[0];
  const subnet = new BlockList();
  if (!tail.check(address)) {
    if (!cidr) throw Error('无法识别局域网掩码。');
    subnet.addSubnet(address, Number(cidr.split('/')[1]));
  }
  const allowed = tail.check(address) ? (ip) => tail.check(ip) : (ip) => lan.check(ip) && subnet.check(ip);
  return { host: address, allowed };
}

// Ephemeral, IP-specific TLS identity. No key or password in Git or command-line arguments.
export async function createIdentity(host) {
  if (!isIPv4(host)) throw Error('需要 IPv4 地址。');
  const dir = await mkdtemp(join(tmpdir(), 'ride-team-'));
  const file = join(dir, 'team.p12');
  const passphrase = randomBytes(24).toString('hex');
  const keytool = (...args) =>
    promisify(execFile)(
      'keytool',
      [...args, '-alias', 'team', '-keystore', file, '-storetype', 'PKCS12', '-storepass:env', 'RIDE_PFX_PASSWORD'],
      { encoding: 'buffer', windowsHide: true, env: { ...process.env, RIDE_PFX_PASSWORD: passphrase } },
    );
  try {
    await keytool(
      '-genkeypair',
      '-keyalg',
      'EC',
      '-groupname',
      'secp256r1',
      '-dname',
      'CN=Ride Team',
      '-validity',
      '7',
      '-ext',
      'SAN=ip:' + host,
      '-ext',
      'EKU=serverAuth',
      '-ext',
      'BC=ca:false',
      '-noprompt',
    );
    const { stdout: certificate } = await keytool('-exportcert');
    return { pfx: await readFile(file), passphrase, certificate };
  } finally {
    await rm(dir, { recursive: true, force: true });
  }
}

const page = await readFile(new URL('./join.html', import.meta.url), 'utf8');
const cookieName = '__Host-ride-team';
const requestHeaders = [
  'accept',
  'accept-language',
  'content-type',
  'content-length',
  'authorization',
  'cache-control',
  'if-none-match',
  'if-modified-since',
  'last-event-id',
  'idempotency-key',
  'x-request-id',
];

function respond(res, status, message, type = 'text/plain') {
  res.writeHead(status, { 'Content-Type': type + '; charset=utf-8', 'Cache-Control': 'no-store' });
  res.end(message);
}

async function enter(req, res, passcode, cookie) {
  let body = '';
  req.setEncoding('utf8');
  for await (const chunk of req) {
    body += chunk;
    if (body.length > 512) return respond(res, 413, '联调码过长');
  }
  const code = Buffer.from(new URLSearchParams(body).get('code') ?? '');
  if (code.length !== passcode.length || !timingSafeEqual(code, passcode)) {
    return respond(
      res,
      403,
      page.replace('请输入主机显示的联调码', '联调码不正确，请向主机确认最新的联调码'),
      'text/html',
    );
  }
  res.writeHead(303, {
    Location: '/',
    'Cache-Control': 'no-store',
    'Set-Cookie': cookie + '; Secure; HttpOnly; SameSite=Strict; Path=/',
  });
  res.end();
}

// Both hops use the same header allowlist. Only the pinned client sends the team cookie.
export function forward(req, res, { host, port, ca }) {
  const headers = Object.fromEntries(requestHeaders.filter((k) => k in req.headers).map((k) => [k, req.headers[k]]));
  if (ca) {
    const cookie = req.headers.cookie?.split(/;\s*/).find((item) => item.startsWith(cookieName + '='));
    if (cookie) headers.cookie = cookie;
  }
  const upstream = (ca ? https : http).request(
    { host, port, ca, rejectUnauthorized: true, method: req.method, path: req.url, headers },
    (response) => {
      for (const [key, value] of Object.entries(response.headers)) {
        if (['connection', 'keep-alive', 'transfer-encoding', 'location'].includes(key)) continue;
        if (key === 'set-cookie' && !ca) continue;
        res.setHeader(key, value);
      }
      // Keep redirects on the team origin even when Tomcat returns an absolute URL.
      if (response.headers.location) {
        const target = URL.parse(response.headers.location, 'http://127.0.0.1' + req.url);
        if (target && !target.pathname.startsWith('//'))
          res.setHeader('Location', target.pathname + target.search + target.hash);
      }
      res.writeHead(response.statusCode);
      res.flushHeaders();
      response.on('error', () => res.destroy());
      response.pipe(res); // do not buffer event streams or downloads
    },
  );
  upstream.on('error', () => {
    if (res.headersSent) res.destroy();
    else respond(res, 502, '主机后端连接中断，请联系主机检查一体化服务。');
  });
  res.on('close', () => upstream.destroy());
  req.pipe(upstream);
}

export async function startShare({
  host,
  port,
  backendPort,
  passcode,
  pfx,
  passphrase,
  allowed = (ip) => ip === '127.0.0.1',
}) {
  const key = Buffer.from(passcode);
  if (key.length < 12) throw Error('联调码过短。');
  const cookie = cookieName + '=' + randomBytes(32).toString('hex');
  const server = https.createServer({ pfx, passphrase, minVersion: 'TLSv1.2' }, (req, res) => {
    const authority = host + (server.address().port === 443 ? '' : ':' + server.address().port);
    res.setHeader('X-Content-Type-Options', 'nosniff');
    res.setHeader('X-Frame-Options', 'DENY');
    // Same-origin form posts need the real Origin for the join check.
    res.setHeader('Referrer-Policy', 'same-origin');
    if (
      !allowed(req.socket.remoteAddress) ||
      req.headers.host !== authority ||
      (req.headers.origin && req.headers.origin !== 'https://' + authority)
    ) {
      return respond(res, 403, '请使用主机提供的联调地址。');
    }
    const path = req.url.split('?', 1)[0];
    if (
      !path.startsWith('/') ||
      /[%;\\#]|\/\/|\/\.{1,2}(?:\/|$)/.test(path) ||
      /^\/(actuator|internal|api\/push|h2-console)(\/|$)/i.test(path)
    ) {
      return respond(res, 403, '该路径未开放。');
    }
    if (path === '/_team/join' && req.method === 'POST') {
      return enter(req, res, key, cookie).catch(() => res.destroy());
    }
    if (!req.headers.cookie?.split(/;\s*/).includes(cookie)) {
      if (req.method === 'GET' && !path.startsWith('/api/')) return respond(res, 200, page, 'text/html');
      return respond(res, 401, '请在联调首页输入联调码。');
    }
    if (!['GET', 'HEAD', 'POST', 'PUT', 'PATCH', 'DELETE'].includes(req.method)) return respond(res, 405, '');
    forward(req, res, { host: '127.0.0.1', port: backendPort });
  });
  await new Promise((resolve, reject) => {
    server.once('error', reject);
    server.listen(port, host, resolve);
  });
  return {
    origin: 'https://' + host + ':' + server.address().port,
    close: () =>
      new Promise((resolve) => {
        server.close(resolve);
        server.closeAllConnections();
      }),
  };
}

async function run() {
  const { values } = parseArgs({
    options: {
      host: { type: 'string' },
      port: { type: 'string', default: '8443' },
      'backend-port': { type: 'string', default: '8083' },
    },
  });
  const network = selectNetwork(values.host);
  const port = Number(values.port);
  const backendPort = Number(values['backend-port']);
  if (![port, backendPort].every((n) => Number.isInteger(n) && n > 0 && n <= 65535) || port === backendPort) {
    throw Error('请分别指定不同的共享端口和本机端口。');
  }
  const local = async (path) => {
    const res = await fetch('http://127.0.0.1:' + backendPort + path, {
      redirect: 'error',
      signal: AbortSignal.timeout(4000),
    });
    return res.ok && res.json();
  };
  async function ready() {
    const [ui, health] = await Promise.all([local('/api/ui/manifest'), local('/api/health')]).catch(() => []);
    return ui?.integrated === true && health?.mode === 'local-integration' && health.status === 'UP';
  }
  if (!(await ready())) {
    throw Error('请先在另一窗口运行 .\\start-unified.ps1，并确认本机端口 ' + backendPort + ' 已启动一体化后端。');
  }
  const identity = await createIdentity(network.host);
  const passcode = randomBytes(10).toString('hex');
  const share = await startShare({ ...network, port, backendPort, passcode, ...identity });
  console.log('行间　组员地址 ' + share.origin + '/');
  const fingerprint = new X509Certificate(identity.certificate).fingerprint256;
  console.log('组员在仓库目录运行以下命令（包含证书 SHA-256 指纹）');
  console.log('node tools/team/connect.mjs ' + share.origin + ' ' + fingerprint);
  console.log('本次联调码 ' + passcode);
  console.log('请仅向组员私下提供以上信息。按 Ctrl+C 结束共享，本机后端和数据库仍保留。');
  function stop() {
    clearInterval(monitor);
    return share.close();
  }
  const monitor = setInterval(async () => {
    if (!(await ready())) {
      console.error('一体化后端已停止响应，已关闭共享。');
      await stop();
    }
  }, 15000);
  process.once('SIGINT', stop);
  process.once('SIGTERM', stop);
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  run().catch((error) => {
    console.error(error.code === 'EADDRINUSE' ? '共享端口已占用，请检查已有入口或选择其他端口。' : error.message);
    process.exitCode = 1;
  });
}
