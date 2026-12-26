// Local browser bridge for teams without a trusted LAN certificate. No Java, DB or npm install.
import http from 'node:http';
import tls from 'node:tls';
import { isIPv4 } from 'node:net';
import { once } from 'node:events';
import { pathToFileURL } from 'node:url';
import { forward } from './share.mjs';

export async function connect(origin, fingerprint) {
  const target = URL.parse(origin);
  if (
    !target ||
    target.protocol !== 'https:' ||
    !isIPv4(target.hostname) ||
    target.href !== target.origin + '/' ||
    !/^(?:[A-F0-9]{2}:){31}[A-F0-9]{2}$/.test(fingerprint ?? '')
  ) {
    throw Error('请复制主机给出的完整连接命令，包含 HTTPS 地址和证书指纹。');
  }
  const host = target.hostname;
  const port = Number(target.port || 443);
  // Probe only for the public certificate. Send no HTTP requests or credentials on this socket.
  const socket = tls.connect({ host, port, rejectUnauthorized: false, minVersion: 'TLSv1.2' });
  socket.setTimeout(6000, () => socket.destroy(Error('无法连接主机，请检查联调地址、网络与防火墙。')));
  let certificate;
  try {
    await once(socket, 'secureConnect');
    certificate = socket.getPeerX509Certificate();
    if (certificate?.fingerprint256 !== fingerprint || !certificate.checkIP(host)) {
      throw Error('主机证书与连接命令不一致，已停止。请向主机确认最新指纹。');
    }
  } finally {
    socket.destroy();
  }
  const endpoint = { host, port, ca: certificate.toString() };
  const server = http.createServer((req, res) => {
    const local = '127.0.0.1:' + server.address().port;
    if (
      req.headers.host !== local ||
      (req.headers.origin && req.headers.origin !== 'http://' + local) ||
      (req.headers['sec-fetch-site'] && !['same-origin', 'none'].includes(req.headers['sec-fetch-site']))
    ) {
      res.writeHead(403).end();
      return;
    }
    forward(req, res, endpoint);
  });
  server.listen(0, '127.0.0.1');
  await once(server, 'listening');
  return {
    origin: 'http://127.0.0.1:' + server.address().port,
    close: () =>
      new Promise((resolve) => {
        server.close(resolve);
        server.closeAllConnections();
      }),
  };
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  connect(process.argv[2], process.argv[3])
    .then((client) => {
      console.log('请在本机浏览器打开 ' + client.origin + '/ 输入联调码。按 Ctrl+C 断开。');
      process.once('SIGINT', client.close);
      process.once('SIGTERM', client.close);
    })
    .catch((error) => {
      console.error(error.message);
      process.exitCode = 1;
    });
}
