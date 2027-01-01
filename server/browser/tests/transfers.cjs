'use strict';
const assert=require('node:assert/strict');
const {chromium}=require('playwright');
const {mkdtempSync}=require('node:fs');
const http=require('node:http');
const {once}=require('node:events');
const {createInterface}=require('node:readline');
const {spawn}=require('node:child_process');
const {Room}=require('../room.cjs');
const {documentReader}=require('../document-tab.cjs');
const path=require('node:path');
const app=path.resolve(__dirname,'../../shared');
const origin='http://127.0.0.1:8781';
const fixtureURL='https://browser-fixture.test/';
async function main(){
 const proc=spawn('python3',[path.join(__dirname,'app_fixture.py')],{env:{...process.env,PYTHONPATH:app},stdio:['ignore','pipe','inherit']});
 const lines=createInterface({input:proc.stdout});
 let browser,clientBrowser,server,mcp;
 try{
  const [line]=await once(lines,'line');
  const k=JSON.parse(line);
  const launchOptions={executablePath:process.env.TEST_CHROME_BIN};
  browser=await chromium.launch(launchOptions);
  const engine=await browser.newContext({viewport:{width:1280,height:720}});
  await engine.route(fixtureURL+'**',route=>route.fulfill({contentType:'text/html',body:'<title>File test</title><input type=file>'}));
  const dir=mkdtempSync('/tmp/chat-browser-');
  let room=new Room(engine,dir,null,documentReader('isolated-test','http://127.0.0.1:8783/document'));
  server=http.createServer(async(req,res)=>{
   assert.equal(req.headers.authorization,'Bearer isolated-test');
   let raw='';for await(const b of req)raw+=b;
   try{const input=JSON.parse(raw);if(input.op==='find')server.emit('finding',input);const value=await room.run(input);await require('../transfers.cjs').sendResult(res,value);}
   catch(e){res.writeHead(e.status||500);res.end(JSON.stringify({error:e.message}));}
  });
  server.listen(8791,'127.0.0.1');await once(server,'listening');
  clientBrowser=await chromium.launch(launchOptions);
  const owner=await clientBrowser.newContext({viewport:{width:1280,height:800}});
  const page=await owner.newPage(),base=origin+'/shared/';
  await owner.addCookies([{url:base,name:'web_session',value:k.owner}]);
  await page.goto(base+'?chat='+k.chat);
  await page.click('#toggleBrowser');
  await page.locator('#browserFrame').waitFor();
  mcp=spawn('python3',[path.join(app,'browser_tool.py'),k.turn,k.runner],{stdio:['pipe','pipe','inherit']});
  const replies=createInterface({input:mcp.stdout});let seq=0;
  async function call(op,fields={},denied=false){
   const answer=once(replies,'line');
   mcp.stdin.write(JSON.stringify({id:++seq,method:'tools/call',params:{name:'browser',arguments:{op,...fields}}})+'\n');
   const [line]=await answer;const r=JSON.parse(line).result;
   assert.equal(Boolean(r.isError),denied,JSON.stringify(r.content[0]).slice(0,250));
   return r.content;
  }

  const json=async(...args)=>JSON.parse((await call(...args))[0].text);
  const target=await json('navigate',{url:fixtureURL});
  const remote=room.pages.get(target.activeTab);
  await remote.waitForSelector('input');
  const generate=async(name,size)=>{
   const event=remote.waitForEvent('download');
   await remote.evaluate(({name,size})=>{
    const link=document.createElement('a');link.download=name;
    const bytes=new Uint8Array(size);bytes[0]=7;bytes[size-1]=9;
    link.href=URL.createObjectURL(new Blob([bytes]));link.click();
   },{name,size});
   await (await event).path();
   for(let i=0;i<40;i++){
    const entry=(await json('downloads')).downloads.find(d=>d.name===name && d.state==='ready');
    if(entry)return entry;
    await new Promise(ok=>setTimeout(ok,50));
   }
   throw Error('download readiness or filename mismatch: '+JSON.stringify((await json('downloads')).downloads));
  };
  const first=await generate('first.txt',8);
  // The full Chrome build falls back to "download" for non-ASCII names in the C locale.
  const second=await generate('큰 자료.bin',8*1024*1024+1);
  let finish;
  const pending=new Promise(ok=>{finish=ok;});
  remote.emit('download',{suggestedFilename:()=>'pending',failure:()=>pending,delete:async()=>{}});
  const queued=(await json('downloads')).downloads.at(-1);
  assert.equal(queued.state,'pending');
  await call('download',{downloadId:queued.id},true);
  finish('canceled');
  assert.equal((await json('downloads')).downloads.at(-1).state,'failed');
  await call('download',{},true);
  await call('download',{downloadId:first.id},false);
  const saved=await json('download',{downloadId:second.id});
  assert.equal(saved.size,second.size);assert.ok(!saved.bytes);
  assert.equal((await json('download',{downloadId:second.id})).fileId,saved.fileId);
  const file=await owner.request.get(base+'file?'+new URLSearchParams({space:k.space,id:saved.fileId}));
  const b=await file.body();
  assert.equal(b.length,second.size);assert.equal(b[0],7);assert.equal(b.at(-1),9);
  await page.click('#browserDownload');
  await page.locator('#downloadRows button').nth(1).waitFor();
  await page.locator('#browserDownloads header button').click();
  console.log('PASS two downloads, explicit IDs, >8 MiB streamed bytes, dedup and owner list');
  const original=await json('openFile',{path:'문서.html'});
  assert.notEqual(original.activeTab,target.activeTab);
  await call('download',{downloadId:first.id},true);
  await call('select',{target:target.activeTab});
  const params={id:saved.fileId,expectedOrigin:'https://browser-fixture.test'};
  await call('upload',{...params,expectedOrigin:'https://other.test'},true);
  const proposal=await json('upload',params);
  assert.equal(proposal.status,'awaiting_owner_confirmation');
  await call('approveUpload',{requestId:proposal.review.requestId},true);
  await page.locator('#attachmentReview').waitFor();
  assert.equal(await page.locator('#attachmentOrigin').textContent(),params.expectedOrigin);
  const count=()=>remote.locator('input').evaluate(el=>el.files.length);
  assert.equal(await count(),0);
  await page.click('#declineAttachment');
  await page.locator('#attachmentReview').waitFor({state:'hidden'});
  assert.equal(await count(),0);
  await page.evaluate(([chat,id])=>window.attachToBrowser(chat,id,1),[k.chat,saved.fileId]);
  await page.click('#approveAttachment');
  await remote.waitForFunction(()=>document.querySelector('input').files.length===1);
  const actual=await remote.locator('input').evaluate(async el=>{
   const f=el.files[0],data=new Uint8Array(await f.arrayBuffer());
   return [f.name,f.size,data[0],data.at(-1)];
  });
  assert.deepEqual(actual,[second.name,second.size,7,9]);
  await page.evaluate(([chat,id])=>window.attachToBrowser(chat,id,1),[k.chat,saved.fileId]);
  await page.locator('#attachmentReview').waitFor();
  await remote.evaluate(()=>{
   const empty=document.createElement('input');empty.type='file';
   document.querySelector('input').replaceWith(empty);
  });
  assert.equal(await count(),0);
  const refused=page.waitForResponse(r=>r.url()===base+'browser' && r.request().postDataJSON()?.op==='approveUpload');
  await page.click('#approveAttachment');
  assert.equal((await refused).status(),409);
  assert.equal(await count(),0);
  console.log('PASS stale file input rejected before transfer');
  console.log('PASS openFile, cross-tab denial, origin mismatch, agent proposal, rejection, owner-only attachment');
 } finally{mcp?.kill();proc.kill();server?.close();await clientBrowser?.close();await browser?.close();}
}
main().catch(e=>{console.error(e);process.exitCode=1;});
