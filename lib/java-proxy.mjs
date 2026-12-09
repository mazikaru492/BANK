import { isIP } from 'node:net';

const MAX_REQUEST = 16384;
const MAX_RESPONSE = 4 * 1024 * 1024;

export class ProxyError extends Error {
  constructor(status, message) { super(message); this.status = status; }
}
export function clientAddress(req) {
  const forwarded = process.env.VERCEL === '1' ? req.headers['x-vercel-forwarded-for'] : undefined;
  if (typeof forwarded === 'string' && isIP(forwarded.trim())) return forwarded.trim();
  return req.socket?.remoteAddress || 'unknown';
}
export function javaOriginUrl(value, serviceToken) {
  const url = new URL(value);
  const local = ['127.0.0.1', '[::1]', 'localhost'].includes(url.hostname);
  if (url.username || url.password || url.pathname !== '/' || url.search || url.hash
      || !(url.protocol === 'https:' || (local && url.protocol === 'http:'))
      || ((!local || serviceToken) && !/^[A-Za-z0-9_-]{43,128}$/.test(serviceToken || ''))) {
    throw new Error('The Java API requires a secure origin and a valid service token for remote connections');
  }
  return url;
}
export function sendProxyError(res, status, message) {
  res.setHeader('Cache-Control', 'no-store');
  res.setHeader('X-Content-Type-Options', 'nosniff');
  res.writeHead(status, { 'Content-Type': 'application/json; charset=utf-8' });
  res.end(JSON.stringify({ error: message }));
}
export async function requestBody(req) {
  if (req.method !== 'POST') return undefined;
  if (String(req.headers['content-type'] || '').split(';')[0].trim().toLowerCase() !== 'application/json') {
    throw new ProxyError(415, 'JSON形式で送信してください。');
  }
  if (Number(req.headers['content-length']) > MAX_REQUEST) throw new ProxyError(413, 'リクエストが大きすぎます。');
  let buffer;
  if (req.body !== undefined) {
    buffer = Buffer.isBuffer(req.body) ? req.body : Buffer.from(typeof req.body === 'string' ? req.body : JSON.stringify(req.body));
  } else {
    const chunks = []; let length = 0;
    for await (const chunk of req) {
      length += Buffer.byteLength(chunk);
      if (length > MAX_REQUEST) throw new ProxyError(413, 'リクエストが大きすぎます。');
      chunks.push(Buffer.from(chunk));
    }
    buffer = Buffer.concat(chunks);
  }
  if (buffer.length > MAX_REQUEST) throw new ProxyError(413, 'リクエストが大きすぎます。');
  try {
    const parsed = JSON.parse(new TextDecoder('utf-8', { fatal: true }).decode(buffer));
    if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) throw new Error();
  } catch { throw new ProxyError(400, 'JSONの内容が不正です。'); }
  return buffer;
}

export async function forwardBank(req, res, { backendUrl, headers = {}, secureCookie = false, fetch: fetcher = fetch }) {
  const url = new URL('/api/bank', backendUrl);
  url.search = new URL(req.url, 'http://localhost').search;
  const body = await requestBody(req);
  const forwarded = { ...headers };
  if (body) forwarded['content-type'] = 'application/json';
  if (typeof req.headers.cookie === 'string') forwarded.cookie = req.headers.cookie;
  const response = await fetcher(url, {
    method: req.method, headers: forwarded, body, redirect: 'manual', signal: AbortSignal.timeout(15000)
  });
  if (response.status >= 300 && response.status < 400) throw new ProxyError(502, '接続先のリダイレクトには対応していません。');
  if (!String(response.headers.get('content-type') || '').toLowerCase().startsWith('application/json')) {
    throw new ProxyError(502, 'Java APIから正しい応答を取得できませんでした。');
  }
  const reader = response.body?.getReader();
  const chunks = []; let length = 0;
  if (reader) for (;;) {
    const { done, value } = await reader.read(); if (done) break;
    length += value.length;
    if (length > MAX_RESPONSE) { await reader.cancel(); throw new ProxyError(502, 'Java APIの応答が大きすぎます。'); }
    chunks.push(Buffer.from(value));
  }
  const cookies = response.headers.getSetCookie().filter(cookie => /^bank_session=/i.test(cookie));
  if (cookies.length) res.setHeader('Set-Cookie', cookies.map(cookie => {
    const clean = cookie.split(';').filter(part => !/^\s*Domain=/i.test(part)).join(';');
    return secureCookie && !/;\s*Secure(?:;|$)/i.test(clean) ? clean + '; Secure' : clean;
  }));
  res.setHeader('Cache-Control', 'no-store');
  res.setHeader('X-Content-Type-Options', 'nosniff');
  res.writeHead(response.status, { 'Content-Type': 'application/json; charset=utf-8' });
  res.end(Buffer.concat(chunks));
}

/** Vercel-only server proxy: no shared secret or private endpoint reaches browser code. */
export async function javaProxy(req, res, options = {}) {
  try {
    const backendUrl = options.backendUrl ?? process.env.BANK_BACKEND_URL;
    const token = options.token ?? process.env.BANK_GATEWAY_TOKEN;
    let upstream;
    try { upstream = new URL(backendUrl); } catch { throw new ProxyError(503, 'Javaバックエンドの接続設定がありません。'); }
    if (upstream.protocol !== 'https:' || upstream.username || upstream.password || upstream.pathname !== '/' || upstream.search || upstream.hash || !/^[A-Za-z0-9_-]{43,128}$/.test(token || '')) {
      throw new ProxyError(503, 'Javaバックエンドの接続設定を確認してください。');
    }
    if (!['GET', 'POST'].includes(req.method)) throw new ProxyError(405, 'GETまたはPOSTで送信してください。');
    if (req.method === 'POST' && req.headers.origin !== `https://${req.headers.host}`) {
      throw new ProxyError(403, 'この送信元からは操作できません。');
    }
    await forwardBank(req, res, {
      backendUrl: upstream, secureCookie: true, fetch: options.fetch,
      headers: { 'x-bank-gateway-token': token, 'ngrok-skip-browser-warning': 'bank-api',
        'x-bank-client-address': clientAddress(req) }
    });
  } catch (error) {
    if (res.headersSent) return res.destroy();
    sendProxyError(res, error instanceof ProxyError ? error.status : 502,
      error instanceof ProxyError ? error.message : 'PC Aまたは中継サーバーに接続できません。起動状態と取引履歴を確認してください。');
  }
}
