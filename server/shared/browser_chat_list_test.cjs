// Exercise the shared navigation against the real catalog and an isolated workspace.
const {chromium}=require('/opt/driver/node_modules/playwright');
const {spawn,execFileSync}=require('node:child_process');
const {createInterface}=require('node:readline');
const {once}=require('node:events');
const {randomUUID}=require('node:crypto');
const assert=require('node:assert/strict');

(async()=>{
 const fixture=spawn('python3',['browser_fixture.py'],{cwd:__dirname,stdio:['ignore','pipe','inherit']});
 const lines=createInterface({input:fixture.stdout});
 let browser;
 try{
  const [line]=await once(lines,'line');
  const {origin,db,web,phone}=JSON.parse(line);
  const address=origin+'/shared/',space=randomUUID();
  const chats=Array.from({length:25},()=>randomUUID());
  function seed(start,end){
   execFileSync('python3',['-c',`
import sqlite3,sys,json,uuid
db,space,start,ids=sys.argv[1:]
with sqlite3.connect(db) as conn:
    conn.execute("INSERT OR IGNORE INTO spaces VALUES(?,?)",(space,'목록 시험'))
    for i,chat in enumerate(json.loads(ids),int(start)):
        conn.execute("INSERT INTO chats VALUES(?,?,?)",(chat,space,'대화 목록 '+str(i)))
        conn.execute("INSERT INTO turns(id,chat,host,origin,prompt,answer,state,stamp) VALUES(?,?,'web','web','q','a','completed',?)",(str(uuid.uuid4()),chat,1000+i))
`,db,space,String(start),JSON.stringify(chats.slice(start,end))]);
  }
  seed(0,10);
  browser=await chromium.launch({args:['--no-sandbox']});
  const pages=[];
  for(const [device,token] of [['web',web],['android84',phone]]){
   const context=await browser.newContext({viewport:{width:device==='web'?1280:390,height:800}});
   await context.addCookies([{url:address,name:device==='web'?'web_session':'shared',value:token,httpOnly:true}]);
   const p=await context.newPage();
   await p.goto(address+'?chat='+chats[0]+(device==='web'?'':'&client=android84'));
   if(device!=='web')await p.click('#toggleNav');
   await p.locator('#chatList button[data-id]').first().waitFor();
   assert.equal(await p.locator('#chatList button[data-id]').count(),10);
   assert.equal(await p.locator('#chatList .moreChats').count(),0);
   pages.push(p);
  }
  seed(10,11);
  for(const p of pages){
   await p.evaluate(()=>refresh());
   await p.getByRole('button',{name:'이전 대화 더보기 · 1개 남음'}).waitFor();
   assert.equal(await p.locator('#chatList button[data-id]').count(),10);
  }
  // Activity in another workspace and below the first ten rows must still count.
  const other=randomUUID(),jobs=[randomUUID(),randomUUID()];
  execFileSync('python3',['-c',`
import sqlite3,sys
db,space,first,second=sys.argv[1:]
with sqlite3.connect(db) as conn:
    conn.execute('INSERT INTO spaces VALUES(?,?)',(space,'전망대'))
    for i,chat in enumerate((first,second)):
        conn.execute('INSERT INTO chats VALUES(?,?,?)',(chat,space,'진행 '+str(i)))
        conn.execute("INSERT INTO turns(id,chat,host,origin,prompt,state,stamp) VALUES(?,?,'web','web','q','running',?)",(chat,chat,2000+i))
`,db,other,...jobs]);
  function mark(id,state){
   execFileSync('python3',['-c',`
import sqlite3,sys
with sqlite3.connect(sys.argv[1]) as conn:
    conn.execute('UPDATE turns SET state=? WHERE chat=?',(sys.argv[3],sys.argv[2]))
`,db,id,state]);
  }
  mark(chats[1],'running');
  const header=(p,id)=>p.locator('.spaceRow[data-space="'+id+'"]');
  for(const p of pages){
   await p.evaluate(()=>refresh());
   const row=header(p,other),badge=row.locator('.spaceRunning'),own=header(p,space);
   await badge.waitFor();
   assert.equal(await badge.textContent(),'작업 중 2개');
   assert(await row.evaluate(el=>{
    const badge=el.querySelector('.spaceRunning'),arrow=el.querySelector('.chevron');
    return badge.nextElementSibling===arrow&&badge.getBoundingClientRect().right<=arrow.getBoundingClientRect().left&&el.scrollWidth<=el.clientWidth;
   }));
   assert.equal(await own.locator('.spaceRunning').count(),0);
   assert.equal(await p.locator('#chatList button[data-id="'+chats[1]+'"]').count(),0);
   await own.click();
   assert.equal(await own.locator('.spaceRunning').textContent(),'작업 중');
   await row.click();
   assert.equal(await badge.count(),0);
   assert.equal(await p.locator('#chats-'+other+' small').count(),2);
   await row.click();
  }
  mark(jobs[0],'completed');mark(chats[1],'completed');
  for(const p of pages){
   await p.evaluate(()=>refresh());
   await header(p,other).getByText('작업 중',{exact:true}).waitFor();
   assert.equal(await header(p,space).locator('.spaceRunning').count(),0);
   await header(p,space).click();
  }
  mark(jobs[1],'cancelled');
  for(const p of pages){
   await p.evaluate(()=>refresh());
   await p.locator('.spaceRunning').waitFor({state:'detached'});
   assert.equal(await header(p,other).getAttribute('aria-expanded'),'false');
  }
  console.log('PASS collapsed workspace activity, off-page conversations, completion and cancellation');
  seed(11,25);
  for(const p of pages){
   const buttons=p.locator('#chatList button[data-id]');
   const more=p.locator('#chatList .moreChats');
   await p.evaluate(()=>refresh());
   await p.getByRole('button',{name:'이전 대화 더보기 · 15개 남음'}).waitFor();
   assert.equal(await buttons.count(),10);
   assert.equal(await buttons.first().getAttribute('data-id'),chats[24]);
   assert.equal(await p.locator('#chatList [aria-current=true]').getAttribute('data-id'),chats[0]);
   await more.focus();await more.press('Enter');
   assert.equal(await buttons.count(),20);
   assert.equal(await p.evaluate(()=>document.activeElement.dataset.id),chats[15]);
   await p.evaluate(()=>refresh());
   assert.equal(await more.textContent(),'이전 대화 더보기 · 5개 남음');
   await more.click();
   assert.equal(await buttons.count(),25);
   assert.equal(await more.count(),0);
   const ids=await buttons.evaluateAll(nodes=>nodes.map(n=>n.dataset.id));
   assert.equal(new Set(ids).size,25);
  }
  const p=pages[0];
  const toggle=p.locator('#toggleNav'),nav=p.locator('#navigation'),thread=p.locator('.thread');
  async function checkBrandToggle(){
   const label=nav.locator('.brand strong');
   const brand=await label.boundingBox(),button=await toggle.boundingBox();
   assert.equal(await nav.locator('.brand #toggleNav').count(),1);
   assert.ok(button.x>=brand.x+brand.width);
   assert.ok(button.x+button.width<=(await nav.boundingBox()).width);
   assert.ok(Math.abs(brand.y+brand.height/2-button.y-button.height/2)<1);
   assert.equal(await label.evaluate(el=>el.getBoundingClientRect().height<parseFloat(getComputedStyle(el).lineHeight)+1),true);
  }
  await checkBrandToggle();
  await p.setViewportSize({width:970,height:800});
  assert.equal(await toggle.getAttribute('aria-expanded'),'true');
  await p.click('#toggleFiles');
  await checkBrandToggle();
  const before=await thread.boundingBox(),files=await p.locator('#filePanel').boundingBox();
  const buttonTop=(await toggle.boundingBox()).y;
  const divider=p.locator('#fileDivider');
  const limit=Number(await divider.getAttribute('aria-valuemax'));
  await toggle.press('Enter');
  assert.ok(await nav.isHidden());
  assert.equal(await thread.locator('#toggleNav:focus').count(),1);
  assert.equal(await toggle.getAttribute('aria-expanded'),'false');
  const after=await thread.boundingBox();
  assert.equal(after.x,0);
  assert.equal(after.width,before.width+before.x);
  assert.ok(Math.abs((await toggle.boundingBox()).y-buttonTop)<1);
  assert.ok((await p.locator('#workspaceName').boundingBox()).width>1);
  assert.deepEqual(await p.locator('#filePanel').boundingBox(),files);
  assert.ok(Number(await divider.getAttribute('aria-valuemax'))>limit);
  await divider.press('End');
  await toggle.press('Space');
  await checkBrandToggle();
  assert.equal(await nav.locator('#toggleNav:focus').count(),1);
  assert.ok((await thread.boundingBox()).width>=320);
  await p.click('#toggleFiles');
  await toggle.click();
  await p.reload();
  await toggle.waitFor();
  assert.ok(await nav.isHidden());
  assert.equal((await thread.boundingBox()).width,970);
  await p.setViewportSize({width:390,height:800});
  await toggle.click();
  await p.locator('#navClose').waitFor();
  await p.keyboard.press('Escape');
  assert.ok(await nav.isHidden());
  await p.setViewportSize({width:1280,height:800});
  await p.getByRole('button',{name:'왼쪽 패널 펼치기'}).waitFor();
  assert.ok(await nav.isHidden());
  await p.fill('#prompt','/resume');
  await p.press('#prompt','Enter');
  await nav.waitFor();
  assert.equal(await toggle.getAttribute('aria-expanded'),'true');
  console.log('PASS sidebar width, divider limits, persistence, mobile drawer and /resume');
  await p.reload();await p.locator('#chatList .moreChats').waitFor();
  await p.setViewportSize({width:390,height:800});
  await thread.locator('#toggleNav').click();
  await p.locator('#navClose').click();
  await p.setViewportSize({width:1280,height:800});
  await nav.locator('#toggleNav').waitFor();
  await checkBrandToggle();
  await p.click('#addChat');
  await p.waitForFunction(()=>document.querySelector('#chatList button[data-id]')?.textContent.includes('작성 전 대화'));
  assert.equal(await p.locator('#chatList button[data-id]').count(),10);
  assert.equal(await p.locator('#chatList button[data-id]').first().getAttribute('aria-current'),'true');
  console.log('PASS desktop and Android shared navigation: cutoff, pinned selection, 10-at-a-time, focus, refresh and new draft.');
 }finally{await browser?.close();fixture.kill();lines.close();}
})().catch(e=>{console.error(e);process.exitCode=1;});
