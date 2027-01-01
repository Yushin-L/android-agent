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
  await engine.route(fixtureURL+'**',route=>route.fulfill({contentType:'text/html; charset=utf-8',body:`<!doctype html><meta charset=utf-8>
    <style>*{margin:0}textarea{position:absolute;top:30px;left:30px}button{position:absolute;top:120px;left:24px;width:140px;height:50px}article{position:absolute;top:220px;background:orange;width:400px;height:300px}</style>
    <a style="position:absolute;left:20px;top:180px" href="/background">배경 탭</a><textarea aria-label="메모"></textarea><button>저장</button><article>캔버스</article>
    <script>document.querySelector('article').onpointerup=e=>document.title='drag-'+e.clientX;
    document.querySelector('button').onclick=()=>{const a=document.createElement('a');a.download='메모.txt';a.href=URL.createObjectURL(new Blob([document.querySelector('textarea').value]));a.click();}</script>`}));
  await require('./tab-capacity.cjs')(engine);
  await require('./keyboard-target.cjs')(engine);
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
  await owner.grantPermissions(['clipboard-read','clipboard-write'],{origin});
  const page=await owner.newPage(),base=origin+'/shared/';
  const request=(context,data,headers={})=>context.request.post(base+'browser',{headers:{Origin:origin,...headers},data});
  const client=require('node:crypto').randomUUID();
  if(process.env.PANEL_HEADED)await require('./tab-return.cjs')(chromium.executablePath(),base,k);
  await require('./phone-ui.cjs')(clientBrowser,base,k);
  const open={op:'open',chat:k.chat,client};
  assert.equal((await request(owner,open)).status(),401);
  assert.equal((await request(owner,open,{Authorization:'Bearer '+k.phone})).status(),403);
  await owner.addCookies([{url:base,name:'web_session',value:k.owner}]);
  assert.equal((await request(owner,open,{Origin:'https://other.test'})).status(),403);
  const csp=[],normalFailures=[];
  await page.exposeFunction('qaStyleViolation',directive=>csp.push(directive));
  await page.addInitScript(()=>addEventListener('securitypolicyviolation',e=>window.qaStyleViolation(e.effectiveDirective)));
  page.on('response',r=>{if([403,409,415,422].includes(r.status()))normalFailures.push([r.status(),new URL(r.url()).pathname]);});
  await require('./video.cjs')(page,room,base,k);
  await page.goto(base+'?chat='+k.chat);
  async function toolbarPositions(){
   return page.evaluate(()=>['toggleBrowser','toggleFiles'].map(id=>{
    const button=document.getElementById(id),box=button.getBoundingClientRect();
    const svg=button.querySelector('svg').getBoundingClientRect();
    return [box.x,box.y,box.width,box.height,svg.y+svg.height/2];
   }));
  }
  async function assertPanelButtons(browserOpen,filesOpen){
   for(const [id,expanded] of [['toggleBrowser',browserOpen],['toggleFiles',filesOpen]]){
    const button=page.locator('#'+id);
    assert.equal(await button.getAttribute('aria-expanded'),String(expanded));
    const ring=await button.evaluate(b=>getComputedStyle(b).boxShadow);
    if(expanded)assert.match(ring,/inset/);else assert.equal(ring,'none');
   }
   assert.ok(await page.locator('#toggleFiles svg path').isVisible());
  }
  const documentLink=page.getByRole('link',{name:'결과 문서',exact:true});
  const documentTab=page.locator('#browserTabs [role=tab][aria-selected=true][title="문서.html"]');
  for(const width of [375,970,1280]){
   await page.setViewportSize({width,height:800});
   await documentLink.press('Enter');await documentTab.waitFor();
   await assertPanelButtons(true,false);
   await page.click('#toggleBrowser');
   await page.getByRole('link',{name:'결과 폴더',exact:true}).click();
   await page.locator('[role=treeitem][aria-expanded=true][aria-selected=true][data-path=folder]').waitFor();
   await assertPanelButtons(false,true);
   if(width>=800){
    await documentLink.click();await documentTab.waitFor();
    await assertPanelButtons(true,true);
    const browserBox=await page.locator('#browserPanel').boundingBox();
    await page.click('#toggleNav');
    assert.equal((await page.locator('.thread').boundingBox()).x,0);
    assert.deepEqual(await page.locator('#browserPanel').boundingBox(),browserBox);
    assert.ok(await documentTab.isVisible());
    await page.click('#toggleNav');
    await page.locator('[role=treeitem][aria-expanded=true][aria-selected=true][data-path=folder]').waitFor();
    await page.click('#toggleBrowser');
   }
   await page.click('#toggleFiles');
  }
  console.log('PASS chat file and folder links preserve the intended panels at 375, 970 and 1280px');
  let credentialDeletes=0;
  await page.route('**/credentials',route=>{
   if(route.request().postDataJSON().action==='credential_delete')credentialDeletes++;
   return route.fulfill({json:{credentials:credentialDeletes?[]:[{
    name:'qa-service',origin:'https://long-workspace-host.example.test',header:'Authorization',bearer:true,revision:1
   }]}});
  });
  for(const width of [1280,970,375,337]){
   await page.emulateMedia({colorScheme:width<=375?'dark':'light'});
   await page.setViewportSize({width,height:800});
   await page.getByRole('button',{name:'브라우저 열기'}).waitFor();
   if(width<=375)await page.click('#toggleNav');
   const settings=page.locator('#navigation #settings');
   const nav=await page.locator('#navigation').boundingBox(),gear=await settings.boundingBox();
   assert.ok(gear.x-nav.x<25 && nav.y+nav.height-gear.y-gear.height<25);
   await settings.click();await page.locator('#preferences[open]').waitFor();
   assert.equal(await page.locator('#preferences').getByText('대화 관리',{exact:true}).count(),0);
   const dialog=page.locator('#preferences'),reset=page.locator('#resetChatSize');
   if(width<=375)assert.deepEqual(await dialog.boundingBox(),{x:0,y:0,width,height:800});
   assert.ok(await reset.isDisabled());
   const preview=page.locator('#chatSizePreview'),size=()=>preview.evaluate(e=>parseFloat(getComputedStyle(e).fontSize));
   const originalSize=await size();await page.locator('#chatSize').press('End');
   assert.equal(await size(),originalSize*2);
   assert.equal(await page.locator('#messages').evaluate(e=>getComputedStyle(e).getPropertyValue('--chat-scale')),'2');
   await reset.click();assert.ok(await reset.isDisabled());
   await page.waitForFunction(()=>['미연결','연결됨'].includes(document.querySelector('#accountState').textContent));
   assert.equal(await page.locator('#pairState').innerText(),'연결됨');
   await page.locator('#phoneSetup > summary').click();
   assert.equal(await page.locator('#issuePhone').innerText(),'다른 휴대폰 연결');
   assert.ok(await page.locator('#phoneResult').isHidden());await page.click('#issuePhone');
   await page.locator('#phoneResult').waitFor();assert.match(await page.inputValue('#phoneKey'),/^\d{6}$/);
   assert.match(await page.locator('#phoneRemaining').innerText(),/^(5:00|4:5\d)$/);
   await page.locator('#phoneSetup > summary').click();
   await page.locator('#credentialSetup > summary').click();await page.locator('#credentialRows .credentialRow').waitFor();
   const url=page.locator('#credentialRows .credentialRow p span');
   assert.equal(await url.evaluate(e=>getComputedStyle(e).textOverflow),'ellipsis');
   await page.locator('.credentialMenu summary').click();await page.getByRole('button',{name:'qa-service 토큰 교체'}).click();
   assert.equal(await page.inputValue('#credentialToken'),'');await page.click('#credentialCancel');
   await page.locator('#chooseModel').click();await page.locator('#modelForm:not([hidden])').waitFor();
   if(width<=375)assert.deepEqual(await page.locator('#modelDialog').boundingBox(),{x:0,y:0,width,height:800});
   assert.equal(await page.locator('#modelId option').first().textContent(),'기본 모델');
   await page.click('#modelBack');assert.ok(await page.locator('#credentialSetup[open]').isVisible());
   if(width===337){
    await page.locator('.credentialMenu summary').click();
    const remove=page.getByRole('button',{name:'qa-service 삭제'});
    page.once('dialog',d=>d.dismiss());await remove.click();assert.equal(credentialDeletes,0);
    page.once('dialog',d=>d.accept());await remove.click();await page.locator('#credentialRows .credentialRow').waitFor({state:'detached'});
    assert.equal(credentialDeletes,1);
   }
   await page.keyboard.press('Escape');await page.locator('#preferences').waitFor({state:'hidden'});
   assert.ok(await settings.evaluate(e=>e===document.activeElement));
   if(width<=375)await page.click('#navClose');
   const group=page.locator('#messages .steps'),summary=group.locator(':scope > summary');
   const outputs=group.locator('li details'),titles=outputs.locator('summary');
   await summary.click();assert.equal(await outputs.count(),2);
   assert.equal(await group.locator('pre:visible').count(),0);
   await titles.first().click();await titles.last().focus();await page.keyboard.press('Enter');
   assert.equal(await group.locator('pre:visible').count(),2);
   await page.evaluate(()=>draw(true));
   assert.ok(await titles.last().evaluate(e=>document.activeElement===e));
   await page.keyboard.press('Space');
   assert.deepEqual(await group.locator('pre:visible').allTextContents(),['첫 출력']);
   await summary.click();await summary.click();
   assert.deepEqual(await group.locator('pre:visible').allTextContents(),['첫 출력']);
   await titles.first().click();await summary.click();
   const closed=await toolbarPositions();await assertPanelButtons(false,false);
   await page.click('#toggleFiles');await page.waitForSelector('#filePanel:not([hidden])');
   const files=await toolbarPositions();await assertPanelButtons(false,true);
   await page.click('#toggleBrowser');await page.waitForSelector('#browserFrame:not([hidden])');
   const browserOpen=await toolbarPositions();await assertPanelButtons(true,false);
   assert.deepEqual(files,closed,'File panel moved toolbar icons at '+width+'px');
   assert.deepEqual(browserOpen,closed,'Browser panel moved toolbar icons at '+width+'px');
   const strip=await page.locator('.browserTabStrip').boundingBox();
   const center=strip.y+strip.height/2;
   for(const selector of ['#toggleFiles svg','#toggleBrowser svg','#browserNew','#browserTabs [aria-selected=true]']){
    const box=await page.locator(selector).boundingBox();
    assert.ok(Math.abs(box.y+box.height/2-center)<=0.5,selector+' is off center at '+width+'px');
   }
   await page.click('#toggleFiles');await assertPanelButtons(true,true);
   const tools=await page.locator('.panelToolbar').boundingBox();
   const reload=await page.locator('#reloadFiles').boundingBox();
   assert.ok(Math.abs(tools.y+tools.height/2-reload.y-reload.height/2)<=0.5);
   if(width>=1100){assert.equal(tools.y,strip.y);assert.equal(tools.height,strip.height);}
   else assert.ok(tools.y>=strip.y+strip.height);
   await page.click('#toggleFiles');
   await page.click('#toggleBrowser');await page.waitForSelector('#browserPanel',{state:'hidden'});
  }
  await page.setViewportSize({width:1280,height:800});
  // A file-tree click opens a real Page. The human and the turn see the same DOM and pixels.
  await page.click('#toggleFiles');
  await page.locator('#fileList').getByText('문서.html',{exact:true}).click();
  const fileTab=page.locator('#browserTabs [role=tab][aria-selected=true][title="문서.html"]');
  await fileTab.waitFor();
  const fileId=await fileTab.getAttribute('data-id'), documentPage=room.pages.get(fileId);
  const heading=documentPage.frameLocator('iframe').locator('h1[data-loaded=yes]');
  await heading.waitFor();
  assert.equal(await heading.evaluate(h=>getComputedStyle(h).color),'rgb(11, 22, 33)');
  // The panel's delayed resize rotates the lease. Claim only after it reaches Chrome.
  const screenSize=await page.locator('#browserScreen').evaluate(el=>[el.clientWidth,el.clientHeight]);
  await documentPage.waitForFunction(([w,h])=>innerWidth===w&&innerHeight===h,screenSize,{timeout:5000});
  const turnScope={turn:k.turn,runner:k.runner};
  const claim=await owner.request.post(origin+'/internal/browser',{data:{...turnScope,op:'claim'}});
  assert.equal(claim.status(),200,await claim.text());
  const observed=await owner.request.post(origin+'/internal/browser',{data:{...turnScope,...await claim.json(),op:'frame'}});
  assert.equal(observed.status(),200,observed.ok()?'':await observed.text());
  const documentFrame=await observed.json();
  assert.equal(observed.status(),200,documentFrame.error);
  assert.equal(documentFrame.tab,fileId);assert.ok(documentFrame.image.length>100);
  await room.run({op:'finish',turn:k.turn});
  assert.equal((await fetch('http://127.0.0.1:8783/document')).status,403);
  assert.ok(await page.locator('#filePanel').isVisible());
  const viewer=room.current.viewer;await page.locator('#fileList').getByText('문서.html',{exact:true}).click();
  await fileTab.waitFor();assert.equal(await fileTab.getAttribute('data-id'),fileId);
  assert.equal(await page.locator('#browserTabs [role=tab]').count(),1);
  const divider=page.locator('#fileDivider');
  assert.ok(await divider.isVisible());await divider.focus();await divider.press('Home');
  assert.equal(Math.round((await page.locator('#filePanel').boundingBox()).width),260);
  await divider.press('ArrowLeft');
  assert.equal(Math.round((await page.locator('#filePanel').boundingBox()).width),292);
  await page.locator('#fileList').getByText('broken.avif',{exact:true}).click();
  const localDownload=page.locator('#browserFileDownload');await localDownload.waitFor();
  assert.equal(await localDownload.getAttribute('download'),'broken.avif');
  const download=page.waitForEvent('download');await localDownload.click();
  const originalStream=await (await download).createReadStream();let original='';for await(const chunk of originalStream)original+=chunk;
  assert.equal(original,'fixture: damaged image');
  const damagedTab=page.locator('#browserTabs [role=tab][title="broken.avif"]');
  await page.click('#browserNew');
  await page.waitForFunction(()=>document.querySelectorAll('#browserTabs [role=tab]').length===3);
  const activeBlank=await page.locator('#browserTabs [aria-selected=true]').getAttribute('data-id');
  await damagedTab.click({button:'middle'});await damagedTab.waitFor({state:'detached'});
  assert.equal(await page.locator('#browserTabs [aria-selected=true]').getAttribute('data-id'),activeBlank);
  await page.locator('#browserTabs .tabClose[data-id="'+activeBlank+'"]').click({button:'middle'});await fileTab.waitFor();
  assert.equal(room.current.viewer,viewer);await page.click('#toggleFiles');
  await fileTab.click({button:'middle'});
  await fileTab.waitFor({state:'detached'});
  assert.deepEqual(await page.locator('#browserTabs [role=tab]').allTextContents(),['새 탭']);
  await page.click('#toggleBrowser');
  await page.getByRole('button',{name:'브라우저 열기'}).click();
  const toggle=page.locator('#toggleBrowser'),file=page.locator('#toggleFiles');
  const [a,b]=await Promise.all([toggle.boundingBox(),file.boundingBox()]);
  assert.equal(a.y,b.y);assert.ok(a.x+a.width<=b.x);
  await page.waitForSelector('#browserFrame:not([hidden])');
  // Hold the navigation until the viewer has announced it. No external network is used.
  let allowSearch;
  const searchGate=new Promise(resolve=>{allowSearch=resolve;});
  await engine.route('https://www.google.com/search?**',async route=>{
   await searchGate;await route.fulfill({contentType:'text/html',body:'<title>검색</title>'});
  });
  await page.locator('#browserURL').fill('혜화역 맛집');await page.locator('#browserURL').press('Enter');
  try{await page.locator('#browserLoading').waitFor({timeout:3000});}finally{allowSearch();}
  await page.waitForFunction(()=>document.querySelector('#browserURL').value.includes('혜화역'));
  await page.locator('#browserURL').fill(fixtureURL);
  await page.locator('#browserURL').press('Enter');
  await page.waitForFunction(u=>document.querySelector('#browserURL').value===u && document.querySelector('#browserTabs [aria-selected=true]').title===u,fixtureURL);
  const first=await page.locator('#browserTabs [aria-selected=true]').getAttribute('data-id');
  const previewArea=await page.locator('#browserScreen').boundingBox();
  const foreground=room.pages.get(first);
  await page.locator('#browserLoading').waitFor({state:'hidden'});
  await foreground.locator('a[href="/background"]').waitFor();
  await page.mouse.move(previewArea.x+36,previewArea.y+187);
  await foreground.waitForFunction(()=>document.querySelector('a:hover'));
  await page.mouse.down({button:'middle'});await page.mouse.up({button:'middle'});
  const linked=page.locator('#browserTabs [role=tab][title="'+fixtureURL+'background"]');
  await linked.waitFor({timeout:5000});assert.equal(await page.locator('#browserTabs [aria-selected=true]').getAttribute('data-id'),first);
  await linked.click({button:'middle'});await linked.waitFor({state:'detached'});
  await page.click('#browserNew');
  await page.waitForFunction(()=>document.querySelectorAll('#browserTabs [role=tab]').length===2);
  const last=await page.locator('#browserTabs [aria-selected=true]').getAttribute('data-id');
  await page.route('**/browser',route=>{
   // Simulate an unloading page whose release never arrives.
   if(route.request().postDataJSON()?.op==='release')return route.abort();
   return route.continue();
  });
  const beforeReload={...room.current};
  await page.reload();await page.waitForSelector('#browserFrame:not([hidden])');
  assert.equal(room.current.viewer,beforeReload.viewer);assert.notEqual(room.current.connection,beforeReload.connection);
  assert.equal(await page.locator('#browserTabs [aria-selected=true]').getAttribute('data-id'),last);
  await room.run({op:'release',chat:k.chat,viewer:beforeReload.viewer,connection:beforeReload.connection,lease:beforeReload.lease});
  assert.equal(room.current.viewer,beforeReload.viewer);
  // Navigating to the canonical URL in this window also retains the client.
  await page.goto(page.url());await page.waitForSelector('#browserFrame:not([hidden])');
  assert.equal(room.current.viewer,beforeReload.viewer);
  assert.equal(await page.locator('#browserTabs [aria-selected=true]').getAttribute('data-id'),last);
  await page.unroute('**/browser');
  await page.setViewportSize({width:375,height:800});
  await page.locator('#browserTabPicker').selectOption(first);
  await page.waitForFunction(id=>document.querySelector('#browserTabs [aria-selected=true]').dataset.id===id,first);
  await page.locator('#browserTabPicker').selectOption(last);
  await page.waitForFunction(id=>document.querySelector('#browserTabs [aria-selected=true]').dataset.id===id,last);
  assert.ok(await page.locator('#browserBlank').isVisible());
  await page.setViewportSize({width:1280,height:800});
  // A running web turn must keep its own tab even as the UI opens another workspace.
  const spaceB=require('node:crypto').randomUUID(),chatB=require('node:crypto').randomUUID();
  const created=await owner.request.post(base+'api',{headers:{Origin:origin},
    data:{action:'create_workspace',id:spaceB,chat:chatB,title:'작업 공간 B'}});
  assert.equal(created.status(),200);
  const agentBrowser=async op=>{
   const response=await owner.request.post(origin+'/internal/browser',{data:{...turnScope,...op}});
   assert.equal(response.status(),200,response.ok()?'':await response.text());
   return response.json();
  };
  const inA=await agentBrowser({op:'claim'});
  assert.equal(inA.tab,last);
  const folderB=page.locator('#spaceList [data-space="'+spaceB+'"]');
  await folderB.waitFor();
  if(await folderB.getAttribute('aria-expanded')==='false')await folderB.click();
  await page.locator('#spaceList [data-id="'+chatB+'"]').click();
  await page.waitForFunction(id=>{
   const selected=document.querySelector('#browserTabs [aria-selected=true]')?.dataset.id;
   return selected && selected!==id;
  },last);
  const visibleB=room.current;
  assert.equal(visibleB.chat,chatB);
  const background=await agentBrowser({...inA,op:'frame'});
  assert.equal(background.tab,last);assert.ok(background.image);
  assert.equal(room.current,visibleB);
  const released=page.waitForResponse(r=>r.url()===base+'browser' &&
    r.request().postDataJSON()?.op==='release' && r.request().postDataJSON().chat===chatB);
  await page.click('#toggleBrowser');
  assert.equal((await released).status(),200);
  assert.equal((await agentBrowser({op:'claim'})).tab,last);
  await page.click('#toggleBrowser');
  await page.waitForSelector('#browserFrame:not([hidden])');
  await room.run({op:'finish',turn:k.turn});
  console.log('PASS active web turn keeps its browser across workspace switch and panel close');
  await page.locator('#spaceList [data-id="'+k.other+'"]').click();
  await page.waitForFunction(id=>new URL(location.href).searchParams.get('chat')===id,k.other);
  await page.reload();
  await page.waitForSelector('#browserFrame:not([hidden])');
  assert.equal(room.current.chat,k.other);
  // Restore a full catalog without launching twenty renderers.
  const full=room.chats[k.other],selected=full.selected;
  room.add(full,{chat:k.other,id:require('crypto').randomUUID(),name:'이전.txt'});
  while(full.tabs.length<20)room.add(full);
  const middle=full.tabs[10];middle.visited=true;full.selected=selected;room.persist();room.changed();
  await page.setViewportSize({width:375,height:812});
  const picker=page.getByRole('combobox',{name:'열린 탭 20개 중 선택'});
  await picker.selectOption(middle.id);
  await page.waitForFunction(id=>document.querySelector('#browserTabs [aria-selected=true]').dataset.id===id,middle.id);
  await page.click('#toggleFiles');await page.getByText('folder',{exact:true}).click();
  const nestedFile=page.getByText('nested.html',{exact:true});await nestedFile.waitFor();
  let requested,deliver;
  const waiting=new Promise(resolve=>{requested=resolve;}),gate=new Promise(resolve=>{deliver=resolve;});
  const updated=async route=>{
   if(route.request().postDataJSON()?.action!=='files')return route.continue();
   const response=await route.fetch(),data=await response.json();
   data.directories.folder.push({name:'fresh.txt',folder:false,size:1});
   requested();await gate;await route.fulfill({response,json:data});
  };
  await page.route('**/api',updated);
  await page.click('#reloadFiles');await waiting;
  await nestedFile.scrollIntoViewIfNeeded();const hit=await nestedFile.boundingBox();await page.mouse.move(hit.x+5,hit.y+5);await page.mouse.down();
  deliver();await page.waitForTimeout(150);await page.mouse.up();
  await page.waitForFunction(()=>document.querySelector('#browserURL').value==='folder/nested.html');
  assert.ok(await page.locator('#browserRetired').isVisible());assert.equal(full.tabs.length,20);
  await page.unroute('**/api',updated);await page.setViewportSize({width:1280,height:800});
  await page.locator('#spaceList [data-id="'+k.chat+'"]').click();
  await page.waitForFunction(id=>document.querySelector('#browserTabs [aria-selected=true]')?.dataset.id===id,last);
  assert.deepEqual(csp,[]);assert.deepEqual(normalFailures,[]);
  async function visibility(hidden){
   await page.evaluate(flag=>{Object.defineProperty(document,'hidden',{value:flag,configurable:true});document.dispatchEvent(new Event('visibilitychange'));},hidden);
  }
  await visibility(true);await page.waitForTimeout(150);
  assert.ok(room.current.parked);room.current.until=Date.now()-1000;assert.ok(await page.locator('#browserPanel').isVisible());
  await visibility(false);await page.waitForTimeout(150);
  assert.equal(room.current.parked,false);
  assert.equal(await page.locator('#browserTabs [aria-selected=true]').getAttribute('data-id'),last);
  await visibility(true);await page.waitForTimeout(150);
  // A second client preempts the first, then a process restart restores the selected tab.
  const other=await browser.newContext();
  await other.addCookies([{url:base,name:'web_session',value:k.owner}]);
  const otherClient=require('node:crypto').randomUUID();
  assert.equal((await request(other,{op:'open',chat:k.other,client:otherClient})).status(),200);
  await visibility(false);
  await page.locator('#browserReconnect').waitFor();
  assert.equal(room.current.chat,k.other);assert.ok(await page.locator('#browserPanel').isVisible());
  await page.click('#browserReconnect');await page.waitForSelector('#browserFrame:not([hidden])');
  room=new Room(engine,dir,null,documentReader('isolated-test','http://127.0.0.1:8783/document'));
  await page.reload();await page.waitForSelector('#browserFrame:not([hidden])');
  assert.equal(await page.locator('#browserTabs [aria-selected=true]').getAttribute('data-id'),last);
  await page.locator('#browserTabs [role=tab][data-id="'+first+'"]').click();
  await page.waitForFunction(u=>document.querySelector('#browserURL').value===u,fixtureURL);
  const bounds=await page.locator('#browserScreen').boundingBox();
  assert.ok(bounds.height>600);
  const currentPage=room.pages.get(first);
  await page.mouse.move(bounds.x+55,bounds.y+39);
  await currentPage.waitForFunction(()=>document.querySelector('textarea:hover'));
  room.setCursor({png:'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+/6WQAAAAASUVORK5CYII=',x:0,y:0});
  await page.waitForFunction(()=>getComputedStyle(document.querySelector('#browserFrame')).cursor.includes('data:image/png'));
  await page.locator('#browserURL').hover();
  await currentPage.waitForFunction(()=>!document.querySelector('textarea:hover'));
  assert.equal(await page.locator('#browserFrame').evaluate(f=>getComputedStyle(f).cursor),'auto');
  await page.locator('#browserURL').fill(fixtureURL+'second');await page.locator('#browserURL').press('Enter');
  await page.click('#browserBack');
  await page.waitForFunction(u=>document.querySelector('#browserURL').value===u,fixtureURL);
  await page.click('#browserForward');
  await page.waitForFunction(u=>document.querySelector('#browserURL').value===u,fixtureURL+'second');
  const reloaded=page.waitForResponse(response=>response.url()===base+'browser' && response.request().postDataJSON()?.op==='reload');
  await page.click('#browserReload');await reloaded;
  await page.locator('#browserLoading').waitFor({state:'hidden'});
  await page.click('#browserRegion');
  await page.mouse.move(bounds.x+10,bounds.y+10);await page.mouse.down();
  await page.mouse.move(bounds.x+60,bounds.y+50);await page.mouse.up();
  await page.waitForFunction(()=>!document.querySelector('#browserSelection').hidden);
  await page.waitForFunction(()=>document.querySelector('#browserRegion').getAttribute('aria-pressed')==='false');
  mcp=spawn('python3',[path.join(app,'browser_tool.py'),k.turn,k.runner],{stdio:['pipe','pipe','inherit']});
  const replies=createInterface({input:mcp.stdout});let seq=0;
  async function call(op,fields={},denied=false){
   const answer=once(replies,'line');
   mcp.stdin.write(JSON.stringify({id:++seq,method:'tools/call',params:{name:'browser',arguments:{op,...fields}}})+'\n');
   const [line]=await answer;const r=JSON.parse(line).result;
   assert.equal(Boolean(r.isError),denied,JSON.stringify(r.content[0]).slice(0,250));
   return r.content;
  }
  const listed=JSON.parse((await call('tabs'))[0].text);
  assert.equal(listed.tabs.length,2);
  assert.ok(listed.tabs.some(tab=>tab.id===first)&&listed.tabs.some(tab=>tab.id===last));
  const frame=await call('frame');assert.equal(frame[1].mimeType,'image/jpeg');
  assert.ok(JSON.parse(frame[0].text).elements.includes('메모'));
  assert.ok(JSON.parse(frame[0].text).region.width>50);
  const read=await call('read_page');
  assert.equal(read.length,1);assert.match(JSON.parse(read[0].text).text,/메모/);
  await currentPage.evaluate(()=>{
   const status=document.createElement('div');status.setAttribute('role','status');
   document.body.append(status);
   document.querySelector('textarea').addEventListener('keydown',event=>{
    if(event.key==='Enter')setTimeout(()=>{status.textContent='입력 확인 완료';},300);
   },{once:true});
   const pw=document.createElement('input');pw.type='password';pw.value='mcp-private-fixture';
   document.body.append(pw);
  });
  const readText=JSON.parse((await call('read_page'))[0].text).text;
  assert.doesNotMatch(readText,/mcp-private-fixture/);
  const protectedInput=currentPage.locator('input[type=password]');
  const expectedOrigin=new URL(fixtureURL).origin;
  await protectedInput.focus();
  await call('text',{text:'fixture-only',expectedOrigin:expectedOrigin+'.invalid'},true);
  assert.equal(await protectedInput.inputValue(),'mcp-private-fixture');
  const verified=await call('text',{text:'fixture-only',expectedOrigin});
  assert.equal(await protectedInput.inputValue(),'fixture-only');
  assert.doesNotMatch(JSON.stringify(verified),/fixture-only/);
  await protectedInput.evaluate(input=>{
   const form=document.createElement('form');form.action='https://other.test/';
   document.body.append(form);form.append(input);input.focus();
  });
  await call('text',{text:'wrong-destination',expectedOrigin},true);
  assert.equal(await protectedInput.inputValue(),'fixture-only');
  await protectedInput.evaluate(input=>{const form=input.form;document.body.append(input);form.remove();});
  console.log('PASS guarded browser input and rejection of a different tab origin or form destination');
  assert.equal(JSON.parse((await call('read_page',{max_chars:100}))[0].text).truncated,true);
  const run=await call('batch',{actions:[
   {op:'find',role:'textbox',query:'메모'},{op:'click',ref:'$match'},{op:'text',text:'묶음 시험'},
   {op:'key',key:'Enter'},{op:'find',query:'입력 확인 완료',wait_ms:3000},{op:'read_page'}
  ]});
  assert.equal(run.length,1);
  const completed=JSON.parse(run[0].text).completed;assert.equal(completed.length,6);
  assert.equal(completed[0].matches.length,1);assert.equal(completed[4].matches.length,1);
  assert.match(completed[5].text,/입력 확인 완료/);
  assert.match(await currentPage.locator('textarea').inputValue(),/묶음 시험/);
  await currentPage.locator('textarea').fill('');
  await currentPage.evaluate(()=>{const extra=document.createElement('textarea');extra.id='extra-fixture';document.body.append(extra);});
  const ambiguous=JSON.parse((await call('batch',{actions:[{op:'find',role:'textbox',limit:1},{op:'click',ref:'$match'}]},true))[0].text);
  assert.equal(ambiguous.failedStep,2);assert.ok(ambiguous.completed[0].truncated);
  await currentPage.evaluate(()=>{
   const el=document.querySelector('textarea');el.replaceWith(el.cloneNode(true));
   document.querySelector('input[type=password]').remove();document.querySelector('#extra-fixture').remove();
  });
  const stale=JSON.parse((await call('batch',{actions:[
   {op:'read_page'},{op:'click',ref:completed[0].matches[0].ref},{op:'text',text:'실행 금지'}
  ]},true))[0].text);assert.equal(stale.failedStep,2);assert.equal(stale.completed.length,1);
  assert.equal(await currentPage.locator('textarea').inputValue(),'');
  await call('click',{x:70,y:50});await call('text',{text:'한글 메모'});await call('drag',{x:30,y:250,toX:180,toY:300});
  assert.equal(await room.pages.get(first).title(),'drag-180');
  await call('click',{x:60,y:140});
  for(let i=0;i<20;i++){
   if(JSON.parse((await call('frame'))[0].text).download)break;
   await new Promise(resolve=>setTimeout(resolve,100));
  }
  const saved=JSON.parse((await call('download'))[0].text);
  assert.ok(saved.path.endsWith('/메모.txt'),saved.path);
  await call('move',{x:90,y:85});
  await page.waitForFunction(()=>!document.querySelector('#browserPointer').hidden);
  const duration=()=>page.locator('#browserPointer').evaluate(p=>getComputedStyle(p).transitionDuration);
  assert.equal(await duration(),'0.16s, 0.16s');
  await page.emulateMedia({reducedMotion:'reduce'});assert.equal(await duration(),'0s');
  await page.emulateMedia({reducedMotion:'no-preference'});
  const clip=await call('frame',{clip:{x:1,y:1,width:200,height:100}});
  assert.ok(clip[1].data.length>100);
  const searching=once(server,'finding');
  const pendingBatch=call('batch',{actions:[{op:'tabs'},{op:'find',query:'존재하지 않는 항목',wait_ms:5000},{op:'text',text:'실행 금지'}]},true);
  await searching;
  await page.mouse.click(bounds.x+70,bounds.y+50);
  await page.waitForFunction(()=>document.activeElement.id==='browserKeyboard');
  const interrupted=JSON.parse((await pendingBatch)[0].text);
  assert.equal(interrupted.failedStep,2);assert.equal(interrupted.completed.length,1);
  assert.match(interrupted.error,/사용자|조작권/);
  assert.equal(await currentPage.locator('textarea').inputValue(),'한글 메모');
  await page.keyboard.insertText(' 추가');
  await room.pages.get(first).waitForFunction(()=>document.querySelector('textarea').value.includes('추가'));
  const remote=room.pages.get(first);
  const beforeKeys=await remote.locator('textarea').inputValue();
  await page.keyboard.press('End');
  const ime=await owner.newCDPSession(page);
  await ime.send('Input.imeSetComposition',{text:'ㅎ',selectionStart:1,selectionEnd:1});
  await ime.send('Input.imeSetComposition',{text:'한',selectionStart:1,selectionEnd:1});
  await ime.send('Input.insertText',{text:'한'});
  await ime.detach();
  await remote.waitForFunction(expected=>document.querySelector('textarea').value===expected,beforeKeys+'한',{timeout:5000});
  const relay=page.locator('#browserKeyboard');
  const softEdit=inputType=>relay.evaluate((el,type)=>el.dispatchEvent(new InputEvent('beforeinput',{inputType:type,cancelable:true})),inputType);
  assert.equal(await softEdit('insertLineBreak'),false);
  await page.keyboard.type('ab');await page.keyboard.press('Backspace');
  assert.equal(await softEdit('deleteContentBackward'),false);
  await page.keyboard.type('c');
  await remote.waitForFunction(expected=>document.querySelector('textarea').value===expected,beforeKeys+'한\nc',{timeout:5000});
  await page.keyboard.press('Control+a');
  const expected=await remote.locator('textarea').inputValue();
  await page.keyboard.press('Control+c');
  await page.waitForFunction(()=>document.querySelector('#browserStatus').textContent.includes('복사했습니다'));
  assert.equal(await page.evaluate(()=>navigator.clipboard.readText()),expected);
  await page.keyboard.press('ArrowRight');
  await page.keyboard.press('Control+c');
  await page.waitForFunction(()=>document.querySelector('#browserStatus').textContent.includes('먼저 복사'));
  assert.equal(await page.evaluate(()=>navigator.clipboard.readText()),expected);
  await page.keyboard.press('Control+a');
  await page.evaluate(()=>Object.defineProperty(navigator.clipboard,'write',{configurable:true,value:async()=>{throw Error('permission denied');}}));
  await page.click('#browserCopy');
  await page.locator('#browserCopyDialog[open]').waitFor();
  assert.equal(await page.locator('#browserCopyText').inputValue(),expected);
  await page.locator('#browserCopyDialog button').click();
  await page.evaluate(()=>delete navigator.clipboard.write);
  await remote.locator('article').click();
  await remote.locator('article').evaluate(el=>{
   const range=document.createRange();range.selectNodeContents(el);
   const sel=getSelection();sel.removeAllRanges();sel.addRange(range);
  });
  await page.click('#browserCopy');
  await page.waitForFunction(()=>document.querySelector('#browserStatus').textContent.includes('복사했습니다'));
  assert.equal(await page.evaluate(()=>navigator.clipboard.readText()),'캔버스');
  await remote.evaluate(()=>{const field=document.createElement('input');field.type='password';field.value='fixture';document.body.append(field);field.select();});
  await page.click('#browserCopy');
  await page.waitForFunction(()=>document.querySelector('#browserStatus').textContent.includes('먼저 복사'));
  assert.equal(await page.evaluate(()=>navigator.clipboard.readText()),'캔버스');
  await remote.route('https://frame-fixture.test/**',route=>route.fulfill({contentType:'text/html; charset=utf-8',body:'<textarea>다른 출처의 메모</textarea>'}));
  await remote.evaluate(()=>{const iframe=document.createElement('iframe');iframe.src='https://frame-fixture.test/';document.body.append(iframe);});
  const nested=remote.frameLocator('iframe').locator('textarea');
  await nested.evaluate(field=>field.select());
  await page.click('#browserCopy');
  await page.waitForFunction(()=>document.querySelector('#browserStatus').textContent.includes('복사했습니다'));
  assert.equal(await page.evaluate(()=>navigator.clipboard.readText()),'다른 출처의 메모');
  await page.mouse.click(bounds.x+70,bounds.y+50);
  await page.keyboard.press('Control+a');await page.keyboard.press('Control+v');
  await remote.waitForFunction(()=>document.querySelector('textarea').value==='다른 출처의 메모');
  assert.equal((await owner.request.post(origin+'/internal/browser',{data:{op:'copySelection',turn:k.turn,runner:k.runner}})).status(),400);
  await call('frame',{},true);
  await call('click',{x:50,y:45},true);
  await page.locator('#browserClear').click();
  await page.waitForFunction(()=>document.querySelector('#browserSelection').hidden);
  assert.equal(room.current.region,null);
  const fresh=await room.run({chat:k.chat,turn:require('node:crypto').randomUUID(),op:'claim'});
  assert.ok(fresh.lease);
  const files=await owner.request.post(base+'api',{headers:{Origin:origin},data:{action:'file_versions',space:k.space,path:saved.path}});
  const rev=(await files.json()).versions[0];
  assert.equal((await(await owner.request.get(base+'file?'+new URLSearchParams({id:rev.id,space:k.space}))).body()).toString(),'한글 메모');
  await page.click('#toggleBrowser');await page.waitForFunction(()=>document.querySelector('#browserPanel').hidden);
  await page.waitForTimeout(100);
  assert.equal(room.current,null);
  await page.setViewportSize({width:375,height:740});
  await page.click('#toggleBrowser');await page.waitForSelector('#browserFrame:not([hidden])');
  await page.click('#toggleFiles');assert.equal(await page.locator('#browserPanel').isVisible(),true);
  assert.equal(await page.locator('#filePanel').isVisible(),true);
  await page.click('#toggleFiles');assert.equal(await page.locator('#filePanel').isHidden(),true);
  await page.click('#browserReturn');assert.equal(await page.locator('#browserPanel').isHidden(),true);
  await page.click('#toggleNav');
  const removable=page.locator('#spaceList [data-id="'+k.other+'"]');
  await removable.click({button:'right'});
  page.once('dialog',dialog=>dialog.accept());
  await page.getByRole('menuitem',{name:'대화 삭제',exact:true}).click();
  await removable.waitFor({state:'detached'});await page.click('#undoDelete');
  await removable.waitFor();
  const deleted=await other.request.post(base+'api',{headers:{Origin:origin},data:{action:'delete',chat:k.other}});
  assert.equal(deleted.status(),200);
  assert.equal((await request(other,{op:'open',chat:k.other,client:otherClient})).status(),404);
  const freshOpen=await request(owner,{op:'open',chat:k.chat,client});
  const access=await freshOpen.json();
  const inputScope={op:'inputs',chat:k.chat,client,lease:access.lease,tab:access.tab};
  assert.equal((await request(owner,{...inputScope,events:[{op:'key',key:'Tab',chat:k.other}]})).status(),400);
  assert.equal((await request(owner,{...inputScope,events:[{op:'navigate',url:fixtureURL}]})).status(),400);
  const edit=room.pages.get(access.tab);
  await edit.setContent('<textarea autofocus></textarea>');
  await edit.locator('textarea').focus();
  const edits=[{op:'text',text:'문서X'},{op:'key',key:'Backspace'},{op:'text',text:' A'}];
  assert.equal((await request(owner,{...inputScope,events:edits})).status(),200);
  assert.equal(await edit.locator('textarea').inputValue(),'문서 A');
  const stream=await fetch(base+'browser',{method:'POST',headers:{Origin:origin,Cookie:'web_session='+k.owner,Accept:'text/event-stream','Content-Type':'application/json'},
    body:JSON.stringify({...inputScope,op:'watch',after:-1,frameId:0})});
  assert.equal(stream.headers.get('content-type'),'text/event-stream');
  const reader=stream.body.getReader(),decoder=new TextDecoder();
  assert.ok(!(await reader.read()).done);
  assert.equal((await owner.request.post(base+'api',{headers:{Origin:origin},data:{action:'logout'}})).status(),200);
  let endOfStream='';
  while(true){const chunk=await reader.read();if(chunk.done)break;endOfStream+=decoder.decode(chunk.value);}
  assert.ok(endOfStream.includes('"status": 401'),'logout revokes an open frame stream');
  console.log('PASS: text clipboard (separate Chromium processes, Korean, cross-origin frame, native paste, password and empty selection, denied OS permission), globe placement, owner/phone/anonymous, second viewer, restored tabs, deletion, real MCP read_page/find/batch, stale refs, partial failure and takeover, image/region/Korean/drag/download, revoke and close');
 } finally{mcp?.kill();proc.kill();server?.close();await clientBrowser?.close();await browser?.close();}
}
main().catch(e=>{console.error(e);process.exitCode=1;});
