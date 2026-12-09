import test from 'node:test';
import assert from 'node:assert/strict';
import { createServer } from 'node:http';
import { once } from 'node:events';
import { javaProxy, requestBody } from '../lib/java-proxy.mjs';
import { createGateway } from '../scripts/gateway.mjs';

const token='a'.repeat(64);
async function listen(server,t) {
  server.listen(0,'127.0.0.1'); await once(server,'listening');
  t.after(()=>{server.closeAllConnections();server.close();});
  return `http://127.0.0.1:${server.address().port}`;
}
test('gateway denies public callers and forwards only authorized API requests',async t=>{
  const seen=[];
  const serviceToken='b'.repeat(64);
  const java=await listen(createServer(async(req,res)=>{
    let body='';for await(const chunk of req)body+=chunk;
    seen.push({headers:req.headers,url:req.url,body});
    res.writeHead(200,{'Content-Type':'application/json','Set-Cookie':'bank_session=fixture; HttpOnly; SameSite=Strict; Path=/'});
    res.end('{"account":null,"mode":"database"}');
  }),t);
  assert.throws(()=>createGateway({token,backendUrl:'http://192.0.2.1:8080',javaOrigin:'http://localhost:8000',serviceToken}));
  const gateway=await listen(createGateway({token,backendUrl:java,javaOrigin:'http://localhost:8000',serviceToken}),t);
  assert.equal((await fetch(gateway+'/api/bank?action=session')).status,401);
  assert.equal((await fetch(gateway+'/api/bank?action=session',{headers:{'x-bank-gateway-token':'wrong'}})).status,401);
  const result=await fetch(gateway+'/api/bank?action=login',{method:'POST',headers:{'x-bank-gateway-token':token,'x-bank-service-token':'spoofed','x-bank-client-address':'192.0.2.10',Origin:'https://bank-nu-eight.vercel.app','Content-Type':'application/json',Cookie:'bank_session=old'},body:'{"pin":"1234"}'});
  assert.equal(result.status,200);assert.equal(seen.length,1);
  assert.equal(seen[0].headers.origin,'http://localhost:8000');
  assert.equal(seen[0].headers.cookie,'bank_session=old');
  assert.equal(seen[0].headers['x-bank-gateway-token'],undefined);
  assert.equal(seen[0].headers['x-bank-service-token'],serviceToken);
  assert.equal(seen[0].headers['x-bank-client-address'],'192.0.2.10');
  assert.equal(seen[0].body,'{"pin":"1234"}');
  assert.equal((await fetch(gateway+'/other',{headers:{'x-bank-gateway-token':token}})).status,404);
});

test('parsed JSON follows the same size and shape limits as a request stream', async () => {
  const req = { method: 'POST', headers: { 'content-type': 'application/json' } };
  await assert.rejects(requestBody({ ...req, body: [] }), { status: 400 });
  await assert.rejects(requestBody({ ...req, body: { text: 'あ'.repeat(6000) } }), { status: 413 });
  await assert.rejects(requestBody({ ...req, headers: { ...req.headers, 'content-length': '16385' }, body: {} }), { status: 413 });
  assert.deepEqual(JSON.parse(await requestBody({ ...req, body: { amount: 10 } })), { amount: 10 });
});

test('Vercel proxy enforces origin, forwards cookie, makes browser cookie Secure and bounds input',async t=>{
  const seen=[];
  const proxy=await listen(createServer((req,res)=>javaProxy(req,res,{backendUrl:'https://gateway.example',token,fetch:async(url,options)=>{
    seen.push({url:String(url),options});
    return new Response('{"account":{"id":"test"}}',{headers:{'Content-Type':'application/json','Set-Cookie':'bank_session=new; HttpOnly; SameSite=Strict; Path=/; Domain=gateway.example'}});
  }})),t);
  const origin=proxy.replace('http:','https:');
  const result=await fetch(proxy+'/api/bank?action=login',{method:'POST',headers:{Origin:origin,'Content-Type':'application/json',Cookie:'bank_session=old'},body:'{"pin":"1234"}'});
  assert.equal(result.status,200);assert.equal(seen[0].url,'https://gateway.example/api/bank?action=login');
  assert.equal(seen[0].options.headers['x-bank-gateway-token'],token);
  assert.equal(seen[0].options.headers.cookie,'bank_session=old');
  assert.equal(seen[0].options.redirect,'manual');
  assert.match(result.headers.get('set-cookie'),/; Secure/i);assert.doesNotMatch(result.headers.get('set-cookie'),/Domain=/i);
  assert.equal((await fetch(proxy+'/api/bank?action=login',{method:'POST',headers:{Origin:'https://evil.example','Content-Type':'application/json'},body:'{}'})).status,403);
  assert.equal((await fetch(proxy+'/api/bank?action=login',{method:'POST',headers:{Origin:origin,'Content-Type':'text/plain'},body:'{}'})).status,415);
  assert.equal((await fetch(proxy+'/api/bank?action=login',{method:'POST',headers:{Origin:origin,'Content-Type':'application/json'},body:JSON.stringify({x:'x'.repeat(17000)})})).status,413);
  assert.equal(seen.length,1);
});

test('Vercel proxy fails closed on missing config, unsafe URL or redirects',async t=>{
  for(const config of [{},{backendUrl:'http://172.22.80.175:8080',token},{backendUrl:'https://gateway.example',token,fetch:async()=>new Response('',{status:302,headers:{Location:'https://evil.example'}})}]) {
    const base=await listen(createServer((req,res)=>javaProxy(req,res,config)),t);
    const r=await fetch(base+'/api/bank?action=session');assert.ok([502,503].includes(r.status));
    assert.equal(r.headers.get('cache-control'),'no-store');assert.ok((await r.json()).error);
  }
});
