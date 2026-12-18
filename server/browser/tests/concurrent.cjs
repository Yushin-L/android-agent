'use strict';
const assert=require('node:assert/strict');
const {mkdtempSync}=require('node:fs');
const {randomUUID}=require('node:crypto');
const {chromium}=require('playwright');
const {Room}=require('../room.cjs');

async function test(browser){
  const context=await browser.newContext();
  const room=new Room(context,mkdtempSync('/tmp/chat-control-'));
  const viewer=randomUUID();
  const human=chat=>({chat,viewer,connection:randomUUID()});
  const a={chat:randomUUID(),turn:randomUUID()}, b={chat:randomUUID(),turn:randomUUID()};
  const viewA=human(a.chat), viewB=human(b.chat);
  async function run(scope,op,fields={}){
    const result=await room.run({...scope,op,...fields});
    if(result.tab)Object.assign(scope,{lease:result.lease,tab:result.tab});
    return result;
  }
  const fixture=name=>'<button onclick="this.textContent=\'done '+name+'\'">'+name+'</button><textarea></textarea>';
  const first=await run(viewA,'open',{width:540,height:480});
  await run(a,'claim');
  const pageA=room.pages.get(a.tab);
  await pageA.setContent(fixture('alpha'));
  const refA=(await run(a,'find',{role:'button'})).matches[0].ref;
  await run(viewA,'release');
  assert.equal(room.current,null);
  assert.equal((await run(a,'claim')).lease,first.lease);
  await run(viewB,'open',{width:700,height:600});
  await run(b,'claim');
  const pageB=room.pages.get(b.tab);
  await pageB.setContent(fixture('beta'));
  await run(viewB,'watch',{after:-1});
  const cast=room.cast;
  const refB=(await run(b,'find',{role:'button'})).matches[0].ref;
  await assert.rejects(run(b,'click',{ref:refA}),e=>e.status===409);
  await assert.rejects(run(a,'select',{target:b.tab}),e=>e.status===404);
  await assert.rejects(run({chat:a.chat,turn:randomUUID()},'claim'),e=>e.status===403);
  await Promise.all([run(a,'click',{ref:refA}),run(b,'click',{ref:refB})]);
  assert.equal(await pageA.locator('button').textContent(),'done alpha');
  assert.equal(await pageB.locator('button').textContent(),'done beta');
  assert.deepEqual(pageA.viewportSize(),{width:540,height:480});
  assert.equal(room.cast,cast);
  await run(a,'new');
  assert.equal(room.cast,cast);
  assert.equal(room.current.chat,b.chat);
  assert.equal(room.current.turn,b.turn);
  assert.equal(await pageB.evaluate(()=>document.visibilityState),'visible');
  await run(a,'select',{target:first.tab});
  await room.sweep(true);
  assert.equal(room.pages.size,3);
  const old={...b};
  await run(viewB,'resize',{width:800,height:600});
  assert.notEqual(old.lease,viewB.lease);
  await assert.rejects(run(old,'click',{x:5,y:5}),e=>e.status===409);
  assert.equal((await run(b,'read_page')).lease,viewB.lease);
  await assert.rejects(run({...old,tab:a.tab},'frame'),e=>e.status===409);
  console.log('PASS background input, isolated references, foreground cast and both chats protected under pressure');

  // Keep A at the network boundary until B has actually completed input.
  let unblock,started;
  const gate=new Promise(resolve=>{unblock=resolve;});
  const loading=new Promise(resolve=>{started=resolve;});
  await pageA.route('https://slow.test/',async route=>{
    started();await gate;await route.fulfill({contentType:'text/html',body:fixture('new alpha')});
  });
  const navigation=run(a,'navigate',{url:'https://slow.test/'});
  await loading;
  try{
    await room.sweep(true);
    assert.equal(room.pages.size,3);
    await pageB.locator('textarea').focus();
    await run(b,'text',{text:'while A loads'});
    assert.equal(await pageB.locator('textarea').inputValue(),'while A loads');
    await run(viewB,'text',{text:' + owner'});
    await assert.rejects(run(b,'claim'),e=>e.status===403);
    await assert.rejects(run(old,'frame'),e=>e.status===403);
    assert.equal(await pageB.locator('textarea').inputValue(),'while A loads + owner');
  }finally{unblock();await navigation;}
  assert.match((await run(a,'read_page')).text,/new alpha/);
  await assert.rejects(run(a,'click',{ref:refA}),e=>e.status===409);
  console.log('PASS independent commands during slow navigation, human takeover blocks only B');

  await run({turn:b.turn},'finish');
  assert.deepEqual((await room.run({op:'prune',removed:[]})).trackedTurns,[a.turn]);
  const nextB={chat:b.chat,turn:randomUUID()};
  await run(nextB,'claim');
  const returned=human(a.chat);
  assert.equal((await run(returned,'open',{width:680,height:420})).mode,'agent');
  await assert.rejects(run(a,'click',{x:20,y:20}),e=>e.status===409);
  assert.equal((await run(a,'frame')).lease,returned.lease);
  await run(viewA,'release'); // late packet from the old viewer
  assert.equal(room.current.connection,returned.connection);
  assert.match((await run(nextB,'read_page')).text,/done beta/);
  await run(returned,'park');
  assert.equal((await run(a,'claim')).tab,first.tab);
  await run(returned,'resume');
  await run(returned,'release');
  await run({turn:a.turn},'finish');
  assert.equal(room.agents.size,1);
  await run(nextB,'claim');
  await room.run({op:'prune',removed:[a.chat]});
  assert.equal(room.chats[a.chat],undefined);
  await room.sweep(true);
  assert.ok(room.pages.has(nextB.tab));
  await room.run({op:'prune',removed:[b.chat]});
  assert.equal(room.agents.size,0);
  assert.equal(room.running.size,0);
  assert.equal(room.pages.size,0);
  console.log('PASS switch without release, reconnect, stale viewer, park, finish and prune');
  await context.close();
}

(async()=>{
  const browser=await chromium.launch({headless:!process.env.PANEL_HEADED});
  try{await test(browser);}finally{await browser.close();}
})().catch(error=>{console.error(error);process.exitCode=1;});
