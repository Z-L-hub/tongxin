'use strict';

const crypto = require('node:crypto');
const fs = require('node:fs');
const http = require('node:http');
const path = require('node:path');
const webPush = require('web-push');

const ALLOWED_ORIGINS = new Set([
  'https://z-l-hub.github.io',
  'https://37npkj10mud5b06sx7a.traesite.cn'
]);
const MAX_BODY_BYTES = 64 * 1024;
const MAX_EVERY_SECONDS = 365 * 24 * 60 * 60;
const MAX_NEXT_AT_AHEAD_MS = 366 * 24 * 60 * 60 * 1000;
const SNAPSHOT_DIR = path.join(process.env.TMPDIR || '/tmp', 'tongxin-push');
const SNAPSHOT_FILE = path.join(SNAPSHOT_DIR, 'subscriptions.json');
const VAPID_PUBLIC_KEY = (process.env.VAPID_PUBLIC_KEY || '').trim();
const VAPID_PRIVATE_KEY = (process.env.VAPID_PRIVATE_KEY || '').trim();
const PORT = Number(process.env.PORT || 8000);

if (!VAPID_PUBLIC_KEY || !VAPID_PRIVATE_KEY) {
  console.error('请通过环境变量设置 VAPID_PUBLIC_KEY 和 VAPID_PRIVATE_KEY');
  process.exit(1);
}
if (!Number.isInteger(PORT) || PORT < 1 || PORT > 65535) {
  console.error('PORT 必须是 1 到 65535 之间的整数');
  process.exit(1);
}

try {
  webPush.setVapidDetails(
    process.env.VAPID_SUBJECT || 'mailto:admin@example.com',
    VAPID_PUBLIC_KEY,
    VAPID_PRIVATE_KEY
  );
} catch {
  console.error('VAPID 密钥无效');
  process.exit(1);
}

const subscriptions = new Map();
let persistQueue = Promise.resolve();
let scanInProgress = false;

class HttpError extends Error {
  constructor(statusCode, code, message) {
    super(message);
    this.statusCode = statusCode;
    this.code = code;
  }
}

function invalid(message) {
  return new HttpError(400, 'INVALID_REQUEST', message);
}

function applyCors(req, res) {
  const origin = req.headers.origin;
  res.setHeader('Vary', 'Origin');
  if (origin && ALLOWED_ORIGINS.has(origin)) {
    res.setHeader('Access-Control-Allow-Origin', origin);
  }
}

function sendJson(req, res, statusCode, body) {
  const data = Buffer.from(JSON.stringify(body));
  applyCors(req, res);
  res.writeHead(statusCode, {
    'Content-Type': 'application/json; charset=utf-8',
    'Content-Length': data.length,
    'X-Content-Type-Options': 'nosniff'
  });
  res.end(data);
}

function sendError(req, res, error) {
  if (res.headersSent) {
    res.end();
    return;
  }
  if (error instanceof HttpError) {
    sendJson(req, res, error.statusCode, {
      error: error.code,
      message: error.message
    });
    return;
  }
  console.error('请求处理失败');
  sendJson(req, res, 500, {
    error: 'INTERNAL_ERROR',
    message: '服务器内部错误'
  });
}

function readJson(req) {
  const lengthHeader = req.headers['content-length'];
  if (lengthHeader !== undefined) {
    const length = Number(lengthHeader);
    if (!Number.isSafeInteger(length) || length < 0) {
      req.resume();
      return Promise.reject(invalid('Content-Length 无效'));
    }
    if (length > MAX_BODY_BYTES) {
      req.resume();
      return Promise.reject(new HttpError(413, 'PAYLOAD_TOO_LARGE', '请求体不能超过 64 KiB'));
    }
  }

  return new Promise((resolve, reject) => {
    let size = 0;
    let settled = false;
    let chunks = [];

    req.on('data', (chunk) => {
      if (settled) return;
      size += chunk.length;
      if (size > MAX_BODY_BYTES) {
        settled = true;
        chunks = [];
        reject(new HttpError(413, 'PAYLOAD_TOO_LARGE', '请求体不能超过 64 KiB'));
        return;
      }
      chunks.push(chunk);
    });

    req.on('end', () => {
      if (settled) return;
      settled = true;
      if (size === 0) {
        reject(invalid('请求体必须是 JSON 对象'));
        return;
      }
      let body;
      try {
        body = JSON.parse(Buffer.concat(chunks).toString('utf8'));
      } catch {
        reject(invalid('JSON 格式无效'));
        return;
      }
      if (!body || typeof body !== 'object' || Array.isArray(body)) {
        reject(invalid('请求体必须是 JSON 对象'));
        return;
      }
      resolve(body);
    });

    req.on('aborted', () => {
      if (settled) return;
      settled = true;
      reject(invalid('请求已中断'));
    });
    req.on('error', () => {
      if (settled) return;
      settled = true;
      reject(invalid('请求读取失败'));
    });
  });
}

function validateClientId(value) {
  if (
    typeof value !== 'string' ||
    value.length < 1 ||
    value.length > 128 ||
    !/^[A-Za-z0-9][A-Za-z0-9._:-]*$/.test(value)
  ) {
    throw invalid('clientId 必须为 1 到 128 位安全字符');
  }
  return value;
}

function decodeKey(value, expectedLength, name) {
  if (
    typeof value !== 'string' ||
    value.length > 256 ||
    !/^[A-Za-z0-9_-]+={0,2}$/.test(value)
  ) {
    throw invalid(`${name} 必须是有效的 Base64URL 字符串`);
  }
  const normalized = value.replace(/-/g, '+').replace(/_/g, '/').replace(/=+$/, '');
  const padded = normalized + '='.repeat((4 - (normalized.length % 4)) % 4);
  const decoded = Buffer.from(padded, 'base64');
  if (decoded.length !== expectedLength) {
    throw invalid(`${name} 长度无效`);
  }
  return decoded;
}

function validateSubscription(value) {
  if (!value || typeof value !== 'object' || Array.isArray(value)) {
    throw invalid('subscription 必须是对象');
  }
  if (typeof value.endpoint !== 'string' || value.endpoint.length > 4096) {
    throw invalid('subscription.endpoint 无效');
  }
  let endpoint;
  try {
    endpoint = new URL(value.endpoint);
  } catch {
    throw invalid('subscription.endpoint 必须是有效 URL');
  }
  if (endpoint.protocol !== 'https:' || !endpoint.hostname || endpoint.username || endpoint.password) {
    throw invalid('subscription.endpoint 必须是无凭据的 HTTPS URL');
  }
  if (!value.keys || typeof value.keys !== 'object' || Array.isArray(value.keys)) {
    throw invalid('subscription.keys 必须是对象');
  }
  const p256dh = decodeKey(value.keys.p256dh, 65, 'p256dh');
  if (p256dh[0] !== 4) {
    throw invalid('p256dh 必须是未压缩的 P-256 公钥');
  }
  decodeKey(value.keys.auth, 16, 'auth');

  const subscription = {
    endpoint: endpoint.href,
    keys: {
      p256dh: value.keys.p256dh,
      auth: value.keys.auth
    }
  };
  if (value.expirationTime !== undefined && value.expirationTime !== null) {
    if (!Number.isSafeInteger(value.expirationTime) || value.expirationTime < 0) {
      throw invalid('subscription.expirationTime 无效');
    }
    subscription.expirationTime = value.expirationTime;
  }
  return subscription;
}

function validateEvery(value, name) {
  if (!Number.isSafeInteger(value) || value < 1 || value > MAX_EVERY_SECONDS) {
    throw invalid(`${name} 必须是 1 到 ${MAX_EVERY_SECONDS} 之间的整数秒数`);
  }
  return value;
}

function validateNextAt(value, name) {
  if (
    !Number.isSafeInteger(value) ||
    value < 0 ||
    value > Date.now() + MAX_NEXT_AT_AHEAD_MS
  ) {
    throw invalid(`${name} 必须是合理范围内的毫秒时间戳`);
  }
  return value;
}

function validateSettings(value) {
  if (!value || typeof value !== 'object' || Array.isArray(value)) {
    throw invalid('settings 必须是对象');
  }
  if (typeof value.mjName !== 'string' || !value.mjName.trim() || value.mjName.trim().length > 40) {
    throw invalid('mjName 必须为 1 到 40 个字符');
  }
  if (typeof value.chatEnabled !== 'boolean' || typeof value.letterEnabled !== 'boolean') {
    throw invalid('chatEnabled 和 letterEnabled 必须是布尔值');
  }
  return {
    mjName: value.mjName.trim(),
    chatEnabled: value.chatEnabled,
    chatEvery: validateEvery(value.chatEvery, 'chatEvery'),
    letterEnabled: value.letterEnabled,
    letterEvery: validateEvery(value.letterEvery, 'letterEvery'),
    chatNextAt: validateNextAt(value.chatNextAt, 'chatNextAt'),
    letterNextAt: validateNextAt(value.letterNextAt, 'letterNextAt')
  };
}

function validateSubscribe(body) {
  return {
    clientId: validateClientId(body.clientId),
    subscription: validateSubscription(body.subscription),
    settings: validateSettings(body.settings)
  };
}

async function loadSubscriptions() {
  let parsed;
  try {
    parsed = JSON.parse(await fs.promises.readFile(SNAPSHOT_FILE, 'utf8'));
    if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
      throw new Error('invalid snapshot');
    }
  } catch {
    console.warn('订阅快照不存在或损坏，使用空订阅列表');
    return;
  }

  let ignored = 0;
  for (const [key, value] of Object.entries(parsed)) {
    try {
      const record = validateSubscribe(value);
      if (record.clientId !== key) throw invalid('clientId 与快照键不一致');
      subscriptions.set(record.clientId, record);
    } catch {
      ignored += 1;
    }
  }
  if (ignored) console.warn(`已忽略 ${ignored} 条无效订阅快照记录`);
}

function persistSubscriptions() {
  const snapshot = JSON.stringify(Object.fromEntries(subscriptions), null, 2);
  const writeSnapshot = async () => {
    await fs.promises.mkdir(SNAPSHOT_DIR, { recursive: true });
    const temporaryFile = `${SNAPSHOT_FILE}.${process.pid}.${crypto.randomBytes(6).toString('hex')}.tmp`;
    try {
      await fs.promises.writeFile(temporaryFile, snapshot, { encoding: 'utf8', mode: 0o600 });
      await fs.promises.rename(temporaryFile, SNAPSHOT_FILE);
    } finally {
      await fs.promises.rm(temporaryFile, { force: true }).catch(() => {});
    }
  };
  const operation = persistQueue.then(writeSnapshot, writeSnapshot);
  persistQueue = operation.catch(() => {});
  return operation;
}

function makePayload(record, kind) {
  if (kind === 'chat') {
    return {
      kind,
      title: '同心 · 新消息',
      body: `${record.settings.mjName}给你发来了新消息，点我查看`,
      url: './?push=chat'
    };
  }
  if (kind === 'letter') {
    return {
      kind,
      title: '同心 · 新的来信',
      body: `${record.settings.mjName}写了一封信给你，点我查收`,
      url: './?push=letter'
    };
  }
  return {
    kind: 'test',
    title: '同心 · 测试通知',
    body: '这是一条来自同心的测试通知',
    url: './?push=test'
  };
}

function deliver(record, kind) {
  return webPush.sendNotification(record.subscription, JSON.stringify(makePayload(record, kind)), {
    TTL: 60
  });
}

function isExpiredSubscription(error) {
  return error && (error.statusCode === 404 || error.statusCode === 410);
}

async function scanSubscriptions() {
  if (scanInProgress) return;
  scanInProgress = true;
  let changed = false;
  try {
    const now = Date.now();
    const deliveries = [];
    for (const record of subscriptions.values()) {
      for (const kind of ['chat', 'letter']) {
        const suffix = kind === 'chat' ? 'chat' : 'letter';
        const enabledKey = `${suffix}Enabled`;
        const everyKey = `${suffix}Every`;
        const nextKey = `${suffix}NextAt`;
        if (record.settings[enabledKey] && record.settings[nextKey] <= now) {
          record.settings[nextKey] = now + record.settings[everyKey] * 1000;
          changed = true;
          deliveries.push({ record, kind });
        }
      }
    }

    for (const { record, kind } of deliveries) {
      try {
        await deliver(record, kind);
      } catch (error) {
        if (
          isExpiredSubscription(error) &&
          subscriptions.get(record.clientId) === record
        ) {
          subscriptions.delete(record.clientId);
          changed = true;
        } else {
          console.error(`定时 ${kind} 通知发送失败`);
        }
      }
    }
    if (changed) await persistSubscriptions();
  } catch {
    console.error('定时扫描或快照保存失败');
  } finally {
    scanInProgress = false;
  }
}

async function handleRequest(req, res) {
  if (req.method === 'OPTIONS') {
    const origin = req.headers.origin;
    if (origin && !ALLOWED_ORIGINS.has(origin)) {
      sendJson(req, res, 403, { error: 'ORIGIN_NOT_ALLOWED', message: '请求来源不被允许' });
      return;
    }
    applyCors(req, res);
    res.writeHead(204, {
      'Access-Control-Allow-Methods': 'GET, POST, OPTIONS',
      'Access-Control-Allow-Headers': 'Content-Type',
      'Access-Control-Max-Age': '600'
    });
    res.end();
    return;
  }

  let pathname;
  try {
    pathname = new URL(req.url, 'http://localhost').pathname;
  } catch {
    throw invalid('请求路径无效');
  }
  const methods = {
    '/api/health': 'GET',
    '/api/push/config': 'GET',
    '/api/push/subscribe': 'POST',
    '/api/push/unsubscribe': 'POST',
    '/api/push/test': 'POST'
  };
  if (!methods[pathname]) {
    throw new HttpError(404, 'NOT_FOUND', '接口不存在');
  }
  if (req.method !== methods[pathname]) {
    res.setHeader('Allow', methods[pathname]);
    throw new HttpError(405, 'METHOD_NOT_ALLOWED', '请求方法不被允许');
  }

  if (pathname === '/api/health') {
    sendJson(req, res, 200, { ok: true, service: 'tongxin-push' });
    return;
  }
  if (pathname === '/api/push/config') {
    sendJson(req, res, 200, { publicKey: VAPID_PUBLIC_KEY });
    return;
  }

  const body = await readJson(req);
  const clientId = validateClientId(body.clientId);
  if (pathname === '/api/push/subscribe') {
    const record = validateSubscribe(body);
    subscriptions.set(clientId, record);
    await persistSubscriptions();
    sendJson(req, res, 200, { ok: true });
    return;
  }
  if (pathname === '/api/push/unsubscribe') {
    const removed = subscriptions.delete(clientId);
    if (removed) await persistSubscriptions();
    sendJson(req, res, 200, { ok: true, removed });
    return;
  }

  const record = subscriptions.get(clientId);
  if (!record) {
    throw new HttpError(404, 'SUBSCRIPTION_NOT_FOUND', '未找到该客户端的订阅');
  }
  try {
    await deliver(record, 'test');
  } catch (error) {
    if (isExpiredSubscription(error)) {
      if (subscriptions.get(clientId) === record) {
        subscriptions.delete(clientId);
        await persistSubscriptions();
      }
      throw new HttpError(410, 'SUBSCRIPTION_GONE', '订阅已失效并删除');
    }
    console.error('测试通知发送失败');
    throw new HttpError(502, 'PUSH_SEND_FAILED', '测试通知发送失败');
  }
  sendJson(req, res, 200, { ok: true });
}

const server = http.createServer((req, res) => {
  handleRequest(req, res).catch((error) => sendError(req, res, error));
});
server.requestTimeout = 15000;
server.headersTimeout = 10000;

async function main() {
  await loadSubscriptions();
  server.listen(PORT, '0.0.0.0', () => {
    console.log(`同心 Push 服务已监听 0.0.0.0:${PORT}`);
    const timer = setInterval(() => {
      void scanSubscriptions();
    }, 30000);
    timer.unref();
    void scanSubscriptions();
  });
}

main().catch(() => {
  console.error('服务启动失败');
  process.exit(1);
});
