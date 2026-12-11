'use strict';
(()=>{
 const byId=id=>document.getElementById(id);
 const panel=byId('terminalPanel'), toggle=byId('toggleTerminal'), frame=byId('terminalFrame');
 const status=byId('terminalStatus'), retry=byId('terminalRetry'), interrupt=byId('terminalInterrupt');
 const narrow=matchMedia('(max-width:799px)');
 let selected='', current=null;

 function layout(){
  const covered=narrow.matches&&(!panel.hidden||!byId('browserPanel').hidden||!byId('filePanel').hidden);
  document.querySelector('.thread').inert=covered||byId('app').classList.contains('navOpen');
  byId('navigation').inert=covered;
 }
 function call(s,op,fields={}){
  return api('terminal',{chat:s.chat,id:s.id,op,...fields});
 }
 function release(s){
  if(!s?.id)return;
  const body=JSON.stringify({action:'terminal',op:'close',chat:s.chat,id:s.id});
  fetch('api',{method:'POST',headers:{'Content-Type':'application/json'},body,keepalive:true}).catch(()=>{});
 }
 function hide(){
  if(panel.hidden)return;
  panel.hidden=true;byId('app').classList.remove('terminalOpen');layout();
  toggle.setAttribute('aria-expanded','false');toggle.title=toggle.ariaLabel='터미널 열기';
 }
 function close(){
  hide();
  const s=current;
  if(!s)return;
  current=null;
  frame.onload=null;
  s.observer?.disconnect();s.term?.dispose();release(s);
  frame.removeAttribute('src');
 }
 function ended(s,message){
  if(current!==s||s.ended)return;
  s.ended=true;
  s.observer?.disconnect();interrupt.disabled=true;retry.hidden=false;status.textContent=message;
  if(s.term)s.term.options.disableStdin=true;
 }
 async function receive(s){
  let offset=0;
  while(current===s&&!s.ended){
   const result=await call(s,'read',{offset});
   if(current!==s)return;
   if(result.lost)s.term.writeln('\r\n[이전 출력 일부 생략]');
   if(result.output){
    const bytes=Uint8Array.from(atob(result.output),ch=>ch.charCodeAt(0));
    await new Promise(resolve=>s.term.write(bytes,resolve));
   }
   offset=result.offset;
   if(result.done)ended(s,'셸이 종료됐습니다.');
  }
 }
 async function flush(s){
  if(s.sending)return;
  s.sending=true;
  try{
   while(current===s&&!s.ended&&s.pending){
    let count=Math.min(4096,s.pending.length);
    if(count<s.pending.length&&/[\uD800-\uDBFF]/.test(s.pending[count-1]))count--;
    const text=s.pending.slice(0,count);s.pending=s.pending.slice(count);
    const fields={input:text,seq:++s.seq};
    try{await call(s,'write',fields);}
    catch(error){
     if(current!==s||s.ended)return;
     await call(s,'write',fields);
    }
   }
  }catch(error){ended(s,error.message);}
  finally{s.sending=false;}
 }
 function input(s,value){
  if(current!==s||s.ended||!s.id)return;
  s.pending+=value;flush(s);
 }
 async function connect(s){
  const win=frame.contentWindow;
  const term=new win.Terminal({fontSize:14,fontFamily:'monospace',scrollback:2000,screenReaderMode:true,
   theme:{background:'#13221d',foreground:'#e3eee7',cursor:'#a3e3b5',selectionBackground:'#385447'}});
  s.term=term;
  const fit=new win.FitAddon.FitAddon();
  term.loadAddon(fit);term.open(win.document.getElementById('screen'));
  if(!panel.hidden)fit.fit();
  const result=await call(s,'open',{cols:term.cols,rows:term.rows});
  s.id=result.id;
  if(current!==s){release(s);return;}
  status.textContent='연결됨';interrupt.disabled=false;
  term.onData(value=>input(s,value));
  s.observer=new ResizeObserver(()=>{
   if(current!==s||s.ended||!frame.offsetWidth)return;
   const size=fit.proposeDimensions();
   if(size&&(term.cols!==size.cols||term.rows!==size.rows)){
    fit.fit();call(s,'resize',{cols:term.cols,rows:term.rows}).catch(error=>ended(s,error.message));
   }
  });
  s.observer.observe(frame);
  if(!panel.hidden)term.focus();
  await receive(s);
 }
 function open(){
  if(!selected)return;
  if(!byId('browserPanel').hidden)window.closeSharedBrowser();
  if(!byId('filePanel').hidden)byId('toggleFiles').click();
  panel.hidden=false;byId('app').classList.add('terminalOpen');layout();
  toggle.setAttribute('aria-expanded','true');toggle.title=toggle.ariaLabel='터미널 닫기';
  if(current){
   if(current.ended)retry.focus();else current.term?.focus();
   return;
  }
  const s={chat:selected,id:'',pending:'',sending:false,seq:0};current=s;
  status.textContent='연결 중…';retry.hidden=true;interrupt.disabled=true;
  frame.onload=()=>{
   if(current===s&&frame.contentWindow.location.pathname.endsWith('/terminal-frame.html'))
    connect(s).catch(error=>ended(s,error.message));
  };
  frame.src='terminal-frame.html';
 }
 window.hideSharedTerminal=hide;
 window.terminalPanelSync=(role,chat)=>{
  const next=role==='web'?chat:'';
  if(next!==selected)close();
  selected=next;toggle.hidden=role!=='web';toggle.disabled=!next;
 };
 toggle.onclick=()=>{if(panel.hidden)open();else{close();toggle.focus();}};
 retry.onclick=()=>{close();open();};
 interrupt.onclick=()=>{if(current){input(current,'\x03');current.term?.focus();}};
 window.addEventListener('pagehide',close);
 narrow.addEventListener('change',layout);
})();
