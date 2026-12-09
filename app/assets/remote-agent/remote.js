'use strict';
(() => {
 const $=id=>document.getElementById(id),host=new URLSearchParams(location.search).get('host')==='1';
 const nativeOrigin='https://appassets.androidplatform.net';
 let bridge=null,link=null,authorized=false,lastSeen=0,seq=0,waiting=null,busy=false,assembly=null,lastMessages='',latest=null,outbound=null,currentTurn='',hasSnapshot=false,lastStatus='',draftScope='',firstRender=true,deviceWide=false,currentWorkspace='',currentSession='';
 const drafts=new Map(),nodes=new Map();
 let refreshRequested=false,recoveryCount=0,phoneDiagnostics=null,phoneDiagnosticsReceivedAt=null;
 // Explicit metadata allowlist: peer/native messages must never become arbitrary diagnostics.
 function cleanPhoneDiagnostics(value){
  if(value?.schema!==1)return null;
  const cleanState=row=>{
   if(!row||typeof row!=='object')return {};
   const out={};
   for(const key of ['at','elapsedMs','uptimeMs','serviceStartedAt','nativeTickGapMs','nativeTickAgeMs','jsAckAgeMs'])if(row[key]===null||Number.isSafeInteger(row[key])&&row[key]>=0)out[key]=row[key];
   for(const key of ['serviceRunning','hostAlive','hostAttached','hostVisible','interactive','deviceIdle','powerSave','batteryExempt','wakeHeld','networkObserved','networkAvailable','networkValidated','networkBlocked'])if(typeof row[key]==='boolean'||row[key]===null)out[key]=row[key];
   if(['unknown','none','wifi','cellular','vpn','ethernet','other'].includes(row.transport))out.transport=row.transport;
   if(['service_created','service_destroyed','service_started','service_stopped','host_created','host_destroyed','host_visibility','power_changed','network_available','network_lost','network_capabilities','network_blocked_changed','network_observer_unavailable','native_tick_delayed','last_checkpoint','sample','renderer_crashed','renderer_killed'].includes(row.event))out.event=row.event;
   return out;
  };
  return {schema:1,scope:'power_network_lifecycle_only',appBuild:/^[0-9.]{1,24}$/.test(value.appBuild)?value.appBuild:null,state:cleanState(value.state),events:Array.isArray(value.events)?value.events.slice(-8).map(cleanState):[]};
 }
 function phoneReport(value){const clean=cleanPhoneDiagnostics(value);if(clean){phoneDiagnostics=clean;phoneDiagnosticsReceivedAt=Date.now();}return clean;}

 const uid=()=>Array.from(crypto.getRandomValues(new Uint8Array(16)),x=>x.toString(16).padStart(2,'0')).join('');
 const native=value=>{if(bridge)bridge.postMessage(JSON.stringify(value));};
 const state=text=>{if($('remoteStatus').textContent!==text)$('remoteStatus').textContent=text;};
 const nearBottom=()=>{const list=$('messages');return list.scrollHeight-list.clientHeight-list.scrollTop<90;};
 function rememberDraft(){if(draftScope){drafts.delete(draftScope);drafts.set(draftScope,$('prompt').value);while(drafts.size>4)drafts.delete(drafts.keys().next().value);}}
 function hostPolicy(background){$('hostPolicy').textContent=background?(window.RemotePair?.hasPair()?'이 PC를 7일간 기억합니다. 연결 해제를 누르면 기억한 권한도 끝납니다.':'폰에서 다른 화면이나 앱을 열어도 연결을 유지합니다.'):'폰에서 연결 화면을 켜 두세요. 이번 연결은 최대 10분 동안 유지됩니다.';$('attention').textContent=background?'폰에서 승인 또는 답변이 필요합니다. 대화로 돌아가 확인하면 웹에 상태가 반영됩니다.':'폰에서 승인 또는 답변이 필요합니다. 연결 화면을 나가 대화에서 확인한 후 다시 연결하세요.';}
 function syncStatus(){
  const live=authorized&&link,stale=live&&Date.now()-lastSeen>=10000;
  $('syncState').textContent=stale?'연결 확인 중':live&&hasSnapshot?'실시간 연결':live?'대화 불러오는 중':'연결 대기';
  $('syncState').dataset.stale=String(!!stale);
  if(stale)state('폰의 상태 갱신이 지연되고 있습니다. 작성 중인 내용은 유지됩니다.');else if(live&&hasSnapshot)state(lastStatus);
  $('reconnect').hidden=host||!!link;
 }
 function controls(){const live=authorized&&link&&hasSnapshot&&Date.now()-lastSeen<10000;
  $('prompt').disabled=host;$('send').disabled=!live||!!waiting||busy||!$('prompt').value.trim();$('stop').disabled=!live||!!waiting||!busy;
  $('send').setAttribute('aria-label',waiting?'전송 확인 중':busy?'응답 대기 중':'보내기');
  for(const id of ['newWorkspace','newSession','resumeSession'])$(id).disabled=!live||!!waiting||!deviceWide;
  $('composerHint').textContent=busy?'응답을 받는 동안 다음 요청을 작성할 수 있습니다.':!live?'작성한 내용은 이 페이지에서 유지됩니다. 연결 후 보낼 수 있습니다.':'Enter로 전송 · Shift+Enter로 줄바꿈. 작업은 폰에서 실행됩니다.';syncStatus();
 }
 function send(value){return !!link&&link.send(JSON.stringify({remote:1,connection:link.session,...value}));}
 function end(){const old=link;close();old?.end();}
 function close(){window.RemotePair?.closed();rememberDraft();hasSnapshot=false;delete document.body.dataset.connected;native({type:'disconnect'});link=null;authorized=false;assembly=null;latest=null;outbound=null;busy=false;seq=0;controls();state(window.RemotePair?.hasPair()?'폰과 다시 연결하는 중입니다. 작성 중인 내용은 유지됩니다.':'연결이 종료되었습니다. 새 코드로 다시 연결하세요.');if(waiting){$('receipt').textContent='전송 결과를 확인하지 못했습니다. 폰의 대화 기록을 먼저 확인하세요. 요청은 자동 재전송되지 않습니다.';waiting=null;}controls();}
 function identify(){if(link&&bridge&&!window.RemotePair?.hasPair())native({type:'connect',connection:link.session,expires:link.expires,verification:link.verification});}
 // The port is transferred by the native WebView to this exact packaged origin.
 window.addEventListener('message',event=>{
  // Android sends from a null native source. The native targetOrigin and packaged-only
  // WebView resource policy are the boundary; no remote frames or scripts are loaded.
  if(!host||location.origin!==nativeOrigin||!['','null',nativeOrigin].includes(event.origin)||event.source!==null||event.data!=='android-agent-remote-v1'||!event.ports[0]||bridge)return;
  bridge=event.ports[0];bridge.onmessage=e=>{let m;try{m=JSON.parse(e.data);}catch(_){return;}fromPhone(m);};bridge.start();identify();
 });
 function fromPhone(m){
  if(m.type==='phone_diagnostics'){
   const clean=phoneReport(m.diagnostics);native({type:'diagnostic_ack',sequence:m.sequence});
   if(clean&&authorized&&link)send({type:'phone_diagnostics',diagnostics:clean});return;
  }
  if(m.type==='remembered'){window.RemotePair?.restore(m.pair);return;}
  if(m.type==='forgotten'){window.RemotePair?.forget(false);end();return;}
  if(!link||m.connection!==link.session)return;
  if(m.type==='authorized'){if(m.pair)window.RemotePair?.register(m.pair);authorized=true;document.body.dataset.connected='true';lastSeen=Date.now();send({type:'authorized',backgroundHost:m.backgroundHost===true,deviceWide:m.deviceWide===true,proof:m.proof||'',remembered:m.remembered===true});hostPolicy(m.backgroundHost===true);state(m.backgroundHost?'PC 연결 허용됨 · 다른 화면으로 이동해도 유지됩니다.':'PC 연결 허용됨 · 이 화면을 켜 두세요.');controls();}
  else if(m.type==='revoked'){send({type:'revoked'});end();}
  else if(authorized&&m.type==='snapshot'){
   const data=JSON.stringify(m);if(data.length>200000){send({type:'unavailable'});return;}
   // Retain only the current transfer and the newest replacement under backpressure.
   latest=data;flush();
   render(m);
  }else if(authorized){lastSeen=Date.now();send(m);controls();}
 }
 function flush(){
  if(!link||!authorized)return;
  if(!outbound&&latest!==null){outbound={id:uid(),data:latest,index:0,count:Math.ceil(latest.length/3000)};latest=null;}
  if(!outbound)return;
  while(outbound.index<outbound.count){const b=outbound;if(!send({type:'chunk',id:b.id,index:b.index,count:b.count,data:b.data.slice(b.index*3000,(b.index+1)*3000)}))return;b.index++;}
  outbound=null;
 }
 setInterval(flush,100);
 const phases={ready:'메시지를 입력하세요',completed:'응답 완료',inProgress:'폰에서 실행 중',running:'폰에서 실행 중',starting:'요청 시작 중',stopping:'중단 요청 처리 중',interrupted:'응답이 중단되었습니다',failed:'작업 실패 · 폰에서 기록을 확인하세요',error:'작업 오류 · 폰에서 기록을 확인하세요',unknown:'결과 확인 필요 · 폰에서 기록을 확인하세요',disconnected:'폰의 실행 연결이 끊겼습니다'};
 function textNode(tag,text,parent){const node=document.createElement(tag);node.textContent=text;parent.append(node);return node;}
 // A small safe block renderer: text nodes only, fenced code and tables stay distinct.
 function renderText(parent,text){
  const lines=text.split('\n');let plain=[];const flush=()=>{if(plain.length){textNode('div',plain.join('\n'),parent).className='message';plain=[];}};
  const cells=line=>line.trim().replace(/^\||\|$/g,'').split('|').map(v=>v.trim());
  for(let i=0;i<lines.length;i++){
   if(/^\s*```/.test(lines[i])){flush();const code=[];while(++i<lines.length&&!/^\s*```/.test(lines[i]))code.push(lines[i]);textNode('code',code.join('\n'),textNode('pre','',parent));}
   else if(i+1<lines.length&&lines[i].includes('|')&&/^\s*\|?\s*:?-{3,}:?\s*(\|\s*:?-{3,}:?\s*)+\|?\s*$/.test(lines[i+1])){
    flush();const wrap=textNode('div','',parent);wrap.className='table-scroll';const table=textNode('table','',wrap),header=textNode('tr','',textNode('thead','',table));cells(lines[i]).forEach(c=>textNode('th',c,header));i++;const body=textNode('tbody','',table);while(i+1<lines.length&&lines[i+1].includes('|')){const row=textNode('tr','',body);cells(lines[++i]).forEach(c=>textNode('td',c,row));}
   }else plain.push(lines[i]);
  }flush();
 }
 function render(m){
  if(!Array.isArray(m.messages)||m.messages.length>40)return;
  if(!host){if(!Number.isSafeInteger(m.sequence)||m.sequence<=seq)return;seq=m.sequence;}
  // A new approval is not enough to send: first identify the phone-selected conversation.
  const scope=typeof m.session==='string'?m.session:'';
  if(!hasSnapshot||scope!==currentSession){
   if(scope&&draftScope!==scope){rememberDraft();$('prompt').value=draftScope?(drafts.get(scope)||''):$('prompt').value;draftScope=scope;}
   hasSnapshot=true;firstRender=true;lastMessages='';nodes.clear();$('messages').replaceChildren();
  }
  currentWorkspace=m.workspace||'';currentSession=scope;renderCatalog(m);$('modelLabel').textContent=[m.model||'기본 모델',m.effort||''].filter(Boolean).join(' · ');
  lastSeen=Date.now();busy=!!m.busy;currentTurn=m.turn||'';$('conversationTitle').textContent=m.title||'연결된 대화';$('attention').hidden=!m.phoneAttention;
  lastStatus=m.phoneAttention?'폰에서 확인이 필요합니다':busy?'폰에서 실행 중 · 응답을 받고 있습니다':(phases[m.status]||'연결됨');
  const stamp=JSON.stringify(m.messages);
  if(stamp!==lastMessages){
   lastMessages=stamp;const list=$('messages'),bottom=firstRender||nearBottom(),top=list.scrollTop;
   const anchor=Array.from(list.children).find(node=>node.getBoundingClientRect().bottom>list.getBoundingClientRect().top);
   const offset=anchor?anchor.getBoundingClientRect().top:0,keep=new Set();
   if(!nodes.size)list.replaceChildren();
   for(const [index,row] of m.messages.entries()){
    if(typeof row.text!=='string'||row.text.length>12000)continue;
    const key=typeof row.id==='string'&&row.id?row.id:'row-'+index;if(keep.has(key))continue;keep.add(key);
    let article=nodes.get(key);if(!article){article=document.createElement('article');nodes.set(key,article);}
    const content=JSON.stringify([row.role,row.text,!!row.truncated]);
    if(article._stamp!==content){
     article._stamp=content;article.replaceChildren();article.className=row.role==='agent'?'agent':'user';
     textNode('div',row.role==='agent'?'Android Agent':'나',article).className='role';
     if(row.role==='agent')renderText(article,row.text);else textNode('div',row.text,article).className='message';
     if(row.truncated)textNode('p','긴 메시지의 일부입니다. 전체 내용은 폰에서 확인하세요.',article).className='muted';
    }
    const position=Array.from(keep).length-1;if(list.children[position]!==article)list.insertBefore(article,list.children[position]||null);
   }
   for(const [key,node] of nodes)if(!keep.has(key)){node.remove();nodes.delete(key);}
   if(!nodes.size)textNode('p','아직 메시지가 없습니다. 첫 요청을 보내보세요.',list).className='muted';
   if(bottom){list.scrollTop=list.scrollHeight;$('latest').hidden=true;}
   else{list.scrollTop=anchor?.isConnected?top+anchor.getBoundingClientRect().top-offset:top;$('latest').hidden=false;}
   firstRender=false;
  }controls();
 }
 function receive(raw){
  if(typeof raw!=='string'||raw.length>24000)return false;
  let m;try{m=JSON.parse(raw);}catch(_){return false;}
  if(m?.remote!==1)return false;
  if(!link||m.connection!==link.session)return true;
  if(m.type==='remember'&&!host&&authorized){window.RemotePair?.remember(m.pair);hostPolicy(true);return true;}
  if(host&&m.type==='hello'){window.RemotePair?.receiveHello(m);return true;}
  if(host){if(authorized&&m.type==='refresh')native({type:'refresh'});if(authorized&&m.type==='command'&&m.command&&JSON.stringify(m.command).length<20000)native({type:'command',command:m.command});return true;}
  if(m.type==='authorized'){const expected=link;Promise.resolve(window.RemotePair?.authorized(m)??true).then(ok=>{if(!ok||expected!==link)return;authorized=true;deviceWide=m.deviceWide===true;hostPolicy(m.backgroundHost===true);document.body.dataset.connected='true';lastSeen=Date.now();state('폰이 연결을 허용했습니다. 대화를 불러오는 중입니다.');send({type:'refresh'});controls();});}
  else if(m.type==='revoked'){end();}
  else if(authorized){
   if(m.type==='phone_diagnostics'){phoneReport(m.diagnostics);return;}
   lastSeen=Date.now();
   if(m.type==='chunk'){
    if(typeof m.id!=='string'||!Number.isInteger(m.index)||!Number.isInteger(m.count)||m.count<1||m.count>67||m.index<0||m.index>=m.count||typeof m.data!=='string'||m.data.length>3000)return true;
    if(m.index===0)assembly={id:m.id,count:m.count,next:0,text:''};
    if(!assembly||assembly.id!==m.id||assembly.next!==m.index||assembly.count!==m.count){assembly=null;return true;}
    assembly.text+=m.data;assembly.next++;
    if(assembly.next===assembly.count){try{const value=JSON.parse(assembly.text);if(value.type==='snapshot'&&value.connection===link.session)render(value);}catch(_){}assembly=null;}
   }else if(m.type==='receipt'||m.type==='rejected'){
    if(waiting&&m.id===waiting.id){
     const labels={queued:'폰이 요청을 접수했습니다.',dispatching:'폰에 요청을 전달하는 중입니다.',phone_requested:'공유 대화에서 휴대폰 실행 승인 대기 중',submitted:'폰에서 요청을 시작했습니다.',stop_requested:'중단 요청을 폰에 전달했습니다.',unknown:'처리 결과를 확인하지 못했습니다. 폰의 기록을 확인한 후 다시 요청하세요.',rejected:'요청이 거절되었습니다.',selected:'대화를 불러왔습니다.',rejected_busy:'다른 요청을 처리 중입니다. 잠시 후 다시 보내세요.'};
     const reasons={MODEL_UNAVAILABLE:'폰 대화의 /model에서 모델을 다시 선택해 주세요.',EFFORT_UNAVAILABLE:'폰 대화의 /model에서 추론 강도를 다시 선택해 주세요.',LOCAL_COMMAND_ONLY:'이 명령은 폰 대화에서 실행해 주세요.',CONCURRENT_TURN_LIMIT:'폰에서 실행 중인 다른 대화를 마친 후 확인해 주세요.',EXECUTION_JOURNAL_UNAVAILABLE:'폰의 실행 기록을 읽지 못했습니다.',SERVICE_STOPPED:'폰의 에이전트 서비스가 종료되었습니다.'};
     $('receipt').textContent=m.type==='rejected'?'요청이 거절되었습니다: '+String(m.reason||'REQUEST_FAILED'):labels[m.phase]||'요청 상태 확인 중';
     if(reasons[m.reason])$('receipt').textContent+=' '+reasons[m.reason];
     if(m.type==='rejected'||!['queued','dispatching'].includes(m.phase)){
      if(['submitted','phone_requested'].includes(m.phase)&&$('prompt').value===waiting.text){$('prompt').value='';rememberDraft();}
      waiting=null;
     }
    }
   }controls();
  }return true;
 }
 function command(op,fields={}){
  if(!authorized||!link||!hasSnapshot||waiting||Date.now()-lastSeen>10000||(op==='send'&&busy))return;
  const text=$('prompt').value;if(op==='send'&&!text.trim())return;
  if(op==='send'&&text.trim()==='/new'&&deviceWide){$('prompt').value='';command('new');return;}
  if(op==='send'&&text.trim()==='/resume'&&deviceWide){$('prompt').value='';$('resumeSession').click();return;}
  const value={v:1,id:uid(),connection:link.session,op,expires:Date.now()+15000,...fields};if(deviceWide){value.workspace=fields.workspace||currentWorkspace;value.session=fields.session||currentSession;}if(op==='send')value.text=text;else if(op==='stop')value.turn=currentTurn;
  waiting={id:value.id,text,at:Date.now()};$('receipt').textContent='폰에 요청을 보내는 중입니다.';
  if(!send({type:'command',command:value})){$('receipt').textContent='전송되지 않았습니다. 연결 상태를 확인하세요.';waiting=null;}controls();
 }
 let catalog=[];
 function renderCatalog(m){
  if(Array.isArray(m.catalog)&&m.catalog.length<=100)catalog=m.catalog;
  const list=$('threadList'),stamp=JSON.stringify([catalog,currentWorkspace]);if(list.dataset.stamp===stamp)return;list.dataset.stamp=stamp;list.replaceChildren();
  for(const w of catalog){const button=textNode('button',String(w.name||'쓰레드'),list);button.type='button';button.className='thread-row';button.setAttribute('aria-current',String(w.id===currentWorkspace));button.onclick=()=>{const id=w.activeSession||w.sessions?.[0]?.id;if(id){command('select',{workspace:w.id,session:id});$('threads').hidden=true;}};}
  if(!catalog.length)textNode('p','연결 후 폰의 쓰레드가 표시됩니다.',list).className='muted';
 }
 $('threadToggle').onclick=()=>{$('threads').hidden=!$('threads').hidden;$('threadToggle').setAttribute('aria-expanded',String(!$('threads').hidden));};
 $('threadsClose').onclick=()=>{$('threads').hidden=true;$('threadToggle').setAttribute('aria-expanded','false');};
 $('newWorkspace').onclick=()=>{$('workspaceDialog').showModal();$('workspaceName').focus();};
 $('workspaceCancel').onclick=()=>$('workspaceDialog').close();
 $('workspaceForm').onsubmit=e=>{e.preventDefault();const title=$('workspaceName').value.trim();if(!title)return;command('create',{title});$('workspaceDialog').close();};
 $('newSession').onclick=()=>{command('new');$('chatMenu').open=false;};
 $('resumeSession').onclick=()=>{const w=catalog.find(row=>row.id===currentWorkspace),list=$('sessionList');list.replaceChildren();for(const row of w?.sessions||[]){const button=textNode('button',row.label+(row.id===currentSession?' · 현재':''),list);button.className='thread-row';button.onclick=()=>{command('select',{workspace:currentWorkspace,session:row.id});$('sessionDialog').close();};}$('sessionDialog').showModal();$('chatMenu').open=false;};
 $('sessionClose').onclick=()=>$('sessionDialog').close();
 window.AgentRemote={
  open(context){refreshRequested=false;rememberDraft();link=context;window.RemotePair?.open(context);authorized=false;hasSnapshot=false;firstRender=true;seq=0;waiting=null;lastMessages='';nodes.clear();$('messages').replaceChildren();$('receipt').textContent='';$('latest').hidden=true;$('attention').hidden=true;state(host?'폰에서 연결을 허용해 주세요.':'폰에서 번호를 확인하고 연결을 허용해 주세요.');controls();identify();},
  health:()=>({authorized,hasSnapshot,heartbeatAgeMs:authorized?Math.max(0,Date.now()-lastSeen):null,requestPending:!!waiting,remembered:!!window.RemotePair?.hasPair(),recoveryCount,phoneDiagnosticsReceivedAt,phoneDiagnostics}),
  closed:close,receive,end
 };
 if(host){document.querySelectorAll('.controller-only').forEach(el=>el.hidden=true);document.querySelectorAll('.host-only').forEach(el=>el.hidden=false);$('intro').textContent='PC에서 https://168.107.63.17/android-agent/remote/ 를 열고 코드를 만드세요.';}
 $('composer').addEventListener('submit',e=>{e.preventDefault();command('send');});$('stop').onclick=()=>command('stop');
 $('prompt').addEventListener('input',()=>{rememberDraft();controls();});
 $('messages').addEventListener('scroll',()=>{if(nearBottom())$('latest').hidden=true;},{passive:true});
 $('latest').onclick=()=>{$('messages').scrollTop=$('messages').scrollHeight;$('latest').hidden=true;$('messages').focus({preventScroll:true});};
 $('reconnect').onclick=()=>{$('reset').click();$('create').click();$('pairing').scrollIntoView({block:'start'});};
 $('prompt').addEventListener('keydown',e=>{if(e.key==='Enter'&&!e.shiftKey&&!e.isComposing){e.preventDefault();command('send');}});
 setInterval(()=>{if(link&&host&&!authorized)identify();if(!link||!authorized)return;controls();
  if(!host&&window.RemotePair?.hasPair()){
   const silent=Date.now()-lastSeen;
   if(silent<10000)refreshRequested=false;
   else if(!refreshRequested){refreshRequested=true;send({type:'refresh'});}
   if(silent>=25000){recoveryCount++;window.RemotePair.reconnect('heartbeat_timeout');return;}
  }
  if(waiting&&Date.now()-waiting.at>20000){$('receipt').textContent='접수 결과를 확인하지 못했습니다. 폰의 대화를 확인하세요. 자동 재전송하지 않습니다.';waiting=null;end();}},1000);
 window.RemotePair?.bind({native,send,state});
 controls();
 if(location.protocol!=='https:'&&!['localhost','127.0.0.1'].includes(location.hostname)){
  document.addEventListener('DOMContentLoaded',()=>{for(const id of ['create','apply'])$(id).disabled=true;state('원격 대화는 HTTPS 주소에서 열어 주세요.');});
 }
})();
