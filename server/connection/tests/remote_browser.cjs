// Linux browser + mocked native service boundary, never an Android execution claim.
const {chromium}=require('/opt/driver/node_modules/playwright');
const fs=require('fs'),assert=require('assert'),path=require('path');
const endpoints=['a','b'].map(x=>JSON.parse(fs.readFileSync('/work/app/results/connection-peer-'+x+'.json')).ws.replace('0.0.0.0:9090','aa-connect-peer-'+x+':9090'));
(async()=>{
 const browsers=await Promise.all(endpoints.map(e=>chromium.connect(e))),contexts=await Promise.all(browsers.map(b=>b.newContext()));
 const pages=await Promise.all(contexts.map(c=>c.newPage())),[pc,phone]=pages,errors=[];
 for(const page of pages){
  page.on('pageerror',e=>errors.push(e.message));
  await page.route('https://appassets.androidplatform.net/**',async route=>{
   const url=new URL(route.request().url());
   if(url.pathname==='/connection-probe/signal'){
    const response=await route.fetch({url:'http://aa-connect-signal:8080/android-agent/connection-api',method:'POST',headers:{'Content-Type':'application/json'},postData:url.searchParams.get('payload')});return route.fulfill({response});
   }
   const file=path.join('/work/app/assets',url.pathname);if(!file.startsWith('/work/app/assets/')||!fs.existsSync(file))return route.fulfill({status:404,body:''});
   await route.fulfill({contentType:file.endsWith('.html')?'text/html':file.endsWith('.js')?'application/javascript':file.endsWith('.css')?'text/css':'font/otf',body:fs.readFileSync(file)});
  });
 }
 await pc.addInitScript(()=>window.addEventListener('DOMContentLoaded',()=>{const open=AgentRemote.open;AgentRemote.open=c=>{window.testLink=c;open(c);};}));
 await phone.addInitScript(()=>{
  // JS test adapter substitutes for WebMessagePort -> AgentService only in this fixture.
  window.fixture={commands:[],approved:false,connection:'',sequence:0};
  window.addEventListener('DOMContentLoaded',()=>{
   const open=AgentRemote.open;AgentRemote.open=c=>{const send=c.send;c.send=raw=>fixture.block&&JSON.parse(raw).type==='chunk'?false:send(raw);open(c);};
   const ports=new MessageChannel();fixture.port=ports.port1;
   fixture.emit=m=>ports.port1.postMessage(JSON.stringify({connection:fixture.connection,...m}));
   fixture.approve=(snapshot=true)=>{fixture.approved=true;fixture.emit({type:'authorized',backgroundHost:true});if(snapshot)fixture.snapshot(false);};
   fixture.snapshot=busy=>fixture.emit({type:'snapshot',sequence:++fixture.sequence,session:fixture.session||'fixture-session',turn:'fixture-turn',title:'격리 시험 대화',status:busy?'running':'completed',busy,phoneAttention:false,messages:fixture.rows||[]});
   ports.port1.onmessage=e=>{const m=JSON.parse(e.data);
    if(m.type==='connect'){fixture.connection=m.connection;fixture.verification=m.verification;}
    if(m.type==='disconnect'){fixture.approved=false;}
    if(m.type==='command'&&fixture.approved){fixture.commands.push(m.command);fixture.emit({type:'receipt',id:m.command.id,phase:'queued'});fixture.emit({type:'receipt',id:m.command.id,phase:m.command.op==='send'?'submitted':'stop_requested'});if(m.command.op==='send'){fixture.rows=[{id:'u',role:'user',text:m.command.text},{id:'a',role:'agent',text:'배터리 상태 확인 중'}];fixture.snapshot(true);}else fixture.snapshot(false);}
   };
   ports.port1.start();window.dispatchEvent(new MessageEvent('message',{origin:'',data:'android-agent-remote-v1',ports:[ports.port2]}));
   setInterval(()=>{if(fixture.approved&&!fixture.pauseHeartbeat)fixture.emit({type:'heartbeat'});},2000);
  });
 });
 try{
  await pc.goto('https://appassets.androidplatform.net/remote-agent/index.html');await phone.goto('https://appassets.androidplatform.net/remote-agent/index.html?host=1');
  await pc.click('#create');await pc.waitForFunction(()=>/^\d{6}$/.test(document.querySelector('#outgoing').value));
  await phone.fill('#incoming',await pc.inputValue('#outgoing'));await phone.click('#apply');await phone.waitForFunction(()=>fixture.connection.length===32);
  assert.equal(await pc.textContent('#verification'),await phone.evaluate(()=>fixture.verification));assert(!await pc.isEnabled('#send'));assert.equal((await phone.evaluate(()=>fixture.commands)).length,0);
  await pc.evaluate(()=>testLink.send(JSON.stringify({remote:1,connection:testLink.session,type:'command',command:{op:'send',text:'unauthorized'}})));await pc.waitForTimeout(150);assert.equal((await phone.evaluate(()=>fixture.commands)).length,0);
  await phone.evaluate(()=>fixture.approve(false));await pc.fill('#prompt','승인 후 대화 정보 대기');await pc.waitForTimeout(150);assert(!await pc.isEnabled('#send'));await phone.evaluate(()=>fixture.snapshot(false));await pc.waitForFunction(()=>document.querySelector('#syncState').textContent==='실시간 연결');assert((await pc.textContent('#hostPolicy')).includes('다른 화면'));
  await pc.fill('#prompt','이 폰의 배터리 상태 확인');await pc.click('#send');await pc.waitForFunction(()=>document.querySelector('#messages').textContent.includes('배터리 상태 확인 중'));
  assert.equal((await phone.evaluate(()=>fixture.commands)).length,1);assert.equal(await pc.inputValue('#prompt'),'');
  await pc.fill('#prompt','응답 중 작성한 다음 요청');await pc.press('#prompt','Enter');assert.equal((await phone.evaluate(()=>fixture.commands)).length,1);assert(!await pc.isEnabled('#send'));assert.equal(await pc.inputValue('#prompt'),'응답 중 작성한 다음 요청');
  await phone.evaluate(()=>{fixture.rows[1].text='배터리 80%\n\n| 이름 | 값 |\n| --- | --- |\n| 배터리 | 80% |\n\n```js\nconsole.log("ok");\n```\n<script>window.injected=true</script>';fixture.snapshot(false);});
  await pc.waitForFunction(()=>document.querySelector('#messages table'));
  assert.equal(await pc.locator('#messages pre').count(),1);assert.equal(await pc.locator('#messages script').count(),0);assert(!await pc.evaluate(()=>window.injected));
  await phone.evaluate(()=>fixture.snapshot(true));await pc.waitForFunction(()=>!document.querySelector('#stop').disabled);await pc.click('#stop');await pc.waitForFunction(()=>document.querySelector('#remoteStatus').textContent.includes('완료'));
  assert.equal((await phone.evaluate(()=>fixture.commands))[1].op,'stop');assert.equal((await phone.evaluate(()=>fixture.commands))[1].turn,'fixture-turn');
  await pc.setViewportSize({width:360,height:780});assert(await pc.evaluate(()=>document.documentElement.scrollWidth<=innerWidth));await pc.screenshot({path:'/work/app/results/remote-phone-width.png',fullPage:true});
  await pc.setViewportSize({width:1280,height:900});await pc.emulateMedia({colorScheme:'dark'});await pc.screenshot({path:'/work/app/results/remote-desktop-dark.png',fullPage:true});
  await phone.evaluate(()=>{fixture.block=true;fixture.rows=[{id:'pressure',role:'agent',text:'backpressure recovered'}];fixture.snapshot(false);});await pc.waitForTimeout(300);assert(!(await pc.textContent('#messages')).includes('backpressure recovered'));
  await phone.evaluate(()=>fixture.block=false);await pc.waitForFunction(()=>document.querySelector('#messages').textContent.includes('backpressure recovered'));
  // Fresh large snapshots cross multiple DataChannel frames, replacing old state by increasing sequence.
  await phone.evaluate(()=>{fixture.rows=Array.from({length:4},(_,i)=>({id:String(i),role:'agent',text:'한글 긴 메시지 '.repeat(500)}));fixture.snapshot(false);});
  await pc.waitForFunction(()=>document.querySelectorAll('#messages article').length===4);
  await phone.evaluate(()=>fixture.emit({type:'snapshot',sequence:1,messages:[],title:'stale',busy:false}));await pc.waitForTimeout(300);assert.notEqual(await pc.textContent('#conversationTitle'),'stale');
  // Unchanged history keeps node identity, selection and viewport during streaming.
  await pc.evaluate(()=>{const list=document.querySelector('#messages');list.scrollTop=0;window.savedRow=list.firstElementChild;const range=document.createRange();range.selectNodeContents(savedRow.querySelector('.message'));getSelection().removeAllRanges();getSelection().addRange(range);window.savedSelection=getSelection().toString();});
  await phone.evaluate(()=>{fixture.rows[3].text+=' streaming';fixture.snapshot(false);});
  await pc.waitForFunction(()=>document.querySelector('#messages').textContent.includes('streaming'));
  assert(await pc.evaluate(()=>savedRow===document.querySelector('#messages').firstElementChild&&getSelection().toString()===savedSelection&&document.querySelector('#messages').scrollTop<10));
  assert(await pc.isVisible('#latest'));await pc.click('#latest');assert(await pc.evaluate(()=>{const l=document.querySelector('#messages');return l.scrollHeight-l.clientHeight-l.scrollTop<5;}));
  await phone.evaluate(()=>fixture.pauseHeartbeat=true);
  await pc.evaluate(()=>{window.actualNow=Date.now;Date.now=()=>actualNow()+11000;});
  await pc.waitForFunction(()=>document.querySelector('#syncState').textContent==='연결 확인 중');assert(!await pc.isEnabled('#send'));assert.equal(await pc.inputValue('#prompt'),'응답 중 작성한 다음 요청');
  await phone.evaluate(()=>{fixture.pauseHeartbeat=false;fixture.emit({type:'heartbeat'});});await pc.waitForFunction(()=>document.querySelector('#syncState').textContent==='실시간 연결');assert(await pc.isEnabled('#send'));
  await pc.evaluate(()=>Date.now=actualNow);
  await phone.evaluate(()=>fixture.emit({type:'revoked'}));await pc.waitForFunction(()=>document.querySelector('#send').disabled&&document.querySelector('#remoteStatus').textContent.includes('종료'));
  assert.equal(await pc.inputValue('#prompt'),'응답 중 작성한 다음 요청');
  // A fresh, phone-approved connection to a different conversation cannot inherit this draft.
  await pc.evaluate(()=>document.getElementById('reconnect').click());await pc.waitForFunction(()=>/^\d{6}$/.test(document.querySelector('#outgoing').value));
  await phone.evaluate(()=>document.getElementById('reset').click());await phone.fill('#incoming',await pc.inputValue('#outgoing'));await phone.click('#apply');
  await phone.waitForFunction(()=>fixture.connection===JSON.parse(document.querySelector('#reportText').value).trialId&&JSON.parse(document.querySelector('#reportText').value).channelState==='open'&&fixture.port);
  await phone.evaluate(()=>{fixture.session='other-session';fixture.rows=[];fixture.approve();});
  await pc.waitForFunction(()=>document.querySelector('#syncState').textContent==='실시간 연결');assert.equal(await pc.inputValue('#prompt'),'');assert(!await pc.isEnabled('#send'));
  await pc.fill('#prompt','별도 대화 초안');await phone.evaluate(()=>fixture.emit({type:'revoked'}));await pc.waitForFunction(()=>document.querySelector('#remoteStatus').textContent.includes('종료'));
  assert.deepEqual(errors,[]);fs.writeFileSync('/work/app/results/remote-browser.json',JSON.stringify({passed:true,scope:'two Linux Chromium peers over real TURN; native AgentService mocked; not Android execution',checks:['native null-origin port','wire command rejected before approval','phone approval gate','backpressure retry without new snapshot','matching fingerprint','send and streamed snapshots','stop request','sequence rejection','multi-frame Korean payload','safe table/code rendering','360px and dark desktop','first snapshot gates send','background capability notice','draft while busy without send','keyed row selection and scroll','jump to latest','stale heartbeat recovery','draft isolation across reconnect','revoke'],pageErrors:errors},null,2));
  console.log('PASS remote web TURN protocol and native-service fixture');
 }finally{await Promise.all(pages.map(p=>p.unrouteAll({behavior:"ignoreErrors"})));await Promise.all(contexts.map(c=>c.close()));await Promise.all(browsers.map(b=>b.close()));}
})().catch(e=>{console.error(e);process.exitCode=1;});
