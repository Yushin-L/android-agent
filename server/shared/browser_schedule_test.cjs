'use strict';
const {chromium}=require('/opt/driver/node_modules/playwright');
const {spawn,execFileSync}=require('node:child_process');
const {createInterface}=require('node:readline');
const {once}=require('node:events');
const assert=require('node:assert/strict');
const {randomUUID}=require('node:crypto');
(async()=>{
 const fixture=spawn('python3',['browser_fixture.py'],{stdio:['ignore','pipe','inherit']});
 let browser;
 try{
  const [line]=await once(createInterface({input:fixture.stdout}),'line');
  const keys=JSON.parse(line),url=keys.origin+'/shared/';
  browser=await chromium.launch({args:['--no-sandbox']});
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
  const click=name=>page.getByRole('button',{name,exact:true}).click();
  const body=page.locator('#scheduleBody');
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
  await click('변경 저장');await body.getByText('변경을 저장했습니다.').waitFor();
  await click('지금 실행');await body.getByText('실행 중지').waitFor();
  const [s]=(await api('schedule_list')).schedules;
  assert.equal(s.day,'2');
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
  execFileSync('python3',['-c',`
import sys
from pathlib import Path
from store import transaction
from library import archive_outputs
db,space,turn=sys.argv[1:]
root=Path(db).parent
folder=root/"workspaces"/space/"shared-results"/turn
folder.mkdir(parents=True)
(folder/"news.html").write_text('<h1>오늘의 보고서</h1><script>window.unsafe=true</script><img src=x onerror="window.unsafe=true"><a href="javascript:alert(1)">악성 링크</a>')
with transaction(db) as conn:
 assert not archive_outputs(root,conn,space,turn,[])
 conn.execute("UPDATE turns SET state='completed',answer='뉴스 3건',rev=rev+1 WHERE id=?",(turn,))
`,keys.db,space,run.turn]);
  await body.locator('.runFiles').getByText(/news.html/).waitFor();
  assert(await body.getByText(/echo <script>/).isVisible());
  await click('결과');await body.getByText('뉴스 3건').waitFor();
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
  await phone.evaluate(()=>{
   const channel=new MessageChannel();
   channel.port1.onmessage=async({data})=>{
    const {id,action,fields}=JSON.parse(data);
    const result=await window.nativeCall({action,...fields});
    channel.port1.postMessage(JSON.stringify({id,result}));
   };
   window.postMessage('android-agent-settings',location.origin,[channel.port2]);
  });
  const tap=name=>phone.getByRole('button',{name,exact:true}).click();
  await tap('실행 로그');
  await phone.locator('.runMeta').getByText(/fixture/).waitFor();
  await phone.locator('.runTimeline summary').filter({hasText:'명령 실행'}).click();
  assert(await phone.locator('#schedulePanel').evaluate(d=>d.scrollWidth<=d.clientWidth));
  if(require('node:fs').existsSync('/result'))await phone.screenshot({path:'/result/log.png'});
  await tap('결과');
  await tap('보고서 열기');await phone.getByText('오늘의 보고서').waitFor();
  assert.equal((await api('list')).scheduleUnread,0);
  await tap('이전 화면');await tap('이전 화면');await tap('일시 정지');
  await phone.getByRole('button',{name:'재개',exact:true}).waitFor();
  assert.equal((await api('schedule_list')).schedules[0].enabled,0);
  await tap('재개');await phone.getByRole('button',{name:'일시 정지',exact:true}).waitFor();
  await phone.close();
  console.log('PASS paired phone deep link, report, synchronized read and native pause/resume bridge');
  if(await body.getByText('새로고침').isVisible())await click('새로고침');
  await click('보고서 열기');
  await page.getByText('오늘의 보고서').waitFor();
  assert.equal(await body.locator('script,img,a[href]').count(),0);
  await page.keyboard.press('Escape');await click('이어서 대화하기');
  await page.waitForFunction(old=>new URL(location.href).searchParams.get('chat')!==old,chat);
  assert.equal((await api('list')).chats.length,2);
  await page.locator('#messages').getByText('뉴스 3건').waitFor();
  await page.reload();await page.goto(url+'?chat='+chat);
  await page.waitForFunction(()=>document.querySelector('#prompt').value==='보존할 초안');
  await page.setViewportSize({width:360,height:720});await page.emulateMedia({colorScheme:'dark'});
  await page.click('#toggleNav');await page.click('#openSchedules');
  await body.getByText('아침 뉴스').click();await click('수정');
  assert(await page.locator('#schedulePanel').evaluate(d=>d.scrollWidth<=d.clientWidth));
  if(require('node:fs').existsSync('/result'))await page.screenshot({path:'/result/schedule.png'});
  await page.evaluate(()=>window.backFromSharedUI());await click('이전 화면');
  await page.getByLabel('예약 상태').selectOption('on');
  await body.getByText('아침 뉴스').click();
  page.once('dialog',d=>d.accept());await click('삭제');await body.getByText('표시할 예약이 없습니다.').waitFor();
  await page.click('#scheduleClose');await page.click('#navClose');
  const proposal=randomUUID();
  const draft={op:'create',name:'뉴스 초안',prompt:'IT 뉴스 HTML',clock:'10:00',repeat:'daily',zone:'Asia/Seoul'};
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
  await click('예약 검토');await click('취소');
  assert.equal((await api('schedule_list')).schedules.length,0);
  await click('예약 검토');await click('예약 등록');
  await page.getByText('예약을 등록했습니다.').waitFor();
  assert.equal((await api('schedule_list')).schedules[0].id,proposal);
  console.log('PASS chat proposal, cancel without saving and explicit registration');
  assert.deepEqual(errors,[]);
  console.log('PASS CRUD, manual run, report safety, history handoff, draft, keyboard, 360px dark mobile form');
 }finally{await browser?.close();fixture.kill();}
})().catch(e=>{console.error(e);process.exitCode=1;});
