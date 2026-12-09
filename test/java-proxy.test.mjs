import test from 'node:test';
import assert from 'node:assert/strict';
import { createServer } from 'node:http';
import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { readFile } from 'node:fs/promises';
import vm from 'node:vm';

test('browser API uses the local proxy and includes session credentials', async () => {
  const app = await readFile(new URL('../assets/bank-app.mjs', import.meta.url), 'utf8');
  const source = app.slice(app.indexOf('const api = async'), app.indexOf('const applyAccount'));
  const calls = [];
  const api = vm.runInNewContext(source + '\napi;', {
    fetch: async (...args) => { calls.push(args); return { ok: true, json: async () => ({ ok: true }) }; }
  });
  await api('session');
  await api('login', { pin: '1234' });
  assert.equal(calls[0][0], '/api/bank?action=session');
  assert.equal(calls[0][1].credentials, 'include');
  assert.equal(calls[1][1].credentials, 'include');
  assert.equal(calls[1][1].method, 'POST');
});

test('local proxy forwards cookies, body, query and errors to Java without redirects', async t => {
  const requests = [];
  const upstream = createServer(async (req, res) => {
    let body = '';
    for await (const chunk of req) body += chunk;
    requests.push({ url: req.url, headers: req.headers, body });
    if (req.url.includes('redirect')) { res.writeHead(302, { Location: 'http://example.invalid/' }); return res.end(); }
    res.writeHead(req.url.includes('fail') ? 401 : 200, {
      'Content-Type': 'application/json',
      'Set-Cookie': ['bank_session=test-session; HttpOnly; SameSite=Strict; Path=/', 'other=value; Path=/']
    });
    res.end(JSON.stringify({ ok: true }));
  });
  await new Promise(resolve => upstream.listen(0, '127.0.0.1', resolve));
  t.after(() => upstream.close());
  const child = spawn(process.execPath, ['scripts/serve.mjs'], {
    cwd: new URL('..', import.meta.url),
    env: { ...process.env, PORT: '0', BANK_BACKEND_URL: `http://127.0.0.1:${upstream.address().port}` },
    stdio: ['ignore', 'pipe', 'pipe']
  });
  t.after(async () => { child.kill(); await once(child, 'exit'); });
  const base = await new Promise((resolve, reject) => {
    const timer = setTimeout(() => reject(new Error('frontend did not start')), 10000);
    child.stdout.on('data', chunk => {
      const match = String(chunk).match(/http:\/\/localhost:(\d+)/);
      if (match) { clearTimeout(timer); resolve(`http://localhost:${match[1]}`); }
    });
    child.once('error', reject);
  });
  const response = await fetch(base + '/api/bank?action=login', {
    method: 'POST', headers: { Origin: base, Cookie: 'bank_session=previous', 'Content-Type': 'application/json' }, body: '{"pin":"1234"}'
  });
  assert.equal(response.status, 200);
  assert.equal(response.headers.getSetCookie().length, 2);
  assert.equal(requests[0].url, '/api/bank?action=login');
  assert.equal(requests[0].headers.cookie, 'bank_session=previous');
  assert.equal(requests[0].headers.origin, base);
  assert.equal(requests[0].body, '{"pin":"1234"}');
  const page = await fetch(base);
  assert.match(page.headers.get('content-security-policy'), /script-src 'self';.*frame-ancestors 'none'/);
  assert.equal(page.headers.get('referrer-policy'), 'no-referrer');
  assert.match((await fetch(base + '/assets/bank-app.mjs')).headers.get('content-type'), /^text\/javascript/);
  assert.match((await fetch(base + '/assets/bank-app.css')).headers.get('content-type'), /^text\/css/);
  assert.equal((await fetch(base + '/api/bank?action=fail')).status, 401);
  assert.equal((await fetch(base + '/api/bank?action=redirect', { redirect: 'manual' })).status, 502);
  const count = requests.length;
  assert.equal((await fetch(base + '/api/bank?action=login', { method: 'POST', headers: { Origin: 'http://evil.example' } })).status, 403);
  assert.equal(requests.length, count);
});
