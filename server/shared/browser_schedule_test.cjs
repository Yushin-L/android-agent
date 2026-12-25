'use strict';
const {chromium}=require('/opt/driver/node_modules/playwright');
const {spawn,execFileSync}=require('node:child_process');
const {createInterface}=require('node:readline');
const {once}=require('node:events');
const assert=require('node:assert/strict');
const {randomUUID}=require('node:crypto');
const {Room}=require('../browser/room.cjs');
const {documentReader}=require('../browser/document-tab.cjs');
(async()=>{
 let browser,room;
 const controller=require('node:http').createServer(async(req,res)=>{
  assert.equal(req.headers.authorization,'Bearer report-test');
  let raw='';for await(const chunk of req)raw+=chunk;
  try{res.end(JSON.stringify(await room.run(JSON.parse(raw))));}
  catch(e){res.writeHead(e.status||500);res.end(JSON.stringify({error:e.message}));}
 });
 controller.listen(0,'127.0.0.1');await once(controller,'listening');
 const env={...process.env,TEST_REPORT_BROWSER:'http://127.0.0.1:'+controller.address().port};
 const fixture=spawn('python3',['browser_fixture.py'],{env,stdio:['ignore','pipe','inherit']});
 try{
  const [line]=await once(createInterface({input:fixture.stdout}),'line');
  const keys=JSON.parse(line),url=keys.origin+'/shared/';
  browser=await chromium.launch({args:['--no-sandbox']});
  const engine=await browser.newContext();
  await engine.route('https://existing.test/',route=>route.fulfill({contentType:'text/html',body:'<meta charset="utf-8"><title>기존 탭</title>'}));
  room=new Room(engine,require('node:path').dirname(keys.db),null,documentReader('report-test',keys.documents));
  const page=await browser.newPage({viewport:{width:1280,height:800}});
  const errors=[];
  page.on('pageerror',e=>errors.push(e.message));
  page.setDefaultTimeout(12000);
  await page.context().addCookies([{url,name:'web_session',value:keys.web}]);
  const api=async(action,data={})=>{
   const r=await page.request.post(url+'api',{headers:{Origin:keys.origin},data:{action,...data}});
   assert.equal(r.status(),200,action+': '+(await r.text()).slice(0,130));return r.json();
  };
  const space=randomUUID(),chat=randomUUID();
  await api('create_workspace',{id:space,chat,title:'IT 리서치'});
  await page.goto(url+'?chat='+chat);
  await page.fill('#prompt','보존할 초안');
  await page.click('#toggleBrowser');
  await page.locator('#browserTabs [role=tab]').waitFor();
  await page.fill('#browserURL','https://existing.test/');
  await page.press('#browserURL','Enter');
  const existing=page.locator('#browserTabs [title="기존 탭"]');
  await existing.waitFor();
  const click=name=>page.getByRole('button',{name,exact:true}).click();
  const body=page.locator('#scheduleBody');
  await page.route('**/shared/credentials',route=>route.fulfill({json:{credentials:[{name:'fixture',origin:'https://api.example.org'}]}}));
  await page.route('**/shared/calendar/status?*',route=>route.fulfill({json:{status:'connected'}}));
  let offline=true;
  await page.route('**/shared/api',async route=>{
   if(!offline||route.request().postDataJSON()?.action!=='schedule_list')return route.continue();
   offline=false;
   await route.fulfill({status:503,contentType:'text/plain',body:'offline'});
  });
  await page.click('#openSchedules');await click('다시 시도');await click('새 예약');
  await click('IT 뉴스 예시 채우기');
  assert.match(await page.getByLabel('작업 지시').inputValue(),/원문 링크/);
  assert.equal((await api('schedule_list')).schedules.length,0);
  await page.getByLabel('예약 이름').fill('아침 뉴스');
  await page.getByLabel('작업 지시').fill('어제의 IT 소식을 HTML로 정리해 줘. '+ '긴 지시 '.repeat(80));
  await page.locator('.scheduleInfo').filter({hasText:'다음 실행 20'}).waitFor();
  await click('예약 등록');await click('일시 정지');await click('재개');
  await click('수정');await page.getByLabel('반복').selectOption('weekly');
  await page.getByLabel('요일').selectOption('2');
  await body.locator('.schedulePermissions summary').click();
  assert(await page.getByLabel('공유 브라우저 사용 허용').isDisabled());
  await page.getByLabel('네트워크',{exact:true}).selectOption('domains');
  await page.getByLabel('허용 도메인').fill('api.example.org');
  await page.getByLabel('fixture ·').check();
  await page.getByLabel('작업 공간 권한').selectOption('edit');
  await page.getByLabel('쓰기 범위').selectOption('some');
  await page.getByLabel('쓰기 허용 폴더').fill('reports/');
  await page.getByLabel('최대 실행 시간').fill('30');
  await page.getByLabel('최대 모델 호출').fill('50');
  await click('변경 저장');await body.getByText('변경을 저장했습니다.').waitFor();
  await click('지금 실행');await body.getByText('실행 중지').waitFor();
  const [s]=(await api('schedule_list')).schedules;
  assert.equal(s.day,'2');
  assert.deepEqual(s.policy,{network:'domains',domains:['api.example.org'],credentials:['fixture'],
   files:'edit',directories:['reports'],calls:50,minutes:30,browser:false});
  await body.getByText(/실행 당시 권한.*fixture.*30분/).waitFor();
  const [run]=(await api('schedule_history',{id:s.id})).runs;
  await click('실행 로그');
  await body.getByText(/자동 갱신/).waitFor();
  execFileSync('python3',['-c',`
import json,sys,time
from activity import save_log
from store import transaction
with transaction(sys.argv[1]) as conn:
 now=int(time.time()*1000)
 steps=[dict(at=0,label="웹 검색",result="IT 뉴스",state="completed",created=0),
        dict(at=0,label="명령 실행",result="saved",state="completed",created=0)]
 conn.execute("UPDATE turns SET state='running',activity=?,rev=rev+1 WHERE id=?",(json.dumps(steps),sys.argv[2]))
 save_log(conn,sys.argv[2],[dict(kind="modelCall",state="completed",model="fixture",inputTokens=83,outputTokens=15,startedMs=now,endedMs=now+12),
  dict(index=0,startedMs=now+13,endedMs=now+40),dict(index=1,startedMs=now+44,endedMs=now+85,command="echo <script>test</script>",exitCode=0,output="saved")])
`,keys.db,run.turn]);
  await body.getByText('입력 83 · 출력 15 토큰').waitFor();
  await body.locator('summary').filter({hasText:'명령 실행'}).click();
  await body.getByText(/echo <script>/).waitFor();
  assert.equal(await body.locator('script').count(),0);
  const answer=[
   '## 뉴스 3건','','- **주요 기사** [출처](https://example.com/news)',
   '- [보관된 보고서](./뉴스/news.html) · [누락](missing.html)','',
   '| 분야 | 매체 | 날짜 | 순위 | 요약 |','|---|---|---|---:|---|','| AI | 예시 | 오늘 | 1 | 기사 |','',
   '~~~js','const value = "'+'x'.repeat(120)+'";','~~~','',
   '<script>window.unsafe=true</script> [위험](javascript:alert) [차단](../private)'
  ].join('\n');
  async function checkAnswer(view){
   const result=view.locator('#scheduleBody .message.agent');
   await result.locator('h2').waitFor();
   assert.equal(await result.locator('h2').innerText(),'뉴스 3건');
   assert.equal(await result.locator('li strong').innerText(),'주요 기사');
   assert.equal(await result.locator('td.align-right').innerText(),'1');
   assert.equal(await result.locator('pre code.language-js').count(),1);
   assert.equal(await result.getByRole('button',{name:'코드 복사'}).count(),1);
   assert.equal(await result.locator('a').count(),2);
   const source=result.getByRole('link',{name:'출처'});
   assert.equal(await source.getAttribute('href'),'https://example.com/news');
   assert.equal(await source.getAttribute('rel'),'noopener noreferrer');
   assert.equal(await result.locator('script,img,[style]').count(),0);
   assert(await view.locator('#schedulePanel').evaluate(el=>el.scrollWidth<=el.clientWidth));
  }
  execFileSync('python3',['-c',`
import sys
from pathlib import Path
from store import transaction
from library import archive_outputs
db,space,turn,answer=sys.argv[1:]
root=Path(db).parent
folder=root/"workspaces"/space/"뉴스"
folder.mkdir(parents=True)
(folder/"news.html").write_text('<!doctype html><style>.item{color:rgb(12, 34, 56)}</style><table><tr><td class="item">오늘의 보고서</td></tr></table><script>window.unsafe=true</script><!--'+'x'*(2*1024*1024)+'-->')
with transaction(db) as conn:
 assert not archive_outputs(root,conn,space,turn,["뉴스/news.html"])
 conn.execute("UPDATE turns SET state='completed',answer=?,rev=rev+1 WHERE id=?",(answer,turn))
(folder/"news.html").write_text('<p>이후 변경된 파일</p>')
`,keys.db,space,run.turn,answer]);
  await body.locator('.runFiles').getByText(/news.html/).waitFor();
  assert(await body.getByText(/echo <script>/).isVisible());
  await click('결과');await checkAnswer(page);
  const phone=await browser.newPage({viewport:{width:360,height:720}});
  phone.on('pageerror',e=>errors.push(e.message));
  phone.setDefaultTimeout(12000);
  await phone.context().addCookies([{url,name:'shared',value:keys.phone,httpOnly:true}]);
  await phone.exposeFunction('nativeCall',async data=>{
   const r=await phone.request.post(url+'api',{headers:{Authorization:'Bearer '+keys.phone},data});
   assert.equal(r.status(),200);return r.json();
  });
  await phone.goto(url+'?client=android84&schedules=1&scheduleId='+s.id+'&scheduleRun='+run.turn);
  await phone.locator('#scheduleBody').getByText('뉴스 3건').waitFor();
  const bridge=()=>phone.evaluate(()=>{
   const channel=new MessageChannel();
   channel.port1.onmessage=async({data})=>{
    const {id,action,fields}=JSON.parse(data);
    const result=await window.nativeCall({action,...fields});
    channel.port1.postMessage(JSON.stringify({id,result}));
   };
   window.postMessage('android-agent-settings',location.origin,[channel.port2]);
  });
  await bridge();
  const tap=name=>phone.getByRole('button',{name,exact:true}).click();
  await tap('실행 로그');
  await phone.locator('.runMeta').getByText(/fixture/).waitFor();
  await phone.locator('.runTimeline summary').filter({hasText:'명령 실행'}).click();
  assert(await phone.locator('#schedulePanel').evaluate(d=>d.scrollWidth<=d.clientWidth));
  if(require('node:fs').existsSync('/result'))await phone.screenshot({path:'/result/log.png'});
  await tap('결과');
  await checkAnswer(phone);
  if(require('node:fs').existsSync('/result'))await phone.screenshot({path:'/result/result-markdown.png'});
  await phone.getByRole('link',{name:'보관된 보고서'}).click();
  const cell='table td.item';
  const mobileCell=phone.frameLocator('#phoneReport').locator(cell);
  await mobileCell.waitFor();
  assert.equal(await mobileCell.innerText(),'오늘의 보고서');
  assert.equal(await mobileCell.evaluate(e=>getComputedStyle(e).color),'rgb(12, 34, 56)');
  assert.equal(await mobileCell.evaluate(()=>window.unsafe),undefined);
  assert(!await phone.locator('#schedulePanel').isVisible());
  const download=phone.locator('#reportDownload');
  await download.click({trial:true});
  assert(await phone.locator('#reportBar').evaluate(el=>el.scrollWidth<=el.clientWidth));
  if(require('node:fs').existsSync('/result'))await phone.screenshot({path:'/result/phone-report.png'});
  const reportURL=new URL(await phone.locator('#phoneReport').getAttribute('src'),url);
  const wrong=new URL(reportURL);wrong.searchParams.set('turn',randomUUID());
  assert.equal((await phone.request.get(wrong.href)).status(),404);
  assert.equal((await page.request.get(reportURL.href)).status(),403);
  const originalDownload=await phone.request.get(new URL(await download.getAttribute('href'),url).href);
  assert.match(originalDownload.headers()['content-disposition'],/attachment/);
  assert.deepEqual(await originalDownload.body(),await (await phone.request.get(reportURL.href)).body());
  assert(await phone.evaluate(()=>window.backFromSharedUI()));
  await phone.locator('#scheduleBody').getByText('뉴스 3건').waitFor();
  assert.equal((await api('list')).scheduleUnread,0);
  await tap('이전 화면');await tap('일시 정지');
  await phone.getByRole('button',{name:'재개',exact:true}).waitFor();
  assert.equal((await api('schedule_list')).schedules[0].enabled,0);
  await tap('재개');await phone.getByRole('button',{name:'일시 정지',exact:true}).waitFor();
  await phone.goto('about:blank');
  console.log('PASS paired phone deep link, report, synchronized read and native pause/resume bridge');
  if(await body.getByText('새로고침').isVisible())await click('새로고침');
  await click('보고서 열기');
  const verifyReport=async(view,owner)=>{
   const tab=view.locator('#browserTabs [aria-selected=true][title="news.html"]');
   await tab.waitFor();
   const key=await tab.getAttribute('data-id');
   const original=room.pages.get(key).frameLocator('iframe').locator(cell);
   await original.waitFor({timeout:8000});
   assert.equal(await original.innerText(),'오늘의 보고서');
   assert.equal(await original.evaluate(e=>getComputedStyle(e).color),'rgb(12, 34, 56)');
   assert(!await view.locator('#schedulePanel').isVisible());
   assert.equal(await view.evaluate(()=>window.unsafe),undefined);
   const href=new URL(await view.locator('#browserOriginal').getAttribute('href'),url);
   assert.equal(href.searchParams.get('space'),space);
   assert.equal(href.searchParams.get('id'),reportURL.searchParams.get('id'));
   assert.equal(room.chats[owner].selected,key);
   await view.locator('#reportBack').click({trial:true});
   if(require('node:fs').existsSync('/result'))await view.screenshot({path:'/result/web-report.png'});
  };
  await verifyReport(page,chat);
  assert.equal(await page.locator('#browserTabs [role=tab]').count(),2);
  assert.equal(await existing.getAttribute('aria-selected'),'false');
  assert.equal(await page.inputValue('#prompt'),'보존할 초안');
  await page.click('#reportBack');await click('이어서 대화하기');
  await page.waitForFunction(old=>new URL(location.href).searchParams.get('chat')!==old,chat);
  assert.equal((await api('list')).chats.length,2);
  await page.locator('#messages').getByText('뉴스 3건').waitFor();
  const other=randomUUID(),otherChat=randomUUID();
  await api('create_workspace',{id:other,chat:otherChat,title:'다른 공간'});
  await page.goto(url+'?chat='+otherChat+'&scheduleId='+s.id+'&scheduleRun='+run.turn);
  await checkAnswer(page);
  await body.getByRole('link',{name:'보관된 보고서'}).click();
  await verifyReport(page,run.chat);
  assert.equal(new URL(page.url()).searchParams.get('chat'),otherChat);
  assert.equal((await api('list')).chats.length,3);
  await page.click('#reportBack');
  await body.getByText('뉴스 3건').waitFor();
  console.log('PASS large original HTML, table and CSS, isolated phone, same and cross-workspace browser, return to run');
  await page.reload();await page.goto(url+'?chat='+chat);
  await page.waitForFunction(()=>document.querySelector('#prompt').value==='보존할 초안');
  await page.setViewportSize({width:360,height:720});await page.emulateMedia({colorScheme:'dark'});
  await page.click('#toggleNav');await page.click('#openSchedules');
  await body.getByText('아침 뉴스').click();await click('수정');
  await body.locator('.schedulePermissions summary').click();
  assert(await page.getByLabel('fixture ·').isChecked());
  assert.equal(await page.getByLabel('쓰기 허용 폴더').inputValue(),'reports');
  assert.equal(await page.getByLabel('최대 실행 시간').inputValue(),'30');
  await page.getByLabel('네트워크',{exact:true}).selectOption('internet');
  await page.getByLabel('공유 브라우저 사용 허용').check();
  await body.getByText(/로그인 상태를 사용할/).waitFor();
  assert(await page.locator('#schedulePanel').evaluate(d=>d.scrollWidth<=d.clientWidth));
  if(require('node:fs').existsSync('/result'))await page.screenshot({path:'/result/schedule.png'});
  await page.evaluate(()=>window.backFromSharedUI());await click('이전 화면');
  await page.getByLabel('예약 상태').selectOption('on');
  await body.getByText('아침 뉴스').click();
  page.once('dialog',d=>d.accept());await click('삭제');await body.getByText('표시할 예약이 없습니다.').waitFor();
  await page.click('#scheduleClose');await page.click('#navClose');
  const proposal=randomUUID();
  const draft={op:'create',policy:{network:'internet',browser:true,credentials:['fixture'],files:'edit',directories:['reports'],minutes:30,calls:50},name:'뉴스 초안',prompt:'IT 뉴스 HTML',clock:'10:00',repeat:'daily',zone:'Asia/Seoul'};
  const fence=String.fromCharCode(96).repeat(3);
  execFileSync('python3',['-c',`
import sys
from store import transaction
with transaction(sys.argv[1]) as db:
 db.execute("INSERT INTO turns(id,chat,host,origin,prompt,answer,state,stamp) VALUES(?,?,'web','web','매일 뉴스 예약',?,'completed',1)",sys.argv[2:])
`,keys.db,proposal,chat,fence+'schedule\n'+JSON.stringify(draft)+'\n'+fence]);
  await page.getByRole('button',{name:'예약 검토'}).waitFor();
  assert.equal(await page.locator('#messages').getByRole('button',{name:'실행 로그'}).count(),0);
  const denied=await page.request.post(url+'api',{headers:{Origin:keys.origin},data:{action:'execution_log',chat,id:proposal}});
  assert.equal(denied.status(),404);
  console.log('PASS scheduled logs only, live updates, Android width, expanded receipt preserved, chat log denied');
  await click('예약 검토');
  const cards=page.locator('#messages .scheduleDraft');
  await cards.getByText(/저장할 권한.*fixture.*30분/).waitFor();
  assert(!await page.locator('#schedulePanel').isVisible());
  await click('취소');
  assert.equal((await api('schedule_list')).schedules.length,0);
  await click('예약 검토');await click('예약 등록');
  await cards.getByText('뉴스 초안 · 등록했습니다.').waitFor();
  const created=(await api('schedule_list')).schedules[0];
  assert.equal(created.id,proposal);
  assert.equal(created.policy.network,'internet');
  assert.equal(created.policy.browser,true);
  assert.deepEqual(created.policy.credentials,['fixture']);
  assert(await cards.evaluate(card=>card.scrollWidth<=card.clientWidth));
  console.log('PASS chat proposal, cancel without saving and explicit registration');
  await page.reload();
  await cards.getByText('뉴스 초안 · 등록했습니다.').waitFor();
  async function suggest(data,view=page){
   const id=randomUUID();
   execFileSync('python3',['-c',`
import sys
from store import transaction
with transaction(sys.argv[1]) as db:
 db.execute("INSERT INTO turns(id,chat,host,origin,prompt,answer,state,stamp) VALUES(?,?,'web','web','예약 처리',?,'completed',2)",sys.argv[2:])
`,keys.db,id,chat,fence+'schedule\n'+JSON.stringify(data)+'\n'+fence]);
   await view.evaluate(()=>refresh());
   const card=view.locator('#messages .scheduleDraft').last();
   await view.waitForFunction(id=>rows.has(id),id);
   return card;
  }
  const press=(card,name)=>card.getByRole('button',{name,exact:true}).click();
  let c=await suggest({op:'edit',id:proposal,rev:1,policy:{calls:40},runNow:true});
  await press(c,'예약 검토');
  await c.getByText(/저장할 권한.*fixture.*40회/).waitFor();
  await press(c,'변경 저장 후 바로 실행');
  await c.getByText('즉시 실행도 접수했습니다.').waitFor();
  const updated=await api('schedule_history',{id:proposal});
  assert.equal(updated.schedule.policy.calls,40);
  assert.equal(updated.runs.length,1);
  const first=updated.runs[0];
  c=await suggest({op:'cancel',id:proposal,turn:first.turn});
  await press(c,'실행 중지');
  await press(c,'실행 중지');
  await c.getByText('실행 중지를 요청했습니다.').waitFor();
  assert.equal((await api('schedule_result',{id:proposal,turn:first.turn})).run.state,'cancelled');
  c=await suggest({op:'run',id:proposal,rev:2,policy:{network:'search',minutes:5}});
  await press(c,'예약 검토');
  await c.getByText(/이번 실행 권한.*인증정보 없음.*5분/).waitFor();
  await press(c,'지금 실행');
  await c.getByText(/즉시 실행을 접수했습니다/).waitFor();
  const latest=await api('schedule_history',{id:proposal});
  assert.equal(latest.runs.length,2);
  assert.equal(latest.schedule.policy.minutes,30);
  assert.equal((await api('schedule_result',{id:proposal,turn:latest.runs[0].turn})).policy.minutes,5);
  c=await suggest({op:'history',id:proposal});
  await press(c,'실행 이력');
  await c.getByText('전체 이력').waitFor();
  c=await suggest({op:'result',id:proposal});
  await press(c,'실행 결과');
  await c.getByText('실행 상세').waitFor();
  c=await suggest({op:'edit',id:proposal,rev:1,policy:{files:'full'}});
  await press(c,'예약 검토');
  await c.getByText(/예약이 변경됐습니다/).waitFor();
  assert(!await page.locator('#schedulePanel').isVisible());
  console.log('PASS inline permission review, persistent receipts, save and run, cancel, one-off overrides, history and stale proposals');
  c=await suggest({op:'edit',id:proposal,rev:2,policy:{credentials:['missing']}});
  await press(c,'예약 검토');
  await c.getByText(/등록 또는 연결을 확인/).waitFor();
  assert(await c.getByRole('button',{name:'변경 저장',exact:true}).isDisabled());
  await phone.goto(url+'?client=android84&schedules=1&chat='+chat);
  await bridge();
  await phone.locator('#messages .scheduleDraft').first().waitFor();
  c=await suggest({op:'edit',id:proposal,rev:2,policy:{network:'search',minutes:15}},phone);
  await press(c,'예약 검토');
  await c.getByText(/저장할 권한.*인증정보 없음.*15분/).waitFor();
  assert(await c.evaluate(card=>card.scrollWidth<=card.clientWidth));
  await press(c,'변경 저장');
  await c.getByText('뉴스 초안 · 수정했습니다.').waitFor();
  const changed=(await api('schedule_history',{id:proposal})).schedule;
  assert.equal(changed.policy.network,'search');
  assert.equal(changed.policy.browser,false);
  assert.deepEqual(changed.policy.credentials,[]);
  assert.equal(changed.policy.minutes,15);
  assert.equal(changed.policy.files,'edit');
  console.log('PASS unregistered alias blocked and Android chat confirmation via native bridge');
  assert.deepEqual(errors,[]);
  console.log('PASS CRUD, manual run, report safety, history handoff, draft, keyboard, 360px dark mobile form');
 }finally{controller.close();await browser?.close();fixture.kill();}
})().catch(e=>{console.error(e);process.exitCode=1;});
