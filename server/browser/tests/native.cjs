// Only run inside the disposable, network-isolated desktop-check pod with an empty profile.
'use strict';
const assert=require('node:assert/strict');
const crypto=require('node:crypto');
const {chromium}=require('playwright');
async function main(){
 assert.equal(require('os').hostname(),'desktop-check');
 const token=require('fs').readFileSync('/run/browser-auth/token','utf8').trim();
 assert.equal(token,'isolated-fixture');
 const chat=crypto.randomUUID(),otherChat=crypto.randomUUID(),turn=crypto.randomUUID();
 const browser=await chromium.connectOverCDP('http://127.0.0.1:9222');
 const ctx=browser.contexts()[0];
 async function rpc(scope,op,fields={},status=200){
  const response=await fetch('http://localhost:8791/',{method:'POST',headers:{Authorization:'Bearer '+token,'Content-Type':'application/json'},body:JSON.stringify({...scope,...fields,op})});
  const data=await response.json(); assert.equal(response.status,status,op+': '+(data.error||''));return data;
 }
 const human={viewer:'test-owner',chat},agent={turn,chat};
 const opening=ctx.waitForEvent('page');
 const first=await rpc(human,'open',{width:480,height:650});Object.assign(human,{tab:first.tab,lease:first.lease});
 const page=await opening;
 await page.setContent('<meta charset=utf-8><style>*{margin:0}textarea{position:absolute;left:35px;top:105px;width:200px;height:70px}</style><textarea aria-label="메모"></textarea><a href="about:blank" target="_blank" style="position:absolute;top:260px">popup</a>');
 await page.evaluate(()=>document.addEventListener('pointerdown',e=>{document.title=e.clientX+','+e.clientY;}));
 await page.evaluate(()=>{
  const handle=document.createElement('div');
  handle.style.cssText='position:absolute;left:10px;top:320px;width:180px;height:60px;cursor:ew-resize';
  document.body.append(handle);
 });
 const shapes=[];
 for(const [x,y,tag] of [[20,269,'a'],[56,125,'textarea'],[56,335,'div']]){
  await rpc(human,'hover',{x,y});
  await page.waitForFunction(tag=>document.querySelector(tag+':hover'),tag);
  // Chrome updates the X11 sprite asynchronously after DOM hit testing.
  await page.waitForTimeout(250);
  let shape;
  for(let i=0;i<25;i++){
   shape=(await rpc(human,'watch',{after:-1,frameId:0})).cursor;
   if(shape?.png && !shapes.includes(shape.png))break;
   await new Promise(resolve=>setTimeout(resolve,60));
  }
  assert.ok(shape?.png && !shapes.includes(shape.png),'distinct cursor for '+tag);
  const png=Buffer.from(shape.png,'base64');
  assert.equal(png.toString('ascii',1,4),'PNG');assert.ok(shape.x<png.readUInt32BE(16)&&shape.y<png.readUInt32BE(20));
  shapes.push(shape.png);
 }
 await rpc(human,'hover');await page.waitForFunction(()=>!document.querySelector('div:hover'));
 await rpc(human,'hover',{x:56,y:335});
 await page.waitForFunction(()=>document.querySelector('div:hover'),null,{timeout:3000});
 // The cursor can change while the mouse stays still.
 await page.locator('div').evaluate(e=>e.style.cursor='text');
 let stationary;
 for(let i=0;i<25;i++){
  stationary=(await rpc(human,'watch',{after:-1,frameId:0})).cursor;
  if(stationary?.png===shapes[1])break;
  await new Promise(resolve=>setTimeout(resolve,60));
 }
 assert.ok(stationary?.png===shapes[1],'stationary cursor changed to text');
 for(const width of [480,352]){
  const size=await rpc(human,'resize',{width,height:650});human.lease=size.lease;
  await rpc(human,'down',{x:54,y:125});await rpc(human,'up',{x:54,y:125});
  assert.equal(await page.title(),'54,125','desktop coordinates at '+width+'px');
  let cast=await rpc(human,'watch',{after:-1,frameId:0});
  if(!cast.image)cast=await rpc(human,'watch',{after:cast.after,frameId:0});
  assert.ok(cast.image,'visible panel frame');
  const jpeg=Buffer.from(cast.image,'base64'),sof=jpeg.indexOf(Buffer.from([255,192]));
  assert.ok(sof>0);assert.equal(jpeg.readUInt16BE(sof+7),width);assert.equal(jpeg.readUInt16BE(sof+5),650);
  await rpc(human,'key',{key:'Control+a'});
  await rpc(human,'text',{text:'서울 메모 42'});
  assert.equal(await page.locator('textarea').inputValue(),'서울 메모 42','native Korean input');
  await rpc(human,'key',{key:'Home'});await rpc(human,'key',{key:'Delete'});
  assert.equal(await page.locator('textarea').inputValue(),'울 메모 42');
  await rpc(human,'text',{text:'서'});await rpc(human,'key',{key:'End'});
  await rpc(human,'key',{key:'Enter'});await rpc(human,'text',{text:'A'});
  assert.equal(await page.locator('textarea').inputValue(),'서울 메모 42\nA');
  await rpc(human,'key',{key:'Backspace'});await rpc(human,'key',{key:'Backspace'});
  await rpc(human,'key',{key:'Tab'});
  assert.ok(await page.locator('a').evaluate(a=>a===document.activeElement));
  await rpc(human,'key',{key:'Shift+Tab'});
  assert.ok(await page.locator('textarea').evaluate(t=>t===document.activeElement));
 }
 await page.evaluate(()=>{document.body.style.minHeight='3000px';document.querySelector('a').removeAttribute('target');});
 await page.locator('a').evaluate(a=>a.href='https://middle-fixture.test/받기');
 await ctx.route('https://middle-fixture.test/**',route=>route.fulfill({contentType:'text/html',body:'<title>middle fixture</title>'}));
 await rpc(human,'down',{x:20,y:269,button:'middle'});await rpc(human,'up',{x:20,y:269});

 let background;
 for(let i=0;i<30;i++){
  background=await rpc(human,'tabs');if(background.tabs.length===2)break;
  await page.waitForTimeout(100);
 }
 assert.equal(background.tabs.length,2);assert.equal(background.tab,first.tab,'middle-click keeps current tab');
 const target=background.tabs.find(t=>t.id!==first.tab);assert.ok(target.url.startsWith('https://middle-fixture.test/'));
 const openedTab=await rpc(human,'select',{target:target.id});Object.assign(human,{tab:openedTab.tab,lease:openedTab.lease});
 assert.ok(ctx.pages().some(p=>p.url()===target.url));
 const closed=await rpc(human,'closeTab',{target:target.id});Object.assign(human,{tab:closed.tab,lease:closed.lease});
 await rpc(human,'down',{x:165,y:430,button:'middle'});await rpc(human,'up',{x:165,y:430});
 await rpc(human,'hover',{x:165,y:500});
 await page.waitForFunction(()=>scrollY>40,null,{timeout:4000});
 await rpc(human,'key',{key:'Escape'});
 await page.evaluate(()=>{document.body.style.minHeight='';scrollTo(0,0);document.querySelector('a').href='about:blank';document.querySelector('a').target='_blank';});
 const popupEvent=page.waitForEvent('popup');
 await rpc(human,'down',{x:20,y:269});await rpc(human,'up',{x:20,y:269});
 await popupEvent;
 let tabs;
 for(let i=0;i<30;i++){
  tabs=await rpc(human,'tabs');if(tabs.tabs.length===2)break;
  await new Promise(resolve=>setTimeout(resolve,100));
 }
 assert.equal(tabs.tabs.length,2);
 Object.assign(agent,await rpc(agent,'claim'));
 await rpc(human,'hover',{x:30,y:30});
 await rpc(agent,'tabs');
 const original=await rpc(agent,'select',{target:first.tab});
 Object.assign(agent,{tab:original.tab,lease:original.lease});
 const frame=await rpc(agent,'frame');assert.ok(frame.elements.includes('서울 메모 42'));assert.ok(frame.image.length>1000);
 await rpc(agent,'click',{x:60,y:125});await rpc(agent,'key',{key:'Control+a'});await rpc(agent,'text',{text:'에이전트 수정'});
 assert.equal(await page.locator('textarea').inputValue(),'에이전트 수정');
 Object.assign(human,{tab:original.tab,lease:original.lease});
 await rpc(human,'down',{x:70,y:125});await rpc(human,'up',{x:70,y:125});
 await rpc(agent,'text',{text:'stale'},403);
 const other=await rpc({...human,chat:otherChat},'open',{width:480,height:650});
 assert.equal(other.tabs.length,1);
 const secondAgent={chat:otherChat,turn:crypto.randomUUID()};
 Object.assign(secondAgent,await rpc(secondAgent,'claim'));
 await rpc(secondAgent,'select',{target:first.tab},404);
 const old=await rpc(human,'open',{width:480,height:650});
 assert.equal(old.tabs.length,2);assert.equal(old.tab,first.tab);
 const backgroundTab=await rpc(secondAgent,'new');
 assert.equal(backgroundTab.tabs.length,2);
 assert.equal(await page.evaluate(()=>document.visibilityState),'visible');
 assert.equal((await rpc(secondAgent,'claim')).tab,backgroundTab.tab);
 await rpc(agent,'claim',{},403);
 console.log('PASS: desktop pixel coordinates, Korean native input, popup, same-tab agent read/write, human takeover and chat isolation');
 const watch={...human,lease:old.lease,tab:old.tab};
 await rpc(watch,'watch',{after:-1});
 const session=await ctx.newCDPSession(page);
 const crashed=page.waitForEvent('crash');
 // The test and the controller use separate CDP connections. Wait until
 // the controller has also handled the crash and closed the broken page.
 const closedByController=require('node:events').once(page,'close',{signal:AbortSignal.timeout(5000)});
 session.send('Page.crash').catch(()=>{});
 await Promise.all([crashed,closedByController]);
 const recovery=await rpc(watch,'watch',{after:-1});
 assert.equal(recovery.tab,old.tab);
 assert.notEqual(recovery.lease,old.lease);
 assert.deepEqual(recovery.tabs.map(t=>t.id),old.tabs.map(t=>t.id));
 assert.ok((await rpc({...watch,lease:recovery.lease},'frame')).image);
 console.log('PASS: desktop Chrome renderer crash, panel reconnection and tab list');
 await browser.close();
}
main().catch(e=>{console.error(e);process.exit(1);});
