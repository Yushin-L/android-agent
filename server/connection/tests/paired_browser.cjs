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
  const hex=n=>Array.from(crypto.getRandomValues(new Uint8Array(n)),x=>x.toString(16).padStart(2,'0')).join('');
  window.fixture={commands:[],approved:false,connection:'',sequence:0,workspace:'w1',session:'s1',rows:[],catalog:[{id:'w1',name:'일상 도우미',activeSession:'s1',sessions:[{id:'s1',label:'대화 1'}]},{id:'w2',name:'개발 프로젝트',activeSession:'s2',sessions:[{id:'s2',label:'대화 1'}]}]};
  window.addEventListener('DOMContentLoaded',()=>{
   const ports=new MessageChannel();fixture.port=ports.port1;
   fixture.emit=m=>ports.port1.postMessage(JSON.stringify({connection:fixture.connection,...m}));
   fixture.proof=async(role,m)=>{const k=await crypto.subtle.importKey('raw',new TextEncoder().encode(fixture.pair.web),{name:'HMAC',hash:'SHA-256'},false,['sign']);return Array.from(new Uint8Array(await crypto.subtle.sign('HMAC',k,new TextEncoder().encode(role+'|'+m.connection+'|'+m.binding))),x=>x.toString(16).padStart(2,'0')).join('');};
   fixture.approve=()=>{fixture.approved=true;fixture.pair={link:hex(16),phone:hex(32),web:hex(32),expires:Math.floor(Date.now()/1000)+604790};fixture.emit({type:'authorized',backgroundHost:true,deviceWide:true,pair:fixture.pair});fixture.snapshot();};
   fixture.snapshot=()=>fixture.emit({type:'snapshot',sequence:++fixture.sequence,workspace:fixture.workspace,session:fixture.session,catalog:fixture.catalog,model:'기본 모델',title:fixture.catalog.find(w=>w.id===fixture.workspace).name,status:'completed',busy:false,phoneAttention:false,messages:fixture.rows});
   ports.port1.onmessage=async e=>{const m=JSON.parse(e.data);
    if(m.type==='connect'){fixture.connection=m.connection;fixture.verification=m.verification;}
    if(m.type==='diagnostic_ack')fixture.diagAck=m.sequence;
    if(m.type==='disconnect')fixture.approved=false;
    if(m.type==='refresh'&&fixture.approved&&!fixture.pauseHeartbeat)fixture.snapshot();
    if(m.type==='forget'){fixture.pair=null;fixture.approved=false;}
    if(m.type==='resume'&&fixture.pair){
     if(m.proof!==await fixture.proof('web',m))throw new Error('Bad controller HMAC');
     fixture.connection=m.connection;fixture.sequence=0;fixture.approved=true;fixture.pauseHeartbeat=false;fixture.resumes=(fixture.resumes||0)+1;
     fixture.emit({type:'authorized',backgroundHost:true,deviceWide:true,remembered:true,proof:await fixture.proof('phone',m)});fixture.snapshot();
    }
    if(m.type==='command'&&fixture.approved){
     const c=m.command;fixture.commands.push(c);fixture.emit({type:'receipt',id:c.id,phase:'queued'});
     if(c.op==='select'){fixture.workspace=c.workspace;fixture.session=c.session;fixture.rows=[];}
     if(c.op==='new'){fixture.session='new-session';fixture.catalog.find(w=>w.id===c.workspace).sessions.push({id:fixture.session,label:'대화 2'});fixture.rows=[];}
     if(c.op==='create'){fixture.workspace='created-workspace';fixture.session='created-session';fixture.catalog.push({id:fixture.workspace,name:c.title,activeSession:fixture.session,sessions:[{id:fixture.session,label:'대화 1'}]});fixture.rows=[];}
     if(c.op==='send')fixture.rows=[{id:'u',role:'user',text:c.text},{id:'a',role:'agent',text:'폰에서 결과를 받았습니다.'}];
     fixture.emit({type:'receipt',id:c.id,phase:c.op==='send'?'submitted':'selected'});fixture.snapshot();
    }
   };
   ports.port1.start();window.dispatchEvent(new MessageEvent('message',{origin:'',data:'android-agent-remote-v1',ports:[ports.port2]}));
   setInterval(()=>{if(fixture.approved&&!fixture.pauseHeartbeat)fixture.emit({type:'heartbeat'});},2000);
  });
 });
 try{
  const url='https://appassets.androidplatform.net/remote-agent/index.html';
  await pc.goto(url);await phone.goto(url+'?host=1');
  await pc.click('#create');await pc.waitForFunction(()=>/^\d{6}$/.test(document.querySelector('#outgoing').value));
  await phone.fill('#incoming',await pc.inputValue('#outgoing'));await phone.click('#apply');await phone.waitForFunction(()=>fixture.connection.length===32);await phone.evaluate(()=>fixture.approve());
  await pc.waitForFunction(()=>localStorage.getItem('android-agent.remote.v1')&&document.querySelector('#syncState').textContent==='실시간 연결');
  const saved=await pc.evaluate(()=>JSON.parse(localStorage.getItem('android-agent.remote.v1')));assert(!saved.phone);assert(saved.expires*1000>Date.now()+6*86400000);
  await pc.fill('#prompt','일상 초안');await pc.click('#threadToggle');await pc.getByRole('button',{name:'개발 프로젝트',exact:true}).click();
  await pc.waitForFunction(()=>document.querySelector('#conversationTitle').textContent==='개발 프로젝트');assert.equal(await pc.inputValue('#prompt'),'');
  await pc.fill('#prompt','프로젝트 초안');await pc.click('#threadToggle');await pc.getByRole('button',{name:'일상 도우미',exact:true}).click();await pc.waitForFunction(()=>document.querySelector('#conversationTitle').textContent==='일상 도우미');assert.equal(await pc.inputValue('#prompt'),'일상 초안');
  await pc.click('#chatMenu summary');await pc.click('#newSession');await pc.waitForFunction(()=>document.querySelector('#prompt').value==='');
  await pc.click('#chatMenu summary');await pc.click('#resumeSession');await pc.getByRole('button',{name:'대화 1',exact:true}).click();await pc.waitForFunction(()=>document.querySelector('#prompt').value==='일상 초안');
  await pc.click('#threadToggle');await pc.click('#newWorkspace');await pc.fill('#workspaceName','주말 여행');await pc.locator('#workspaceForm button[type=submit]').click();await pc.click('#threadsClose');await pc.waitForFunction(()=>document.querySelector('#conversationTitle').textContent==='주말 여행');
  await pc.fill('#prompt','주말 일정을 정리해줘');await pc.click('#send');await pc.waitForFunction(()=>document.querySelector('#messages').textContent.includes('폰에서 결과'));
  const command=await phone.evaluate(()=>fixture.commands.at(-1));assert.equal(command.workspace,'created-workspace');assert.equal(command.session,'created-session');
  const oldLink=await pc.evaluate(()=>testLink.session);await pc.reload();
  await pc.waitForFunction(()=>document.querySelector('#syncState').textContent==='실시간 연결',{timeout:45000});assert.notEqual(await pc.evaluate(()=>testLink.session),oldLink);assert.equal(await phone.evaluate(()=>fixture.resumes),1);
  assert.equal(await phone.evaluate(()=>fixture.commands.length),6); // No command replay after reload.
  await pc.screenshot({path:'/work/app/results/remote-027-desktop.png',fullPage:true});await pc.setViewportSize({width:360,height:780});await pc.screenshot({path:'/work/app/results/remote-027-mobile.png',fullPage:true});assert(await pc.evaluate(()=>document.documentElement.scrollWidth<=innerWidth));
  // A second tab cannot take over an active remembered controller.
  const tab=await contexts[0].newPage();await tab.route('**/*',async route=>{const u=new URL(route.request().url()),file=path.join('/work/app/assets',u.pathname);if(fs.existsSync(file))return route.fulfill({contentType:file.endsWith('.html')?'text/html':file.endsWith('.js')?'application/javascript':file.endsWith('.css')?'text/css':'font/otf',body:fs.readFileSync(file)});return route.abort();});await tab.goto(url);await tab.waitForFunction(()=>document.querySelector('#remoteStatus').textContent.includes('다른 탭'));assert(!await tab.isEnabled('#create'));await tab.close();
  // Exercise the same renewal path used by the eight-minute transport rotation.
  await pc.evaluate(()=>RemotePair.reconnect());
  await phone.waitForFunction(()=>fixture.resumes===2,{timeout:45000});await pc.waitForFunction(()=>document.querySelector('#syncState').textContent==='실시간 연결');
  // An open DataChannel with a stalled native heartbeat must not wait for the eight-minute rotation.
  await phone.evaluate(()=>fixture.emit({type:'phone_diagnostics',sequence:7,diagnostics:{schema:1,appBuild:'0.27.2',token:'DO_NOT_EXPORT_DIAGNOSTIC_SECRET',state:{interactive:false,batteryExempt:true,networkAvailable:true,networkBlocked:false,transport:'wifi',jsAckAgeMs:1000,ip:'203.0.113.99',token:'DO_NOT_EXPORT_DIAGNOSTIC_SECRET'},events:[{event:'power_changed',interactive:false,at:Date.now(),content:'DO_NOT_EXPORT_DIAGNOSTIC_SECRET'}]}}));
  await phone.waitForFunction(()=>fixture.diagAck===7);
  await pc.waitForFunction(()=>AgentRemote.health().phoneDiagnostics?.state.interactive===false);
  const interruptedTrial=await pc.evaluate(()=>testLink.session);
  await pc.fill('#prompt','복구 후에도 남아야 하는 초안');await phone.evaluate(()=>fixture.pauseHeartbeat=true);
  await pc.waitForFunction(()=>AgentRemote.health().recoveryCount===1,null,{timeout:40000});
  await phone.waitForFunction(()=>fixture.resumes===3,null,{timeout:15000});await pc.waitForFunction(()=>document.querySelector('#syncState').textContent==='실시간 연결');
  assert.equal(await pc.inputValue('#prompt'),'복구 후에도 남아야 하는 초안');assert.equal(await phone.evaluate(()=>fixture.commands.length),6);
  const health=await pc.evaluate(()=>JSON.parse(document.querySelector('#reportText').value).remoteHealth);assert(health.remembered);assert.equal(health.recoveryCount,1);assert(!JSON.stringify(health).includes(saved.web));
  const report=await pc.evaluate(()=>JSON.parse(document.querySelector('#reportText').value));
  assert.equal(report.lastInterruption.trialId,interruptedTrial);
  assert.equal(report.lastInterruption.ended,'heartbeat_timeout');
  assert.equal(report.lastInterruption.channelState,'open');
  assert.equal(report.lastInterruption.remoteHealth.authorized,true);
  assert(report.lastInterruption.remoteHealth.heartbeatAgeMs>=25000);
  assert.equal(report.lastInterruption.remoteHealth.phoneDiagnostics.state.batteryExempt,true);
  assert(report.previousAttempts.length<=3);
  const serialized=JSON.stringify(report);for(const secret of [saved.web,'DO_NOT_EXPORT_DIAGNOSTIC_SECRET','203.0.113.99','주말 일정을 정리해줘'])assert(!serialized.includes(secret));
  // Further transport attempts must not overwrite the original heartbeat interruption.
  await pc.evaluate(()=>RemotePair.reconnect());
  await phone.waitForFunction(()=>fixture.resumes===4,null,{timeout:45000});
  await pc.waitForFunction(()=>document.querySelector('#syncState').textContent==='실시간 연결');
  assert.equal(await pc.evaluate(()=>JSON.parse(document.querySelector('#reportText').value).lastInterruption.trialId),interruptedTrial);
  await pc.evaluate(()=>document.getElementById('reset').click());await pc.waitForFunction(()=>!localStorage.getItem('android-agent.remote.v1'));await phone.waitForFunction(()=>fixture.pair===null,{timeout:20000});
  assert.deepEqual(errors,[]);fs.writeFileSync('/work/app/results/remote-paired-browser.json',JSON.stringify({passed:true,scope:'Linux Chromium with real TURN and link server; Android native boundary mocked',checks:['seven-day browser grant without phone token','list/select/new/resume/create','conversation-scoped drafts and send','reload auto reconnect with mutual HMAC','no command replay','single controller tab','transport rotation path (triggered without waiting eight minutes)','stalled native heartbeat reconnect with draft preserved and no replay','content-free remote health diagnostics','native diagnostic ACK and strict metadata allowlist','pre-close heartbeat interruption preserved through multiple reconnects','bounded attempt history','revoke both sides','360px layout'],pageErrors:errors},null,2));console.log('PASS remembered seven-day grant, thread navigation and reconnect');
 }finally{await Promise.all(pages.map(p=>p.unrouteAll({behavior:"ignoreErrors"})));await Promise.all(contexts.map(c=>c.close()));await Promise.all(browsers.map(b=>b.close()));}
})().catch(e=>{console.error(e);process.exitCode=1;});
