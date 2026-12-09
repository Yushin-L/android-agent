// Shared chat history against the loopback service, with a deterministic phone runner.
const assert=require('node:assert/strict');
const {spawn}=require('node:child_process');
const {randomUUID}=require('node:crypto');
const {once}=require('node:events');
const {createInterface}=require('node:readline');
const {chromium}=require('/opt/driver/node_modules/playwright');

(async()=>{
 const fixture=spawn('python3',['browser_fixture.py'],{cwd:__dirname,stdio:['ignore','pipe','inherit']});
 let browser;
 try{
  const [line]=await once(createInterface({input:fixture.stdout}),'line');
  const keys=JSON.parse(line),url=keys.origin+'/shared/';
  browser=await chromium.launch({args:['--no-sandbox']});
  for(const width of [970,375]){
   const context=await browser.newContext({viewport:{width,height:700},permissions:['clipboard-read','clipboard-write']});
   await context.addCookies([{url,name:'shared',value:keys.phone,httpOnly:true}]);
   const chat=randomUUID(),space=randomUUID();
   async function api(action,fields){
    const r=await context.request.post(url+'api',{headers:{Authorization:'Bearer '+keys.phone},data:{action,chat,...fields}});
    assert.ok(r.ok(),await r.text());return r.json();
   }
   await api('create_workspace',{id:space,title:'스크롤 QA'});
   const runner=randomUUID(),id=randomUUID();
   await api('send',{id,prompt:'긴 제목을 확인하는 문장입니다. '.repeat(8)});
   await api('claim',{id,runner});
   const long=Array.from({length:90},(_,i)=>'기록 '+i).join('\n');
   await api('update',{id,runner,state:'completed',answer:long});
   const page=await context.newPage();
   await page.goto(url+'?space='+space+'&chat='+chat);
   await page.locator('.answerActions').waitFor();
   const gap=()=>page.locator('#messages').evaluate(m=>m.scrollHeight-m.clientHeight-m.scrollTop);
   assert.ok((await page.textContent('#title')).endsWith('…'));
   await page.locator('#messages').evaluate(m=>m.scrollTop=0);
   await page.getByRole('button',{name:'↓ 맨 아래'}).waitFor();
   assert.ok(await gap()>1500);
   await page.fill('#prompt','이번 요청');await page.click('#send');
   await page.locator('#progress').getByText('접수됨').waitFor();
   assert.ok(await gap()<2,'own send with queued controls');
   const turn=(await api('read',{})).turns.at(-1).id;
   await api('claim',{id:turn,runner});
   await api('update',{id:turn,runner,state:'running',answer:long+'\n첫 응답'});
   await page.evaluate(()=>refresh());
   await page.locator('#progress').getByText('작업 중',{exact:true}).waitFor();
   const stop=page.getByRole('button',{name:'응답 중지',exact:true});
   assert.ok(await stop.isVisible());assert.ok(await page.locator('#send').isHidden());
   assert.equal(await stop.evaluate(b=>b.closest('form').id),'composer');
   await page.locator('#prompt').press('Enter');
   assert.equal((await api('read',{})).turns.at(-1).stop,false);
   await page.fill('#prompt','진행 중 추가 지시');await page.locator('#send').click();
   await page.getByText('전송 대기 중',{exact:true}).waitFor();
   const follow=(await api('take_followup',{id:turn,runner}));
   assert.equal(follow.prompt,'진행 중 추가 지시');
   await api('finish_followup',{id:turn,runner,message:follow.id,delivery:'delivered'});
   await page.evaluate(()=>refresh());
   await page.getByText('진행 중 응답에 전달됨',{exact:true}).waitFor();
   assert.ok(await stop.isVisible());
   const bar=page.locator('.workPulse i').first();
   assert.equal(await bar.evaluate(e=>e.getAnimations().length),1);
   await page.emulateMedia({reducedMotion:'reduce'});
   assert.ok(await bar.isVisible());
   assert.equal(await bar.evaluate(e=>e.getAnimations().length),0);
   await page.emulateMedia({reducedMotion:'no-preference'});
   assert.ok(await gap()<2,'stream follows at bottom');
   await page.locator('#messages').evaluate(m=>m.scrollTop-=84);
   await api('update',{id:turn,runner,state:'running',answer:long+'\n추가 응답'});
   await page.evaluate(()=>refresh());
   assert.ok(await gap()<2,'near-bottom threshold');
   await page.locator('#messages').evaluate(m=>m.scrollTop=235);
   await page.getByRole('button',{name:'↓ 맨 아래'}).waitFor();
   await page.click('#cancelTurn');
   const answer='앞부분\n\n```txt\n한 줄\n```\n\n[외부](https://example.org) 중단 직전';
   await api('update',{id:turn,runner,state:'cancelled',answer,activity:[{at:3,label:'명령 실행',result:long,state:'completed',created:0}]});
   await page.evaluate(()=>refresh());await page.getByRole('button',{name:'↓ 새 메시지'}).waitFor();
   assert.ok(Math.abs(await page.locator('#messages').evaluate(m=>m.scrollTop)-235)<2);
   await page.click('#jumpLatest');assert.ok(await gap()<2,'jump to newest');
   await page.reload();await page.getByText('중단됨',{exact:true}).waitFor();
   assert.equal(await bar.isVisible(),false);
   const link=page.getByRole('link',{name:'외부'});assert.equal(await link.getAttribute('target'),'_blank');
   assert.match(await link.getAttribute('rel'),/noopener/);
   await page.getByRole('button',{name:'답변 복사',exact:true}).last().click();
   assert.equal(await page.evaluate(()=>navigator.clipboard.readText()),answer);
   await page.getByRole('button',{name:'코드 복사'}).click();
   assert.equal(await page.evaluate(()=>navigator.clipboard.readText()),'한 줄\n');
   await page.locator('.steps > summary').click();await page.locator('.steps li summary').click();assert.ok(await page.locator('.steps pre').evaluate(p=>p.scrollHeight>p.clientHeight&&p.clientHeight<250));
   const actions=[];
   page.on('request',r=>{if(r.url()===url+'api')actions.push(r.postDataJSON().action);});
   await page.waitForFunction(()=>!busy);await page.evaluate(()=>refresh());
   assert.deepEqual(actions,['list']);
   await context.close();
   console.log('PASS '+width+'px send from history, status resize, stream follow, unread position, stop receipt and copy');
  }
 }finally{await browser?.close();fixture.kill();}
})().catch(e=>{console.error(e);process.exitCode=1;});
