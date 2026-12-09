// Exercise the shared progress indicator using the API and a disposable runner.
const assert=require('node:assert/strict');
const {spawn,execFileSync}=require('node:child_process');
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
  const space=randomUUID(),chat=randomUUID(),runner=randomUUID();
  const owner=await browser.newContext({viewport:{width:1100,height:800}});
  const phone=await browser.newContext({viewport:{width:390,height:800},reducedMotion:'reduce'});
  await owner.addCookies([{url,name:'web_session',value:keys.web,httpOnly:true}]);
  await phone.addCookies([{url,name:'shared',value:keys.phone,httpOnly:true}]);
  async function api(action,fields={}){
   const r=await phone.request.post(url+'api',{headers:{Authorization:'Bearer '+keys.phone},data:{action,chat,...fields}});
   assert.ok(r.ok(),await r.text());return r.json();
  }
  await api('create_workspace',{id:space,title:'상태 확인'});
  const pages=[];
  for(const context of [owner,phone]){
   const page=await context.newPage();pages.push(page);
   await page.goto(url+'?chat='+chat+'&space='+space+(context===phone?'&client=android84':''));
  }
  async function expectLabel(label){
   for(const page of pages){
    await page.evaluate(()=>refresh());
    await page.waitForFunction(label=>document.querySelector('#progressLabel').textContent===label,label,{timeout:6000});
   }
  }
  function age(id,column,seconds){
   assert.ok(['stamp','runner_seen'].includes(column));
   execFileSync('python3',['-c','import sqlite3,sys\nwith sqlite3.connect(sys.argv[1]) as db:db.execute("UPDATE turns SET '+column+'='+column+'-? WHERE id=?",(int(sys.argv[3]),sys.argv[2]))',keys.db,id,String(seconds)]);
  }
  for(const manual of [false,true]){
   const id=randomUUID();await api('send',{id,prompt:manual?'/compact':'일반 요청'});await api('claim',{id,runner});
   const update=(state,fields={})=>api('update',{id,runner,state,...fields});
   if(!manual){
    await expectLabel('작업 중');await update('running',{compacting:true});
   }
   await expectLabel('대화 문맥 압축 중');
   const anim=p=>p.locator('.workPulse i').first().evaluate(e=>getComputedStyle(e).animationName);
   assert.equal(await anim(pages[0]),'compactTop');assert.equal(await anim(pages[1]),'none');
   age(id,'stamp',180);await expectLabel('대화 문맥 압축 중');
   age(id,'runner_seen',65);await expectLabel('휴대폰 실행 상태 확인 중');
   await update('running',{compacting:true});await expectLabel('대화 문맥 압축 중');
   if(!manual){
    const page=pages[0],apiURL=url+'api';
    await page.route(apiURL,route=>route.request().postDataJSON()?.action==='list'?route.abort():route.continue());
    await page.evaluate(()=>refresh());
    await page.getByText('서버 연결 확인 중',{exact:true}).waitFor();
    await page.unroute(apiURL);
    await expectLabel('대화 문맥 압축 중');
    await update('running',{compacting:false});await expectLabel('작업 중');
   }
   await update('completed',{answer:manual?'대화 문맥을 압축했습니다.':'완료'});await expectLabel('');
  }
  console.log('PASS manual/automatic compaction, host heartbeat, recovery and reduced motion on desktop and Android WebView layout');
 }finally{if(browser)await browser.close();fixture.kill();}
})().catch(e=>{console.error(e);process.exitCode=1;});
