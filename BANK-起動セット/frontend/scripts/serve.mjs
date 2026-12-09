import { createServer, request as httpRequest } from 'node:http';
import { request as httpsRequest } from 'node:https';
import { readFile } from 'node:fs/promises';

const port = Number(process.env.PORT || 8000);
const serviceToken = process.env.BANK_JAVA_SERVICE_TOKEN;
const backend = new URL(process.env.BANK_BACKEND_URL || 'http://127.0.0.1:8080');
const local = ['127.0.0.1', '[::1]', 'localhost'].includes(backend.hostname);
if (backend.username || backend.password || backend.pathname !== '/' || backend.search || backend.hash
    || !(backend.protocol === 'https:' || (local && backend.protocol === 'http:'))
    || ((!local || serviceToken) && !/^[A-Za-z0-9_-]{43,128}$/.test(serviceToken || ''))) {
  throw new Error('The Java API requires a secure origin and a valid service token for remote connections');
}

function proxyBank(req, res) {
  res.setHeader('Cache-Control', 'no-store');
  res.setHeader('X-Content-Type-Options', 'nosniff');
  const fail = (status, message) => {
    if (res.headersSent) return res.destroy();
    res.writeHead(status, { 'Content-Type': 'application/json; charset=utf-8' });
    res.end(JSON.stringify({ error: message }));
  };
  if (!['GET', 'POST'].includes(req.method)) return fail(405, 'GETまたはPOSTで送信してください。');
  // Cookieを付けた第三者サイトからの更新を、Javaへの転送前にも拒否する。
  if (req.method === 'POST' && req.headers.origin !== `http://${req.headers.host}`) {
    return fail(403, 'この送信元からは操作できません。');
  }
  const target = new URL('/api/bank', backend);
  target.search = new URL(req.url, 'http://localhost').search;
  const headers = {};
  if (serviceToken) {
    headers['x-bank-service-token'] = serviceToken;
    headers['x-bank-client-address'] = req.socket.remoteAddress;
  }
  for (const name of ['content-type', 'cookie', 'origin', 'accept']) {
    if (req.headers[name]) headers[name] = req.headers[name];
  }
  const upstream = (backend.protocol === 'https:' ? httpsRequest : httpRequest)(target, {
    method: req.method, headers
  }, incoming => {
    // Java以外のホストへ認証情報を転送・誘導しない。
    if (incoming.statusCode >= 300 && incoming.statusCode < 400) {
      incoming.resume();
      return fail(502, 'Java APIのリダイレクトには対応していません。');
    }
    for (const name of ['content-type', 'set-cookie']) {
      if (incoming.headers[name]) res.setHeader(name, incoming.headers[name]);
    }
    res.writeHead(incoming.statusCode);
    incoming.on('error', () => res.destroy());
    incoming.pipe(res);
  });
  upstream.setTimeout(10000, () => upstream.destroy(new Error('Java API timeout')));
  upstream.on('error', () => fail(502, 'Java APIに接続できません。PC Aの起動と接続先を確認してください。'));
  req.on('aborted', () => upstream.destroy());
  res.on('close', () => upstream.destroy());
  req.pipe(upstream);
}

const server = createServer(async (req, res) => {
  const path = new URL(req.url, 'http://localhost').pathname;
  if (path === '/api/bank') return proxyBank(req, res);
  if (/^\/assets\/(?:(stocks|stock-companies|demo-accounts|bank-app)\.mjs|bank-app\.css)$/.test(path) && ['GET', 'HEAD'].includes(req.method)) {
    const script = await readFile(new URL('..' + path, import.meta.url));
    const type = path.endsWith('.css') ? 'text/css' : 'text/javascript';
    res.writeHead(200, { 'Content-Type': type + '; charset=utf-8', 'Cache-Control': 'no-cache', 'X-Content-Type-Options': 'nosniff' });
    return res.end(req.method === 'HEAD' ? undefined : script);
  }
  if (/^\/assets\/backgrounds\/(sakura|forest|sea)\.jpg$/.test(path) && ['GET', 'HEAD'].includes(req.method)) {
    try {
      const photo = await readFile(new URL('..' + path, import.meta.url));
      res.writeHead(200, { 'Content-Type': 'image/jpeg', 'Cache-Control': 'public, max-age=3600', 'X-Content-Type-Options': 'nosniff' });
      return res.end(req.method === 'HEAD' ? undefined : photo);
    } catch { res.writeHead(404); return res.end('Image not found'); }
  }
  if (['/', '/index.html'].includes(path) && ['GET', 'HEAD'].includes(req.method)) {
    try {
      const html = await readFile(new URL('../index.html', import.meta.url));
      res.writeHead(200, {
        'Content-Type': 'text/html; charset=utf-8', 'Cache-Control': 'no-cache', 'X-Content-Type-Options': 'nosniff',
        'Content-Security-Policy': "default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' data:; object-src 'none'; base-uri 'none'; frame-ancestors 'none'; form-action 'self'",
        'Referrer-Policy': 'no-referrer', 'X-Frame-Options': 'DENY'
      });
      return res.end(req.method === 'HEAD' ? undefined : html);
    } catch { res.writeHead(500); return res.end('Could not load the application.'); }
  }
  res.writeHead(404); res.end('Not found');
});
server.listen(port, '127.0.0.1', () => console.log(`Bank: http://localhost:${server.address().port}`));
async function shutdown() {
  server.close(() => process.exit(0));
  server.closeAllConnections();
}
process.on('SIGINT', shutdown);
process.on('SIGTERM', shutdown);
