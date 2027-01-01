'use strict';
(()=>{
 const $=id=>document.getElementById(id);
 const toggle=$('toggleBrowser'),panel=$('browserPanel'),screen=$('browserScreen'),frame=$('browserFrame'),keyboard=$('browserKeyboard');
 const narrow=matchMedia('(max-width:799px)');
 let openFromLink=new URL(location.href).searchParams.get('browser')==='1';
 const clientKey='shared.browserClient';
 let identity,releaseIdentity;
 function windowClient(){
  if(identity)return identity;
  const saved=sessionStorage.getItem(clientKey);
  function remember(id){sessionStorage.setItem(clientKey,id);return id;}
  const fallback=()=>remember(saved&&performance.getEntriesByType('navigation')[0]?.type!=='navigate'?saved:crypto.randomUUID());
  if(!navigator.locks)return identity=Promise.resolve(fallback());
  // Duplicating a tab copies its sessionStorage. Only one live window may reuse that ID.
  const lifetime=new Promise(resolve=>{releaseIdentity=resolve;});
  identity=new Promise(resolve=>{
   function claim(id){
    navigator.locks.request('shared-browser-window-'+id,{ifAvailable:true},lock=>{
     if(!lock){claim(crypto.randomUUID());return;}
     resolve(remember(id));return lifetime;
    }).catch(()=>resolve(fallback()));
   }
   claim(saved||crypto.randomUUID());
  });
  return identity;
 }
 let retiredTimer;
 let selected='',session=null,report=null,drag=null,selecting=false,resizeTimer,wheel=null;
 function status(text,reconnect=false){
  $('browserStatus').textContent=text;$('browserReconnect').hidden=!reconnect;
  $('browserStatus').parentElement.hidden=!text;
 }
 function size(){return {width:Math.min(2560,Math.max(160,screen.clientWidth)),height:Math.min(2160,Math.max(120,screen.clientHeight))};}
 async function call(s,op,fields={},options={}){
  const stream=op==='watch';
  const response=await fetch('browser',{method:'POST',credentials:'same-origin',headers:{'Content-Type':'application/json',Accept:stream?'text/event-stream':'application/json'},
   body:JSON.stringify({chat:s.chat,client:s.client,connection:s.connection,op,lease:s.lease,tab:s.tab,...fields}),...options});
  if(stream && response.ok && response.headers.get('content-type')?.startsWith('text/event-stream'))return response;
  const r=await response.json().catch(()=>({}));
  if(!response.ok){const e=Error(r.error||connectionMessage);e.status=response.status;throw e;}
  return r;
 }
 function focusBoundary(){
  const covered=(!panel.hidden||!$('filePanel').hidden||!$('terminalPanel').hidden)&&narrow.matches;
  document.querySelector('.thread').inert=covered||$('app').classList.contains('navOpen');
  $('navigation').inert=covered;
 }
 narrow.addEventListener('change',focusBoundary);
 function explainRegion(box){
  const help=$('regionHelp');
  help.parentElement.hidden=!box&&!selecting;
  const message=selecting?'에이전트와 함께 볼 영역을 드래그하세요.':box?'선택한 영역을 에이전트가 다음 화면 확인 때 볼 수 있어요.':'';
  if(help.textContent!==message)help.textContent=message;
 }
 function region(s,box){
  explainRegion(box);
  const mark=$('browserSelection');mark.hidden=!box;
  if(box)Object.assign(layoutFor(mark.id),{left:box.x/s.width*100+'%',top:box.y/s.height*100+'%',width:box.width/s.width*100+'%',height:box.height/s.height*100+'%'});
 }
 function drawTabs(s,r){
  const list=$('browserTabs'),signature=JSON.stringify([r.tab,r.tabs]);
  if(s.list===signature)return;
  s.list=signature;
  const focused=document.activeElement?.closest('#browserTabs button');
  list.replaceChildren(...r.tabs.map((tab,i)=>{
   const holder=document.createElement('div'),button=document.createElement('button'),close=document.createElement('button');
   holder.className='browserTab';
   const label=tab.title || (tab.url==='about:blank'?'새 탭':tab.url);
   button.textContent=label;button.title=label;button.type='button';button.dataset.id=tab.id;
   button.setAttribute('role','tab');button.setAttribute('aria-controls','browserScreen');
   button.setAttribute('aria-selected',String(tab.id===r.tab));button.tabIndex=tab.id===r.tab?0:-1;
   button.onclick=()=>run('select',{target:tab.id});
   button.onkeydown=e=>{
    const keys={ArrowLeft:(i+r.tabs.length-1)%r.tabs.length,ArrowRight:(i+1)%r.tabs.length,Home:0,End:r.tabs.length-1};
    if(Object.hasOwn(keys,e.key)){e.preventDefault();run('select',{target:r.tabs[keys[e.key]].id});}
   };
   close.type='button';close.className='tabClose';close.textContent='×';close.dataset.id=tab.id;
   const closeTab=()=>run('closeTab',{target:tab.id});
   close.title=label+' 닫기';close.setAttribute('aria-label',close.title);close.onclick=closeTab;
   holder.onmousedown=e=>{if(e.button===1)e.preventDefault();};
   holder.onauxclick=e=>{
    if(e.button!==1)return;
    e.preventDefault();closeTab();
   };
   holder.append(button,close);return holder;
  }));
  const picker=$('browserTabPicker');
  picker.replaceChildren(...r.tabs.map((tab,i)=>new Option((i+1)+'. '+(tab.filePath||tab.title||(tab.url==='about:blank'?'새 탭':tab.url)),tab.id)));
  picker.value=r.tab;$('browserTabCount').textContent=r.tabs.length+' ▾';
  picker.setAttribute('aria-label','열린 탭 '+r.tabs.length+'개 중 선택');
  const active=list.querySelector('[aria-selected=true]');
  if(active){
   const tabBox=active.parentElement.getBoundingClientRect(),strip=list.getBoundingClientRect();
   if(tabBox.left<strip.left)list.scrollLeft+=tabBox.left-strip.left;
   else if(tabBox.right>strip.right)list.scrollLeft+=tabBox.right-strip.right;
  }
  if(focused)(focused.className==='tabClose'?list.querySelector('.tabClose[data-id="'+focused.dataset.id+'"]'):active)?.focus({preventScroll:true});
 }
 function address(r){
  const path=r.tabs.find(t=>t.id===r.tab)?.filePath;
  if(path)return path;
  if(r.url==='about:blank')return '';
  // Decode Unicode for display only. Preserve reserved URL delimiters and controls.
  return r.url.replace(/(?:%[8-9a-f][0-9a-f])+/gi,match=>{
   try{return decodeURIComponent(match).replace(/[\p{Cf}\p{Cc}]/gu,encodeURIComponent);}catch{return match;}
  });
 }
 const video=$('browserVideo');
 function setVideo(path,id,owner){
  if(id===video.dataset.fileId)return;
  video.pause();video.hidden=!id;
  if(id){
   video.dataset.fileId=id;video.setAttribute('aria-label',path);
   video.src='media?'+new URLSearchParams({space:owner,id});
  }else{
   delete video.dataset.fileId;video.removeAttribute('src');video.load();
  }
 }
 video.onerror=()=>{
  if(video.dataset.fileId){video.hidden=true;$('browserFileError').hidden=false;}
 };
 function render(s,r){
  const sameTarget=r.tab===s.tab && r.lease===s.lease;
  if(sameTarget && 'cursor' in r && r.revision>=(s.cursorRevision??-1) && r.mode!=='agent'){
   s.cursorRevision=r.revision;
   const c=r.cursor;
   s.cursor=c?'url("data:image/png;base64,'+c.png+'") '+c.x+' '+c.y+', auto':'';
   if(s.overFrame)layoutFor(frame.id).cursor=s.cursor;
  }
  if(r.revision<s.revision){
   if(r.tab===s.tab && r.lease===s.lease && r.image && r.frameId>s.frameId){
    frame.src='data:image/jpeg;base64,'+r.image;frame.hidden=false;$('browserLoading').hidden=!s.changing;s.frameId=r.frameId;
   }
   return;
  }
  s.revision=r.revision;
  if(!sameTarget || r.mode==='agent'){
   s.overFrame=false;s.cursor='';layoutFor(frame.id).cursor='';
  }
  s.mode=r.mode;
  const switched=s.tab!==r.tab;
  Object.assign(s,{tab:r.tab,lease:r.lease,width:r.width,height:r.height});
  if(switched){$('browserDownloads').close();clearManualCopy();frame.hidden=true;s.frameId=0;}
  const active=r.tabs.find(t=>t.id===r.tab);
  if(report)$('reportBar').hidden=active?.fileId!==report.file.id&&s.chat===selected;
  const videoId=r.mode!=='agent'&&active?.fileId&&window.isWorkspaceVideo(active.filePath||active.title)?active.fileId:undefined;
  setVideo(active?.filePath||active?.title,videoId,s.space);
  const fallback=Boolean(active?.fileId&&r.url.endsWith('#image-unavailable')||videoId&&video.error);
  $('browserBlank').hidden=r.url!=='about:blank'||Boolean(active?.title);
  $('browserFileError').hidden=!fallback;
  const original=$('browserOriginal');
  original.hidden=!active?.fileId;
  if(active?.fileId){
   const href='file?'+new URLSearchParams({space:s.space,id:active.fileId});
   for(const link of [original,$('browserFileDownload')]){
    link.href=href;link.download=active.filePath?.split('/').pop()||active.title||'파일';
   }
  }
  s.tabs=r.tabs;drawTabs(s,r);s.address=address(r);s.url=r.url;
  if(document.activeElement!==$('browserURL')||switched)$('browserURL').value=s.address;
  if(r.image){frame.src='data:image/jpeg;base64,'+r.image;frame.hidden=false;}
  if(r.frameId!==undefined)s.frameId=r.frameId;
  $('browserLoading').hidden=(!s.changing&&(!frame.hidden||videoId))||s.displaced;
  const pointer=$('browserPointer');pointer.hidden=!(r.mode==='agent'&&r.pointer);
  if(!pointer.hidden){layoutFor(pointer.id).left=r.pointer.x/s.width*100+'%';layoutFor(pointer.id).top=r.pointer.y/s.height*100+'%';}
  if(r.canBack!==undefined){$('browserBack').disabled=!r.canBack;$('browserForward').disabled=!r.canForward;}
  if(!drag)region(s,r.region);
  $('browserDownload').hidden=!r.downloadCount;
  $('browserDownload').title='다운로드 목록 · '+(r.downloadCount||0)+'개';
  const proposal=r.uploadReview;
  $('attachmentReview').hidden=!proposal;
  if(proposal && s.review!==proposal.requestId){
   $('attachmentOrigin').textContent=proposal.origin;
   $('attachmentName').textContent=proposal.path+' · v'+proposal.version+' · '+proposal.size.toLocaleString()+'바이트';
   const picker=$('attachmentField');
   $('attachmentFields').hidden=proposal.fields<=1;
   picker.replaceChildren(...Array.from({length:Math.min(proposal.fields,100)},(_,i)=>new Option(String(i+1),String(i+1))));
   picker.value=String(proposal.field);
   picker.onchange=()=>{
    if(s===session && s.review===proposal.requestId){
     $('approveAttachment').disabled=true;
     run('upload',{id:proposal.id,field:Number(picker.value)});
    }
   };
   $('approveAttachment').disabled=false;
   const decide=op=>{if(s===session && s.review===proposal.requestId)run(op,{requestId:proposal.requestId});};
   $('approveAttachment').onclick=()=>decide('approveUpload');
   $('declineAttachment').onclick=()=>decide('declineUpload');
  }
  s.review=proposal?.requestId;
 }
 function fail(s,e){
  if(s!==session)return;
  const lost=[401,403,404,409].includes(e.status);
  if(lost){clearManualCopy();s.displaced=true;setVideo();frame.hidden=true;s.controller?.abort();}
  if(report)$('reportBar').hidden=false;
  $('browserLoading').hidden=true;status(e.message||connectionMessage,lost||Boolean(report));
 }
 async function watch(s){
  if(s.controller||s!==session||s.paused||s.displaced||!s.lease)return;
  const controller=new AbortController();s.controller=controller;
  try{
   while(s===session&&!s.paused&&!s.displaced&&!controller.signal.aborted){
    const response=await call(s,'watch',{after:s.after,frameId:s.frameId},{signal:controller.signal});
    const display=r=>{
     if(s!==session||controller.signal.aborted)return;
     if(r.error)throw Object.assign(Error(r.error),{status:r.status});
     s.after=r.after;render(s,r);
    };
    if(!(response instanceof Response)){display(response);continue;}
    const reader=response.body.getReader(),decoder=new TextDecoder();
    let pending='';
    try{
     while(!controller.signal.aborted){
      const {value,done}=await reader.read();
      if(done)break;
      pending+=decoder.decode(value,{stream:true});
      let end;
      while((end=pending.indexOf('\n\n'))!==-1){
       const event=pending.slice(0,end);pending=pending.slice(end+2);
       if(event.startsWith('data:'))display(JSON.parse(event.slice(5)));
      }
     }
    }finally{await reader.cancel().catch(()=>{});}
   }
  }catch(e){if(!controller.signal.aborted)fail(s,e);}
  finally{
   if(s.controller===controller)s.controller=null;
   if(s===session&&!s.paused&&!s.displaced)setTimeout(()=>watch(s),300);
  }
 }
 function run(op,fields={}){
  const s=session;if(!s)return Promise.resolve();
  const tab=s.tab,lease=s.lease;
  const input=['down','pointerMove','up','scroll','text','key'].includes(op);
  const event=input?{op,...fields}:null;
  const cost=input?(fields.text?.length||0)*6+96:0;
  const pending=s.pendingInputs;
  if(input && pending && pending.tab===tab && pending.lease===lease && pending.events.length<32 && pending.size+cost<46000){
   const last=pending.events.at(-1);
   if(op==='scroll' && last.op==='scroll' && last.x===event.x && last.y===event.y &&
       Math.sign(last.dy)===Math.sign(event.dy) && Math.abs(last.dy+event.dy)<=3000)last.dy+=event.dy;
   else pending.events.push(event);
   pending.size+=cost;return pending.result;
  }
  const batch=input?{tab,lease,events:[event],size:cost}:null;
  s.pendingInputs=batch;
  const task=async()=>{
   if(batch && s.pendingInputs===batch)s.pendingInputs=null;
   if(s!==session||s.paused||s.displaced)return;
   // Explicit tab targets survive a queued viewport resize. Coordinate inputs stay bound to their observed tab and lease.
   const fileOperation=['upload','download','approveUpload','declineUpload'].includes(op);
   if(fileOperation){
    // File and review IDs survive layout changes. Never retarget another tab.
    if(tab!==s.tab || (fields.requestId && fields.requestId!==s.review)){
     status('탭이나 첨부 요청이 바뀌었습니다. 다시 확인하세요.');return;
    }
   }else if(!['open','resume','resize','openFile','select','closeTab','new'].includes(op)&&(tab!==s.tab||lease!==s.lease))return;
   if(['select','closeTab'].includes(op)&&!s.tabs?.some(t=>t.id===fields.target))return;
   try{
    if(op==='hover'){
     if(!s.changing && !drag && !selecting && s.mode!=='agent')await call(s,op,fields);
     return;
    }
    if(op==='open'||op==='resume'){
     s.client=await windowClient();
     if(s!==session||s.paused)return;
    }
    s.changing=['select','new','openFile','navigate','reload','back','forward'].includes(op);
    if(s.changing)$('browserLoading').hidden=false;
    const r=batch && batch.events.length>1?await call(s,'inputs',{events:batch.events}):await call(s,op,fields);
    if(s!==session){if(['open','resume'].includes(op))call({...s,lease:r.lease},'release',{}, {keepalive:true}).catch(()=>{});return;}
    s.changing=false;render(s,r);status(r.path?'저장됨 · '+r.path:r.attached?'첨부됨 · '+r.attached:'');watch(s);
    if(r.path)window.refreshBrowserFiles?.(s.space);
    if(r.retiredFile){
     const notice=$('browserRetired');notice.hidden=false;clearTimeout(retiredTimer);
     retiredTimer=setTimeout(()=>{notice.hidden=true;},3500);
    }
    if(op==='copySelection' && s.tab===tab && s.lease===lease){
     if(!r.text)status('먼저 복사할 텍스트를 선택하세요.');
     return r.text;
    }
   }catch(e){if(op!=='hover'){
    s.changing=false;
    if(['download','upload','approveUpload','declineUpload'].includes(op))status(e.message);
    else fail(s,e);
   }}
  };
  const result=s.queue.then(task,task);if(batch)batch.result=result;
  s.queue=result.then(()=>{});return result;
 }
 function close(remember=false){
  clearReport();
  setVideo();
  const s=session;session=null;s?.controller?.abort();clearTimeout(resizeTimer);drag=null;wheel=null;selecting=false;
  $('browserRegion').setAttribute('aria-pressed','false');$('browserSelection').hidden=true;
  panel.hidden=true;toggle.setAttribute('aria-expanded','false');toggle.title=toggle.ariaLabel='브라우저 열기';
  explainRegion(null);$('browserLoading').hidden=true;
  $('app').classList.remove('browserOpen');window.updateFilePanelLayout?.();focusBoundary();frame.removeAttribute('src');frame.hidden=true;
  clearManualCopy();layoutFor(frame.id).cursor='';
  keyboard.value='';$('browserURL').value='';$('browserPointer').hidden=true;status('');
  $('browserDownloads').close();
  $('attachmentReview').hidden=true;
  if(!remember)sessionStorage.removeItem('shared.openBrowser');
  $('browserRetired').hidden=true;clearTimeout(retiredTimer);
  if(s?.lease){
   const payload={op:'release',client:s.client,chat:s.chat,connection:s.connection,lease:s.lease};
   if(remember && navigator.sendBeacon?.('browser',new Blob([JSON.stringify(payload)],{type:'application/json'})))return;
   call(s,'release',{}, {keepalive:true}).catch(()=>{});
  }
 }
 window.closeSharedBrowser=()=>close();
 function open(op='open',keepFiles=false,target=selected,owner=space){
  if(!target)return;
  window.hideSharedTerminal?.();
  if(!keepFiles&&!$('filePanel').hidden)$('toggleFiles').click();
  session={chat:target,space:owner,connection:crypto.randomUUID(),queue:Promise.resolve(),revision:-1,after:-1,frameId:0};
  if(target===selected)sessionStorage.setItem('shared.openBrowser',selected);
  $('browserBlank').hidden=true;$('browserFileError').hidden=true;$('browserOriginal').hidden=true;
  panel.hidden=false;toggle.title=toggle.ariaLabel='브라우저 닫기';toggle.setAttribute('aria-expanded','true');
  $('browserLoading').hidden=false;$('app').classList.add('browserOpen');window.updateFilePanelLayout?.();focusBoundary();status('연결 중…');return run(op,size());
 }
 window.openBrowserFile=async(chat,id,{fromChat=false}={})=>{
  if(!chat||chat!==selected)return false;
  if(session&&(session.displaced||session.chat!==chat))close();
  return openDocument(chat,space,id,fromChat);
 };
 async function openDocument(chat,owner,id,fromChat=false){
  const opening=session?session.queue:open('open',true,chat,owner),s=session;
  if(!fromChat&&matchMedia('(max-width:1099px)').matches&&!$('filePanel').hidden)$('toggleFiles').click();
  await opening;
  if(s!==session||s.chat!==chat)return true;
  if(s.lease&&!s.displaced){await run('openFile',{id});if(!s.displaced&&s===session)$('browserTabs').querySelector('[aria-selected=true]')?.focus();}
  return true;
 }
 function clearReport(){
  if(!report)return;
  report=null;
  $('reportBar').hidden=true;
  panel.classList.remove('localReport');
  $('phoneReport').hidden=true;
  $('phoneReport').removeAttribute('src');
 }
 window.openScheduledReport=entry=>{
  // Never select a hidden run as the conversation. Use its browser only when
  // there is no selected conversation in the report's workspace.
  const target=entry.space===space&&selected?selected:entry.chat;
  if(session&&(session.displaced||session.chat!==target))close();
  const {file}=entry;
  report={...entry,sourceChat:chat};
  $('reportBar').hidden=false;
  $('reportTitle').textContent=[entry.workspace,file.path,'v'+file.version].filter(Boolean).join(' · ');
  $('reportTitle').title=$('reportTitle').textContent;
  const download=$('reportDownload');
  download.hidden=role==='web';
  if(role==='web'){
   return openDocument(target,entry.space,file.id);
  }
  // A paired device cannot access the owner's Chrome profile.
  if(!$('filePanel').hidden)$('toggleFiles').click();
  const params=new URLSearchParams({space:entry.space,id:file.id});
  download.href='file?'+params;download.download=file.path.split('/').pop();
  params.set('turn',entry.turn);
  panel.classList.add('localReport');panel.hidden=false;
  $('app').classList.add('browserOpen');
  $('phoneReport').hidden=false;$('phoneReport').src='report?'+params;
  focusBoundary();$('reportBack').focus();
 };
 window.backFromReport=()=>{
  if(!report)return false;
  const {back}=report;
  close();back();return true;
 };
 $('reportBack').onclick=window.backFromReport;
 window.browserPanelSync=(role,chat)=>{
  window.terminalPanelSync?.(role,chat);
  if(report&&(!role||report.sourceChat!==chat||!catalog?.spaces.some(s=>s.id===report.space)))close();
  const next=role==='web'?chat:'';
  const changed=next!==selected,restore=next&&sessionStorage.getItem('shared.openBrowser')===next;
  const reopen=!!session&&changed;
  if(changed&&session)close();
  selected=next;toggle.hidden=role!=='web';toggle.disabled=!selected;
  if(!session&&next&&(reopen||restore||openFromLink)){
   const fromLink=openFromLink;openFromLink=false;
   if(fromLink){const url=new URL(location.href);url.searchParams.delete('browser');history.replaceState(history.state,'',url);}
   open(reopen||fromLink?'open':'resume');
  }
  if(!role)sessionStorage.removeItem('shared.openBrowser');
 };
 toggle.onclick=()=>session?close():open();
 $('browserReturn').onclick=()=>{
  if(!$('filePanel').hidden)$('toggleFiles').click();
  close();toggle.focus();
 };
 $('browserReconnect').onclick=()=>{
  const retry=report;
  close();
  if(retry)window.openScheduledReport(retry);else open();
 };
 const resize=new ResizeObserver(()=>{
  clearTimeout(resizeTimer);resizeTimer=setTimeout(()=>{
   const s=session;if(!s?.lease)return;const v=size();
   if(s.width!==v.width||s.height!==v.height)run('resize',v);
  },100);
 });resize.observe(screen);
 $('browserTabPicker').onchange=e=>run('select',{target:e.target.value});
 $('browserNew').onclick=()=>run('new').then(()=>{$('browserURL').focus();$('browserURL').select();});
 for(const [id,op] of [['browserBack','back'],['browserForward','forward'],['browserReload','reload']])$(id).onclick=()=>run(op);
 window.canAttachToBrowser=chat=>session && session.chat===chat && !session.displaced &&
  session.tabs?.some(t=>t.id===session.tab && !t.fileId && t.url.startsWith('https://'));
 window.attachToBrowser=async(chat,id,field)=>{
  if(!window.canAttachToBrowser(chat))throw Error('대상 브라우저 탭을 먼저 여세요.');
  if(narrow.matches&&!$('filePanel').hidden)$('toggleFiles').click();
  await run('upload',{id,field});
 };
 $('browserDownload').onclick=async()=>{
  const s=session,tab=s.tab,dialog=$('browserDownloads'),rows=$('downloadRows');
  let signature='';
  rows.textContent='목록을 불러오는 중…';
  dialog.showModal();
  const active=()=>dialog.open && s===session && s.tab===tab;
  async function refresh(){
   if(!active())return;
   try{
    const {downloads}=await call(s,'downloads');
    if(!active())return;
    const key=JSON.stringify(downloads);
    if(key!==signature){
     signature=key;
     rows.replaceChildren(...downloads.map((item,i)=>{
      const button=document.createElement('button');
      button.type='button';button.disabled=item.state!=='ready';
      const label=item.state==='pending'?'받는 중':item.state==='failed'?'실패':item.size.toLocaleString()+'바이트 · 저장';
      button.textContent=(i+1)+'. '+item.name+' · '+label;
      button.onclick=()=>{if(active()){dialog.close();run('download',{downloadId:item.id});}};
      return button;
     }));
    }
    if(downloads.some(item=>item.state==='pending'))setTimeout(refresh,700);
   }catch(e){if(active())rows.textContent=e.message;}
  }
  await refresh();
 };
 $('browserNav').onsubmit=e=>{
  e.preventDefault();const value=$('browserURL').value.trim();if(!value)return;
  if(value===session?.address){$('browserURL').blur();return;}
  const url=/^[a-z][\w+.-]*:\/\//i.test(value)?value:(!/\s/.test(value)&&value.includes('.')?'https://'+value:'https://www.google.com/search?q='+encodeURIComponent(value));
  $('browserURL').blur();run('navigate',{url});
 };
 $('browserRegion').onclick=()=>{selecting=!selecting;$('browserRegion').setAttribute('aria-pressed',String(selecting));explainRegion(!$('browserSelection').hidden);};
 $('browserClear').onclick=()=>{
  selecting=false;$('browserRegion').setAttribute('aria-pressed','false');run('region',{clip:null});
 };
 function point(e){const b=screen.getBoundingClientRect(),s=session;return {x:Math.max(0,Math.min(s.width-1,Math.floor((e.clientX-b.left)*s.width/b.width))),y:Math.max(0,Math.min(s.height-1,Math.floor((e.clientY-b.top)*s.height/b.height)))};}
 function box(a,b){return {x:Math.min(a.x,b.x),y:Math.min(a.y,b.y),width:Math.abs(a.x-b.x)+1,height:Math.abs(a.y-b.y)+1};}
 // Keep at most one hover request in flight and one latest position. Clicks and drags use the input queue directly.
 let hoverPending=null,hoverTimer,hoverBusy=false;
 function queueHover(fields){
  const s=session;
  hoverPending={s,tab:s.tab,lease:s.lease,fields};
  if(!hoverTimer&&!hoverBusy)hoverTimer=setTimeout(flushHover,45);
 }
 async function flushHover(){
  hoverTimer=null;
  const next=hoverPending;hoverPending=null;
  if(!next||session!==next.s||session.tab!==next.tab||session.lease!==next.lease||drag||selecting)return;
  hoverBusy=true;
  try{await run('hover',next.fields);}finally{
   hoverBusy=false;
   if(hoverPending)hoverTimer=setTimeout(flushHover,45);
  }
 }
 frame.onpointerleave=e=>{
  if(e.pointerType==='touch'||drag||!session?.overFrame)return;
  session.overFrame=false;layoutFor(frame.id).cursor='';queueHover({});
 };
 let motion=null,moving=false;
 async function sendMotion(){
  if(moving)return;
  moving=true;
  try{
   while(motion){const next=motion;motion=null;if(next.drag===drag)await run('pointerMove',next.point);}
  }finally{moving=false;}
 }
 screen.onauxclick=e=>{if(e.button===1 && !e.target.closest('button,a'))e.preventDefault();};
 screen.onpointerdown=e=>{
  if(e.target.closest('a,button,video')||!e.isPrimary||!(e.button===0||e.button===1&&!selecting)||!session?.tab||session.displaced||!$('browserLoading').hidden)return;
  e.preventDefault();hoverPending=null;drag=point(e);screen.setPointerCapture(e.pointerId);
  keyboard.focus({preventScroll:true});run(selecting?'take':'down',e.button===1?{...drag,button:'middle'}:drag);
 };
 screen.onpointermove=e=>{
  if(!session?.tab||session.paused||session.displaced)return;
  if(!drag){
   if(e.isPrimary && !e.buttons && e.pointerType!=='touch' && e.target===frame && !selecting && !session.changing && session.mode!=='agent'){
    if(!session.overFrame)layoutFor(frame.id).cursor=session.cursor||'';
    session.overFrame=true;queueHover(point(e));
   }
   return;
  }
  if(selecting)region(session,box(drag,point(e)));
  else {motion={drag,point:point(e)};sendMotion();}
 };
 screen.onpointercancel=()=>{if(drag&&!selecting)run('up',{...drag,cancel:true});drag=null;motion=null;};
 screen.onpointerup=e=>{
  if(!drag||!session)return;const from=drag,to=point(e);drag=null;motion=null;
  if(selecting){selecting=false;$('browserRegion').setAttribute('aria-pressed','false');run('region',{clip:box(from,to)});}
  else run('up',to);
 };
 screen.addEventListener('wheel',e=>{
  if(!session?.tab||e.target===video)return;e.preventDefault();
  const dy=e.deltaY*(e.deltaMode===1?16:e.deltaMode===2?screen.clientHeight:1);
  if(wheel){wheel.dy+=dy;return;}
  const pending=wheel={...point(e),dy};const s=session,tab=s.tab;
  requestAnimationFrame(()=>{if(wheel!==pending)return;wheel=null;if(session===s&&s.tab===tab)run('scroll',{...pending,dy:Math.max(-3000,Math.min(3000,pending.dy))});});
 },{passive:false});
 function clearManualCopy(){
  const dialog=$('browserCopyDialog');
  if(dialog.open)dialog.close();
  $('browserCopyText').value='';
 }
 $('browserCopyDialog').onclose=()=>{$('browserCopyText').value='';};
 async function copySelection(){
  const s=session;if(!s?.tab||s.displaced||s.paused)return;
  const tab=s.tab,lease=s.lease;
  const current=()=>s===session&&!s.displaced&&!s.paused&&tab===s.tab&&lease===s.lease;
  const result=run('copySelection');
  try{
   if(window.ClipboardItem && navigator.clipboard?.write){
    // Start the OS write during the click or key gesture, before the server replies.
    const blob=result.then(text=>{
     if(!text||!current())throw Error();
     return new Blob([text],{type:'text/plain'});
    });
    blob.catch(()=>{}); // Permission can be rejected before the browser consumes the item.
    await navigator.clipboard.write([new ClipboardItem({'text/plain':blob})]);
   }else{
    const text=await result;if(!text||!current())return;
    await navigator.clipboard.writeText(text);
   }
   if(current())status('선택한 텍스트를 복사했습니다.');
  }catch{
   const text=await result;if(!text||!current())return;
   const field=$('browserCopyText');field.value=text;
   const dialog=$('browserCopyDialog');if(!dialog.open)dialog.showModal();
   field.focus();field.select();
  }
 }
 $('browserCopy').onclick=copySelection;
 function commitText(){const text=keyboard.value;keyboard.value='';if(text)run('text',{text});}
 // Soft keyboards can send edit intentions without a usable keydown, even when the relay is empty.
 const editKeys=new Map([['deleteContentBackward','Backspace'],['deleteContentForward','Delete'],
  ['insertLineBreak','Enter'],['insertParagraph','Enter']]);
 keyboard.onbeforeinput=e=>{
  const key=editKeys.get(e.inputType);
  if(!key||e.isComposing)return;
  if(e.cancelable)e.preventDefault();
  run('key',{key});
 };
 keyboard.oninput=e=>{
  if(e.isComposing)return;
  if(editKeys.has(e.inputType)){keyboard.value='';return;}
  commitText();
 };
 keyboard.addEventListener('compositionend',()=>queueMicrotask(commitText));
 keyboard.onkeydown=e=>{
  if(e.isComposing||e.keyCode===229||['Meta','Shift','Alt','Control'].includes(e.key))return;
  if(e.ctrlKey||e.metaKey){
   const k=e.key.toLowerCase(),s=session;
   if(s?.tab&&!e.altKey&&!e.shiftKey&&['t','w','l','r'].includes(k)){
    e.preventDefault();
    if(k==='l'){$('browserURL').focus();$('browserURL').select();}
    if(k==='t')$('browserNew').click();
    if(k==='w')run('closeTab',{target:s.tab});
    if(k==='r')run('reload');
    return;
   }
   if(s?.tabs?.length&&k==='tab'){
    e.preventDefault();
    const index=s.tabs.findIndex(tab=>tab.id===s.tab);
    run('select',{target:s.tabs[(index+(e.shiftKey?-1:1)+s.tabs.length)%s.tabs.length].id});return;
   }
  }
  if((e.ctrlKey||e.metaKey)&&!e.altKey&&!e.shiftKey&&e.key.toLowerCase()==='c'){
   e.preventDefault();if(!e.repeat)copySelection();return;
  }
  if(e.key.length===1&&(!e.metaKey&&!e.ctrlKey&&!e.altKey||((e.metaKey||e.ctrlKey)&&e.key.toLowerCase()==='v')))return;
  if(!/^(Enter|Backspace|Tab|Escape|Delete|Home|End|Arrow(Up|Down|Left|Right)|Page(Up|Down)|[a-zA-Z0-9])$/.test(e.key))return;
  e.preventDefault();
  run('key',{key:(e.ctrlKey||e.metaKey?'Control+':'')+(e.shiftKey?'Shift+':'')+(e.altKey?'Alt+':'')+e.key});
 };
 function pause(){
  const s=session;if(!s||s.paused)return;
  s.paused=true;video.pause();s.controller?.abort();
  s.queue=s.queue.then(()=>s===session&&s.lease?call(s,'park').catch(()=>{}):undefined);
 }
 function resume(){
  const s=session;if(!s?.paused)return;
  s.paused=false;s.revision=-1;s.cursorRevision=-1;s.after=-1;s.frameId=0;
  if(!s.displaced)run('resume',size());
 }
 document.addEventListener('visibilitychange',()=>document.hidden?pause():resume());
 window.addEventListener('pagehide',e=>{
  if(e.persisted)pause();else close(true);
  releaseIdentity?.();identity=null;releaseIdentity=null;
 });
 window.addEventListener('pageshow',e=>{if(e.persisted&&!document.hidden)resume();});
})();
