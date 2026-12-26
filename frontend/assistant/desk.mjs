import { DatabaseSync } from 'node:sqlite';
import { mkdirSync } from 'node:fs';
import { fileURLToPath } from 'node:url';

// Same-origin preview service. Always resolve identity and order rights in the owning Java application.
export function customerDesk(backendPort, persistent = false) {
  const dir = new URL('../../backend/data/', import.meta.url);
  if (persistent) mkdirSync(dir, { recursive: true });
  const db = new DatabaseSync(persistent ? fileURLToPath(new URL('tang.sqlite', dir)) : ':memory:');
  db.exec(`CREATE TABLE IF NOT EXISTS ticket(
    id INTEGER PRIMARY KEY, owner TEXT NOT NULL, role TEXT NOT NULL, orderId TEXT,
    subject TEXT NOT NULL, state TEXT NOT NULL, updated INTEGER NOT NULL, rating INTEGER);
    CREATE INDEX IF NOT EXISTS ticket_owner ON ticket(owner,updated);
    CREATE TABLE IF NOT EXISTS message(id INTEGER PRIMARY KEY,ticketId INTEGER NOT NULL,
    sender TEXT NOT NULL, content TEXT NOT NULL, sent INTEGER NOT NULL);
    CREATE INDEX IF NOT EXISTS msg_ticket ON message(ticketId,id)`);
  const fail = (status, message) => {
    throw Object.assign(Error(message), { status });
  };
  async function handle(req, res) {
    const send = (status, value) => {
      res.writeHead(status, { 'Content-Type': 'application/json;charset=utf-8', 'Cache-Control': 'no-store' });
      res.end(JSON.stringify(value));
    };
    try {
      const authorization = req.headers.authorization;
      if (!authorization?.startsWith('Bearer ')) fail(401, '请先登录');
      async function get(path) {
        const response = await fetch('http://127.0.0.1:' + backendPort + '/api/' + path, {
          headers: { authorization },
          redirect: 'error',
          signal: AbortSignal.timeout(5000),
        });
        if (!response.ok) fail(response.status, '请检查登录状态和订单权限');
        return response.json();
      }
      const who = await get('auth/me');
      if (!who.id || !who.role || !who.username) fail(401, '未获取到用户身份');
      const owner = JSON.stringify([who.id, who.role, who.username]);
      const admin = who.role === 'ADMIN';
      const match = /^\/api\/tang\/tickets(?:\/([1-9]\d*))?$/.exec(req.url);
      if (!match) fail(404, '找不到此服务');
      const id = Number(match[1] || 0);
      if (!Number.isSafeInteger(id)) fail(400, '工单编号错误');
      const ticket = id ? db.prepare('SELECT * FROM ticket WHERE id=?').get(id) : null;
      if (id && (!ticket || (!admin && ticket.owner !== owner))) fail(404, '未找到工单');
      if (req.method === 'GET') {
        if (id) {
          const messages = db
            .prepare('SELECT id,content,sender,sent FROM message WHERE ticketId=? ORDER BY id DESC LIMIT 100')
            .all(id);
          return send(200, { state: ticket.state, rating: ticket.rating, messages: messages.reverse() });
        }
        const sql =
          'SELECT id,role,orderId,state,subject,updated,rating FROM ticket ' +
          (admin ? '' : 'WHERE owner=? ') +
          "ORDER BY state='CLOSED',updated DESC LIMIT 80";
        return send(200, db.prepare(sql).all(...(admin ? [] : [owner])));
      }
      if (req.method !== 'POST' || !req.headers['content-type']?.startsWith('application/json'))
        fail(400, '请求格式错误');
      let raw = '';
      req.setEncoding('utf8');
      for await (const part of req) {
        raw += part;
        if (raw.length > 6000) fail(413, '内容太长');
      }
      let data;
      try {
        data = JSON.parse(raw);
      } catch {
        fail(400, '格式错误');
      }
      const content = typeof data?.text === 'string' ? data.text.trim() : '';
      const orderId = String(data?.orderId || '');
      if (!id) {
        if (admin) fail(403, '请在工作台选择会话');
        if (orderId) {
          if (!/^[1-9]\d{0,18}$/.test(orderId)) fail(400, '订单编号错误');
          const { order } = await get('order-history/' + orderId);
          if (String(order?.id) !== orderId) fail(403, '不能访问此订单');
        }
      }
      const now = Date.now();
      // All reads below and the write run synchronously, after the last await.
      const current = id ? db.prepare('SELECT state,rating FROM ticket WHERE id=?').get(id) : null;
      if (current?.state === 'CLOSED') {
        if (!admin && !current.rating && Number.isInteger(data.rating) && data.rating >= 1 && data.rating <= 5) {
          db.prepare('UPDATE ticket SET rating=? WHERE id=?').run(data.rating, id);
          return send(200, { id });
        }
        fail(409, '本次服务已结束');
      }
      if (!content || content.length > 600) fail(400, '请填写 1 至 600 字的问题或回复');
      if (!id && db.prepare("SELECT count(*) AS n FROM ticket WHERE owner=? AND state!='CLOSED'").get(owner).n >= 8)
        fail(409, '已有多条待处理的会话，请在原会话内补充');
      if (data.close && !admin) fail(403, '仅客服可以结单');
      db.exec('BEGIN');
      let target = id;
      try {
        if (!id)
          target = db
            .prepare("INSERT INTO ticket(owner,role,orderId,subject,state,updated) VALUES(?,?,?,?,'WAITING',?)")
            .run(owner, who.role, orderId || null, content.slice(0, 72), now).lastInsertRowid;
        db.prepare('INSERT INTO message(ticketId,sender,content,sent) VALUES(?,?,?,?)').run(
          target,
          admin ? 'ADMIN' : who.role,
          content,
          now,
        );
        const state = admin ? (data.close ? 'CLOSED' : 'REPLIED') : 'WAITING';
        db.prepare('UPDATE ticket SET state=?,updated=? WHERE id=?').run(state, now, target);
        db.exec('COMMIT');
      } catch (error) {
        db.exec('ROLLBACK');
        throw error;
      }
      send(200, { id: target });
    } catch (error) {
      send(error.status || 503, { message: error.status ? error.message : '客服连接暂不可用，请稍后重试' });
    }
  }
  return { handle, close: () => db.close() };
}
