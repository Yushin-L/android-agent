'use strict';
(()=>{
 const $=id=>document.getElementById(id);
 const toggle=$('toggleBrowser'), panel=$('browserPanel'),screen=$('browserScreen'),frame=$('browserFrame');
 let selected='',session=null,timer,drag=null,selecting=false;
 const status=text=>{$('browserStatus').textContent=text;};
 async function call(s,op,fields={},keepalive=false){
  const response=await fetch('browser',{method:'POST',credentials:'same-origin',keepalive,headers:{'Content-Type':'application/json'},
   body:JSON.stringify({chat:s.chat,client:s.client,op,lease:s.lease,tab:s.tab,...fields})});
  const result=await response.json().catch(()=>({}));
  if(!response.ok){const e=Error(result.error||connectionMessage);e.status=response.status;throw e;}
  return result;
 }
 function region(box){
  const mark=$('browserSelection');
  mark.hidden=!box;
  if(box)Object.assign(mark.style,{left:box.x/1280*100+'%',top:box.y/720*100+'%',width:box.width/1280*100+'%',height:box.height/720*100+'%'});
 }
 function render(s,r){
  const changed=s.tab!==r.tab;
  Object.assign(s,{tab:r.tab,lease:r.lease,mode:r.mode});
  if(changed){frame.hidden=true;$('browserPointer').hidden=true;}
  const human=r.mode==='human';
  for(const id of ['browserTabs','browserNew','browserRemove','browserURL','browserText','browserRegion'])$(id).disabled=!human;
  $('browserNav').querySelector('button').disabled=!human;$('browserTyping').querySelector('button').disabled=!human;
  $('browserMode').disabled=false;$('browserMode').value=r.mode;
  const tabs=$('browserTabs');
  if(s.list!==JSON.stringify(r.tabs)){tabs.replaceChildren(...r.tabs.map((t,i)=>new Option(t.url==='about:blank'?'새 탭 '+(i+1):t.url,t.id)));s.list=JSON.stringify(r.tabs);}
  tabs.value=s.tab;
  if(document.activeElement!==$('browserURL')||changed)$('browserURL').value=r.url==='about:blank'?'':r.url;
  if(r.image){frame.src='data:image/jpeg;base64,'+r.image;frame.hidden=false;}
  if(r.pointer){const p=$('browserPointer');p.hidden=false;p.style.left=r.pointer.x/1280*100+'%';p.style.top=r.pointer.y/720*100+'%';}
  if(!drag)region(r.region);
  $('browserDownload').hidden=!r.download||!human;
 }
 function schedule(s){clearTimeout(timer);if(s===session&&!document.hidden)timer=setTimeout(()=>run('frame'),550);}
 function run(op,fields={}){
  const s=session;if(!s)return Promise.resolve();
  clearTimeout(timer);
  const boundLease=s.lease,boundTab=s.tab;
  const task=async()=>{
   if(session!==s)return;
   // A pointer or key event belongs to the tab shown when it was received.
   if(op!=='frame'&&op!=='open'&&(boundLease!==s.lease||boundTab!==s.tab))return;
   try{
    const r=await call(s,op,fields);
    if(session!==s){if(op==='open')call({...s,lease:r.lease},'release',{},true).catch(()=>{});return;}
    render(s,r);
    if(op!=='frame')status(r.path?'저장됨 · '+r.path:'');
   }catch(e){
    if(session!==s)return;
    status(e.message);
    if(op==='open'||[401,403,404,409].includes(e.status)){
     frame.removeAttribute('src');frame.hidden=true;clearTimeout(timer);s.failed=true;
     $('browserMode').disabled=true;return;
    }
   }
   if(!s.failed)schedule(s);
  };
  if(s.failed)return Promise.resolve();
  s.queue=s.queue.then(task,task);
  return s.queue;
 }
 const narrow=matchMedia('(max-width:799px)');
 function focusBoundary(){
  const covered=(!panel.hidden||!$('filePanel').hidden)&&narrow.matches;
  document.querySelector('.thread').inert=covered||$('app').classList.contains('navOpen');
  $('navigation').inert=covered;
 }
 narrow.addEventListener('change',focusBoundary);
 function close(notify=true){
  const s=session;session=null;clearTimeout(timer);drag=null;selecting=false;
  $('browserRegion').setAttribute('aria-pressed','false');region(null);
  panel.hidden=true;toggle.setAttribute('aria-expanded','false');toggle.title=toggle.ariaLabel='브라우저 열기';
  $('app').classList.remove('browserOpen');focusBoundary();frame.removeAttribute('src');frame.hidden=true;
  $('browserText').value='';$('browserURL').value='';$('browserPointer').hidden=true;
  if(s?.lease&&notify)call(s,'release',{},true).catch(()=>{});
 }
 window.closeSharedBrowser=close;
 function open(){
  if(!selected)return;
  if(!$('filePanel').hidden)$('toggleFiles').click();
  session={chat:selected,client:crypto.randomUUID(),queue:Promise.resolve()};
  panel.hidden=false;toggle.title=toggle.ariaLabel='브라우저 닫기';toggle.setAttribute('aria-expanded','true');
  $('app').classList.add('browserOpen');focusBoundary();$('browserMode').disabled=true;status('브라우저 연결 중…');run('open');
 }
 window.browserPanelSync=(role,chat)=>{
  const next=role==='web'?chat:'';
  const reopen=!!session && next!==selected;
  if(next!==selected||!next)close();
  selected=next;toggle.hidden=role!=='web';toggle.disabled=!selected;
  if(reopen&&selected)open();
 };
 toggle.onclick=()=>session?close():open();
 $('browserMode').onchange=e=>run('mode',{mode:e.target.value});
 $('browserTabs').onchange=e=>run('select',{target:e.target.value});
 $('browserNew').onclick=()=>run('new');
 $('browserRemove').onclick=()=>run('closeTab',{target:session?.tab});
 $('browserNav').onsubmit=e=>{e.preventDefault();const url=$('browserURL').value.trim();if(url)run('navigate',{url:url.includes(':')?url:'https://'+url});};
 $('browserTyping').onsubmit=e=>{e.preventDefault();const input=$('browserText');if(input.value){run('text',{text:input.value});input.value='';}};
 $('browserDownload').onclick=()=>run('download');
 $('browserRegion').onclick=()=>{selecting=!selecting;$('browserRegion').setAttribute('aria-pressed',String(selecting));};
 function point(e){const b=screen.getBoundingClientRect();return {x:Math.max(0,Math.min(1279,Math.floor((e.clientX-b.left)*1280/b.width))),y:Math.max(0,Math.min(719,Math.floor((e.clientY-b.top)*720/b.height)))};}
 function box(a,b){return {x:Math.min(a.x,b.x),y:Math.min(a.y,b.y),width:Math.abs(a.x-b.x)+1,height:Math.abs(a.y-b.y)+1};}
 screen.onpointerdown=e=>{if(!e.isPrimary||e.button||session?.mode!=='human')return;drag=point(e);screen.setPointerCapture(e.pointerId);screen.focus();};
 screen.onpointermove=e=>{if(drag&&selecting)region(box(drag,point(e)));};
 screen.onpointercancel=()=>{drag=null;};
 screen.onpointerup=e=>{
  if(!drag)return;const from=drag,to=point(e);drag=null;
  if(selecting){selecting=false;$('browserRegion').setAttribute('aria-pressed','false');run('region',{clip:box(from,to)});}
  else if(Math.hypot(from.x-to.x,from.y-to.y)>5)run('drag',{...from,toX:to.x,toY:to.y});
  else run('click',to);
 };
 screen.addEventListener('wheel',e=>{if(session?.mode==='human'){e.preventDefault();run('scroll',{...point(e),dy:Math.max(-2000,Math.min(2000,e.deltaY))});}},{passive:false});
 screen.onkeydown=e=>{
  if(session?.mode!=='human'||e.isComposing||['Meta','Shift','Alt','Control'].includes(e.key))return;
  e.preventDefault();
  if(e.key.length===1&&!e.ctrlKey&&!e.metaKey&&!e.altKey)run('text',{text:e.key});
  else run('key',{key:(e.ctrlKey||e.metaKey?'Control+':'')+(e.shiftKey?'Shift+':'')+(e.altKey?'Alt+':'')+e.key});
 };
 document.addEventListener('keydown',e=>{
  if(e.key==='Escape'&&session&&document.activeElement!==screen&&!document.querySelector('dialog[open]')){
   close();toggle.focus();e.preventDefault();
  }
 });
 document.addEventListener('visibilitychange',()=>{if(document.hidden&&session)close();});
 window.addEventListener('pagehide',()=>close());
})();
