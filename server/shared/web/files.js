'use strict';
(()=>{
 const $=id=>document.getElementById(id);
 let rangeStart=null,rangeEnd=null,cellRange='';
 let workspace='',conversation='',cursor='',selected=null,page=1,pages=1,source=false,preview=null,serial=0,objectUrl='';
 const small=matchMedia('(max-width:799px)');
 const expanded=new Set(['']),marked=new Set();
 let picking=false,multiple=false;
 const batch=$('fileBatch');
 let selectionAnchor='',moveDrag=null,hoverPath=null,hoverTimer;
 let directories=new Map(),treeRequest=0,refreshing=false,searchTimer;
 const divider=$('fileDivider');
 let preferredWidth=Number(sessionStorage.getItem('shared.fileWidth')),drag=null;
 function sizePanel(width=preferredWidth){
  if(divider.hidden)return;
  const available=$('app').clientWidth;
  const combined=$('app').classList.contains('browserOpen')&&available>=1100;
  const reserved=combined?Math.max(340,available*.37)+200:320;
  const min=260,max=Math.max(min,available-$('navigation').offsetWidth-divider.offsetWidth-reserved);
  const px=Math.max(min,Math.min(max,Math.round(width||(selected?420:300))));
  layoutFor('app').setProperty('--file-width',px+'px');
  divider.setAttribute('aria-valuemin',min);divider.setAttribute('aria-valuemax',max);
  divider.setAttribute('aria-valuenow',px);divider.setAttribute('aria-valuetext',px+' 픽셀');
  return px;
 }
 function controls(){
  const open=!$('filePanel').hidden;
  const toggle=$('toggleFiles'),label=open?'파일 닫기':'파일 열기';
  $('app').classList.toggle('filesOpen',open);
  toggle.setAttribute('aria-expanded',String(open));toggle.setAttribute('aria-label',label);toggle.title=label;
  divider.hidden=!open||small.matches;sizePanel();
  const covered=(open||!$('browserPanel').hidden||!$('terminalPanel').hidden)&&small.matches;
  document.querySelector('.thread').inert=covered||$('app').classList.contains('navOpen');
  $('navigation').inert=covered;
 }
 window.updateFilePanelLayout=()=>sizePanel();
 small.addEventListener('change',controls);window.addEventListener('resize',()=>sizePanel());
 divider.onpointerdown=e=>{
  if(!e.isPrimary||e.button!==0)return;
  drag={id:e.pointerId,x:e.clientX,width:$('filePanel').offsetWidth};
  divider.setPointerCapture(e.pointerId);divider.classList.add('dragging');divider.focus();e.preventDefault();
 };
 divider.onpointermove=e=>{
  if(drag?.id===e.pointerId)sizePanel(drag.width+drag.x-e.clientX);
 };
 divider.onlostpointercapture=()=>{
  if(!drag)return;
  preferredWidth=Number(divider.getAttribute('aria-valuenow'));sessionStorage.setItem('shared.fileWidth',preferredWidth);
  drag=null;divider.classList.remove('dragging');
 };
 divider.onkeydown=e=>{
  const width=Number(divider.getAttribute('aria-valuenow'));
  const widths={ArrowLeft:width+32,ArrowRight:width-32,Home:260,End:Infinity};
  if(!Object.hasOwn(widths,e.key))return;
  e.preventDefault();preferredWidth=sizePanel(widths[e.key]);sessionStorage.setItem('shared.fileWidth',preferredWidth);
 };
 function reset(){
  batch.close();
  dismissMenu(false);
  clearTimeout(searchTimer);serial++;treeRequest++;refreshing=false;selected=null;preview=null;sizePanel();
  $('treeTools').hidden=false;$('detailTools').hidden=true;
  if(objectUrl)URL.revokeObjectURL(objectUrl);objectUrl='';
  $('filePreview').replaceChildren();$('fileDetail').hidden=true;$('fileList').hidden=false;$('fileStatus').textContent='';
 }
 function close(){
  clearSelection();
  reset();$('filePanel').hidden=true;controls();$('toggleFiles').focus();
 }
 function show(){window.hideSharedTerminal?.();$('filePanel').hidden=false;controls(); }
 window.filePanelSync=(id,chatId)=>{
  $('toggleFiles').disabled=!id;
  $('attachFile').disabled=!chatId;
  conversation=chatId;
  if(workspace===id)return;
  workspace=id;cursor='';clearSelection();endMove();expanded.clear();expanded.add('');directories.clear();$('fileSearch').value='';reset();
  if(!id){close();return;}
  if(!$('filePanel').hidden)list();
 };
 function button(label,click,cls){
  const node=document.createElement('button');node.textContent=label;node.onclick=click;if(cls)node.className=cls;return node;
 }
 const tree=$('fileEntries');
 let pressingTree=false,deferredTreePaint=false;
 tree.addEventListener('pointerdown',()=>{pressingTree=true;},true);
 function finishTreePress(){
  if(!pressingTree)return;
  setTimeout(()=>{pressingTree=false;if(deferredTreePaint){deferredTreePaint=false;drawList();}},0);
 }
 for(const event of ['pointerup','pointercancel','dragend'])window.addEventListener(event,finishTreePress,true);
 window.addEventListener('blur',finishTreePress);
 const parent=path=>path.split('/').slice(0,-1).join('/');
 const child=(path,name)=>path?path+'/'+name:name;
 function targetFolder(){
  if(!cursor)return '';
  if($('fileSearch').value.trim())return visibleItems().find(item=>item.dataset.path===cursor)?.hasAttribute('aria-expanded')?cursor:parent(cursor);
  const dir=parent(cursor);
  return directories.get(dir)?.find(r=>r.name===cursor.split('/').pop())?.folder?cursor:dir;
 }
 function visibleItems(){return Array.from(tree.querySelectorAll('[role=treeitem]'));}
 function markOnly(path){
  picking=multiple=false;
  marked.clear();if(path)marked.add(path);selectionAnchor=cursor=path;
 }
 function clearSelection(startPicking=false){
  picking=startPicking;multiple=false;marked.clear();selectionAnchor='';paintSelection();
 }
 function paintSelection(){
  const active=picking||(multiple&&marked.size>0);
  $('fileFilter').hidden=active;$('fileSelection').hidden=!active;
  $('selectionCount').textContent=marked.size+'개 선택';
  $('moveSelection').disabled=$('deleteSelection').disabled=!marked.size;
  tree.classList.toggle('selecting',picking);
  for(const item of visibleItems()){
   const path=item.dataset.path;
   item.tabIndex=path===cursor?0:-1;
   item.setAttribute('aria-selected',String(marked.has(path)));
  }
 }
 function selectRow(path,event){
  const toggle=event.ctrlKey||event.metaKey||(picking&&!event.shiftKey&&(event.type==='click'||event.key===' '));
  if(!path||(!toggle&&!event.shiftKey))return false;
  // Expanding a folder should not implicitly include it when picking its children.
  const withinFolder=!multiple&&!picking&&cursor&&path.startsWith(cursor+'/');
  if(withinFolder)marked.clear();
  multiple=true;
  if(event.shiftKey){
   const paths=visibleItems().map(item=>item.dataset.path).filter(Boolean);
   if(withinFolder)selectionAnchor=paths.find(p=>p.startsWith(cursor+'/'));
   let start=paths.indexOf(selectionAnchor),end=paths.indexOf(path);
   if(start<0){start=paths.indexOf(cursor);if(start<0)start=0;selectionAnchor=paths[start];}
   if(!toggle)marked.clear();
   for(const entry of paths.slice(Math.min(start,end),Math.max(start,end)+1))marked.add(entry);
  }else{
   if(marked.has(path))marked.delete(path);else marked.add(path);
   selectionAnchor=path;
  }
  cursor=path;paintSelection();return true;
 }
 function activate(path,isFolder){
  markOnly(path);
  if(!isFolder){paintSelection();open(path);return;}
  if($('fileSearch').value.trim()){window.showWorkspaceEntry(workspace,path);return;}
  if(expanded.has(path))expanded.delete(path);else expanded.add(path);
  drawList(true);refreshTree(false,true);
 }
 let uploadDirectory=null;
 function insertPath(value){
  const input=$('prompt');
  if(small.matches)close();
  input.setRangeText(value,input.selectionStart,input.selectionEnd,'end');
  input.dispatchEvent(new Event('input'));input.focus();
 }
 async function download(owner,path,chat){
  const {versions}=await api('file_versions',{space:owner,path});
  if(owner!==workspace||chat!==conversation)return;
  const link=document.createElement('a');
  link.href='file?'+new URLSearchParams({space:owner,id:versions[0].id});
  link.download=path.split('/').pop();link.click();
 }
 function showMenu(item,path,isFolder,x,y){
  if(marked.has(path)&&marked.size>1){
   openMenu(item,'선택한 항목 작업',x,y,[
    ['선택 항목 이동',()=>batchDialog(false)],
    ['선택 항목 삭제',()=>batchDialog(true),'danger']
   ]);
   return;
  }
  const owner=workspace,chat=conversation;
  const actions=[];
  const name=path.split('/').pop(), relative=path||'.';
  const fields={space:owner,path};
  const stillHere=()=>owner===workspace;
  function action(label,run,group){
   actions.push([label,async()=>{
    if(!stillHere())return;
    try{await run();}catch(e){if(stillHere())$('fileStatus').textContent=e.message;}
   },group]);
  }
  if(!isFolder)action('버전 및 파일 정보',()=>open(path,null,{detail:true}));
  if(path)action('상대 경로 복사',async()=>{await navigator.clipboard.writeText(relative);if(stillHere())$('fileStatus').textContent='경로를 복사했습니다.';});
  if(isFolder&&chat&&path)action('대화에 폴더 경로 넣기',()=>{if(chat===conversation)insertPath(relative+' ');});
  if(!isFolder){
   const version=async()=>(await api('file_versions',fields)).versions[0];
   if(chat&&window.canAttachToBrowser?.(chat))action('브라우저에 파일 첨부',async()=>{
    const file=await version();
    if(!stillHere()||chat!==conversation)return;
    await window.attachToBrowser(chat,file.id,1);
   });
   if(chat)action('대화에 파일 첨부',async()=>{
    const file=await version();if(!stillHere()||chat!==conversation)return;
    attachVersion(chat,file);if(small.matches)close();$('prompt').focus();
   });
   action('다운로드',()=>download(owner,path,chat));
  }else{
   action('새 폴더',async()=>{const childName=prompt('새 폴더 이름')?.trim();if(!childName)return;if(childName.includes('/'))throw Error('이름만 입력해 주세요');await api('file_mkdir',{space:owner,path:child(path,childName)});if(stillHere()){expanded.add(path);await refreshTree();}},path?'menuGroup':undefined);
   action('여기에 파일 올리기',()=>pickUpload(owner,path,false));
   action('여기에 폴더 올리기',()=>pickUpload(owner,path,true));
  }
  if(path){
   action('이름 변경',async()=>{const row=await api('file_info',fields);if(!stillHere())return;const value=prompt('새 이름',name)?.trim();if(!value||value===name)return;const r=await api('file_rename',{...fields,name:value,base:row.token});if(stillHere()){cursor=r.path;await refreshTree();}},'menuGroup');
   action('삭제',async()=>{
    const row=await api(isFolder?'folder_info':'file_info',fields);
    const contents=isFolder?' 및 하위 항목 '+row.count+'개':'';
    if(!stillHere()||!confirm('“'+path+'”'+contents+'을 웹과 폰에서 삭제할까요?'))return;
    await api(isFolder?'remove_folder':'sync_remove',{...fields,base:row.token});
    if(stillHere())await refreshTree();
   },'danger');
  }
  openMenu(item,'파일 작업',x,y,actions);
 }
 function branch(path,name,isFolder,size,searchResult=false){
   const item=document.createElement('div'),row=document.createElement('div');
   item.setAttribute('role','treeitem');item.dataset.path=path;
   item.setAttribute('aria-label',name);row.className='fileEntry';item.append(row);
   const icon=$(isFolder?'spaceRow':'documentIcon').content.querySelector('svg').cloneNode(true);
   const label=textNode('span',name);label.className='fileLabel';label.title=path||name;
   row.append(icon,label);
   if(searchResult&&parent(path))label.append(textNode('small',parent(path)));
   const opened=isFolder&&!searchResult&&expanded.has(path);
   if(isFolder)item.setAttribute('aria-expanded',String(opened));
   else row.append(textNode('small',size>=1048576?(size/1048576).toFixed(1)+' MB':size>=1024?Math.ceil(size/1024)+' KB':size+' B'));
   row.draggable=Boolean(path);
   row.onclick=e=>{
    if(selectRow(path,e)){item.focus({preventScroll:true});return;}
    activate(path,isFolder);
   };
   item.setAttribute('aria-haspopup','menu');
   const more=button('⋯',e=>{e.stopPropagation();const box=more.getBoundingClientRect();showMenu(item,path,isFolder,box.left,box.bottom);},'fileMore');
   more.type='button';more.tabIndex=-1;more.setAttribute('aria-label',(name||'작업 공간')+' 작업');row.append(more);
   item.oncontextmenu=e=>{e.preventDefault();e.stopPropagation();showMenu(item,path,isFolder,e.clientX,e.clientY);};
   if(opened){
    const group=document.createElement('div');group.setAttribute('role','group');
    for(const entry of directories.get(path)||[]){
     const node=branch(child(path,entry.name),entry.name,entry.folder,entry.size);
     if(node)group.append(node);
    }
    if(group.childElementCount)item.append(group);
   }
   return item;
 }
 function drawList(focus=false,results=null){
  if($('fileSearch').value.trim()&&!results)return;
  const restore=focus||tree.contains(document.activeElement);
  if(results)tree.replaceChildren(...results.matches.map(r=>branch(r.path,r.name,r.folder,r.size,true)));
  else tree.replaceChildren(branch('','최상위 폴더',true,0));
  const items=new Map(visibleItems().map(item=>[item.dataset.path,item]));
  let current=cursor;
  while(current&&!items.has(current))current=parent(current);
  if(!items.has(current))current=items.keys().next().value||'';
  cursor=current;
  for(const path of marked)if(!items.has(path))marked.delete(path);
  paintSelection();
  if(restore)items.get(cursor)?.focus({preventScroll:true});
  $('fileStatus').textContent=results&&!items.size?'일치하는 항목이 없습니다.':results?.more?'앞의 200개 항목입니다. 검색어를 더 입력해 주세요.':'';
 }
 tree.onkeydown=e=>{
  const item=e.target.closest('[role=treeitem]');if(!item)return;
  const path=item.dataset.path,opened=item.getAttribute('aria-expanded');
  const nodes=Array.from(tree.querySelectorAll('[role=treeitem]')),index=nodes.indexOf(item);
  let next;
  if((e.ctrlKey||e.metaKey)&&e.key.toLowerCase()==='a'){
   e.preventDefault();multiple=true;for(const node of nodes)if(node.dataset.path)marked.add(node.dataset.path);paintSelection();return;
  }
  if(e.key==='Delete'&&marked.size){e.preventDefault();if(!e.repeat)batchDialog(true);return;}
  if(e.key===' '&&(picking||e.ctrlKey||e.metaKey)){e.preventDefault();selectRow(path,e);return;}
  if(e.key==='ContextMenu'||(e.key==='F10'&&e.shiftKey)){e.preventDefault();const box=item.firstElementChild.getBoundingClientRect();showMenu(item,path,opened!==null,box.left,box.bottom);return;}
  switch(e.key){
   case 'ArrowDown':next=nodes[index+1];break;
   case 'ArrowUp':next=nodes[index-1];break;
   case 'Home':next=nodes[0];break;
   case 'End':next=nodes.at(-1);break;
   case 'ArrowRight':
    if(opened==='false')activate(path,true);else next=item.querySelector('[role=treeitem]');
    break;
   case 'ArrowLeft':
    if(opened==='true')activate(path,true);else next=item.parentElement.closest('[role=treeitem]');
    break;
   case 'Enter':case ' ':activate(path,opened!==null);break;
   default:return;
  }
  e.preventDefault();
  if(next){
   if(picking&&!e.shiftKey)cursor=next.dataset.path;
   else if(!selectRow(next.dataset.path,e))markOnly(next.dataset.path);
   paintSelection();next.focus();
  }
 };
 window.refreshBrowserFiles=owner=>{
  if(owner===workspace&&!$('filePanel').hidden&&!$('fileList').hidden)refreshTree(true);
 };
 async function refreshTree(background=false,alreadyDrawn=false){
  if(background&&(refreshing||moveDrag))return;
  const ticket=++treeRequest,space=workspace;
  const query=$('fileSearch').value.trim();
  refreshing=true;
  try{
   if(query){
    const results=await api('file_search',{space,query});
    if(ticket===treeRequest)drawList(false,results);
    return;
   }
   const result=await api('files',{space,expanded:[...expanded]});
   const fresh=new Map(Object.entries(result.directories));
   if(ticket!==treeRequest||moveDrag)return;
   const changed=fresh.size!==directories.size||Array.from(fresh).some(([p,rows])=>JSON.stringify(rows)!==JSON.stringify(directories.get(p)));
   directories=fresh;
   if(changed||(!background&&!alreadyDrawn)){
    if(pressingTree)deferredTreePaint=true;else drawList();
   }

  }catch(e){if(ticket===treeRequest)$('fileStatus').textContent=e.message;}
  finally{if(ticket===treeRequest)refreshing=false;}
 }
 function list(){
  reset();drawList();$('fileStatus').textContent='파일 목록을 읽는 중…';return refreshTree();
 }
 function returnToTree(){list();tree.querySelector('[tabindex="0"]')?.focus();}
 function versionMenu(versions,id){
  $('fileVersions').replaceChildren(...versions.map(v=>new Option('v'+v.version+' · '+({phone:'휴대폰',web:'웹',ubuntu:'Ubuntu'})[v.source],v.id)));
  $('fileVersions').onchange=()=>display(versions.find(v=>v.id===$('fileVersions').value));
  const v=versions.find(v=>v.id===id)||versions[0];$('fileVersions').value=v.id;display(v);
 }
 window.isWorkspaceVideo=path=>/\.(mp4|m4v|webm)$/i.test(path);
 function supportsFileTab(path){return window.isWorkspaceVideo(path)||/\.(txt|md|markdown|json|xml|ya?ml|toml|log|ini|py|java|kt|js|ts|jsx|tsx|css|rs|go|sh|c|cpp|h|sql|properties|diff|patch|pdf|docx|xlsx|pptx|hwpx?|csv|tsv|png|jpe?g|jfif|webp|gif|avif|bmp|html?)$/i.test(path);}
 async function open(path,reference,{detail=false,fromChat=false}={}){
  const chat=conversation;
  const ticket=++serial;
  if(!fromChat)$('fileStatus').textContent='버전을 확인하는 중…';
  try{
   const result=await api('file_versions',{space:workspace,path,id:reference?.id});
   if(ticket!==serial||chat!==conversation)return;
   const version=result.versions.find(v=>v.id===reference?.id)||result.versions[0];
   if(!detail && supportsFileTab(path) &&
      await window.openBrowserFile?.(chat,version.id,{fromChat})){
    if(!fromChat&&ticket===serial)$('fileStatus').textContent='';
    return;
   }
   if(ticket===serial&&chat===conversation){show();reset();versionMenu(result.versions,reference?.id);}
  }catch(e){if(ticket===serial&&chat===conversation)fileOpenError(e);}
 }
 function fileOpenError(error){
  const feedback=$('filePanel').hidden?$('status'):$('fileStatus');
  feedback.textContent=error.message;
 }
 window.showWorkspaceEntry=async(owner,path,menu=null)=>{
  if(owner!==workspace)return;
  const ticket=++serial,chat=conversation;
  const current=()=>ticket===serial&&chat===conversation&&(!menu||menuReturn===menu.link);
  try{
   const entry=await api('file_info',{space:owner,path});
   if(!current())return;
   if(entry.kind!=='file'&&entry.kind!=='dir')throw Error('현재 작업 공간에서 이 경로를 열 수 없습니다.');
   const activate=()=>entry.kind==='file'?open(path,null,{fromChat:true}):reveal(path);
   if(menu){
    const actions=[['열기',activate],
                   ['파일 위치 보기',()=>reveal(parent(path))]];
    if(entry.kind==='file')actions.push(['다운로드',()=>download(owner,path,chat)]);
    openMenu(menu.link,'파일 작업',menu.x,menu.y,actions);
    return;
   }
   await activate();
  }catch(error){if(current())fileOpenError(error);}
  async function reveal(folder){
   if(owner!==workspace||chat!==conversation)return;
   show();reset();const request=serial;
   for(let dir=folder;dir;dir=parent(dir))expanded.add(dir);
   expanded.add('');$('fileSearch').value='';markOnly(path);
   await refreshTree();
   if(request!==serial||chat!==conversation)return;
   const item=tree.querySelector('[role=treeitem][data-path="'+CSS.escape(path)+'"]');
   if(item){item.focus({preventScroll:true});item.firstElementChild.scrollIntoView({block:'nearest'});}
   else if(!$('fileStatus').textContent)$('fileStatus').textContent='현재 작업 공간에서 이 경로를 찾을 수 없습니다.';
  }
 };
 window.showFileVersion=f=>open(f.path,f,{fromChat:true});
 function display(v){
  $('treeTools').hidden=true;$('detailTools').hidden=false;
  if(!selected)$('backFiles').focus();
  $('openFileTab').hidden=!conversation || $('toggleBrowser').hidden || !supportsFileTab(v.path);
  $('openFileTab').onclick=()=>window.openBrowserFile?.(conversation,v.id);
  $('fileActionMenu').open=!$('app').classList.contains('browserOpen');
  selected=v;sizePanel();page=1;source=false;$('fileList').hidden=true;$('fileDetail').hidden=false;
  $('fileName').textContent=v.path;$('downloadFile').href=url('file');$('downloadFile').download=v.path.split('/').pop();
  load();
 }
 function url(action){return action+'?'+new URLSearchParams({space:workspace,id:selected.id,page});}
 async function fetchFile(action){
  return request(url(action));
 }
 function textNode(tag,value){const node=document.createElement(tag);node.textContent=value;return node;}
 function markdown(html){
  const template=document.createElement('template');template.innerHTML=html;
  const keep=new Set('P H1 H2 H3 H4 H5 H6 EM STRONG CODE PRE UL OL LI BLOCKQUOTE TABLE THEAD TBODY TH TD TR HR BR'.split(' '));
  function clean(node){
   if(node.nodeType===3)return document.createTextNode(node.textContent);
   const result=keep.has(node.nodeName)?document.createElement(node.nodeName):document.createDocumentFragment();
   for(const child of node.childNodes)result.append(clean(child));
   return result;
  }
  return clean(template.content);
 }
 function paint(){
  const box=$('filePreview');box.replaceChildren();const hasMarkdown=typeof preview?.markdown==='string';$('toggleSource').hidden=!hasMarkdown;
  if(preview.kind==='text'){
   if(preview.metadata&&!source){
    const meta=document.createElement('details');meta.append(textNode('summary','문서 속성'),textNode('pre',preview.metadata));box.append(meta);
   }
   box.append(hasMarkdown&&!source?markdown(preview.markdown):textNode('pre',preview.text));$('toggleSource').textContent=source?'문서':'원문';
  }else if(preview.kind==='table'){
   rangeStart=null;rangeEnd=null;cellRange='';
   const table=document.createElement('table');
   table.onclick=event=>{
    const td=event.target.closest('td');if(!td)return;
    const pos=[td.parentElement.rowIndex,td.cellIndex];
    if(!rangeStart||rangeEnd){rangeStart=pos;rangeEnd=null;}else rangeEnd=pos;
    const last=rangeEnd||rangeStart,r1=Math.min(last[0],rangeStart[0]),r2=Math.max(last[0],rangeStart[0]);
    const c1=Math.min(last[1],rangeStart[1]),c2=Math.max(last[1],rangeStart[1]);
    const column=n=>n<26?String.fromCharCode(65+n):String.fromCharCode(64+Math.floor(n/26),65+n%26);
    cellRange=column(c1)+(r1+1)+(r1===r2&&c1===c2?'':(':'+column(c2)+(r2+1)));
    for(const row of table.rows)for(const cell of row.cells)cell.classList.toggle('pickedCell',row.rowIndex>=r1&&row.rowIndex<=r2&&cell.cellIndex>=c1&&cell.cellIndex<=c2);
    $('fileStatus').textContent=cellRange+(rangeEnd?' 선택됨':' 선택됨 · 끝 셀을 누르면 범위를 선택합니다.');
   };
   for(const r of preview.rows){const tr=table.insertRow();for(const value of r)tr.insertCell().textContent=value;}
   box.append(table);
  }else{
   const img=new Image();img.alt=selected.path+' 미리보기';
   img.onerror=()=>{if(box.contains(img))unavailable('미리보기를 지원하지 않는 형식입니다.');};
   img.src=objectUrl||'data:image/png;base64,'+preview.image;
   const zoom=$('zoomPage');zoom.hidden=false;zoom.textContent='확대';
   zoom.onclick=()=>{zoom.textContent=img.classList.toggle('zoom')?'너비에 맞추기':'확대';};
   box.append(img);
  }
 }
 function unavailable(reason){
  const message=textNode('div',reason);message.className='unsupportedFile';
  const link=$('downloadFile').cloneNode(true);link.removeAttribute('id');link.textContent='원본 다운로드';
  message.append(link);$('filePreview').replaceChildren(message);$('previewNav').hidden=true;$('fileStatus').textContent='';
 }
 async function load(){
  cellRange='';preview=null;const ticket=++serial;
  if(objectUrl)URL.revokeObjectURL(objectUrl);objectUrl='';
  $('zoomPage').hidden=true;$('previewSearch').hidden=true;$('findPreview').value='';$('filePreview').replaceChildren();$('previewNav').hidden=true;$('toggleSource').hidden=true;
  $('fileStatus').textContent='미리보기를 여는 중…';
  try{
   let result;
   if(!supportsFileTab(selected.path) || /\.html?$/i.test(selected.path)){
    unavailable('이 형식은 다운로드해서 열 수 있습니다.');return;
   }
   if(window.isWorkspaceVideo(selected.path)){
    const video=document.createElement('video');
    video.controls=true;video.playsInline=true;video.preload='metadata';video.setAttribute('aria-label',selected.path);
    video.onerror=()=>{if(ticket===serial)unavailable('이 기기에서 재생할 수 없는 영상입니다.');};
    video.src=url('media');$('filePreview').replaceChildren(video);$('fileStatus').textContent='';return;
   }
   const match=selected.path.match(/\.(png|jpe?g|jfif|webp|gif|avif|bmp)$/i);
   if(match){
    const blob=await (await fetchFile('file')).blob();if(ticket!==serial)return;
    const type=match[1].toLowerCase().replace(/^(jpg|jfif)$/,'jpeg');objectUrl=URL.createObjectURL(blob.slice(0,blob.size,'image/'+type));result={kind:'image'};
   }else result=await readJson(await fetchFile('preview'));
   if(ticket!==serial)return;preview=result;pages=result.pages||result.sheets?.length||1;
   $('previewNav').hidden=pages<2&&!['image','page'].includes(preview.kind);
   for(const id of ['prevPage','pageLabel','nextPage'])$(id).hidden=pages<2;$('pageLabel').textContent=page+' / '+pages;
   $('prevPage').disabled=page===1;$('nextPage').disabled=page===pages;
   $('sheet').hidden=!result.sheets?.length;
   if(result.sheets?.length){$('previewNav').hidden=false;$('sheet').replaceChildren(...result.sheets.map((s,i)=>new Option(s,String(i+1))));$('sheet').value=String(page);}
   $('fileStatus').textContent=result.clipped?'미리보기 한도까지 표시했습니다. 전체 내용은 다운로드할 수 있습니다.':'';
   $('previewSearch').hidden=!['text','table'].includes(result.kind);paint();
  }catch(e){if(ticket===serial)$('fileStatus').textContent=e.message;}
 }
 let lastMatch=null;
 $('previewSearch').onsubmit=e=>{
  e.preventDefault();const q=$('findPreview').value.toLocaleLowerCase();if(!q)return;
  const nodes=document.createTreeWalker($('filePreview'),NodeFilter.SHOW_TEXT),hits=[];
  for(let n=nodes.nextNode();n;n=nodes.nextNode()){
   const text=n.textContent.toLocaleLowerCase();let index=0;
   while(hits.length<2000&&(index=text.indexOf(q,index))!==-1){hits.push([n,index]);index+=q.length;}
  }
  if(!hits.length){$('fileStatus').textContent='일치하는 내용이 없습니다.';return;}
  const i=(hits.findIndex(([n,index])=>lastMatch?.[0]===n&&lastMatch?.[1]===index)+1)%hits.length;
  lastMatch=hits[i];const range=document.createRange();range.setStart(lastMatch[0],lastMatch[1]);range.setEnd(lastMatch[0],lastMatch[1]+q.length);
  const selection=getSelection();selection.removeAllRanges();selection.addRange(range);lastMatch[0].parentElement.scrollIntoView({block:'nearest'});
  $('fileStatus').textContent=(i+1)+' / '+hits.length;
 };
 $('toggleFiles').onclick=()=>{if($('filePanel').hidden){show();list();}else close();};
 $('backFiles').onclick=returnToTree;$('reloadFiles').onclick=()=>refreshTree();
 $('fileSearch').oninput=()=>{
  clearSelection();
  clearTimeout(searchTimer);treeRequest++;refreshing=false;
  if(!$('fileSearch').value.trim()){drawList();refreshTree();return;}
  tree.replaceChildren();$('fileStatus').textContent='검색 중…';
  searchTimer=setTimeout(()=>refreshTree(),220);
 };
 $('toggleSource').onclick=()=>{source=!source;paint();};
 $('sheet').onchange=()=>{page=Number($('sheet').value);load();};
 $('prevPage').onclick=()=>{if(page>1){page--;load();}};$('nextPage').onclick=()=>{if(page<pages){page++;load();}};
 $('attachFile').onmousedown=e=>e.preventDefault();
 $('attachFile').onclick=()=>{
  if(!selected||!conversation)return;
  const selection=getSelection(),quote=selection&&$('filePreview').contains(selection.anchorNode)?selection.toString().slice(0,1500):'';
  const context=(preview?.sheets?.length?' · '+preview.sheets[page-1]:preview?.pages?' · '+page+'쪽':'')+(cellRange?' · '+cellRange:'');
  attachVersion(conversation,selected);
  const input=$('prompt'),excerpt=[context.trim(),quote].filter(Boolean).join('\n');
  if(excerpt){input.value+=(input.value?'\n':'')+excerpt;input.dispatchEvent(new Event('input'));}
  if(small.matches)close();input.focus();
 };
 $('folderCreate').onclick=async()=>{
  const name=prompt('새 폴더 이름')?.trim();if(!name)return;
  if(name.includes('/')){$('fileStatus').textContent='폴더 이름에 /를 사용할 수 없습니다.';return;}
  const space=workspace,dir=targetFolder(),ticket=serial;
  try{await api('file_mkdir',{space,path:child(dir,name)});if(ticket===serial){expanded.add(dir);await refreshTree();}}catch(e){if(ticket===serial)$('fileStatus').textContent=e.message;}
 };
 $('removeFile').onclick=async()=>{
  if(!selected||!confirm('웹과 폰의 현재 파일을 삭제할까요? 대화에 첨부한 버전은 계속 열 수 있습니다.'))return;
  const ticket=serial;
  try{await api('remove_file',{space:workspace,id:selected.id});if(ticket===serial)returnToTree();}catch(e){if(ticket===serial)$('fileStatus').textContent=e.message;}
 };
 setInterval(()=>{
  if(!document.hidden&&!$('app').hidden&&!$('filePanel').hidden&&!$('fileList').hidden&&workspace&&!$('fileSearch').value.trim())refreshTree(true);
 },15000);
 function pickUpload(owner,path,folder){
  function chooseFiles(){uploadDirectory={owner,path};$(folder?'uploadFolder':'uploadFile').click();}
  if(folder&&phoneApp){
   pickPhoneFolder().then(async archive=>{
    if(!archive)return;
    await uploadTree(owner,path,[phoneFolderEntries(archive)]);
   }).catch(error=>{$('fileStatus').textContent=error.message;});
   return;
  }
  if(folder&&window.showDirectoryPicker){
   window.showDirectoryPicker().then(handle=>uploadTree(owner,path,[pickedFolder(handle)]))
    .catch(error=>{if(error.name==='SecurityError')chooseFiles();else if(error.name!=='AbortError')$('fileStatus').textContent=error.message;});
   return;
  }
  chooseFiles();
 }
 $('chooseUpload').setAttribute('aria-haspopup','menu');
 $('chooseUpload').onclick=e=>{
  const anchor=e.currentTarget,box=anchor.getBoundingClientRect(),owner=workspace,dir=targetFolder();
  openMenu(anchor,'작업 공간에 올리기',box.left,box.bottom,[
   ['파일 올리기',()=>pickUpload(owner,dir,false)],['폴더 올리기',()=>pickUpload(owner,dir,true)]
  ]);
 };
 function fileEntry(file,path=file.name){return {path,size:file.size,read:()=>file};}
 for(const id of ['uploadFile','uploadFolder']){
  $(id).onchange=e=>{
   const files=Array.from(e.target.files);e.target.value='';
   const target=uploadDirectory||{owner:workspace,path:targetFolder()};uploadDirectory=null;
   if(files.length)uploadTree(target.owner,target.path,[files.map(f=>fileEntry(f,f.webkitRelativePath||f.name))]);
  };
 }
 async function uploadTree(owner,dir,groups){
  if(!owner)return;
  const ensured=new Set([dir]),errors=[];
  let saved=0,created=0,last;
  async function ensure(relative){
   if(ensured.has(relative))return;
   await ensure(parent(relative));
   const fields={space:owner,path:relative},info=await api('file_info',fields);
   if(info.kind==='gone'){
    try{await api('sync_mkdir',{...fields,base:info.token});created++;}
    catch(error){if((await api('file_info',fields)).kind!=='dir')throw error;}
   }else if(info.kind!=='dir')throw Error('같은 이름의 파일이 있습니다.');
   ensured.add(relative);
  }
  if(owner===workspace)$('fileStatus').textContent='파일을 저장하는 중…';
  for(const group of groups){
   try{
    for await(const entry of group){
     try{
      if(entry.path.split('/').some(name=>!name||name.startsWith('.')||/[\\\x00-\x1f]/.test(name)))throw Error('지원하지 않는 경로입니다.');
      const path=child(dir,entry.path);
      if(entry.folder){await ensure(path);continue;}
      await ensure(parent(path));last=await uploadVersion(owner,parent(path),await entry.read(),entry.path.includes('/')?path.split('/').pop():undefined);saved++;
     }catch(error){errors.push(entry.path+' · '+error.message);}
    }
   }catch(error){errors.push(error.message);}
  }
  if(owner!==workspace)return;
  expanded.add(dir);await refreshTree();
  if(owner!==workspace)return;
  const result=saved===1&&!created?last.name+' · v'+last.version+' 저장했습니다.':'파일 '+saved+'개 저장 · 새 폴더 '+created+'개';
  $('fileStatus').textContent=[result,...errors.slice(0,3),...(errors.length>3?['외 '+(errors.length-3)+'건 실패']:[])].join(' · ');
 }
 const panel=$('filePanel');
 $('selectFiles').onclick=()=>{
  clearSelection(true);tree.querySelector('[tabindex="0"]')?.focus({preventScroll:true});
 };
 $('clearSelection').onclick=()=>{clearSelection();$('selectFiles').focus({preventScroll:true});};
 $('moveSelection').onclick=()=>batchDialog(false);
 $('deleteSelection').onclick=()=>batchDialog(true);
 $('batchCancel').onclick=()=>batch.close();
 function batchDialog(removing){
  if(!marked.size||batch.open)return;
  const owner=workspace,paths=[...marked],apply=$('batchApply'),entries=$('batchEntries'),note=$('batchNote');
  const fields={space:owner,paths},excluded=new Set(paths);
  const title=$('batchTitle');
  title.textContent=paths.length+'개 항목 '+(removing?'삭제':'이동');
  apply.textContent=removing?'삭제':'여기로 이동';apply.className=removing?'danger':'primary';
  $('batchCancel').disabled=false;entries.inert=false;
  batch.showModal();
  let request=0;
  const active=()=>batch.open&&owner===workspace&&apply.onclick===submit;
  let target='',preview;
  async function load(dir){
   const ticket=++request;
   apply.disabled=true;entries.replaceChildren();note.textContent='확인하는 중…';
   try{
    if(removing){
     preview=await api('removal_info',fields);
     if(!active())return;
     title.textContent=preview.paths.length+'개 항목 삭제';
     note.textContent='웹과 폰에서 아래 항목을 삭제할까요?'+(preview.count?' 하위 항목 '+preview.count+'개도 삭제됩니다.':'');
     for(const path of preview.paths)entries.append(textNode('p',path));
    }else{
     const result=await api('files',{space:owner,path:dir});
     if(!active()||ticket!==request)return;
     target=dir;note.textContent=dir||'최상위 폴더';
     if(dir)entries.append(button('↑ 상위 폴더',()=>load(parent(dir))));
     for(const row of result.entries){
      if(!row.folder)continue;
      const path=child(dir,row.name);
      if(excluded.has(path))continue;
      entries.append(button(row.name,()=>load(path)));
     }
    }
    entries.scrollTop=0;apply.disabled=false;
   }catch(error){if(active()&&ticket===request)note.textContent=error.message;}
  }
  async function submit(){
   if(!active()||apply.disabled)return;
   apply.disabled=true;$('batchCancel').disabled=true;entries.inert=true;
   try{
    if(!removing){
     await moveEntries({owner,paths},target,note);
     if(active())batch.close();
     return;
    }
    note.textContent='삭제하는 중…';
    await api('remove_entries',{...fields,base:preview.token});
    if(owner!==workspace)return;
    if(active()){batch.close();clearSelection();}
    await refreshTree();
    if(owner===workspace)$('fileStatus').textContent=preview.paths.length+'개 항목을 삭제했습니다.';
   }catch(error){
    if(!active())return;
    note.textContent=error.message;$('batchCancel').disabled=false;entries.inert=false;
   }
  }
  apply.onclick=submit;
  load('');
 }
 // Keep native drag-and-drop on rows. Start a range in the gutter, with Ctrl,
 // or on an unchecked row while the explicit selection mode is active.
 const body=panel.querySelector('.panelBody');
 body.addEventListener('mousedown',e=>{
  if(e.button!==0||$('fileList').hidden||e.target.closest('button,input,.filebar'))return;
  const row=e.target.closest('.fileEntry'),add=e.ctrlKey||e.metaKey;
  if(row&&!add&&(!picking||marked.has(row.parentElement.dataset.path)))return;
  const box=body.getBoundingClientRect();
  if(e.clientX>=box.left+body.clientWidth)return;
  e.preventDefault();
  const ticket=serial,start=e.clientY+body.scrollTop,initial=add?[...marked]:[];
  let dragged=false;
  function move(event){
   if(ticket!==serial||!event.buttons){finish();return;}
   if(!dragged&&Math.abs(event.clientY-e.clientY)<5)return;
   dragged=true;
   const edge=$('fileEntries').getBoundingClientRect().top;
   if(event.clientY>box.bottom-16)body.scrollTop+=16;
   else if(event.clientY<box.top+50&&edge<box.top)body.scrollTop-=16;
   const y=start-body.scrollTop,lo=Math.min(y,event.clientY),hi=Math.max(y,event.clientY);
   marked.clear();for(const path of initial)marked.add(path);
   const range=[];
   for(const item of visibleItems()){
    const rect=item.firstElementChild.getBoundingClientRect(),path=item.dataset.path;
    if(path&&rect.bottom>lo&&rect.top<hi){marked.add(path);range.push(path);}
   }
   if(range.length){
    selectionAnchor=event.clientY>=y?range[0]:range.at(-1);
    cursor=event.clientY>=y?range.at(-1):range[0];
   }
   multiple=true;paintSelection();
  }
  function finish(){
   window.removeEventListener('mousemove',move);
   window.removeEventListener('mouseup',finish);
   window.removeEventListener('blur',finish);
   if(!dragged||ticket!==serial)return;
   tree.querySelector('[tabindex="0"]')?.focus({preventScroll:true});
   // Suppress the click generated on release over the starting row.
   const swallow=click=>{click.preventDefault();click.stopPropagation();};
   body.addEventListener('click',swallow,true);
   setTimeout(()=>body.removeEventListener('click',swallow,true),0);
  }
  window.addEventListener('mousemove',move);
  window.addEventListener('mouseup',finish);
  window.addEventListener('blur',finish);
 });
 body.addEventListener('contextmenu',e=>{
  if(!workspace||$('fileList').hidden||e.target.closest('[role=treeitem],input,button,a'))return;
  e.preventDefault();showMenu(tree,'',true,e.clientX,e.clientY);
 });
 function dropFolder(target){
  const row=target.closest('[role=treeitem]');
  return row?(row.hasAttribute('aria-expanded')?row.dataset.path:parent(row.dataset.path)):'';
 }
 function clearDrop(){
  panel.classList.remove('dropActive');panel.querySelector('.dropTarget')?.classList.remove('dropTarget');
 }
 function endMove(){
  moveDrag=null;clearTimeout(hoverTimer);hoverPath=null;clearDrop();
 }
 tree.addEventListener('dragstart',e=>{
  const row=e.target.closest('.fileEntry');
  if(!row?.draggable||e.target.closest('button')){e.preventDefault();return;}
  const path=row.parentElement.dataset.path;
  if(!marked.has(path))markOnly(path);
  paintSelection();
  moveDrag={owner:workspace,paths:[...marked]};
  e.dataTransfer.effectAllowed='move';
  e.dataTransfer.setData('application/x-workspace-move',path);
 });
 document.addEventListener('dragend',endMove);
 function hoverFolder(path){
  if(hoverPath===path)return;
  clearTimeout(hoverTimer);hoverPath=path;
  if(!path||expanded.has(path)||$('fileSearch').value.trim())return;
  const drag=moveDrag;
  hoverTimer=setTimeout(async()=>{
   try{
    const {entries}=await api('files',{space:drag.owner,path});
    if(moveDrag!==drag||hoverPath!==path)return;
    const item=tree.querySelector('[role=treeitem][data-path="'+CSS.escape(path)+'"]');
    if(!item||item.getAttribute('aria-expanded')!=='false')return;
    directories.set(path,entries);expanded.add(path);
    const row=branch(path,item.getAttribute('aria-label'),true,0);
    if(row){item.replaceWith(row);paintSelection();}
   }catch{/* A stale hover target is refreshed after the drag. */}
  },650);
 }
 async function moveEntries({owner,paths},target,feedback=$('fileStatus')){
  feedback.textContent='이동하는 중…';
  const result=await api('file_move',{space:owner,paths,target});
  if(owner!==workspace)return;
  for(let dir=target;dir;dir=parent(dir))expanded.add(dir);
  expanded.add('');
  if(result.paths.length){
   markOnly(result.paths[0]);for(const path of result.paths)marked.add(path);
   multiple=marked.size>1;
  }
  await refreshTree();
  if(owner===workspace)$('fileStatus').textContent=result.paths.length?result.paths.length+'개 항목을 이동했습니다.':'이미 같은 폴더에 있습니다.';
 }
 panel.addEventListener('dragover',event=>{
  if(!moveDrag&&!fileDrag(event))return;
  const target=dropFolder(event.target);
  const allowed=workspace&&(!moveDrag||!moveDrag.paths.some(p=>p===target||target.startsWith(p+'/')));
  event.preventDefault();event.dataTransfer.dropEffect=allowed?(moveDrag?'move':'copy'):'none';
  if(moveDrag)hoverFolder(allowed?target:null);
  if(!allowed){clearDrop();return;}
  clearDrop();panel.classList.add('dropActive');
  const path=dropFolder(event.target);
  tree.querySelector('[data-path="'+CSS.escape(path)+'"] > .fileEntry')?.classList.add('dropTarget');
 });
 panel.addEventListener('dragleave',event=>{if(!panel.contains(event.relatedTarget)){clearDrop();hoverFolder(null);}});
 panel.addEventListener('drop',event=>{
  if(moveDrag){
   const drag=moveDrag,target=dropFolder(event.target);
   event.preventDefault();endMove();
   moveEntries(drag,target).catch(error=>{if(drag.owner===workspace)$('fileStatus').textContent=error.message;});
   return;
  }
  if(!fileDrag(event))return;
  event.preventDefault();clearDrop();
  const groups=[],items=Array.from(event.dataTransfer.items||[]);
  for(const item of items){
   if(item.kind!=='file')continue;
   const entry=item.webkitGetAsEntry?.(),file=item.getAsFile();
   if(entry?.isDirectory)groups.push(droppedFolder(entry));
   else if(file)groups.push([fileEntry(file)]);
  }
  if(!items.length)groups.push(Array.from(event.dataTransfer.files,f=>fileEntry(f)));
  uploadTree(workspace,dropFolder(event.target),groups);
 });
 window.backFromSharedFiles=()=>{
  if($('filePanel').hidden||$('app').hidden)return false;
  if(!selected&&!$('fileSelection').hidden){clearSelection();return true;}
  if(selected)returnToTree();else close();
  return true;
 };
 document.addEventListener('keydown',e=>{if(e.key==='Escape'&&!e.defaultPrevented&&!document.querySelector('dialog[open]'))window.backFromSharedFiles();});
})();
