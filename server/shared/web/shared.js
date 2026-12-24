'use strict';
const el=id=>document.getElementById(id);
const layoutRules=new Map();
function layoutFor(id){
 if(!layoutRules.has(id)){
  const sheet=document.querySelector('link[href="browser.css"]').sheet;
  const index=sheet.insertRule('#'+CSS.escape(id)+' {}',sheet.cssRules.length);
  layoutRules.set(id,sheet.cssRules[index].style);
 }
 return layoutRules.get(id);
}
const query=new URLSearchParams(location.search);
const phoneApp=query.get('client')==='android84';
const quickComposer=phoneApp&&query.get('entryMode')==='compose';
document.documentElement.classList.toggle('quickComposer',quickComposer);
const nativeSettings=phoneApp||query.get('client')==='android33';
const phoneSelections=new Map(),phoneCalls=new Map();
let phonePort;
window.addEventListener('message',event=>{
 if(!phoneApp||event.data!=='android-agent-settings'||!event.ports[0]||event.source!==null&&event.source!==window)return;
 phonePort?.close();phonePort=event.ports[0];
 phonePort.onmessage=({data})=>{
  const reply=JSON.parse(data),call=phoneCalls.get(reply.id);
  if(call){phoneCalls.delete(reply.id);clearTimeout(call.timer);if(reply.error)call.reject(Error(reply.error));else call.resolve(reply.result);}
 };
});
function phoneSetting(action,fields={}){
 if(!phonePort)return Promise.reject(Error('휴대폰 설정을 준비하고 있습니다. 다시 시도하세요.'));
 return new Promise((resolve,reject)=>{
  const id=crypto.randomUUID(),timer=setTimeout(()=>{phoneCalls.delete(id);reject(Error('휴대폰 응답을 기다리는 시간이 초과되었습니다.'));},action==='pick_folder'?600000:60000);
  phoneCalls.set(id,{resolve,reject,timer});phonePort.postMessage(JSON.stringify({id,action,fields}));
 });
}
const nativeUrl=(page,id)=>'native-settings?'+new URLSearchParams({page,space:id});
if(query.has('login')){
 el('loginMessage').textContent=query.get('login')==='unavailable'?'GitHub에 연결할 수 없습니다. 잠시 후 다시 시도해 주세요.':'이 서비스의 소유자 계정으로 다시 로그인해 주세요.';
 query.delete('login');
}
if(location.hash||location.search.includes('login='))history.replaceState(null,'',location.pathname+(query.size?'?'+query:''));
const labels={queued:'접수됨',phone_request:'휴대폰 응답 대기 중',notified:'휴대폰에서 확인해 주세요',approval:'휴대폰에서 승인 또는 답변 필요',running:'작업 중',unknown:'실행 결과 확인 필요',failed:'실패',cancelled:'취소됨',expired:'요청 만료',completed:'완료',record:'가져온 기록',unresolved:'결과 미상 · 사용자 확인'};
let noticeId=new URLSearchParams(location.search).get('request');
const active=new Set(['queued','phone_request','notified','approval','running','unknown']);
let role='',space=new URLSearchParams(location.search).get('space')||'',chat='',pending=null,rows=new Map(),busy=false;
let focusChat=new URLSearchParams(location.search).get('chat');
const uploading=new Map(),uploadMessages=new Map();
const keyFor=(id,kind)=>'shared.'+role+'.'+id+'.'+kind;
const connectionMessage='서버에 연결할 수 없어요. 잠시 후 다시 시도해 주세요.';
let signedOut=false,refreshTimer,failures=0,refreshQueued=false;
function showLogin(){
 window.browserPanelSync?.('', '');
 if(phoneApp){
  el('login').querySelector('h1').textContent='휴대폰 연결';
  const link=el('login').querySelector('a');link.href='reconnect-device';link.textContent='휴대폰 다시 연결';
  el('loginMessage').textContent='웹 설정에서 6자리 연결 코드를 발급해 주세요.';
 }
 signedOut=true;role='';clearTimeout(refreshTimer);
 for(const dialog of document.querySelectorAll('dialog[open]'))dialog.close();
 el('app').hidden=true;el('settings').hidden=true;el('login').hidden=false;el('status').textContent='';
}
async function request(url,options){
 let response;
 try{response=await fetch(url,options);}catch{throw Error(connectionMessage);}
 if(response.ok)return response;
 if(response.status===401)showLogin();
 if(response.status===507)throw Error('서버 저장 공간이 부족합니다.');
 if(response.status>=500)throw Error(connectionMessage);
 const data=await response.json().catch(()=>null);
 throw Error(data?.error||(response.status===413?'파일 크기 제한을 초과했습니다.':'요청을 처리할 수 없어요. 다시 시도해 주세요.'));
}
async function readJson(response){
 try{return await response.json();}catch{throw Error(connectionMessage);}
}
async function api(action,fields={}){
 if(phoneApp&&role==='phone'&&(action.startsWith('credential_')||action==='remove_space'))return phoneSetting(action,fields);
 const options={method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({action,...fields})};
 // A stalled status poll must release the refresh loop so subsequent polls can reconnect.
 const controller=['bootstrap','list','read','execution_log'].includes(action)?new AbortController():null;
 let timeout;
 if(controller){options.signal=controller.signal;timeout=setTimeout(()=>controller.abort(),12000);}
 try{return await readJson(await request(action.startsWith('credential_')?'credentials':'api',options));}
 finally{clearTimeout(timeout);}
}
const expandedSpaces=new Set();
const chatPageSize=10;
const chatLimits=new Map();
let activeSpace='',creatingChat=false,catalog=null;
const mobile=matchMedia('(max-width:700px)');
const navToggle=el('toggleNav');
let navCollapsed=localStorage.getItem('shared.navCollapsed')==='1';
function setNavCollapsed(collapsed){
 navCollapsed=collapsed;
 localStorage.setItem('shared.navCollapsed',collapsed?'1':'0');
 navigation(false);
}
function navigation(open){
 const drawer=mobile.matches&&open;
 const collapsed=!mobile.matches&&navCollapsed;
 const app=el('app');
 const changed=app.classList.contains('navCollapsed')!==collapsed;
 const inSidebar=!mobile.matches&&!collapsed;
 const header=app.querySelector(inSidebar?'#navigation .brand':'.threadhead');
 const restoreFocus=document.activeElement===navToggle&&navToggle.parentElement!==header;
 if(navToggle.parentElement!==header){
  if(inSidebar)header.append(navToggle);else header.prepend(navToggle);
 }
 app.classList.toggle('navCollapsed',collapsed);
 app.classList.toggle('navOpen',drawer);
 navToggle.setAttribute('aria-expanded',String(mobile.matches?drawer:!collapsed));
 navToggle.title=mobile.matches?'대화 목록 열기':collapsed?'왼쪽 패널 펼치기':'왼쪽 패널 접기';
 navToggle.setAttribute('aria-label',navToggle.title);
 document.querySelector('.thread').inert=drawer||el('navigation').inert;
 el('navShade').hidden=!drawer;
 if(drawer)el('navClose').focus();
 else if(restoreFocus)navToggle.focus({preventScroll:true});
 if(changed)window.updateFilePanelLayout?.();
}
el('navShade').onclick=()=>el('navClose').click();
navToggle.onclick=()=>mobile.matches?navigation(true):setNavCollapsed(!navCollapsed);
el('navClose').onclick=()=>{navigation(false);navToggle.focus();};
mobile.addEventListener('change',()=>navigation(false));
navigation(false);
document.addEventListener('keydown',event=>{if(event.key==='Escape'&&!document.querySelector('dialog[open]')&&!event.defaultPrevented&&el('app').classList.contains('navOpen'))el('navClose').click();});
const actionMenu=el('fileMenu');
let menuReturn=null;
function dismissMenu(restore=true){
 actionMenu.hidden=true;
 if(restore&&menuReturn?.isConnected)menuReturn.focus({preventScroll:true});
 menuReturn=null;
}
function openMenu(anchor,label,x,y,actions){
 actionMenu.replaceChildren();actionMenu.setAttribute('aria-label',label);menuReturn=anchor;
 for(const [name,run,group] of actions){
  const option=document.createElement('button');option.setAttribute('role','menuitem');option.textContent=name;
  if(group)option.classList.add(group);
  option.onclick=async()=>{dismissMenu();try{await run();}catch(error){el('status').textContent=error.message;}};
  actionMenu.append(option);
 }
 actionMenu.hidden=false;
 layoutFor(actionMenu.id).left=Math.max(8,Math.min(x,innerWidth-actionMenu.offsetWidth-8))+'px';
 layoutFor(actionMenu.id).top=Math.max(8,Math.min(y,innerHeight-actionMenu.offsetHeight-8))+'px';
 actionMenu.firstElementChild.focus();
}
actionMenu.onkeydown=e=>{
 const buttons=Array.from(actionMenu.children),i=buttons.indexOf(document.activeElement);
 if(e.key==='Escape'||e.key==='Tab'){
  if(e.key==='Escape'){e.preventDefault();e.stopPropagation();}dismissMenu();return;
 }
 const index={ArrowDown:(i+1)%buttons.length,ArrowUp:(i+buttons.length-1)%buttons.length,Home:0,End:buttons.length-1}[e.key];
 if(index!==undefined){e.preventDefault();buttons[index].focus();}
};
document.addEventListener('pointerdown',e=>{if(menuReturn&&!actionMenu.contains(e.target))dismissMenu(false);});
document.addEventListener('keydown',e=>{
 if(menuReturn&&actionMenu.hidden&&(e.key==='Escape'||e.key==='Tab'))dismissMenu(false);
});
window.addEventListener('resize',()=>dismissMenu(false));
function navigationMenu(e){
 const button=e.target.closest('button[data-space],button[data-id]');
 if(!button||e.type==='keydown'&&e.key!=='ContextMenu'&&!(e.shiftKey&&e.key==='F10'))return;
 e.preventDefault();
 const box=button.getBoundingClientRect(),isSpace=Boolean(button.dataset.space);
 if(isSpace&&role!=='web'&&!phoneApp)return;
 const actions=isSpace?[['예약 작업',()=>window.schedules.open(button.dataset.space)],['작업 공간 삭제',()=>deleteSpace(button.dataset.space,button.title)]]
                    :[['대화 삭제',()=>deleteChat(button.dataset.id,button.title,el('status'))]];
 openMenu(button,button.title+' 작업',e.clientX||box.left,e.clientY||box.bottom,actions);
}
el('spaceList').oncontextmenu=navigationMenu;
el('spaceList').onkeydown=navigationMenu;
function renderNavigation(spaces,chats,focusId){
 const list=el('spaceList');
 const signature=JSON.stringify([spaces.map(s=>[s.id,s.title]),chats.map(c=>[c.id,c.space,c.title,c.state,c.lastResponseAt!=null]),space,chat,[...expandedSpaces],[...chatLimits]]);
 if(list.dataset.items===signature)return;
 const focused=list.contains(document.activeElement)?document.activeElement:null;
 const fragment=document.createDocumentFragment();
 for(const item of spaces){
  const entry=el('spaceRow').content.firstElementChild.cloneNode(true);
  const button=entry.querySelector('button'),current=item.id===space;
  button.dataset.space=item.id;if(role==='web'||phoneApp)button.setAttribute('aria-haspopup','menu');
  button.title=item.title;
  button.querySelector('span').textContent=item.title;
  button.setAttribute('aria-current',String(current));
  const opened=expandedSpaces.has(item.id);
  button.setAttribute('aria-expanded',String(opened));
  button.onclick=()=>{
   if(opened)expandedSpaces.delete(item.id);else expandedSpaces.add(item.id);
   renderNavigation(spaces,chats);
  };
  {
   const conversations=document.createElement('ul');
   conversations.className='chatList';conversations.id=current?'chatList':'chats-'+item.id;
   conversations.hidden=!opened;
   conversations.setAttribute('aria-label',item.title+' 대화 목록');
   button.setAttribute('aria-controls',conversations.id);
   const children=chats.filter(c=>c.space===item.id);
   if(!opened){
    const running=children.filter(c=>c.state==='running').length;
    if(running){
     const badge=document.createElement('small');
     badge.className='spaceRunning';
     badge.textContent=running===1?'작업 중':'작업 중 '+running+'개';
     button.querySelector('.chevron').before(badge);
    }
   }
   const limit=chatLimits.get(item.id)||chatPageSize;
   const selected=children.find(c=>c.id===chat);
   let visible=children.slice(0,limit);
   if(selected&&selected.lastResponseAt==null){
    visible=[selected,...children.filter(c=>c!==selected).slice(0,limit-1)];
   }else if(selected&&!visible.includes(selected)){
    visible[limit-1]=selected;
   }
   for(const c of visible){
    const row=document.createElement('li'),link=document.createElement('button'),title=document.createElement('span');
    link.dataset.id=c.id;link.title=c.title;link.setAttribute('aria-current',String(chat===c.id));
    title.textContent=c.title;link.append(title);
    if(active.has(c.state)){
     const status=document.createElement('small');status.textContent=labels[c.state];link.append(status);
    }
    link.onclick=()=>{noticeId=null;space=item.id;choose(c.id);showCatalog(catalog);draw(false);navigation(false);refresh();if(mobile.matches)el('toggleNav').focus();};
    link.setAttribute('aria-haspopup','menu');row.append(link);conversations.append(row);
   }
   const remaining=children.length-visible.length;
   if(remaining>0){
    const row=document.createElement('li'),more=document.createElement('button');
    more.type='button';more.dataset.more=item.id;more.className='moreChats';
    more.textContent='이전 대화 더보기 · '+remaining+'개 남음';
    more.setAttribute('aria-controls',conversations.id);
    more.onclick=()=>{
     chatLimits.set(item.id,limit+chatPageSize);
     const visibleIds=new Set(visible.map(c=>c.id));
     const firstNew=children.find(c=>!visibleIds.has(c.id));
     renderNavigation(spaces,chats,firstNew.id);
    };
    row.append(more);conversations.append(row);
   }
   if(!children.length){
    const empty=document.createElement('li');empty.className='noChats';const create=document.createElement('button');create.textContent='첫 대화 만들기';
    create.onclick=async()=>{try{await newChat(item.id);navigation(false);await refresh();}catch(error){el('status').textContent=error.message;}};
    empty.append(create);conversations.append(empty);
   }
   entry.append(conversations);
  }
  fragment.append(entry);
 }
 list.replaceChildren(fragment);list.dataset.items=signature;
 if(focusId){
  list.querySelector('button[data-id="'+CSS.escape(focusId)+'"]')?.focus();
 }else if(focused){
  const key=['id','space','more'].find(k=>focused.dataset[k]);
  const replacement=key&&Array.from(list.querySelectorAll('button')).find(b=>b.dataset[key]===focused.dataset[key]);
  (replacement||list.querySelector('.spaceRow[aria-current=true]')||el('addSpace')).focus({preventScroll:true});
 }
}
el('settings').onclick=()=>{
 el('preferences').showModal();
 if(role==='web')refreshAccount();
 if(role==='phone'&&phoneApp){
  el('accountState').textContent='확인 중';
  phoneSetting('phone_account').then(r=>{el('accountState').textContent=r.connected?'연결됨':'미연결';el('accountState').classList.toggle('connected',r.connected);}).catch(()=>{el('accountState').textContent='확인 실패';});
  const owner=space;if(owner)phoneSetting('phone_model_selection',{space:owner}).then(r=>{phoneSelections.set(owner,r.selection);if(catalog)showCatalog(catalog);}).catch(()=>{});
 }
};
for(const btn of document.querySelectorAll('dialog .close'))btn.onclick=()=>btn.closest('dialog').close();
const transcript=el('messages'),jumpLatest=el('jumpLatest');
let following=true,unread=false;
function updateJump(){
 jumpLatest.hidden=following||!rows.size;
 jumpLatest.textContent=unread?'↓ 새 메시지':'↓ 맨 아래';
}
function followLatest(){
 following=true;unread=false;transcript.scrollTop=transcript.scrollHeight;updateJump();
}
function trackScroll(){
 following=transcript.scrollHeight-transcript.clientHeight-transcript.scrollTop<=96;
 if(following)unread=false;
 updateJump();
}
transcript.addEventListener('scroll',trackScroll,{passive:true});
jumpLatest.onclick=()=>{followLatest();transcript.focus({preventScroll:true});};
if(window.ResizeObserver)new ResizeObserver(()=>{
 if(following&&rows.size)followLatest();
}).observe(transcript);
function choose(id){
 if(chat===id)return;
 dismissMenu(false);
 if(chat)sessionStorage.setItem(keyFor(chat,'scroll'),String(el('messages').scrollTop));
 chat=id;
 if((role==='web'||phoneApp)&&id){
  localStorage.setItem(keyFor('selected','chat'),id);
  query.set('chat',id);query.set('space',space);
  const url=new URL(location.href);url.searchParams.set('chat',id);url.searchParams.set('space',space);
  history.replaceState(null,'',url);
 }
 window.browserPanelSync?.(role,chat);sessionStorage.setItem(keyFor('selected','chat'),id);
 rows=new Map();pending=null;following=true;unread=false;updateJump();sentImages.disconnect();transcript.replaceChildren();
 el('prompt').value=sessionStorage.getItem(keyFor(id,'draft'))||'';commandHints();updateUploadStatus();
}
const markdown=window.markdownit({html:false,breaks:true}).disable('image');
// CommonMark sees punctuation before a Korean particle as an intraword delimiter.
markdown.inline.ruler.before('emphasis','korean_quote_end',state=>{
 if(state.src.startsWith('**',state.pos) && /['"’”」』]/u.test(state.src.charAt(state.pos-1)) &&
    /[가-힣]/u.test(state.src.charAt(state.pos+2))){
  const scan=state.scanDelims;
  state.scanDelims=function(start,split){
   this.scanDelims=scan;
   const flags=scan.call(this,start,split);
   if(flags.length===2)flags.can_close=true;
   return flags;
  };
 }
 return false;
});
// markdown-it emits alignment as a style attribute. Use classes under the app CSP.
for(const rule of ['th_open','td_open']){
 markdown.renderer.rules[rule]=(tokens,i,options,env,self)=>{
  const token=tokens[i],at=token.attrIndex('style');
  if(at>=0){const align=/^text-align:(left|right|center)$/.exec(token.attrs[at][1]);
   token.attrs.splice(at,1);if(align)token.attrJoin('class','align-'+align[1]);}
  return self.renderToken(tokens,i,options);
 };
}
function answerFilePath(url,owner){
 if(!owner||/[?#]/.test(url)||/^[a-z][a-z0-9+.-]*:/i.test(url))return null;
 const prefix='/state/data/workspaces/'+owner+'/';
 let path=url.startsWith(prefix)?url.slice(prefix.length):url;
 if(path.startsWith('./'))path=path.slice(2);
 if(path.endsWith('/'))path=path.slice(0,-1);
 try{
  const parts=path.split('/').map(decodeURIComponent);
  if(parts.some(part=>!part||part.startsWith('.')||/[\/\\\x00-\x1f\x7f]/.test(part)))return null;
  return parts.join('/');
 }catch{return null;}
}
function copyButton(label,text){
 const button=document.createElement('button');
 button.type='button';button.className='copyButton';button.textContent=label;
 button.onclick=async()=>{
  try{await navigator.clipboard.writeText(text);button.textContent='복사됨';}
  catch{el('status').textContent='복사할 수 없어요. 브라우저의 클립보드 권한을 확인해 주세요.';}
  setTimeout(()=>{button.textContent=label;},1500);
 };
 return button;
}
function bindAnswerFile(link,owner,path){
 link.setAttribute('aria-haspopup','menu');
 let hold,x,y,held=false;
 async function menu(left,top){
  if(!link.isConnected)return;
  dismissMenu(false);
  // A click elsewhere can cancel the menu while the server checks the path.
  menuReturn=link;
  await window.showWorkspaceEntry(owner,path,{link,x:left,y:top});
  if(menuReturn===link&&actionMenu.hidden)dismissMenu(false);
 }
 link.onkeydown=e=>{
  if(e.key!=='ContextMenu'&&!(e.key==='F10'&&e.shiftKey))return;
  e.preventDefault();
  const box=link.getBoundingClientRect();menu(box.left,box.bottom);
 };
 link.oncontextmenu=e=>{
  e.preventDefault();clearTimeout(hold);
  if(held)return;
  held=true;
  menu(e.clientX,e.clientY);
 };
 // Some WebViews don't dispatch contextmenu for a long press.
 link.onpointerdown=e=>{
  clearTimeout(hold);held=false;
  if(e.pointerType!=='touch'||!e.isPrimary)return;
  x=e.clientX;y=e.clientY;
  hold=setTimeout(()=>{held=true;menu(x,y);},500);
 };
 link.onpointermove=e=>{if(Math.hypot(e.clientX-x,e.clientY-y)>10)clearTimeout(hold);};
 link.onpointerup=link.onpointercancel=()=>clearTimeout(hold);
 link.onclick=e=>{
  if(held&&e.detail){e.preventDefault();return;}
  if(e.ctrlKey||e.metaKey||e.shiftKey||e.altKey)return;
  e.preventDefault();window.showWorkspaceEntry(owner,path);
 };
}
function renderAnswer(node,text,{owner=space,fileLink}={}){
 // A scheduled result can belong to a workspace other than the selected chat.
 const parser=Object.create(markdown);
 parser.validateLink=url=>/^(https?:\/\/|mailto:)/i.test(url)||answerFilePath(url,owner)!==null;
 node.innerHTML=parser.render(text);
 for(const link of node.querySelectorAll('a[href]')){
  const path=answerFilePath(link.getAttribute('href'),owner);
  if(path===null){link.target='_blank';link.rel='noopener noreferrer';continue;}
  link.className='answerFile';link.title=path;
  if(fileLink){fileLink(link,path);continue;}
  const target=new URL(location.href);
  target.searchParams.set('space',owner);target.searchParams.set('chat',chat);target.searchParams.set('entry',path);
  link.href=target.href;
  bindAnswerFile(link,owner,path);
 }
 for(const pre of node.querySelectorAll('pre')){
  const wrapper=document.createElement('div');wrapper.className='codeBlock';
  pre.replaceWith(wrapper);wrapper.append(copyButton('코드 복사',pre.textContent),pre);
 }
}
function showSteps(block,key,opened){
 const details=document.createElement('details');details.className='steps';details.dataset.key=key;details.open=opened.has(key);
 const summary=document.createElement('summary');summary.textContent=block.summary;details.append(summary);
 const list=document.createElement('ol');details.append(list);
 function appendStep(label,result,suffix){
  const item=document.createElement('li');
  if(result){
   const entry=document.createElement('details');entry.dataset.key=key+'-'+suffix;entry.open=opened.has(entry.dataset.key);
   const title=document.createElement('summary');title.textContent=label;
   const output=document.createElement('pre');output.textContent=result;
   entry.append(title,output);item.append(entry);
  }else item.textContent=label;
  list.append(item);
 }
 for(const [index,step] of block.steps.entries()){
  const state=({completed:'완료',succeeded:'완료',failed:'실패',inProgress:'실행 중',started:'시작',returned:'반환',declined:'거절'})[step.state]||step.state;
  appendStep([step.label,state].filter(Boolean).join(' · '),step.result,index);
 }
 if(block.shared){
  const paths=block.paths?.length?block.paths.join('\n')+(block.shared>block.paths.length?'\n…':''):'';
  appendStep('작업 공간에 파일 '+block.shared+'개 저장',paths,'files');
 }
 return details;
}
function setChatSize(value){
 const percent=Math.max(50,Math.min(200,Number(value)||100));
 el('resetChatSize').disabled=percent===100;el('chatSize').value=percent;el('chatPercent').value=percent+'%';
 layoutFor('messages').setProperty('--chat-scale',percent/100);
 layoutFor('chatSizePreview').fontSize=(1.0625*percent/100)+'rem';
}
setChatSize(localStorage.getItem('chatFontPercent'));
function saveChatSize(value){setChatSize(value);localStorage.setItem('chatFontPercent',String(value));}
el('chatSize').oninput=e=>saveChatSize(e.target.value);
el('resetChatSize').onclick=()=>saveChatSize(100);
function showTurnProgress(turn,connected=true){
 let label=turn&&!['completed','record'].includes(turn.state)?labels[turn.state]:'';
 let moving=false,compacting=false;
 if(turn?.state==='running'||turn?.state==='approval'){
  const head=catalog?.chats.find(c=>c.id===turn.chat&&c.lastSeq===turn.seq);
  if(!connected)label='서버 연결 확인 중';
  else if(turn.stop)label='중단 요청됨';
  else if(['requested','notified'].includes(turn.intentState))label='휴대폰에서 앱 실행 승인 대기';
  else if(turn.intentState==='approved')label='앱 실행 결과 대기';
  else if(turn.state==='running'){
   if(head?.runnerAge>=60)label=turn.host==='phone'?'휴대폰 실행 상태 확인 중':'Ubuntu 실행 상태 확인 중';
   else{
    moving=true;
    compacting=turn.compacting||turn.prompt?.trim()==='/compact';
    if(compacting)label='대화 문맥 압축 중';
   }
  }
 }
 el('progress').classList.toggle('working',moving);
 el('progress').classList.toggle('compacting',compacting);
 const output=el('progressLabel');
 if(output.textContent!==label)output.textContent=label;
}
const imageName=/\.(png|jpe?g|jfif|webp|gif|avif|bmp|heic|heif)$/i;
// Keep only small previews in memory. A file version stays the same across redraws.
const thumbnails=new Map();
async function shrinkImage(blob){
 const bitmap=await createImageBitmap(blob);
 try{
  const scale=Math.min(1,224/Math.max(bitmap.width,bitmap.height));
  const canvas=document.createElement('canvas');
  canvas.width=Math.max(1,Math.round(bitmap.width*scale));
  canvas.height=Math.max(1,Math.round(bitmap.height*scale));
  canvas.getContext('2d').drawImage(bitmap,0,0,canvas.width,canvas.height);
  return canvas.toDataURL();
 }finally{bitmap.close();}
}
function cacheThumbnail(key,result){
 if(thumbnails.size>=48)thumbnails.delete(thumbnails.keys().next().value);
 thumbnails.set(key,result);
 return result;
}
async function showThumbnail(img,local){
 const {id,space}=img.dataset,key=space+'/'+id;
 const result=local||thumbnails.get(key)||cacheThumbnail(key,
  request('file?'+new URLSearchParams({space,id})).then(r=>r.blob()).then(shrinkImage).catch(()=>null));
 const src=await result;
 if(src){img.src=src;return;}
 if(thumbnails.get(key)===result)thumbnails.delete(key);
 const card=img.parentElement;
 card.classList.remove('photoAttachment');
 const remove=card.querySelector('button');
 if(remove){remove.textContent=img.alt+' ×';card.replaceWith(remove);}
 else img.replaceWith(img.alt);
}
const sentImages=new IntersectionObserver(entries=>{
 for(const {target,isIntersecting} of entries){
  if(!isIntersecting||!target.isConnected)continue;
  sentImages.unobserve(target);
  showThumbnail(target);
 }
});
function photoAttachment(card,id,name){
 const img=new Image();
 img.alt=name;img.dataset.id=id;img.dataset.space=space;
 card.classList.add('photoAttachment');card.append(img);
 return img;
}
function appendRequest(fragment,message,running){
 const request=document.createElement('div');request.className='request';
 if(message.files?.length){
  const attachments=document.createElement('div');attachments.className='sentAttachments';
  attachments.setAttribute('role','group');attachments.setAttribute('aria-label','보낸 첨부 파일');
  for(const file of message.files){
   const button=document.createElement('button'),name=file.path.split('/').pop();
   if(imageName.test(name))sentImages.observe(photoAttachment(button,file.id,name));
   else button.textContent=name;
   button.title=file.path+' · v'+file.version;button.onclick=()=>window.showFileVersion?.(file);
   attachments.append(button);
  }
  request.append(attachments);
 }
 if(message.prompt){
  const prompt=document.createElement('div');prompt.className='message user';
  prompt.setAttribute('role','group');prompt.setAttribute('aria-label','내 메시지');prompt.textContent=message.prompt;
  request.append(prompt);
 }
 if(message.delivery){
  const status=document.createElement('small');
  status.className='followupStatus';
  status.textContent=({waiting:'전송 대기 중',next:'다음 응답 대기 중',sending:running?'현재 응답에 전달 중':'전달 결과 확인 필요',
                       uncertain:'전달 결과 확인 필요',delivered:'진행 중 응답에 전달됨',cancelled:'전송 취소됨'})[message.delivery];
  request.append(status);
 }
 if(request.childElementCount)fragment.append(request);
}
function draw(changed){
 el('composer').closest('.thread').classList.toggle('newConversation',Boolean(chat)&&!rows.size);
 const box=transcript,oldTop=box.scrollTop,first=changed&&!box.childElementCount;
 if(changed){
  sentImages.disconnect();
  const opened=new Set(Array.from(box.querySelectorAll('details[open]'),d=>d.dataset.key));
  const focused=document.activeElement?.closest('#messages details[data-key]')?.dataset.key;
  const fragment=document.createDocumentFragment();
  for(const row of rows.values()){
   appendRequest(fragment,row);
   for(const message of row.followups||[])appendRequest(fragment,message,active.has(row.state));
   const blocks=row.blocks?.length?row.blocks:(row.answer?[{text:row.answer}]:[]);
   for(const [index,block] of blocks.entries()){
    if(block.steps){fragment.append(showSteps(block,row.id+'-'+index,opened));continue;}
    const answer=document.createElement('div');answer.className='message agent';
    answer.setAttribute('role','group');answer.setAttribute('aria-label','답변');renderAnswer(answer,block.text);
    window.schedules?.proposal(answer,row);
    fragment.append(answer);
   }
   if(!active.has(row.state)&&(row.state==='cancelled'||row.answer)){
    const actions=document.createElement('div');actions.className='answerActions';
    if(row.state==='cancelled'){
     const note=document.createElement('span');note.textContent=row.answer?'중단됨':'요청 취소됨';actions.append(note);
    }
    if(row.answer)actions.append(copyButton('답변 복사',row.answer));
    fragment.append(actions);
   }
  }
  box.replaceChildren(fragment);
  if(focused)box.querySelector('details[data-key="'+CSS.escape(focused)+'"] > summary')?.focus({preventScroll:true});

 }
 const last=Array.from(rows.values()).pop();
 pending=last&&active.has(last.state)?last:null;
 showTurnProgress(last);
 if(noticeId&&rows.size&&!rows.has(noticeId)){
  el('status').textContent='이 알림의 요청을 찾을 수 없습니다.';
 }
 el('deviceReview').hidden=!(phoneApp&&pending?.host==='phone'&&pending.state==='approval');
 el('deviceReview').href='device-review?'+new URLSearchParams({chat});
 const staleNotice=noticeId&&noticeId!==pending?.id;
 if(staleNotice&&rows.has(noticeId))el('status').textContent='이 알림의 요청은 이미 처리되었습니다.';
 const review=el('intentReview');
 const intentWaiting=pending&&!pending.stop&&['requested','notified'].includes(pending.intentState);
 review.hidden=!(intentWaiting&&role==='phone'&&!staleNotice);
 if(intentWaiting){
  review.href='intent-review?'+new URLSearchParams({chat,id:pending.id,request:pending.intentRequest});
 }else review.removeAttribute('href');
 el('approval').hidden=!(!staleNotice&&role==='phone'&&pending&&['phone_request','notified'].includes(pending.state));
 el('acknowledge').hidden=pending?.state!=='unknown';
 el('empty').hidden=rows.size>0;
 el('emptyTitle').textContent=chat?'무엇을 도와드릴까요?':space?'대화가 없습니다':'작업 공간이 없습니다';
 el('emptyHint').textContent=chat?'':space?'이 작업 공간에서 첫 대화를 시작하세요.':'새 작업 공간을 만들어 대화를 시작하세요.';
 el('emptyAction').hidden=Boolean(chat);
 el('emptyAction').textContent=space?'새 대화':'새 작업 공간';
 el('prompt').disabled=!chat;
 updateSend();
 el('addAttachment').disabled=!chat;el('addFolder').disabled=!chat;
 const saved=first?sessionStorage.getItem(keyFor(chat,'scroll')):null;
 if(saved!==null){
  box.scrollTop=Number(saved);trackScroll();
 }else if(changed&&following)followLatest();
 else if(changed){
  box.scrollTop=oldTop;unread=true;updateJump();
 }
}
function showCatalog(list){
 const wanted=focusChat||sessionStorage.getItem(keyFor('selected','chat'))||((role==='web'||phoneApp)&&localStorage.getItem(keyFor('selected','chat')));
 const initial=list.chats.find(x=>x.id===wanted);
 if(initial&&(focusChat||!space))space=initial.space;
 if(!space)space=sessionStorage.getItem(keyFor('selected','space'))||'';
 if(!list.spaces.some(s=>s.id===space))space=list.spaces[0]?.id||'';
 const drafts=new Map();
 for(const c of list.chats){
  if(c.title==='새 대화'&&!c.firstPrompt){
   if(!drafts.has(c.space))drafts.set(c.space,[]);
   drafts.get(c.space).unshift(c.id);
  }
 }
 const allChats=list.chats.map(c=>{
  const automatic=c.title==='새 대화'||/^대화 \d/.test(c.title);
  if(automatic&&c.firstPrompt)return {...c,title:c.firstPrompt.replace(/\s+/g,' ').trim()};
  if(c.title==='새 대화'){
   const ids=drafts.get(c.space);
   return {...c,title:ids.length>1?'작성 전 대화 '+(ids.indexOf(c.id)+1):'작성 전 대화'};
  }
  return c;
 });
 const chats=allChats.filter(c=>c.space===space);
 if(activeSpace!==space){expandedSpaces.add(space);activeSpace=space;}
 sessionStorage.setItem(keyFor('selected','space'),space);
 if(!chats.some(c=>c.id===chat))choose(chats.find(c=>c.id===wanted)?.id||chats[0]?.id||'');
 renderNavigation(list.spaces,allChats);
 const currentSpace=list.spaces.find(s=>s.id===space);
 const calendarSettings=el('calendarSettings');
 if(calendarSettings){
  calendarSettings.hidden=!currentSpace||role!=='web'&&!(phoneApp&&query.get('sharedKeys')==='1');
  window.syncCalendarStatus?.(calendarSettings.hidden?'':space);
  calendarSettings.querySelector('a').href='calendar/manage?'+new URLSearchParams({space});
 }
 el('workspaceName').textContent=currentSpace?.title||'';
 el('workspaceModel').hidden=!space;
 el('scopeName').textContent='이 작업 공간 · '+(currentSpace?.title||'');
 const selected=phoneApp?phoneSelections.get(space):currentSpace;
 const modelName=modelChoices.find(m=>m.id===selected?.model)?.name||selected?.model?.replace(/^gpt-/,'GPT-').replace(/-(astra|sol|terra)$/i,(_,family)=>'-'+family[0].toUpperCase()+family.slice(1))||'기본 모델';
 el('selectedModel').textContent=role==='web'||phoneApp&&selected?modelName+' · '+(selected?.effort||'기본 강도'):'휴대폰 모델 설정';
 el('title').textContent=chats.find(c=>c.id===chat)?.title||'대화';
 el('settings').hidden=false;
 el('phoneActions').hidden=phoneApp||role!=='phone'||(!nativeSettings&&query.get('client')!=='android31');
 el('nativeTools').hidden=!phoneApp&&!space||role!=='phone'||!nativeSettings;
 for(const link of el('nativeTools').querySelectorAll('a')){
  const page=link.dataset.nativePage;link.href=nativeUrl(page,space);
  link.hidden=page==='permissions'&&!space || (phoneApp?['settings','about','background'].includes(page):!['permissions','apps','settings'].includes(page));
 }
 el('addChat').disabled=!space||creatingChat;
 focusChat=null;
 window.filePanelSync?.(space,chat);window.browserPanelSync?.(role,chat);
 if(query.has('entry')&&window.showWorkspaceEntry){
  const path=query.get('entry'),owner=query.get('space');query.delete('entry');
  history.replaceState(null,'',location.pathname+(query.size?'?'+query:''));
  if(owner===space)window.showWorkspaceEntry(owner,path);
 }
}
async function refresh(){
 if(busy){refreshQueued=true;return;}busy=true;refreshQueued=false;
 try{
  const list=await api(role?'list':'bootstrap');if(!list.role||phoneApp&&list.role!=='phone'){showLogin();return;}signedOut=false;role=list.role;for(const id of ['credentialSetup','modelSetup','phoneSetup'])el(id).hidden=role!=='web'&&!phoneApp;
  el('deviceAbout').hidden=el('deviceSettings').hidden=el('phoneAccount').hidden=el('unpairDevice').hidden=!phoneApp;
  el('issuePhone').hidden=phoneApp;el('login').hidden=true;el('app').hidden=false;
  el('logout').hidden=role!=='web';
  el('pairState').classList.toggle('connected',list.phoneConnected);
  el('pairState').textContent=list.phoneConnected?'연결됨':'미연결';
  el('disconnectPhone').hidden=phoneApp||!list.phoneConnected;
  el('issuePhone').textContent=list.phoneConnected?'다른 휴대폰 연결':'휴대폰 연결';
  const pairingChanged=catalog&&catalog.phoneConnected!==list.phoneConnected;
  catalog=list;showCatalog(list);window.schedules?.sync(list);
  if(pairingChanged&&role==='web'&&el('preferences').open)refreshAccount();
  const current=chat;
  if(current){
   const boundary=Array.from(rows.values()).pop();
   const head=list.chats.find(c=>c.id===current);
   let changed=false;
   if(head?.lastSeq!==(boundary?.seq??null)||head?.lastRev!==(boundary?.rev??null)){
    const page=await api('read',{chat:current,after:boundary?.seq||0,afterRev:boundary?.rev??-1,view:'conversation'});
    if(chat!==current)return;
    for(const row of page.turns){if(rows.get(row.id)?.rev!==row.rev){rows.set(row.id,row);changed=true;}}
   }
   draw(changed);
  }else draw(false);
  failures=0;
  if(el('status').dataset.network){el('status').textContent='';delete el('status').dataset.network;}
 }catch(e){failures++;if(!signedOut){if(pending)showTurnProgress(pending,false);el('status').textContent=e.message;el('status').dataset.network='1';}}
 finally{
  busy=false;clearTimeout(refreshTimer);
  if(!signedOut&&!document.hidden)refreshTimer=setTimeout(refresh,refreshQueued?0:failures?Math.min(30000,2000*2**Math.min(failures-1,4)):pending?.state==='running'?1200:pending&&pending.state!=='unknown'?2500:6000);
 }
}
function on(id,event,fn){el(id).addEventListener(event,async e=>{e.preventDefault();try{await fn();await refresh();}catch(error){el('status').textContent=error.message;}});}
let modelChoices=[],modelSpace='',modelRequest=0;
function effortOptions(value=''){
 const model=modelChoices.find(m=>m.id===el('modelId').value);
 el('modelEffort').replaceChildren(new Option('모델 기본값'+(model?.defaultEffort?' · '+model.defaultEffort:''),''),
  ...(model?.efforts||[]).map(e=>new Option(e,e)));
 el('modelEffort').value=value;el('modelEffort').disabled=!model;
}
async function chooseModel(){
 if(!space)return;
 const fromSettings=el('preferences').open;
 el('modelBack').hidden=!fromSettings;
 const dialog=el('modelDialog'),ticket=++modelRequest;
 modelSpace=space;modelChoices=[];el('modelForm').hidden=true;
 el('phoneModelLink').hidden=true;
 el('modelWorkspace').textContent='이 작업 공간 · '+el('workspaceName').textContent;
 dialog.showModal();
 if(role==='phone'&&!phoneApp){
  el('catalogStatus').textContent=nativeSettings?'휴대폰 계정의 모델과 추론 강도를 선택합니다.':'Android 앱에서 해당 작업 공간을 열고 대화 메뉴의 모델 설정을 선택하세요.';
  el('phoneModelLink').href=nativeSettings?nativeUrl('model',modelSpace):'workspaces';
  el('phoneModelLink').textContent=nativeSettings?'이 작업 공간의 모델 선택':'앱 작업 공간 목록 열기';
  el('phoneModelLink').hidden=el('phoneActions').hidden;
  return;
 }
 el('catalogStatus').textContent='모델 목록을 읽는 중…';
 try{
  const result=phoneApp?await phoneSetting('phone_models',{space:modelSpace}):await api('web_models',{space:modelSpace});
  if(ticket!==modelRequest||!dialog.open)return;
  modelChoices=result.models;
  el('modelId').replaceChildren(new Option('기본 모델',''),...modelChoices.map(m=>new Option(m.name+(m.default?' · 기본':''),m.id)));
  const available=!result.selection.model||modelChoices.some(m=>m.id===result.selection.model);
  el('modelId').value=available?result.selection.model:'';
  effortOptions(result.selection.effort);
  el('catalogStatus').textContent=available?'이 작업 공간에서 이 기기로 보낼 다음 메시지부터 적용됩니다.':'이전 모델을 사용할 수 없습니다. 다시 선택해 주세요.';
  el('modelForm').hidden=false;el('saveModel').disabled=false;el('modelId').focus();
 }catch(e){if(ticket===modelRequest)el('catalogStatus').textContent=e.message;}
}
el('chooseModel').onclick=chooseModel;
el('modelBack').onclick=()=>el('modelDialog').close();
el('modelDialog').addEventListener('close',()=>modelRequest++);
el('modelId').onchange=()=>effortOptions();
el('modelForm').onsubmit=async e=>{
 e.preventDefault();const ticket=modelRequest;
 el('saveModel').disabled=true;
 try{
  const fields={space:modelSpace,model:el('modelId').value,effort:el('modelEffort').value};
  if(phoneApp){const result=await phoneSetting('save_phone_model',fields);phoneSelections.set(fields.space,result.selection);}
  else await api('save_web_model',fields);
  if(ticket===modelRequest){el('modelDialog').close();await refresh();}
 }catch(error){if(ticket===modelRequest){el('catalogStatus').textContent=error.message;el('saveModel').disabled=false;}}
};
let loginTimer,loginRequest=0;
async function modelLogin(action){
 clearTimeout(loginTimer);
 const ticket=++loginRequest;
 const result=await api(action);
 if(ticket!==loginRequest||!el('preferences').open)return;
 const connected=result.state==='connected',pending=['waiting','pc','phone','exchanging'].includes(result.state),busy=result.state==='busy';
 el('accountState').textContent=connected?'연결됨':pending||busy?'연결 중':'미연결';
 el('accountState').classList.toggle('connected',connected);
 el('pcLogin').hidden=el('startModelLogin').hidden=connected||pending||busy;
 el('startPhoneLogin').hidden=connected||pending||busy||!catalog?.phoneConnected;
 el('linkNumber').hidden=result.state!=='phone';
 el('linkNumber').textContent=result.state==='phone'?result.number:'';
 const link=el('deviceLink');
 link.hidden=true;link.removeAttribute('href');
 el('modelLogout').hidden=!connected&&!pending;
 el('modelLogout').textContent=connected?'계정 연결 해제':'연결 취소';
 el('modelState').textContent=({idle:catalog?.phoneConnected?'연결된 휴대폰으로 승인하거나 이 PC에서 도우미를 실행하세요.':'PC 도우미를 실행하거나 아래 휴대폰 연결에서 먼저 앱을 연결하세요.',
  phone:result.started?'휴대폰 브라우저에서 ChatGPT 승인을 마치세요.':'앱 0.43.1 이상에서 설정 → 에이전트 계정 → 계정 관리 → 웹 계정 연결을 열고 10분 안에 아래 번호를 확인하세요.',
  pc:'PC 도우미가 연 브라우저에서 10분 안에 승인하세요.',exchanging:'Ubuntu에서 계정 연결을 확인하고 있습니다.',
  busy:'다른 브라우저에서 계정을 연결하고 있습니다.',connected:'이 계정으로 웹 대화의 요청을 실행합니다.',ended:'연결을 마치지 못했습니다. 다시 시도해 주세요.'})[result.state]||'연결 대기 중';
 if(result.revoked===false)el('modelState').textContent='로그아웃했습니다. 원격 권한 취소는 ChatGPT 설정에서 확인하세요.';
 if(result.state==='waiting'&&result.url){
  const url=new URL(result.url);
  if(url.origin!=='https://auth.openai.com')throw new Error('계정 연결 주소를 확인하세요.');
  const port=new URL(url.searchParams.get('redirect_uri')).port;
  el('modelState').textContent='원격 서버를 쓰면 이 컴퓨터의 127.0.0.1:'+port+'를 Ubuntu 실행 환경의 같은 포트로 전달한 뒤 승인하세요.';
  link.href=url.href;link.hidden=false;
 }
 if(pending||busy)loginTimer=setTimeout(refreshAccount,2000);
}
function refreshAccount(){
 modelLogin('model_login_status').catch(error=>{
  el('accountState').textContent='확인 실패';el('accountState').classList.remove('connected');el('modelState').textContent=error.message;
 });
}
window.addEventListener('focus',()=>{
 if(role==='web'&&el('preferences').open&&el('modelSetup').open)refreshAccount();
});
for(const [id,action] of [['startPhoneLogin','model_phone_login'],['startModelLogin','model_login'],['modelLogout','model_logout']]){
 on(id,'click',()=>modelLogin(action).catch(error=>{el('modelState').textContent=error.message;}));
}
let pairTimer,pairRequest=0;
function clearPair(){
 pairRequest++;clearInterval(pairTimer);
 el('phoneKey').value='';el('phoneRemaining').textContent='';el('pairFeedback').textContent='';el('phoneResult').hidden=true;
}
on('issuePhone','click',async()=>{
 clearPair();const ticket=pairRequest;
 const reply=await api('phone_key');
 if(ticket!==pairRequest)return;
 const deadline=performance.now()+reply.remaining*1000;
 function tick(){
  const seconds=Math.max(0,Math.ceil((deadline-performance.now())/1000));
  if(!seconds){clearPair();el('pairFeedback').textContent='코드가 만료되었습니다. 새 코드를 발급받으세요.';return;}
  el('phoneRemaining').textContent=Math.floor(seconds/60)+':'+String(seconds%60).padStart(2,'0');
 }
 el('phoneKey').value=reply.code;el('phoneResult').hidden=false;el('phoneKey').select();
 pairTimer=setInterval(tick,500);tick();
});
el('phoneSetup').addEventListener('toggle',()=>{if(!el('phoneSetup').open)clearPair();});
el('preferences').addEventListener('close',()=>{loginRequest++;clearTimeout(loginTimer);clearPair();});
on('logout','click',async()=>{
 await api('logout');
 localStorage.removeItem(keyFor('selected','chat'));
 for(const key of Object.keys(sessionStorage))if(key.startsWith('shared.web.'))sessionStorage.removeItem(key);
 location.replace('/shared/');
});
on('disconnectPhone','click',async()=>{
 if(!confirm('연결된 휴대폰의 접근을 해제할까요? 다시 연결하려면 새 코드가 필요합니다.'))return;
 await api('disconnect_phone');
 clearPair();
});
el('emptyAction').onclick=()=>space?el('addChat').click():el('addSpace').click();
async function newChat(owner=space){
 const previous=space;
 if(!owner||creatingChat)return;
 const id=crypto.randomUUID();creatingChat=true;el('addChat').disabled=true;
 try{
  await api('chat',{space:owner,id,title:'새 대화'});
  if(previous===space){space=owner;expandedSpaces.add(owner);choose(id);}
 }finally{creatingChat=false;el('addChat').disabled=!space;}
}
el('addSpace').onclick=()=>{el('spaceName').value='';Object.assign(el('spaceName').dataset,{id:crypto.randomUUID(),chat:crypto.randomUUID()});el('createSpace').showModal();el('spaceName').focus();};
on('spaceForm','submit',async()=>{
 const title=el('spaceName').value.trim();if(!title)return;
 const id=el('spaceName').dataset.id,first=el('spaceName').dataset.chat;await api('create_workspace',{id,title,chat:first});space=id;choose(first);
 el('createSpace').close();navigation(false);
});
on('addChat','click',async()=>{await newChat();navigation(false);if(chat)el('prompt').focus();});
async function uploadName(file){
 const extensions={'image/jpeg':'jpg','image/png':'png','image/webp':'webp','image/gif':'gif','image/avif':'avif','image/heic':'heic','image/heif':'heif'};
 const ext=extensions[file.type];
 const original=file.name.normalize('NFC')||'첨부';
 let name=original.replace(/[\\/\u0000-\u001f\u007f]/g,'_').replace(/^\.+/,'_');
 if(ext&&!name.includes('.'))name+='.'+ext;
 const bytes=new TextEncoder();
 if(name===original&&bytes.encode(name).length<=255)return name;
 if(name===original+'.'+ext&&bytes.encode(name).length<=255)return name;
 const hash=await crypto.subtle.digest('SHA-256',bytes.encode(original));
 const tag=Array.from(new Uint8Array(hash).slice(0,6),b=>b.toString(16).padStart(2,'0')).join('');
 const suffix=name.match(/\.[a-z0-9]{1,12}$/i)?.[0]||'';
 const stemLimit=255-tag.length-1-suffix.length;
 let stem='',length=0;
 for(const ch of name.slice(0,name.length-suffix.length)){
  length+=bytes.encode(ch).length;if(length>stemLimit)break;stem+=ch;
 }
 return stem+'-'+tag+suffix;
}
async function uploadVersion(space,directory,file,originalName){
 const name=originalName??await uploadName(file),path=directory?directory+'/'+name:name;
 if(directory==='첨부'){
  const parent={space,path:directory},row=await api('file_info',parent);
  if(row.kind==='gone'){
   try{await api('sync_mkdir',{...parent,base:row.token});}
   catch(error){if((await api('file_info',parent)).kind!=='dir')throw error;}
  }
 }
 const prior=await api('file_info',{space,path});
 const response=await request('upload?'+new URLSearchParams({space,path,base:prior.token}),{method:'POST',headers:{'Content-Type':'application/octet-stream'},body:file});
 const result=await readJson(response);
 if(!result?.id)throw Error('파일을 저장하지 못했습니다.');
 return {...result,name};
}
function attachments(id){
 return JSON.parse(sessionStorage.getItem(keyFor(id,'attachments'))||'[]');
}
function attachVersion(owner,file){
 const list=attachments(owner);
 if(!list.some(f=>f.id===file.id))list.push({id:file.id,name:file.name||file.path.split('/').pop(),version:file.version});
 sessionStorage.setItem(keyFor(owner,'attachments'),JSON.stringify(list));
 if(owner===chat){drawAttachments();updateSend();}
}
function drawAttachments(){
 el('attachmentDraft').replaceChildren(...attachments(chat).map(file=>{
  const b=document.createElement('button');
  b.type='button';b.textContent=file.name+' ×';b.setAttribute('aria-label',file.name+' 첨부 제거');
  b.onclick=()=>{
   sessionStorage.setItem(keyFor(chat,'attachments'),JSON.stringify(attachments(chat).filter(f=>f.id!==file.id)));drawAttachments();updateSend();
  };
  if(!imageName.test(file.name))return b;
  const card=document.createElement('span');
  const img=photoAttachment(card,file.id,file.name);
  b.title=file.name+' 첨부 제거';b.textContent='×';
  card.append(b);
  showThumbnail(img);
  return card;
 }));
 const upload=uploadMessages.get(chat);
 if(upload?.preview){
  const card=document.createElement('span');
  card.setAttribute('aria-busy','true');
  showThumbnail(photoAttachment(card,'',upload.name),upload.preview);
  el('attachmentDraft').append(card);
 }
}
function updateSend(){
 const text=el('prompt').value.trim(),hasInput=Boolean(text||attachments(chat).length);
 const stop=el('cancelTurn'),send=el('send');
 const stopping=Boolean(pending&&pending.state!=='unknown'&&!hasInput);
 stop.hidden=!stopping;send.hidden=stopping;
 stop.disabled=Boolean(pending?.stop);
 stop.title=pending?.stop?'중지 요청됨':pending&&['queued','phone_request','notified'].includes(pending.state)?'대기 요청 취소':'응답 중지';
 stop.setAttribute('aria-label',stop.title);
 send.disabled=!chat||!hasInput||uploading.has(chat)||(pending?.state==='unknown'&&text!=='/status');
}
function updateUploadStatus(){
 const info=uploadMessages.get(chat);
 drawAttachments();
 el('uploadStatus').textContent=info?.text||'';
 el('uploadStatus').classList.toggle('failed',Boolean(info?.failed));
 updateSend();
}
function attachFiles(files,owner=chat,workspace=space){
 if(!owner||!files.length)return;
 const previous=uploading.get(owner);
 const jobs=(previous||Promise.resolve()).then(async()=>{
  const errors=[];
  for(const file of files){
   const photo=file.type?.startsWith('image/')||imageName.test(file.name);
   const preview=photo?shrinkImage(file).catch(()=>null):null;
   uploadMessages.set(owner,{name:file.name,preview,text:photo?'이미지 업로드 중…':file.name+' 업로드 중…'});
   if(chat===owner)updateUploadStatus();
   try{
    const result=await uploadVersion(workspace,'첨부',file.prepare?await file.prepare():file);
    if(preview)cacheThumbnail(workspace+'/'+result.id,preview);
    uploadMessages.delete(owner);
    attachVersion(owner,result);
   }catch(error){errors.push(file.name+' · '+error.message);}
  }
  uploadMessages.set(owner,{text:errors.join('\n'),failed:errors.length>0});
 }).finally(()=>{
  if(uploading.get(owner)===jobs)uploading.delete(owner);
  if(chat===owner)updateUploadStatus();
 });
 uploading.set(owner,jobs);updateSend();
}
async function pickPhoneFolder(){
 const picked=await phoneSetting('pick_folder');
 if(!picked.path)return null;
 const response=await request(picked.path);
 return new File([await response.blob()],picked.name,{type:'application/zip'});
}
el('addFolder').onclick=async()=>{
 const owner=chat,workspace=space;
 if(phoneApp){
  try{const file=await pickPhoneFolder();if(file)attachFiles([file],owner,workspace);}catch(e){el('status').textContent=e.message;}
  return;
 }
 if(!window.showDirectoryPicker){el('folderPicker').click();return;}
 try{
  const handle=await window.showDirectoryPicker();
  attachFiles([folderAttachment(handle.name,pickedFolder(handle))],owner,workspace);
 }catch(error){if(error.name==='SecurityError')el('folderPicker').click();else if(error.name!=='AbortError')el('status').textContent=error.message;}
};
el('folderPicker').onchange=event=>{
 const files=Array.from(event.target.files);event.target.value='';
 if(!files.length)return;
 const entries=files.map(f=>({path:f.webkitRelativePath,size:f.size,read:()=>f}));
 attachFiles([folderAttachment(entries[0].path.split('/')[0],entries)]);
};
el('addAttachment').onclick=()=>el('attachmentPicker').click();
el('attachmentPicker').onchange=event=>{
 const files=Array.from(event.target.files);event.target.value='';attachFiles(files);
};
const dropArea=document.querySelector('.thread');
const fileDrag=event=>Array.from(event.dataTransfer?.types||[]).includes('Files');
for(const type of ['dragenter','dragover'])dropArea.addEventListener(type,event=>{
 if(!fileDrag(event))return;
 event.preventDefault();event.dataTransfer.dropEffect=chat?'copy':'none';el('dropHint').hidden=!chat;
});
dropArea.addEventListener('dragleave',event=>{
 if(!dropArea.contains(event.relatedTarget))el('dropHint').hidden=true;
});
dropArea.addEventListener('drop',event=>{
 el('dropHint').hidden=true;
 if(!fileDrag(event))return;
 event.preventDefault();
 const items=Array.from(event.dataTransfer.items||[]);
 const files=items.length?items.filter(item=>item.kind==='file').map(item=>{
  const entry=item.webkitGetAsEntry?.();
  return entry?.isDirectory?folderAttachment(entry.name,droppedFolder(entry)):item.getAsFile();
 }).filter(Boolean):Array.from(event.dataTransfer.files);
 attachFiles(files);
});
document.addEventListener('paste',event=>{
 const data=event.clipboardData,target=event.target,input=el('prompt');
 if(!data||event.defaultPrevented||!chat||input.disabled||el('app').hidden||dropArea.inert||document.querySelector('dialog[open]'))return;
 if(target!==input){
  if(target!==document.body&&!dropArea.contains(target))return;
  if(target.isContentEditable||target.closest('input,textarea,select'))return;
 }
 const files=Array.from(data.files||[]);
 if(!files.length){
  for(const item of data.items||[]){
   const file=item.kind==='file'&&item.getAsFile();
   if(file)files.push(file);
  }
 }
 const accepted=target===input?files:files.filter(file=>file.type.startsWith('image/')||imageName.test(file.name));
 if(!accepted.length)return;
 event.preventDefault();attachFiles(accepted);
 if(target!==input)input.focus({preventScroll:true});
});
function sizePrompt(){
 const input=el('prompt');layoutFor('prompt').height='auto';layoutFor('prompt').height=input.scrollHeight+'px';
}
if(window.ResizeObserver){
 let width=0;
 new ResizeObserver(([entry])=>{if(entry.contentRect.width!==width){width=entry.contentRect.width;sizePrompt();}}).observe(el('composer'));
}
el('prompt').addEventListener('keydown',event=>{
 if(event.key!=='Enter'||event.shiftKey||event.isComposing||event.keyCode===229)return;
 if(!event.ctrlKey&&!event.metaKey&&matchMedia('(pointer:coarse)').matches)return;
 event.preventDefault();if(!el('send').disabled)el('composer').requestSubmit();
});
function commandHints(){
 sizePrompt();updateSend();
 const value=el('prompt').value;
 const commands=[['/new','새 대화'],['/resume','이전 대화'],['/model','모델 설정'],['/compact','이 기기의 대화 문맥 압축'],['/delete','현재 대화 삭제'],['/status','대화 상태'],['/help','명령 목록']];
 if(role==='web'||phoneApp)commands.push(['/credential','인증정보 등록']);
 if(role==='phone'&&nativeSettings)commands.push(['/permissions','승인 방식']);
 const matches=value.startsWith('/')?commands.filter(([cmd])=>cmd!==value&&cmd.startsWith(value)):[];
 el('commandHints').replaceChildren(...matches.map(([cmd,label])=>{
  const b=document.createElement('button');b.type='button';b.textContent=cmd+' · '+label;
  b.onclick=()=>{el('prompt').value=cmd;el('prompt').dispatchEvent(new Event('input'));el('prompt').focus();};return b;
 }));
 el('commandHints').hidden=!matches.length;
}
// Keep recognized GitHub tokens and registration arguments out of saved drafts and chat turns.
const githubToken=/(?:github_pat_|ghp_)[A-Za-z0-9_]{16,}/;
const registration=/^\/credentials?(?:\s|$)/i;
el('prompt').addEventListener('input',()=>{
 const value=el('prompt').value;
 if(/github_pat_|ghp_/.test(value)||registration.test(value.trim()))sessionStorage.removeItem(keyFor(chat,'draft'));
 else sessionStorage.setItem(keyFor(chat,'draft'),value);
 commandHints();
});
on('composer','submit',async()=>{
 const typed=el('prompt').value.trim(),current=chat,host=role;
 if(!current)return;
 const pat=typed.match(githubToken);
 if(pat||registration.test(typed)){
  el('prompt').value='';sessionStorage.removeItem(keyFor(current,'draft'));commandHints();
  if(!window.openCredentialForm||el('credentialSetup').hidden)throw Error('전송하지 않았습니다. 설정의 인증정보에서 등록하세요.');
  window.openCredentialForm(pat?.[0]);return;
 }
 if(typed==='/status'){
  const last=Array.from(rows.values()).pop();
  el('status').textContent=last?'최근 요청 · '+(labels[last.state]||last.state):'아직 요청이 없습니다.';
  el('prompt').value='';el('prompt').dispatchEvent(new Event('input'));return;
 }
 if(pending?.state==='unknown'||uploading.has(current))return;
 const files=attachments(current);
 const prompt=[typed,...files.map(f=>'['+f.name+' v'+f.version+'](shared-file:'+f.id+')')].filter(Boolean).join('\n');
 if(!prompt)return;
 if(typed==='/help'){el('prompt').value='/';el('prompt').dispatchEvent(new Event('input'));el('prompt').focus();return;}
 if(typed==='/delete'){await deleteChat(current,el('title').textContent,el('status'));return;}
 if(typed==='/compact'&&files.length)throw Error('문맥을 압축하려면 첨부를 먼저 빼 주세요.');
 if(prompt.length>8000)throw Error('첨부를 포함해 8000자까지 보낼 수 있습니다.');
 if((prompt==='/permissions'||prompt==='/permission')&&role==='phone'&&nativeSettings){
  el('prompt').value='';sessionStorage.removeItem(keyFor(current,'draft'));commandHints();
  el('preferences').showModal();el('nativeTools').open=true;el('nativeTools').querySelector('a').focus();return;
 }
 if(prompt==='/model'){
  el('prompt').value='';sessionStorage.removeItem(keyFor(current,'draft'));commandHints();await chooseModel();return;
 }
 if(prompt==='/new'){await newChat();sessionStorage.removeItem(keyFor(current,'draft'));return;}
 if(prompt==='/resume'){
  el('prompt').value='';sessionStorage.removeItem(keyFor(current,'draft'));commandHints();
  if(mobile.matches)navigation(true);else if(navCollapsed)setNavCollapsed(false);
  expandedSpaces.add(space);showCatalog(catalog);
  el('chatList')?.querySelector('[aria-current=true]')?.focus();return;
 }
 const key=keyFor(current,'request');let intent=JSON.parse(sessionStorage.getItem(key)||'null');
 if(!intent||intent.prompt!==prompt||intent.host!==host){intent={id:crypto.randomUUID(),prompt,host,parent:pending?.id};sessionStorage.setItem(key,JSON.stringify(intent));}
 await api(intent.parent?'followup':'send',{chat:current,...intent});sessionStorage.removeItem(key);
 if(current===chat){sessionStorage.removeItem(keyFor(current,'scroll'));followLatest();}
 const sent=new Set(files.map(f=>f.id));
 sessionStorage.setItem(keyFor(current,'attachments'),JSON.stringify(attachments(current).filter(f=>!sent.has(f.id))));
 if(current===chat)drawAttachments();
 if(current===chat&&el('prompt').value.trim()===typed){el('prompt').value='';commandHints();sessionStorage.removeItem(keyFor(current,'draft'));}
 updateSend();if(quickComposer)phonePort?.postMessage(JSON.stringify({id:crypto.randomUUID(),action:'widget_done',fields:{}}));
});
on('acknowledge','click',async()=>{if(confirm('실행 기기의 기록을 확인했나요? 결과는 미상으로 남고 다음 메시지를 보낼 수 있습니다.'))await api('acknowledge',{chat,id:pending.id});});
on('cancelTurn','click',()=>api('cancel',{chat,id:pending.id}));
for(const action of ['approve','decline'])on(action,'click',()=>api(action,{chat,id:pending.id}));
async function deleteSpace(id,title){
 if(id&&confirm('“'+title+'” 작업 공간과 대화를 웹과 폰의 목록에서 제거할까요?')){
  await api('remove_space',{space:id});await refresh();
 }
}
let deleteToastTimer;
async function deleteChat(id,title,feedback){
 if(!id||!confirm('“'+title+'” 대화의 공유 기록을 웹과 폰에서 삭제할까요?'))return;
 let result;
 try{result=await api('delete',{chat:id,undoable:true});}
 catch(error){feedback.textContent=error.message;return;}
 if(chat===id)choose('');
 const saved=new Map();
 for(const field of ['scroll','draft','request','attachments']){
  const key=keyFor(id,field);saved.set(key,sessionStorage.getItem(key));sessionStorage.removeItem(key);
 }
 feedback.textContent='';
 const toast=el('undoToast');
 toast.hidden=false;
 clearTimeout(deleteToastTimer);
 deleteToastTimer=setTimeout(()=>{toast.hidden=true;},Math.max(0,(result.expires*1000)-Date.now()));
 const owner=space;
 el('undoDelete').onclick=async()=>{
  try{await api('undo_delete',{chat:id});
   for(const [key,value] of saved)if(value!==null)sessionStorage.setItem(key,value);
   if(space===owner)choose(id);
   await refresh();
  }catch(error){feedback.textContent=error.message;}
  toast.hidden=true;
 };
 await refresh();
}
refresh();
document.addEventListener('visibilitychange',()=>{clearTimeout(refreshTimer);if(!document.hidden)refresh();});

window.backFromSharedUI=()=>{
 if(window.schedules?.back())return true;
 if(!actionMenu.hidden){dismissMenu();return true;}
 const dialog=[...document.querySelectorAll('dialog[open]')].at(-1);
 if(dialog){
  const menu=dialog.querySelector('.credentialMenu[open]');if(menu)menu.open=false;else dialog.close();
  return true;
 }
 if(window.backFromReport?.()||window.backFromSharedFiles?.())return true;
 if(el('app').classList.contains('navOpen')){el('navClose').click();return true;}
 return false;
};

async function showDeviceInfo(){
 if(!phoneApp||!el('preferences').open||(!el('deviceAbout').open&&!el('deviceSettings').open))return;
 try{
  const device=await phoneSetting('device_info');
  el('deviceVersion').textContent='Android Agent '+device.version+' · Android API '+device.sdk+' · FreeHand '+device.runtime;
  el('deviceStatus').textContent=(device.running?'에이전트 실행 중':'에이전트 꺼짐')+' · 알림 '+(device.notifications?'허용':'꺼짐')+' · 배터리 '+(device.battery?'제한 없음':'최적화 중');
  el('deviceService').textContent=device.running?'에이전트 종료':'에이전트 시작';
 }catch(error){el('deviceVersion').textContent=el('deviceStatus').textContent=error.message;}
}
for(const id of ['deviceAbout','deviceSettings'])el(id).ontoggle=showDeviceInfo;
window.addEventListener('focus',showDeviceInfo);

const widgetSelect=phoneApp&&query.get('entryMode')==='widgetSelect';
el('chooseWidgetChat').hidden=!widgetSelect;
el('chooseWidgetChat').onclick=()=>{if(chat)phonePort?.postMessage(JSON.stringify({id:crypto.randomUUID(),action:'choose_widget_chat',fields:{chat}}));};
el('floatingActions').hidden=!(phoneApp&&query.get('entryMode')==='floating');
for(const [id,action] of [['foldPanel','collapse'],['disableFloat','disable']])el(id).onclick=()=>phonePort?.postMessage(JSON.stringify({id:crypto.randomUUID(),action,fields:{}}));
