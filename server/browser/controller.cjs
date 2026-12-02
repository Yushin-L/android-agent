'use strict';
const http = require('node:http');
const fs = require('node:fs');
const {chromium} = require('playwright');
const {Room, check} = require('./room.cjs');

async function main() {
  const token = fs.readFileSync('/run/browser-auth/token','utf8').trim();
  const context = await chromium.launchPersistentContext('/profile/chromium', {
    executablePath:'/usr/bin/chromium', chromiumSandbox:true, headless:true, viewport:{width:1280,height:720},
    args:['--disable-background-networking','--disable-quic','--force-webrtc-ip-handling-policy=disable_non_proxied_udp',
      '--proxy-server=http://' + process.env.EGRESS_PROXY, '--proxy-bypass-list=<-loopback>'],
    env:{HOME:'/tmp',PATH:'/usr/bin:/bin',LANG:'C.UTF-8'}, acceptDownloads:true
  });
  // Verify Chromium actually enabled the renderer protections before serving.
  const probe = context.pages()[0] || await context.newPage();
  await probe.goto('chrome://sandbox');
  const report = await probe.locator('body').innerText();
  if (!/Seccomp-BPF sandbox\s+Yes/i.test(report) || !/(?:Namespace Sandbox|PID namespaces)\s+Yes/i.test(report)) {
    throw Error('Chromium renderer sandbox unavailable');
  }
  await probe.goto('about:blank');
  const room = new Room(context,'/profile');
  const server = http.createServer(async (req,res) => {
    function send(status,data) {res.writeHead(status,{'Content-Type':'application/json','Cache-Control':'no-store'}); res.end(JSON.stringify(data));}
    try {
      if (req.url==='/health' && req.method==='GET') return send(200,{ready:true});
      check(req.method==='POST' && req.url==='/' && !req.headers.origin && req.headers.authorization==='Bearer '+token,'브라우저 서비스 권한 필요',403);
      check(req.headers['content-type']==='application/json','JSON 요청 필요',415);
      const chunks=[]; let size=0;
      for await (const block of req) { size+=block.length; check(size<=262144,'요청 크기 초과',413); chunks.push(block); }
      const r=JSON.parse(Buffer.concat(chunks));
      check(!r.internalPopup && (r.op==='prune'||r.op==='finish'||/^[a-f0-9-]{36}$/.test(r.chat)),'대화 오류',400);
      send(200,await room.run(r));
    } catch (error) { send(error.status || 502,{error:error.status ? error.message : '브라우저 작업을 완료하지 못했습니다.'}); }
  });
  context.on('close',()=>process.exit(1));
  process.on('SIGTERM',async()=>{await context.close();});
  server.listen(8791,'0.0.0.0');
}
main().catch(error=>{console.error(error.message);process.exit(1);});
