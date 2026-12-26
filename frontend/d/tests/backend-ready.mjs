import { setTimeout as delay } from 'node:timers/promises';

// Tomcat 打印端口时，索引和管理员初始化可能还没有结束。
export async function waitForReady(origin) {
  const deadline = Date.now() + 60000;
  while (Date.now() < deadline) {
    const response = await fetch(origin + '/api/health', { signal: AbortSignal.timeout(10000) });
    const { status } = await response.json();
    if (response.ok && status === 'UP') return;
    if (response.status !== 503 || status !== 'NOT_READY') {
      throw Error('测试服务健康检查失败，HTTP ' + response.status);
    }
    await delay(300);
  }
  throw Error('测试服务初始化超时');
}
