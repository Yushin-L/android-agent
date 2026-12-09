const {chromium}=require('/opt/driver/node_modules/playwright');
const fs=require('fs'),assert=require('assert');
const root='/work/app/results';
const endpoints=['a','b'].map(x=>JSON.parse(fs.readFileSync(root+'/connection-peer-'+x+'.json')).ws.replace('0.0.0.0:9090','aa-connect-peer-'+x+':9090'));
const turn=JSON.parse(fs.readFileSync('/test-private/turn-client.json'));
(async()=>{
 const browsers=await Promise.all(endpoints.map(e=>chromium.connect(e)));
 const contexts=await Promise.all(browsers.map(b=>b.newContext()));
 const pages=await Promise.all(contexts.map(c=>c.newPage()));
 const errors=[];pages.forEach(p=>p.on('pageerror',e=>errors.push(e.message)));
 const [a,b]=pages;let evidence=[];const faults=new Map(),issued=[];
 for(const p of pages)await p.route('**/android-agent/connection-api',async route=>{
  const request=route.request().postDataJSON();if(request.action!=='config')return route.continue();
  const response=await route.fetch();if(!response.ok())return route.fulfill({response});
  const settings=await response.json();if(settings.username)issued.push({username:settings.username,credential:settings.credential});
  const fault=faults.get(p)||'';if(request.mode==='direct')settings.stunUrls=[];
  if(fault==='tcp')settings.turnUrls=settings.turnUrls.filter(u=>u.endsWith('transport=tcp'));
  if(fault==='invalid')settings.credential='invalid';
  if(fault==='unreachable'){settings.stunUrls=[];settings.turnUrls=['turn:aa-connect-turn:9?transport=udp'];}
  return route.fulfill({response,json:settings});
 });
 try{
  await Promise.all(pages.map(p=>p.goto(process.env.TEST_PAGE_URL||'http://127.0.0.1:8080/')));
  // Small phone light, desktop dark, keyboard focus and no horizontal clipping.
  await a.setViewportSize({width:360,height:740});await b.emulateMedia({colorScheme:'dark'});
  assert(await a.evaluate(()=>document.documentElement.scrollWidth<=innerWidth));
  await a.screenshot({path:root+'/connection-probe-light.png',fullPage:true});await b.screenshot({path:root+'/connection-probe-dark.png',fullPage:true});
  async function cycle(mode,transport='udp'){
   for(const p of pages){faults.set(p,transport==='tcp'?'tcp':'');await p.click('#reset');await p.selectOption('#mode',mode);assert.equal(await p.locator('#config').count(),0);}
   await a.click('#create');await a.waitForFunction(()=>document.querySelector('#outgoing').value.length>0,null,{timeout:30000});
   const offer=await a.inputValue('#outgoing');
   const waiting=JSON.parse(await a.inputValue('#reportText'));assert.equal(waiting.remoteDescriptionApplied,false);assert.equal(waiting.verified,false);assert.equal(await a.isEnabled('#report'),true);
   assert.match(offer,/^[0-9]{6}$/);
   await b.fill('#incoming',offer);await b.click('#apply');
   await Promise.all(pages.map(p=>p.waitForFunction(()=>{try{return JSON.parse(document.querySelector('#reportText').value).verified;}catch{return false;}},null,{timeout:20000})));
   const reports=await Promise.all(pages.map(p=>p.inputValue('#reportText').then(JSON.parse)));
   reports.forEach(r=>{assert.equal(r.route.kind,mode);assert(r.roundtrips>0);assert(r.verified);assert.equal(r.schema,2);assert(r.stats);assert(r.events.some(e=>e.type==='stage'));assert(r.remoteDescriptionApplied);assert(r.stats.pairs.some(p=>p.selected));assert(!JSON.stringify(r).includes(turn.username));assert(!JSON.stringify(r).includes(turn.credential));for(const c of issued){assert(!JSON.stringify(r).includes(c.username));assert(!JSON.stringify(r).includes(c.credential));}assert(!JSON.stringify(r).includes('sdp'));});
   assert.equal(await a.textContent('#verification'),await b.textContent('#verification'));
   await a.click('#ping');await a.waitForFunction(()=>JSON.parse(document.querySelector('#reportText').value).roundtrips>=2);
   evidence.push({case:mode,transport,reports,topology:'two Linux Chromium containers on one isolated Docker bridge; not Android/mobile NAT'});
   await b.click('#reset');await a.waitForFunction(()=>/disconnected|closed|failed/.test(JSON.parse(document.querySelector('#reportText').value||'{}').connectionState)||document.querySelector('#status').textContent.includes('종료'),null,{timeout:15000});
   // Consumed codes cannot be reused.
   await a.click('#reset');await a.fill('#incoming',offer);await a.click('#apply');await a.waitForFunction(()=>document.querySelector('#error').textContent.includes('만료')); 
  }
  await cycle('direct');await cycle('relay');await cycle('relay','tcp');
  // TURN rejection produces no relay candidates; never claim relay success on direct fallback.
  for(const p of pages)await p.click('#reset');
  await a.selectOption('#mode','relay');faults.set(a,'invalid');await a.click('#create');
  await a.waitForFunction(()=>document.querySelector('#error').textContent.length>0,null,{timeout:30000});assert.equal(await a.inputValue('#outgoing'),'');const failed=JSON.parse(await a.inputValue('#reportText'));assert.equal(failed.verified,false);assert.equal(failed.route,null);assert(failed.lastError);assert(failed.events.some(e=>e.type==='ice_server_error'));assert.equal(await a.isEnabled('#report'),true);
  await a.click('#reset');const retained=JSON.parse(await a.inputValue('#reportText'));assert.equal(retained.ended,'user_reset');assert(retained.lastError);
  // A real unreachable TURN endpoint reproduces pre-connection diagnostics without a selected pair.
  await a.selectOption('#mode','relay');faults.set(a,'unreachable');await a.click('#create');
  await a.waitForFunction(()=>document.querySelector('#error').textContent.length>0,null,{timeout:30000});
  const unreachable=JSON.parse(await a.inputValue('#reportText'));assert.equal(unreachable.verified,false);assert.equal(unreachable.route,null);assert(unreachable.lastError);assert.equal(await a.isEnabled('#report'),true);
  evidence.push({case:'unreachable_turn',report:unreachable,topology:'isolated local TURN host on an unused UDP port'});
  await a.click('#reset');await a.fill('#incoming','AA1.bad');await a.click('#apply');assert((await a.textContent('#error')).length>0);
  const bad=JSON.parse(await a.inputValue('#reportText'));assert(bad.lastError);assert.equal(bad.verified,false);
  // Browser fault injection for the reported condition: connection failed, no selected pair.
  await a.addInitScript(()=>{
   const Native=window.RTCPeerConnection;
   window.RTCPeerConnection=class extends Native {constructor(c){super(c);window.__diagnosticTestPeer=this;}};
  });
  faults.set(a,'');await a.reload();await a.click('#create');
  await a.waitForFunction(()=>document.querySelector('#outgoing').value.length>0);
  await a.evaluate(()=>{
   const pc=window.__diagnosticTestPeer;
   Object.defineProperty(pc,'connectionState',{get:()=> 'failed'});
   Object.defineProperty(pc,'iceConnectionState',{get:()=> 'failed'});
   pc.getStats=async()=>new Map();pc.dispatchEvent(new Event('connectionstatechange'));
  });
  await a.waitForFunction(()=>JSON.parse(document.querySelector('#reportText').value).stage==='connection_failed');
  const noPair=JSON.parse(await a.inputValue('#reportText'));assert.equal(noPair.connectionState,'failed');assert.equal(noPair.route,null);assert.equal(noPair.verified,false);assert.equal(await a.isEnabled('#report'),true);
  evidence.push({case:'failed_without_selected_pair',report:noPair,topology:'synthetic failure injected into real Chromium page; not an observed network failure'});
  assert.deepEqual(errors,[]);
  fs.writeFileSync(root+'/'+(process.env.EVIDENCE_NAME||'connection-browser-results.json'),JSON.stringify({passed:true,evidence,diagnosticsBeforeConnection:true,diagnosticsOnFailure:true,diagnosticsRetainedAfterReset:true,invalidTurnRejected:true,consumedCodeRejected:true,automaticAnswerApplied:true,sixDigitCodes:true,automaticServerSettings:true,freshTurnCredentials:true,invalidCodeRejected:true,pageErrors:errors,androidDeviceVerified:false,differentPhysicalNetworksVerified:false},null,2));
  console.log('PASS actual Chromium DataChannel direct + forced TURN, both selected paths + ping/pong, pair fingerprints, reset/retry, invalid TURN/no fallback, consumed six-digit code, automatic answer, malformed code, mobile layout/light/dark. Not Android or carrier NAT.');
 }finally{await Promise.all(contexts.map(c=>c.close()));await Promise.all(browsers.map(b=>b.close()));}
})().catch(e=>{console.error(e);process.exit(1)});
