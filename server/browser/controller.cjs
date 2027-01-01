'use strict';
const http = require('node:http');
const fs = require('node:fs');
const {chromium} = require('playwright');
const {documentReader} = require('./document-tab.cjs');
const {NativeInput} = require('./native-input.cjs');
const {Room, check} = require('./room.cjs');

async function main() {
  const token = fs.readFileSync('/run/browser-auth/token','utf8').trim();
  // Chrome starts as the desktop user. Only this pod-local broker can attach.
  const until=Date.now()+30000;
  let browser;
  while(!browser){
    try {browser=await chromium.connectOverCDP('http://127.0.0.1:9222',{timeout:2000});}
    catch(error){if(Date.now()>=until)throw error;await new Promise(resolve=>setTimeout(resolve,200));}
  }
  const context=browser.contexts()[0];
  // Verify Chromium actually enabled the renderer protections before serving.
  const probe = await context.newPage();
  await probe.goto('chrome://sandbox');
  const report = await probe.locator('body').innerText();
  if (!/Seccomp-BPF sandbox\s+Yes/i.test(report) || !/(?:Namespace Sandbox|PID namespaces)\s+Yes/i.test(report)) {
    throw Error('Chromium renderer sandbox unavailable');
  }
  await probe.close();
  const room = new Room(context,'/room-state',new NativeInput(context),
    documentReader(token,'http://shared-codex.android-agent-download.svc.cluster.local:8783/document'));
  async function maintainTabs() {
    try { await room.sweep(); }
    catch { console.error('Browser tab maintenance failed'); }
    finally { setTimeout(maintainTabs,5000).unref(); }
  }
  setTimeout(maintainTabs,5000).unref();
  function monitorCursor(){
    const child=require('node:child_process').spawn('python3',[require('node:path').join(__dirname,'cursor.py')],{stdio:['ignore','pipe','inherit']});
    require('node:readline').createInterface({input:child.stdout}).on('line',line=>room.setCursor(JSON.parse(line)));
    child.on('error',()=>console.error('Chrome cursor monitor unavailable'));
    child.on('close',()=>{room.setCursor(null);setTimeout(monitorCursor,3000).unref();});
  }
  monitorCursor();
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
      await require('./transfers.cjs').sendResult(res,await room.run(r));
    } catch (error) { send(error.status || 502,{error:error.status ? error.message : '브라우저 작업을 완료하지 못했습니다.'}); }
  });
  browser.on('disconnected',()=>process.exit(1));
  process.on('SIGTERM',()=>process.exit(0));
  server.listen(8791,'0.0.0.0');
}
main().catch(error=>{console.error(error.message);process.exit(1);});
