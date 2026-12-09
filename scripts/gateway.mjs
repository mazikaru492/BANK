import { createServer } from 'node:http';
import { timingSafeEqual } from 'node:crypto';
import { isIP } from 'node:net';
import { fileURLToPath } from 'node:url';
import { resolve } from 'node:path';
import { forwardBank, javaOriginUrl, sendProxyError, ProxyError } from '../lib/java-proxy.mjs';

export function createGateway({ token, backendUrl, javaOrigin, serviceToken }) {
  if (!/^[A-Za-z0-9_-]{43,128}$/.test(token || '')) throw new Error('A gateway token of at least 256 bits is required');
  if (!/^[A-Za-z0-9_-]{43,128}$/.test(serviceToken || '')) throw new Error('A Java service token of at least 256 bits is required');
  if (serviceToken === token) throw new Error('Use distinct gateway and Java service tokens');
  const backend = javaOriginUrl(backendUrl, serviceToken);
  const origin = new URL(javaOrigin);
  if (!['http:', 'https:'].includes(origin.protocol) || origin.origin !== javaOrigin) throw new Error('Invalid Java allowlisted origin');
  const expected = Buffer.from(token);
  return createServer(async (req, res) => {
    try {
      const supplied = req.headers['x-bank-gateway-token'];
      if (typeof supplied !== 'string' || !/^[A-Za-z0-9_-]+$/.test(supplied) || supplied.length !== token.length || !timingSafeEqual(expected, Buffer.from(supplied))) {
        return sendProxyError(res, 401, '中継サーバーの認証が必要です。');
      }
      if (new URL(req.url, 'http://localhost').pathname !== '/api/bank') return sendProxyError(res, 404, 'APIが見つかりません。');
      if (!['GET', 'POST'].includes(req.method)) return sendProxyError(res, 405, 'GETまたはPOSTで送信してください。');
      const headers = { origin: javaOrigin, 'x-bank-service-token': serviceToken };
      const address = req.headers['x-bank-client-address'];
      if (typeof address === 'string' && isIP(address)) headers['x-bank-client-address'] = address;
      await forwardBank(req, res, { backendUrl: backend, headers });
    } catch (error) {
      if (res.headersSent) return res.destroy();
      sendProxyError(res, error instanceof ProxyError ? error.status : 502,
        error instanceof ProxyError ? error.message : 'PC AのJava APIに接続できません。');
    }
  });
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const server = createGateway({ token: process.env.BANK_GATEWAY_TOKEN, backendUrl: process.env.BANK_BACKEND_URL || 'http://127.0.0.1:8080',
    javaOrigin: process.env.BANK_GATEWAY_JAVA_ORIGIN || 'http://localhost:8000', serviceToken: process.env.BANK_JAVA_SERVICE_TOKEN });
  server.listen(Number(process.env.BANK_GATEWAY_PORT || 18090), '127.0.0.1', () => console.log(`BANK gateway listening on loopback port ${server.address().port}`));
  for (const signal of ['SIGTERM', 'SIGINT']) process.on(signal, () => { server.close(); server.closeAllConnections(); });
}
