import { createServer } from 'node:http';
import { timingSafeEqual } from 'node:crypto';
import { fileURLToPath } from 'node:url';
import { resolve } from 'node:path';
import { forwardBank, sendProxyError, ProxyError } from '../lib/java-proxy.mjs';

export function createGateway({ token, backendUrl, javaOrigin }) {
  if (!/^[A-Za-z0-9_-]{43,128}$/.test(token || '')) throw new Error('A gateway token of at least 256 bits is required');
  const backend = new URL(backendUrl);
  if (!['http:', 'https:'].includes(backend.protocol) || backend.username || backend.password || backend.pathname !== '/' || backend.search || backend.hash) throw new Error('Invalid Java API origin');
  const origin = new URL(javaOrigin);
  if (!['http:', 'https:'].includes(origin.protocol) || origin.origin !== javaOrigin) throw new Error('Invalid Java allowlisted origin');
  const expected = Buffer.from(token);
  return createServer(async (req, res) => {
    try {
      const supplied = req.headers['x-bank-gateway-token'];
      if (typeof supplied !== 'string' || supplied.length !== token.length || !timingSafeEqual(expected, Buffer.from(supplied))) {
        return sendProxyError(res, 401, '中継サーバーの認証が必要です。');
      }
      if (new URL(req.url, 'http://localhost').pathname !== '/api/bank') return sendProxyError(res, 404, 'APIが見つかりません。');
      if (!['GET', 'POST'].includes(req.method)) return sendProxyError(res, 405, 'GETまたはPOSTで送信してください。');
      await forwardBank(req, res, { backendUrl: backend, headers: { origin: javaOrigin } });
    } catch (error) {
      if (res.headersSent) return res.destroy();
      sendProxyError(res, error instanceof ProxyError ? error.status : 502,
        error instanceof ProxyError ? error.message : 'PC AのJava APIに接続できません。');
    }
  });
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const server = createGateway({ token: process.env.BANK_GATEWAY_TOKEN, backendUrl: process.env.BANK_BACKEND_URL || 'http://172.22.80.175:8080', javaOrigin: process.env.BANK_GATEWAY_JAVA_ORIGIN || 'http://localhost:8000' });
  server.listen(Number(process.env.BANK_GATEWAY_PORT || 18090), '127.0.0.1', () => console.log(`BANK gateway listening on loopback port ${server.address().port}`));
  for (const signal of ['SIGTERM', 'SIGINT']) process.on(signal, () => { server.close(); server.closeAllConnections(); });
}
