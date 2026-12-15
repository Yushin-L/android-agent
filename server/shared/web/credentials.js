'use strict';
(() => {
 const section=el('credentialSetup'), form=el('credentialForm'), status=el('credentialStatus');
 const name=el('credentialName'), origin=el('credentialOrigin'), scheme=el('credentialScheme');
 const header=el('credentialHeader'), token=el('credentialToken'), add=el('credentialAdd');
 const bashForm=el('bashGrant'),variable=el('bashVariable');
 let grant=null;
 const calendarState=el('calendarState');
 let calendarSpace='', calendarGeneration=0;
 async function refreshCalendar(){
  const current=++calendarGeneration;
  calendarState.textContent='';
  if(!section.open||!calendarSpace)return;
  calendarState.textContent='확인 중…';
  try{
   const info=phoneApp?(await api('credential_list',{space:calendarSpace})).credentials.find(row=>row.type==='oauth'&&row.name==='google-calendar-personal'):
    await readJson(await request('calendar/status?'+new URLSearchParams({space:calendarSpace}),{cache:'no-store'}));
   if(current!==calendarGeneration)return;
   const label={connected:'연결됨',reconnect:'재연결 필요',disconnected:'연결 전'}[info.status]||'상태 확인 실패';
   calendarState.textContent=[label,info.account].filter(Boolean).join(' · ');
  }catch{
   if(current===calendarGeneration)calendarState.textContent='상태 확인 실패';
  }
 }
 window.syncCalendarStatus=selected=>{
  if(calendarSpace===selected)return;
  calendarSpace=selected;
  if(section.open){
   if(grant)closeForm();
   generation++;snapshot='';el('credentialRows').replaceChildren();list();
  }
  refreshCalendar();
 };
 document.addEventListener('visibilitychange',()=>{
  if(document.visibilityState==='visible'&&section.open)refresh();
 });
 let editing=null, saving=false, generation=0, snapshot='';
 const legacy=el('legacyKeys');
 async function refreshLegacy(){
  if(!phoneApp||query.get('sharedKeys')!=='1')return;
  legacy.href=nativeUrl('migrate',space);
  try{legacy.hidden=!(await api('credential_legacy_status')).count;}
  catch{legacy.hidden=true;}
 }
 function refresh(){refreshCalendar();refreshLegacy();list();}
 window.addEventListener('focus',()=>{if(section.open)refresh();});
 setInterval(()=>{
  if(section.open&&!document.hidden&&!saving&&form.hidden&&bashForm.hidden&&!section.querySelector('.credentialMenu[open]'))list();
 },10000);
 window.openCredentialForm=pat=>{
  el('preferences').showModal();section.open=true;edit(null);
  if(pat){
   name.value='github.personal';origin.value='https://api.github.com';token.value=pat;
   origin.disabled=scheme.disabled=true;
   status.textContent='GitHub 토큰을 대화로 보내지 않았습니다. 참조 이름을 확인하고 저장하세요.';
   name.focus();
  }
 };
 function closeForm(){
  grant=null;bashForm.hidden=true;bashForm.reset();
  form.reset();token.value='';form.hidden=true;editing=null;add.hidden=false;
 }
 function edit(row){
  closeForm();editing=row;status.textContent='';add.hidden=true;form.hidden=false;
  name.value=row?.name||'';origin.value=row?.origin||'';scheme.value=row&&!row.bearer?'header':'bearer';
  header.value=row?.header||'Authorization';
  for(const field of [name,origin,scheme])field.disabled=!!row;
  header.disabled=!!row||scheme.value==='bearer';
  if(row)status.textContent='토큰을 교체하면 모든 작업 공간의 Bash 허용이 해제됩니다.';
  (row?token:name).focus();
 }
 async function setBash(target,value){
  if(saving||target.space!==calendarSpace||target.space!==space)return;
  const row=target.row;
  saving=true;status.textContent='저장 중…';
  try{
   await api('credential_bash',{bashSpace:target.space,name:row.name,revision:row.revision,previous:row.bashVariable||'',variable:value});
   closeForm();status.textContent=value?'이 작업 공간에서 Bash 사용을 허용했습니다.':'다음 명령부터 Bash 사용을 차단합니다.';
  }catch(error){status.textContent=error.message;}
  finally{saving=false;await list();}
 }
 bashForm.onsubmit=event=>{event.preventDefault();if(grant)setBash(grant,variable.value);};
 el('bashCancel').onclick=closeForm;
 async function list(){
  const current=++generation;
  try{
   const bashSpace=role==='web'&&!phoneApp?calendarSpace:'';
   const result=await api('credential_list',bashSpace?{bashSpace}:{});
   if(current!==generation||!section.open)return;
   const next=JSON.stringify([calendarSpace,result.credentials]);
   if(next===snapshot)return;
   snapshot=next;
   const rows=el('credentialRows');rows.replaceChildren();
   if(!result.credentials.length)rows.textContent=calendarSpace?'등록된 공유 API 키가 없습니다.':'등록된 공유 인증정보가 없습니다.';
   for(const row of result.credentials){
    const entry=document.createElement('div'), label=document.createElement('p');
    const replace=document.createElement('button'), remove=document.createElement('button');
    entry.className='credentialRow';
    const title=document.createElement('strong'), url=document.createElement('span');
    title.textContent=row.name;url.textContent=row.origin;url.title=row.origin;label.append(title,url);
    const menu=document.createElement('details'),toggle=document.createElement('summary'),actions=document.createElement('div');
    menu.name='credential-actions';menu.className='credentialMenu';
    toggle.textContent='⋯';toggle.setAttribute('aria-label',row.name+' 작업');toggle.title=row.name+' 작업';
    actions.className='credentialActions';actions.append(replace,remove);menu.append(toggle,actions);
    if(bashSpace&&row.name!=='google-calendar-personal'){
     const button=document.createElement('button'),target={space:bashSpace,row};
     button.type='button';button.textContent=row.bashVariable?'Bash 허용 해제':'Bash 사용 설정';
     button.setAttribute('aria-label',row.name+' '+button.textContent);
     if(row.bashVariable){
      const detail=document.createElement('span');detail.textContent='Bash · '+row.bashVariable;label.append(detail);
     }
     button.onclick=()=>{
      if(saving||space!==bashSpace)return;
      menu.open=false;
      if(row.bashVariable){setBash(target,'');return;}
      closeForm();grant=target;bashForm.hidden=false;add.hidden=true;status.textContent='';
      el('bashTarget').textContent=el('workspaceName').textContent+' · '+row.name;
      variable.value=row.name.toUpperCase().replace(/[^A-Z0-9_]/g,'_').slice(0,48)+'_PAT';
      variable.focus();variable.select();
     };
     actions.prepend(button);
    }
    remove.className='danger';
    menu.onkeydown=e=>{if(e.key==='Escape'&&menu.open){e.preventDefault();e.stopPropagation();menu.open=false;toggle.focus();}};
    replace.textContent='토큰 교체';replace.setAttribute('aria-label',row.name+' 토큰 교체');
    remove.textContent='삭제';remove.setAttribute('aria-label',row.name+' 삭제');
    replace.onclick=()=>{if(!saving){menu.open=false;edit(row);}};
    remove.onclick=async()=>{
     if(saving||!confirm(row.name+' 공유 인증정보를 웹과 폰에서 삭제할까요?'))return;
     saving=true;
     try{await api('credential_delete',{name:row.name,revision:row.revision});closeForm();status.textContent='삭제했습니다.';}
     catch(error){status.textContent=error.message;}
     finally{saving=false;await list();}
    };
    entry.append(label,menu);rows.append(entry);
   }
  }catch(error){if(current===generation)status.textContent=error.message;}
 }
 function reset(){
  generation++;snapshot='';legacy.hidden=true;closeForm();el('credentialRows').replaceChildren();status.textContent='';
 }
 document.addEventListener('click',event=>{
  const open=section.querySelector('.credentialMenu[open]');
  if(open&&!open.contains(event.target))open.open=false;
 });
 section.ontoggle=()=>{
  calendarSpace=el('calendarSettings').hidden?'':space;
  if(section.open)refresh();else{refreshCalendar();reset();}
 };
 el('preferences').addEventListener('close',()=>{section.open=false;reset();});
 add.onclick=()=>edit(null);el('credentialCancel').onclick=()=>closeForm();
 scheme.onchange=()=>{header.disabled=scheme.value==='bearer';header.value=header.disabled?'Authorization':'X-API-Key';};
 form.onsubmit=async event=>{
  event.preventDefault();if(saving)return;
  const row=editing, data={name:name.value.trim(),token:token.value};
  if(row)data.revision=row.revision;
  else Object.assign(data,{origin:origin.value.trim(),header:header.value.trim(),bearer:scheme.value==='bearer'});
  const submit=form.querySelector('[type=submit]');
  saving=true;submit.disabled=true;status.textContent='저장 중…';
  try{
   await api(row?'credential_replace':'credential_create',data);
   closeForm();status.textContent='저장했습니다.';await list();
  }catch(error){status.textContent=error.message;}
  finally{saving=false;submit.disabled=false;}
 };
})();
