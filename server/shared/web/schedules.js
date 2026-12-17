'use strict';
window.schedules=(()=>{
 const panel=el('schedulePanel'),body=el('scheduleBody'),status=el('scheduleStatus');
 const repeats={daily:'매일',weekdays:'평일',weekly:'매주',once:'한 번'};
 const notices={all:'모든 결과',attention:'실패·확인 필요',important:'중요한 변화',off:'끄기'};
 const days=['월','화','수','목','금','토','일'];
 const writable=()=>role==='web'||phoneApp&&query.get('schedules')==='1';
 const write=(action,data)=>role==='phone'?phoneSetting(action,data):api(action,data);
 let page=0,previous=null,filter='',state='',timer;
 function node(tag,text,cls){
  const v=document.createElement(tag);
  if(text!=null)v.textContent=text;
  if(cls)v.className=cls;
  return v;
 }
 function group(...items){const v=node('div',null,'scheduleGroup');v.append(...items);return v;}
 function btn(text,task,cls){
  const b=node('button',text,cls);b.type='button';
  b.onclick=async()=>{
   const ticket=page;b.disabled=true;status.textContent='';
   try{await task();}catch(e){if(page===ticket)error(e);}finally{b.disabled=false;}
  };
  return b;
 }
 function choices(label,values,value){
  const s=node('select');s.setAttribute('aria-label',label);
  for(const [key,name] of Object.entries(values))s.add(new Option(name,key));
  s.value=value;return s;
 }
 function time(value,zone){
  return value?new Intl.DateTimeFormat('ko-KR',{dateStyle:'medium',timeStyle:'short',timeZone:zone}).format(new Date(value*1000)):'없음';
 }
 function cadence(s){
  return [repeats[s.repeat],s.repeat==='weekly'?days[Number(s.day)-1]+'요일':s.day,s.clock,s.zone].filter(Boolean).join(' ');
 }
 function error(e){status.textContent=e.message||connectionMessage;panel.scrollTop=0;}
 function begin(title,back){
  clearTimeout(timer);page++;previous=back;status.textContent='';body.replaceChildren();
  el('scheduleTitle').textContent=title;el('scheduleBack').hidden=!back;
  if(!panel.open)panel.showModal();
  panel.scrollTop=0;el('scheduleTitle').focus({preventScroll:true});
  return page;
 }
 async function load(title,back,read,display){
  const id=begin(title,back);body.textContent='불러오는 중…';
  try{const result=await read();if(id!==page||!panel.open)return;body.replaceChildren();display(result);}
  catch(e){if(id===page){error(e);body.replaceChildren(btn('다시 시도',()=>load(title,back,read,display)));}}
 }
 function back(){
  if(!panel.open)return false;
  if(previous)previous();else panel.close();
  return true;
 }
 panel.oncancel=e=>{e.preventDefault();back();};
 panel.onclose=()=>{clearTimeout(timer);page++;previous=null;body.replaceChildren();};
 el('scheduleClose').onclick=()=>panel.close();
 el('scheduleBack').onclick=back;
 el('openSchedules').onclick=()=>open();
 function open(owner=''){filter=owner;state='';list();}
 const spaces=()=>Object.fromEntries(catalog.spaces.map(s=>[s.id,s.title]));
 function entry(name,meta,detail,task){
  const b=btn('',task,'scheduleEntry');
  b.append(node('strong',name),node('small',meta),node('span',detail));
  const row=node('div',null,'scheduleRow');row.append(b);return row;
 }
 function list(){
  load('예약 작업',null,()=>api('schedule_list'),({schedules,notices:unread=[]})=>{
   const owner=choices('작업 공간 필터',{'':'전체 작업 공간',...spaces()},filter);
   const mode=choices('예약 상태',{'':'전체 상태',on:'사용 중',off:'정지·종료',active:'실행 중',failed:'확인 필요'},state);
   const controls=group(owner,mode);
   if(writable()&&catalog.spaces.length)controls.append(btn('새 예약',()=>edit({space:filter||space},list),'primary'));
   body.append(controls);
   if(!writable())body.append(node('p','예약을 변경하려면 앱을 업데이트하거나 웹에서 로그인하세요.','scheduleNote'));
   const rows=node('div');body.append(rows);
   function render(){
    filter=owner.value;state=mode.value;rows.replaceChildren();
    const pending=unread.filter(n=>!filter||filter===n.space);
    if(pending.length&&!state){
     rows.append(node('h2','읽지 않은 결과'));
     for(const n of pending)rows.append(entry(n.name,spaces()[n.space]+' · '+time(n.due,schedules.find(s=>s.id===n.schedule)?.zone),labels[n.state],()=>detail(n.schedule,n.turn)));
     rows.append(node('h2','예약 목록'));
    }
    for(const s of schedules){
     if(filter&&s.space!==filter)continue;
     if(state==='on'&&!s.enabled||state==='off'&&s.enabled||state==='active'&&!active.has(s.last_state)||
        state==='failed'&&!s.last_error&&!['failed','unknown','approval'].includes(s.last_state))continue;
     const when=s.enabled?'다음 실행 '+time(s.next_at,s.zone):s.last_error?'확인 필요':s.repeat==='once'&&s.last_state?'종료':'일시 정지';
     rows.append(entry(s.name,s.workspace+' · '+cadence(s),when+(s.last_state?' · 최근 '+labels[s.last_state]:''),()=>historyPage(s.id)));
    }
    if(!rows.childElementCount)rows.append(node('p',catalog.spaces.length?'표시할 예약이 없습니다.':'먼저 작업 공간을 만들어 주세요.','scheduleInfo'));
   }
   owner.onchange=mode.onchange=render;render();
  });
 }
 function edit(s,back,creationId){
  const ticket=begin(s.id?'예약 수정':'새 예약',back);
  const form=node('form'),name=node('input'),prompt=node('textarea'),clock=node('input'),zone=node('input'),date=node('input');
  const owner=choices('작업 공간',spaces(),s.space||space),repeat=choices('반복',repeats,s.repeat||'daily');
  const day=choices('요일',Object.fromEntries(days.map((d,i)=>[i+1,d+'요일'])),s.repeat==='weekly'?s.day:'1');
  const notify=choices('완료 알림',notices,s.notify||'all');
  owner.disabled=!!s.id;owner.required=true;name.value=s.name||'';name.maxLength=100;
  prompt.value=s.prompt||'';prompt.rows=5;prompt.maxLength=7500;
  prompt.placeholder='예를 들어 지정한 사이트에서 전날 IT 뉴스를 조사하고 출처가 포함된 HTML 보고서 한 개를 만들어 주세요.';
  clock.type='time';clock.value=s.clock||'10:00';zone.value=s.zone||'Asia/Seoul';
  date.type='date';date.value=s.repeat==='once'?s.day:'';
  for(const field of [name,prompt,clock,zone,repeat,day,date,notify])field.required=true;
  function field(text,control){const l=node('label',text);l.append(control);return l;}
  const weekday=field('요일',day),once=field('날짜',date);
  function toggle(){
   day.disabled=weekday.hidden=repeat.value!=='weekly';
   date.disabled=once.hidden=repeat.value!=='once';
  }
  repeat.onchange=toggle;toggle();
  const forecast=node('p',null,'scheduleInfo');
  const save=node('button',s.id?'변경 저장':'예약 등록','primary');
  const key=s.id||creationId||crypto.randomUUID();
  function values(){
   return {id:key,rev:s.rev,space:owner.value,name:name.value.trim(),prompt:prompt.value.trim(),repeat:repeat.value,
    day:repeat.value==='once'?date.value:repeat.value==='weekly'?day.value:'',clock:clock.value,zone:zone.value.trim(),notify:notify.value};
  }
  let revision=0,confirmed='';
  async function preview(){
   const serial=++revision;confirmed='';save.disabled=true;
   if(!form.checkValidity()){forecast.textContent='필수 항목을 입력하면 다음 실행 시각을 확인할 수 있습니다.';return;}
   const data=values();
   try{
    const r=await api('schedule_preview',data);
    if(ticket!==page||serial!==revision)return;
    forecast.textContent=(s.id&&!s.enabled?'정지 상태로 저장 · 재개 시 ':'다음 실행 ')+time(r.next_at,data.zone)+' · '+data.zone;
    confirmed=JSON.stringify(data);save.disabled=false;
   }catch(e){if(serial===revision)forecast.textContent=e.message;}
  }
  form.oninput=()=>{revision++;confirmed='';save.disabled=true;clearTimeout(timer);timer=setTimeout(preview,200);};
  form.onsubmit=async e=>{
   e.preventDefault();const data=values();
   if(save.disabled||confirmed!==JSON.stringify(data))return;
   save.disabled=true;
   try{
    const r=await write(s.id?'schedule_edit':'schedule_create',data);
    if(ticket===page){historyPage(r.id,s.id?'변경을 저장했습니다.':'예약을 등록했습니다.');refresh();}
   }catch(e){if(ticket===page){error(e);save.disabled=false;}}
  };
  form.append(field('작업 공간',owner));
  if(!s.id&&!creationId){
   const example=btn('IT 뉴스 예시 채우기',()=>{
    if((prompt.value||name.value)&&!confirm('이름과 작업 지시를 예시로 바꿀까요?'))return;
    name.value='아침 IT 뉴스';
    prompt.value='GeekNews(https://news.hada.io/)와 Hacker News(https://news.ycombinator.com/)에서 IT 뉴스를 찾아 주세요. '
     +'예약 시간대 기준 전날 0시부터 당일 0시 전까지 공개된 원문만 포함하고, 날짜와 출처를 확인하세요. '
     +'공간의 스킬, 템플릿, 이전 보고서를 참고해 중복을 합치고 중요도와 이유를 설명하세요. 필요한 내용은 추가 조사하세요. '
     +'접근 실패나 확인이 어려운 항목은 따로 명시하고 확인한 내용으로 원문 링크가 담긴 HTML 한 파일을 뉴스/YYYY-MM-DD.html에 전날 날짜로 저장하고 짧은 요약을 남겨 주세요.';
    prompt.focus();preview();
   });
   form.append(group(example));
  }
  form.append(field('예약 이름',name),field('작업 지시',prompt),
   group(field('반복',repeat),weekday,once,field('시각',clock)),group(field('시간대',zone),field('완료 알림',notify)),
   forecast,node('p','앱을 닫아도 서버의 Ubuntu FreeHand 계정으로 최대 10분, 모델 호출 16회까지 실행합니다. 이 공간의 일반 파일·스킬과 공개 웹 검색을 사용하며 결과는 작업 지시에 적은 경로에 저장합니다. 경로를 생략하면 작업 공간 최상위에 저장하고, 같은 이름이 있으면 번호를 붙입니다. 휴대폰, 공유 브라우저, 등록한 키, 외부 전송 도구는 사용하지 않습니다.','scheduleNote'),group(btn('취소',back),save));
  body.append(form);preview();
 }
 function historyPage(id,receipt){
  const again=()=>historyPage(id);
  load('예약 상세',list,()=>api('schedule_history',{id}),({schedule:s,runs})=>{
   const ticket=page;
   if(receipt)body.append(node('p',receipt,'scheduleInfo'));
   body.append(node('h2',s.name),node('small',spaces()[s.space]+' · Ubuntu FreeHand · '+cadence(s)),
    node('p',s.prompt,'scheduleInfo'),node('p',(s.enabled?'다음 실행 '+time(s.next_at,s.zone):'예약 비활성')+' · 알림 '+notices[s.notify],'scheduleNote'));
   if(s.last_error)body.append(node('p',s.last_error,'danger'));
   const request=crypto.randomUUID();
   async function change(op){
    if(op==='delete'&&!confirm('이 예약과 실행 이력을 목록에서 삭제할까요? 작업 공간 파일은 유지됩니다.'))return;
    const r=await write('schedule_'+op,{id,rev:s.rev,request});
    if(page!==ticket)return;
    if(op==='delete')list();else if(op==='run')detail(id,r.turn);else again();
   }
   if(writable())body.append(group(btn('지금 실행',()=>change('run'),'primary'),btn('수정',()=>edit(s,again)),
    btn(s.enabled?'일시 정지':'재개',()=>change(s.enabled?'pause':'resume')),btn('삭제',()=>change('delete'),'danger')));
   body.append(group(node('h2','실행 이력'),btn('새로고침',again)));
   if(!runs.length)body.append(node('p','아직 실행한 기록이 없습니다.','scheduleNote'));
   function records(items){
    for(const r of items)body.append(entry(time(r.due,s.zone),r.summary,labels[r.state],()=>detail(id,r.turn)));
    if(items.length===30){
     const more=btn('이전 실행 더보기',async()=>{
      const r=await api('schedule_history',{id,before:items.at(-1).seq});
      if(ticket===page){more.remove();records(r.runs);}
     });body.append(more);
    }
   }
   records(runs);
  });
 }
 // Rebuild only passive content. Never insert the agent's document in this origin.
 function report(text){
  const source=node('template');source.innerHTML=text;
  const safe=node('article',null,'scheduleReport');
  const allowed=new Set('p br hr h1 h2 h3 h4 h5 h6 div section article header main footer ul ol li pre code em strong b i small blockquote time a'.split(' '));
  function copy(from,to,level){
   if(level>60)return;
   for(const c of from.childNodes){
    if(c.nodeType===3){to.append(c.data);continue;}
    const tag=c.localName;
    if(!tag||['script','style','title','noscript','iframe','object','svg'].includes(tag))continue;
    if(!allowed.has(tag)){copy(c,to,level+1);continue;}
    const out=node(tag);
    if(tag==='a'&&/^https?:\/\//i.test(c.getAttribute('href')||'')){out.href=c.getAttribute('href');out.rel='noopener noreferrer';out.target='_blank';}
    copy(c,out,level+1);to.append(out);
   }
  }
  copy(source.content,safe,0);return safe;
 }
 function elapsed(ms){
  if(ms<1000)return ms+'ms';
  const sec=Math.floor(ms/1000),min=Math.floor(sec/60);
  return (min?min+'분 ':'')+sec%60+'초';
 }
 function span(events,now){
  const start=events.find(e=>e.kind==='turn'&&e.state==='running');
  const end=events.find(e=>e.kind==='turn'&&['completed','failed','cancelled','unknown'].includes(e.state));
  if(!start||!(end||now))return '';
  const seconds=(end?.stamp||now)-start.stamp;
  return seconds>0?elapsed(seconds*1000):'1초 미만';
 }
 function tabs(result,log,showLog){
  const bar=group(btn('결과',result),btn('실행 로그',log));
  bar.classList.add('runTabs');bar.setAttribute('role','group');bar.setAttribute('aria-label','회차 보기');
  for(const [i,b] of [...bar.children].entries()){
   b.setAttribute('aria-pressed',String(i===Number(showLog)));
   if(i===Number(showLog))b.onclick=null;
  }
  return bar;
 }
 function logStatus(data,now){
  const live=active.has(data.state)&&data.state!=='unknown';
  return [labels[data.state],span(data.events,now),live?'자동 갱신':''].filter(Boolean).join(' · ');
 }
 function renderLog(target,data,zone){
  const {entries,events,files,now,state}=data;
  const live=active.has(state)&&state!=='unknown';
  const clock=new Intl.DateTimeFormat('ko-KR',{hourCycle:'h23',hour:'2-digit',minute:'2-digit',second:'2-digit',timeZone:zone});
  const fragment=document.createDocumentFragment();
  const calls=entries.filter(e=>e.kind==='modelCall');
  const metered=calls.filter(e=>Number.isInteger(e.inputTokens)&&Number.isInteger(e.outputTokens));
  const total=k=>metered.reduce((n,e)=>n+e[k],0).toLocaleString('ko-KR');
  const meta=node('section',null,'runMeta');
  meta.append(node('strong',logStatus(data,now)));
  if(events.length)meta.append(node('span',time(events[0].stamp,zone)+' · '+clock.resolvedOptions().timeZone));
  const models=[...new Set(calls.map(e=>e.model).filter(Boolean))];
  meta.append(node('span',[data.host==='phone'?'Android':'Ubuntu',...models,calls.length?'모델 호출 '+calls.length+'회':''].filter(Boolean).join(' · ')));
  if(metered.length)meta.append(node('span','입력 '+total('inputTokens')+' · 출력 '+total('outputTokens')+' 토큰'+(metered.length<calls.length?' (확인된 호출만)':'')));
  else if(calls.length)meta.append(node('span','토큰 사용량 미제공'));
  fragment.append(meta);
  function fold(key,title,text){
   const d=node('details');d.dataset.logKey=key;d.append(node('summary',title),node('pre',text));return d;
  }
  if(data.prompt)fragment.append(fold('prompt','실행 당시 지시문',data.prompt));
  if(files.length){
   const list=node('div',null,'runFiles');
   for(const file of files)list.append(node('span',(file.input?'입력':'결과')+' · '+file.path+' · v'+file.version));
   fragment.append(node('h3','연결된 파일'),list);
  }
  fragment.append(node('h3','실행 기록'),node('small','시각 기록이 없으면 —로 표시합니다.'));
  const timeline=node('ol',null,'runTimeline');
  function line(stamp,phase,content){
   const li=node('li');li.dataset.phase=phase;
   li.append(node('time',stamp?clock.format(stamp):'—'),content);timeline.append(li);
  }
  const stages=events.filter(e=>e.kind==='turn');
  const order=[];
  for(const e of stages){
   const end=['completed','failed','cancelled','unknown','unresolved','expired'].includes(e.state);
   order.push({at:end?Infinity:e.stamp*1000,show:()=>line(e.stamp*1000,e.state,node('span',e.state==='running'?'실행 시작':labels[e.state]||e.state))});
  }
  for(const [i,e] of entries.entries()){
   const model=e.kind==='modelCall',retry=e.kind==='modelRetry';
   const stamp=e.startedMs||e.endedMs;
   let phase=e.state;
   if(!live&&['inProgress','started'].includes(phase))phase='unfinished';
   const status=({inProgress:'실행 중',started:'시작',returned:'반환',succeeded:'완료',declined:'거절됨',waiting:'대기 요청',unfinished:'종료 기록 없음',incomplete:'일부 완료'})[phase]||labels[phase]||phase;
   const title=model?'모델 호출':retry?'모델 재시도 '+(e.attempt||1)+'회차':e.label;
   const duration=e.startedMs&&e.endedMs?elapsed(Math.max(0,e.endedMs-e.startedMs)):'';
   const summary=[title,status,duration].filter(Boolean).join(' · ');
   const lines=[];
   if(e.model)lines.push(e.model);
   if(e.inputTokens!=null)lines.push('입력 '+e.inputTokens+' 토큰');
   if(e.outputTokens!=null)lines.push('출력 '+e.outputTokens+' 토큰');
   if(e.httpStatus)lines.push('HTTP '+e.httpStatus);
   if(e.waitMs!=null)lines.push('재시도 대기 '+elapsed(e.waitMs));
   if(e.command)lines.push('$ '+e.command);
   if(e.exitCode!=null&&!e.result?.startsWith('종료 코드 '))lines.push('종료 코드 '+e.exitCode);
   if(e.result)lines.push(e.result);
   if(e.limited)lines.push('길이 제한으로 명령이나 출력 일부가 생략될 수 있습니다.');
   const key=e.kind?'model'+i:'tool'+(e.index??i);
   const content=lines.length?fold(key,summary,lines.join('\n')):node('span',summary);
   order.push({at:stamp||Number.MAX_SAFE_INTEGER,show:()=>line(stamp,phase,content)});
  }
  for(const event of order.sort((a,b)=>a.at-b.at))event.show();
  fragment.append(timeline.children.length?timeline:node('p','아직 기록된 실행 단계가 없습니다.'));
  if(data.failure)fragment.append(node('h3','종료 시 응답'),node('p',data.failure,'scheduleCopy danger'));
  const opened=new Set([...target.querySelectorAll('details[open]')].map(d=>d.dataset.logKey));
  const focused=document.activeElement?.closest('details')?.dataset.logKey;
  const top=panel.scrollTop;
  target.replaceChildren(fragment);
  for(const d of target.querySelectorAll('details')){
   d.open=opened.has(d.dataset.logKey);
   if(d.dataset.logKey===focused)d.firstChild.focus({preventScroll:true});
  }
  panel.scrollTop=top;
 }
 function log(row,scheduled){
  const ticket=begin('실행 로그',scheduled.result);
  body.append(node('h2',scheduled.name),tabs(scheduled.result,null,true));
  const output=node('div','불러오는 중…','runLog');body.append(output);
  let current;
  async function poll(){
   if(ticket!==page||!panel.open)return;
   try{
    const data=await api('execution_log',{chat:row.chat,id:row.id,rev:current?.rev});
    if(ticket!==page||!panel.open)return;
    status.textContent='';
    if(data.unchanged){
     output.querySelector('.runMeta strong').textContent=logStatus(current,data.now);
    }else{
     renderLog(output,data,scheduled.zone);
     current=data;
     if(!active.has(data.state)||data.state==='unknown')return;
    }
    timer=setTimeout(poll,2000);
   }catch(e){
    if(ticket!==page||!panel.open)return;
    status.textContent=e.message||connectionMessage;
    if(!current)output.replaceChildren();
    const retry=btn('다시 시도',()=>{retry.remove();poll();});
    output.prepend(retry);
   }
  }
  poll();
 }
 function detail(id,turn){
  const again=()=>detail(id,turn);
  load('실행 결과',()=>historyPage(id),()=>api('schedule_result',{id,turn}),({run:r,files,due,schedule:s})=>{
   const ticket=page;
   if(!active.has(r.state)||r.state==='unknown')api('schedule_seen',{turn}).then(refresh).catch(error);
   body.append(node('h2',s.name),node('small',[time(due,s.zone),labels[r.state],span(r.events||[])].filter(Boolean).join(' · ')),
    tabs(null,()=>log(r,{name:s.name,zone:s.zone,result:again}),false));
   if(r.answer)body.append(node('p',r.answer,'scheduleCopy'));
   else if(r.state==='failed')body.append(node('p','실행에 실패했습니다. 계정 연결과 실행 기록을 확인하세요.','danger'));
   for(const file of files){
    const link=node('a',file.path+' · v'+file.version+' 다운로드');
    link.href='file?'+new URLSearchParams({space:s.space,id:file.id});link.download=file.path.split('/').pop();
    const actions=group(link);
    if(/\.html?$/i.test(file.path)&&file.size<=2*1024*1024){
     actions.prepend(btn('보고서 열기',async()=>{
      const text=await (await request(link.href)).text();if(page!==ticket)return;
      begin('보고서',again);body.append(report(text));
     }));
    }
    body.append(actions);
   }
   if(active.has(r.state)){
    const command=r.state==='unknown'?'acknowledge':'cancel';
    body.append(group(btn('새로고침',again),btn(command==='cancel'?'실행 중지':'결과 미상 확인',async()=>{
     if(!confirm(command==='cancel'?'이 실행을 중지할까요?':'실제 작업 결과를 확인했나요? 다음 예약부터 다시 실행됩니다.'))return;
     await api(command,{chat:r.chat,id:r.id});if(page===ticket)again();
    })));
    if(r.state!=='unknown')timer=setTimeout(()=>{if(ticket===page&&!body.contains(document.activeElement))again();},4000);
   }else{
    const requestId=crypto.randomUUID();
    body.append(group(btn('이어서 대화하기',async()=>{
     const next=await api('schedule_continue',{id,turn,request:requestId});
     if(page!==ticket)return;
     panel.close();space=next.space;expandedSpaces.add(space);choose(next.chat);navigation(false);await refresh();
    },'primary')));
   }
  });
 }
 function sync(data){
  el('openSchedules').hidden=quickComposer;
  const badge=el('scheduleBadge'),count=data.scheduleUnread||0;
  badge.hidden=!count;badge.textContent=count;badge.setAttribute('aria-label','읽지 않은 결과 '+count+'개');
  const id=query.get('scheduleId'),turn=query.get('scheduleRun');
  if(!quickComposer&&id&&turn){
   query.delete('scheduleId');query.delete('scheduleRun');
   const url=new URL(location.href);url.searchParams.delete('scheduleId');url.searchParams.delete('scheduleRun');
   history.replaceState(null,'',url);detail(id,turn);
  }
 }
 function proposal(answer,row){
  if(row.state!=='completed'||!writable())return;
  const blocks=answer.querySelectorAll('code.language-schedule');
  if(blocks.length!==1)return;
  const code=blocks[0];
  let draft;
  try{draft=JSON.parse(code.textContent);}catch{return;}
  const verbs={create:'등록',edit:'수정',pause:'일시 정지',resume:'재개',delete:'삭제'};
  if(!draft||typeof draft.op!=='string'||!Object.hasOwn(verbs,draft.op))return;
  const owner=space,op=draft.op,action=verbs[op],close=()=>panel.close();
  const card=node('div',null,'scheduleInfo scheduleDraft');
  card.append(node('strong','예약 '+action+' 제안'),node('small','검토 후 직접 확인해야 적용됩니다.'));
  if(draft.name)card.append(node('span',String(draft.name)));
  card.append(btn('예약 검토',()=>{
   if(owner!==space)return;
   load('예약 '+action+' 확인',null,()=>api('schedule_list',{space:owner}),({schedules})=>{
    const changes={};
    for(const k of ['name','prompt','zone','repeat','day','clock','notify']){
     if(typeof draft[k]==='string')changes[k]=draft[k];
    }
    if(op==='create'){
     if(schedules.some(s=>s.id===row.id)){historyPage(row.id);return;}
     edit({...changes,space:owner},close,row.id);return;
    }
    const target=schedules.find(s=>s.id===draft.id&&s.rev===draft.rev);
    if(!target){
     body.append(node('p','대상이 없거나 변경되었습니다. 예약 목록에서 다시 선택하세요.'),btn('예약 목록',()=>open(owner)));return;
    }
    if(op==='edit'){edit({...target,...changes},close);return;}
    const ticket=page;
    body.append(node('h2',target.name),node('small',target.workspace+' · '+cadence(target)),node('p',target.prompt,'scheduleInfo'),
     node('p',op==='delete'?'예약과 실행 이력을 목록에서 삭제합니다. 작업 공간 파일은 유지됩니다.':'이 예약을 '+action+'할까요?'),
     group(btn('취소',close),btn('예약 '+action,async()=>{
      await write('schedule_'+op,{id:target.id,rev:target.rev});
      if(ticket!==page)return;
      if(op==='delete')open(owner);else historyPage(target.id,'변경을 저장했습니다.');
     },op==='delete'?'danger':'primary')));
   });
  }));
  code.closest('.codeBlock').replaceWith(card);
 }
 return {open,back,sync,proposal};
})();
