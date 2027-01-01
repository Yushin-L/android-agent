'use strict';
const assert=require('node:assert/strict');
const {mkdtempSync,writeFileSync,readFileSync}=require('node:fs');
const {randomUUID}=require('node:crypto');
const {once}=require('node:events');
const {chromium}=require('playwright');
const {Room,memoryPressure}=require('../room.cjs');

async function test(browser) {
  const dir=mkdtempSync('/tmp/lifecycle-');
  const context=await browser.newContext();
  const room=new Room(context,dir);
  const viewer=randomUUID(),chat=randomUUID(),connection=randomUUID();
  const origin='https://fixture.test/';
  await context.route(origin+'**',route=>route.fulfill({contentType:'text/html',body:'<title>Test</title><input>'}));
  const realNow=Date.now;
  let now=realNow();
  Date.now=()=>now;
  const advance=seconds=>{now+=seconds*1000;};
  const scope={viewer,chat,connection};
  async function run(op,fields={}) {
    const result=await room.run({...scope,op,...fields});
    if(result.tab) Object.assign(scope,{tab:result.tab,lease:result.lease});
    return result;
  }
  try {
    writeFileSync(dir+'/memory.max','400');
    writeFileSync(dir+'/memory.current','299');
    assert.equal(memoryPressure(dir),false);
    writeFileSync(dir+'/memory.current','300');
    assert.equal(memoryPressure(dir),true);
    writeFileSync(dir+'/memory.max','max');
    assert.equal(memoryPressure(dir),false);
    const first=(await run('open')).tab;
    await run('navigate',{url:origin});
    const page=room.pages.get(first);
    await page.evaluate(()=>{document.cookie='login=test'; localStorage.setItem('saved','yes');});
    await run('new');
    advance(899);
    await run('open');
    await room.sweep(false);
    assert(room.pages.has(first));
    advance(1);
    await room.sweep(false);
    assert(!room.pages.has(first));
    assert(room.pages.has(scope.tab));
    await run('select',{target:first});
    assert.notEqual(room.pages.get(first),page);
    assert.deepEqual(await room.pages.get(first).evaluate(()=>[location.href,document.cookie,localStorage.saved]),[origin,'login=test','yes']);
    const saved=readFileSync(room.file,'utf8');
    await run('release');
    advance(299);
    await room.sweep(false);
    assert.equal(room.pages.size,2);
    advance(1);
    await room.sweep(false);
    assert.equal(room.pages.size,0);
    assert.equal(readFileSync(room.file,'utf8'),saved);
    assert.equal((await run('resume')).tab,first);
    await run('open',{chat:randomUUID()});
    advance(300);
    await room.sweep(false);
    assert(!room.pages.has(first));
    assert.equal(room.pages.size,0); // The second viewer stopped sending heartbeats too.
    console.log('PASS 15/5 minute inactivity, panel close, viewer expiry, switching chats, cookie and storage restoration');

    const pending=randomUUID();
    await room.run({op:'protect',chat,turn:pending});
    assert.equal(room.pages.size,0);
    assert.equal(room.agents.size,0);
    await run('open');
    await run('navigate',{url:origin});
    const unsaved=room.pages.get(scope.tab);
    await unsaved.locator('input').fill('작성 중');
    await run('new');
    await run('release');
    advance(1200);
    await room.sweep(false);await room.sweep(true);
    assert.equal(room.pages.size,2);
    assert.equal(await unsaved.locator('input').inputValue(),'작성 중');
    await run('open');
    await room.run({op:'claim',chat,turn:pending});
    await run('take');
    await assert.rejects(room.run({op:'claim',chat,turn:pending}),e=>e.status===403);
    await run('release');
    advance(1200);
    await room.sweep(true);
    assert.equal(room.pages.size,2);
    await room.run({op:'finish',turn:pending});
    advance(299);await room.sweep(false);
    assert.equal(room.pages.size,2);
    advance(1);await room.sweep(false);
    assert.equal(room.pages.size,0);
    console.log('PASS long model wait before claim, manual takeover without unloading, idle timer starts at finish');

    await run('open');
    advance(1);
    const second=(await run('new')).tab;
    advance(1);
    const third=(await run('new')).tab;
    const turn=randomUUID();
    await room.run({chat,turn,op:'claim'});
    await room.sweep(true);
    assert.equal(room.pages.size,3);
    await room.run({chat,turn,op:'finish'});
    await room.sweep(true);
    assert.deepEqual([...room.pages.keys()],[second,third]);
    await room.sweep(true);
    await room.sweep(true);
    assert.deepEqual([...room.pages.keys()],[third]);
    console.log('PASS 75% memory threshold, oldest first, agent and visible page protected');

    await run('navigate',{url:origin});
    const source=room.pages.get(third);
    let finish;
    const gate=new Promise(resolve=>{finish=resolve;});
    await source.route(origin+'upload',async route=>{await gate;await route.fulfill({body:'ok'});});
    const started=source.waitForRequest(origin+'upload');
    await source.evaluate(()=>{window.upload=fetch('/upload',{method:'POST',body:'fixture'});});
    await started;
    const completed=source.waitForEvent('requestfinished',{predicate:r=>r.url().endsWith('/upload')});
    await run('new');
    await room.sweep(true);
    assert(room.pages.has(third));
    finish();await completed;
    let finishDownload;
    const downloading=new Promise(resolve=>{finishDownload=resolve;});
    const download={failure:()=>downloading,suggestedFilename:()=>'sample.txt',path:async()=>__filename,delete:async()=>{}};
    source.emit('download',download);
    await room.sweep(true);
    assert(room.pages.has(third));
    const item=room.files.list(third)[0];
    assert.equal(item.state,'pending');
    await assert.rejects(room.files.open(third,item.id),e=>e.status===409);
    finishDownload(null);await downloading;
    while(room.files.list(third)[0].state==='pending')await new Promise(ok=>setTimeout(ok,10));
    assert.equal(room.files.list(third)[0].state,'ready');
    await room.sweep(true);
    assert(!room.pages.has(third));
    assert.equal(room.files.downloads.get(third)[0].download,download);
    console.log('PASS pending HTTP upload and download protected, completed download retained');

    await run('select',{target:third});
    await run('watch',{after:-1});
    const stale={...scope};
    async function crash() {
      const old=room.pages.get(third);
      const session=await context.newCDPSession(old);
      const crashed=once(old,'crash');
      session.send('Page.crash').catch(()=>{});
      await crashed;
      assert(!room.pages.has(third));
      assert(!room.cast);
    }
    await crash();
    const restored=await run('watch',{after:-1});
    assert.equal(restored.tab,third);
    assert.equal(restored.url,origin);
    assert.notEqual(restored.lease,stale.lease);
    assert((await run('frame')).image);
    await assert.rejects(room.run({...stale,op:'text',text:'stale'}),e=>e.status===409);
    await crash();
    await assert.rejects(run('watch',{after:-1}),e=>e.status===409);
    assert.equal((await run('open')).url,origin);
    assert.equal(room.chats[chat].selected,third);
    console.log('PASS Chromium crash, watch recovery, stale input rejected and repeated crash loop stopped');
  } finally {
    Date.now=realNow;
    await context.close();
  }
}

(async()=>{
  const browser=await chromium.launch();
  try {await test(browser);} finally {await browser.close();}
})().catch(e=>{console.error(e);process.exitCode=1;});
