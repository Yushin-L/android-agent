// Two independent browser contexts. The device worker is a deterministic test double.
const {chromium}=require('/opt/driver/node_modules/playwright');
const {spawn}=require('node:child_process');
const {createInterface}=require('node:readline');
const assert=require('node:assert/strict');
const {randomUUID}=require('node:crypto');
(async()=>{
 const fixture=spawn('python3',['browser_fixture.py'],{cwd:__dirname,stdio:['ignore','pipe','inherit']});
 let browser;
 try{
  const [line]=await require('node:events').once(createInterface({input:fixture.stdout}),'line');
  const keys=JSON.parse(line);
  const address=keys.origin+'/shared/';
  browser=await chromium.launch({args:['--no-sandbox']});
  const pages={};
  for(const role of ['web','phone']){
   if(role==='phone'){
    const web=pages.web;
    await web.click('#settings');await web.locator('#phoneSetup summary').click();
    await web.click('#issuePhone');
    await web.waitForFunction(()=>/^[0-9]{6}$/.test(document.querySelector('#phoneKey').value));
    const code=await web.inputValue('#phoneKey');
    const exchange=()=>web.request.post(address+'api',{headers:{Authorization:'Bearer '+code},data:{action:'pair_phone'}});
    const result=await exchange();
    assert.equal(result.status(),200);
    keys.phone=(await result.json()).token;
    assert.equal((await exchange()).status(),403);await web.getByRole('button',{name:'설정 닫기'}).click();
   }
   const context=await browser.newContext({viewport:{width:role==='phone'?390:1440,height:740}});
   const page=pages[role]=await context.newPage();
   // This fixture has no document browser service. Exercise the built-in file panel.
   await page.addInitScript(()=>window.addEventListener('DOMContentLoaded',()=>{
    window.openBrowserFile=async()=>false;
   }));
   const initialErrors=[];
   page.on('response',r=>{if(r.status()===401)initialErrors.push(r.url());});
   if(role==='web')await page.route('**/shared/api',route=>route.fulfill({status:503,contentType:'text/plain',body:'no available server'}),{times:1});
   await page.goto(role==='phone'?address+'?client=android33':address);
   if(role==='web')await page.getByText('서버에 연결할 수 없어요. 잠시 후 다시 시도해 주세요.',{exact:true}).waitFor();
   await page.getByRole('link',{name:'GitHub로 로그인'}).waitFor();
   assert.deepEqual(initialErrors,[]);
   await context.addCookies([{url:address,name:role==='web'?'web_session':'shared',value:keys[role],httpOnly:true}]);
   await page.reload();
   await page.locator('#app').waitFor();
  }
  const {web,phone}=pages;
  if(process.env.TEST_SHARED_CREDENTIALS){
   await web.click('#settings');await web.locator('#credentialSetup summary').click();
   await web.click('#credentialAdd');await web.fill('#credentialName','notion');
   await web.fill('#credentialOrigin','https://api.notion.com');await web.fill('#credentialToken','temporary-browser-test');
   await web.locator('#credentialForm button[type=submit]').click();
   await web.locator('.credentialMenu summary').click();await web.getByRole('button',{name:'notion 토큰 교체'}).click();assert.equal(await web.inputValue('#credentialToken'),'');
   await web.fill('#credentialToken','temporary-browser-rotation');await web.locator('#credentialForm button[type=submit]').click();
   await web.locator('#credentialForm').waitFor({state:'hidden'});
   const meta=await phone.request.post(address+'credentials',{headers:{Authorization:'Bearer '+keys.phone},data:{action:'credential_list'}});
   const shared=await meta.json();assert.equal(shared.credentials[0].name,'notion');assert.ok(!JSON.stringify(shared).includes('temporary-browser'));
   await web.locator('.credentialMenu summary').click();web.once('dialog',dialog=>dialog.accept());await web.getByRole('button',{name:'notion 삭제'}).click();
   await web.getByText(/등록된 공유 (API 키가|인증정보가) 없습니다/).waitFor();await web.getByRole('button',{name:'설정 닫기'}).click();
  }
  const currentSpace=page=>page.locator('.spaceRow[aria-current=true]').getAttribute('data-space');
  const workspaceButton=(page,id)=>page.locator('.spaceRow[data-space="'+id+'"]');
  async function createSpace(name){
   await web.click('#addSpace');await web.fill('#spaceName',name);await web.click('#spaceForm .primary');
   await web.waitForFunction(n=>document.querySelector('.spaceRow[aria-current=true] span')?.textContent===n,name);
  }
  await createSpace('출장');
  if(process.env.TEST_SHARED_CREDENTIALS){
   const selected=await currentSpace(web);
   await web.click('#settings');await web.locator('#credentialSetup summary').click();
   await web.click('#credentialAdd');await web.fill('#credentialName','demo');
   await web.fill('#credentialOrigin','https://api.example.org');await web.fill('#credentialToken','temporary-browser-test');
   await web.locator('#credentialForm button[type=submit]').click();
   await web.getByText('Bash · DEMO_PAT').waitFor();
   assert.equal(await web.locator('#bashGrant,#bashVariable').count(),0);
   await web.getByLabel('demo 작업').click();
   assert.equal(await web.locator('.credentialActions').getByText(/Bash/).count(),0);
   web.once('dialog',d=>d.accept());await web.getByRole('button',{name:'demo 삭제'}).click();
   await web.locator('.credentialMenu').waitFor({state:'detached'});
   await web.getByRole('button',{name:'설정 닫기'}).click();
   console.log('PASS automatic Bash variable after registration without a permission form');
   const app=await phone.context().newPage();
   await app.goto(address+'?client=android84&sharedKeys=1&space='+selected);
   await app.locator('#app').waitFor();
   await app.evaluate(selected=>{
    const channel=new MessageChannel();
    channel.port1.onmessage=({data})=>{
     const {action,fields,id}=JSON.parse(data);
     const result=action==='credential_legacy_status'?{count:1}:action==='credential_list'?
      {credentials:fields.space===selected?[{name:'google-calendar-personal',type:'oauth',status:'connected',account:'fixture@example.test'}]:[]}:{};
     channel.port1.postMessage(JSON.stringify({id,result}));
    };
    window.postMessage('android-agent-settings','*',[channel.port2]);
   },selected);
   await app.evaluate(()=>document.getElementById('settings').click());
   await app.locator('#credentialSetup summary').click();
   await app.locator('#calendarState').filter({hasText:'연결됨 · fixture@example.test'}).waitFor();
   await app.locator('#calendarSettings').getByText('모든 작업 공간에서 공유').waitFor();
   await app.locator('#legacyKeys').waitFor();
   assert.equal(await app.locator('#nativeTools [data-native-page=credentials]').count(),0);
   await app.getByRole('button',{name:'설정 닫기'}).click();
   for(const page of [web,app]){
    const sample='ghp_'+'a'.repeat(36);
    await page.fill('#prompt','GitHub 등록 '+sample);
    assert.ok(!await page.evaluate(value=>JSON.stringify(sessionStorage).includes(value),sample));
    await page.locator('#composer').evaluate(f=>f.requestSubmit());
    await page.locator('#credentialForm').waitFor();
    assert.equal(await page.inputValue('#credentialToken'),sample);
    assert.equal(await page.inputValue('#credentialOrigin'),'https://api.github.com');
    assert.equal(await page.inputValue('#prompt'),'');
    await page.getByRole('button',{name:'설정 닫기'}).click();
    await page.waitForFunction(()=>!document.querySelector('#credentialToken').value);
    await page.fill('#prompt','/credential');
    await page.locator('#composer').evaluate(f=>f.requestSubmit());
    await page.locator('#credentialForm').waitFor();
    assert.equal(await page.inputValue('#credentialName'),'');
    await page.getByRole('button',{name:'설정 닫기'}).click();
   }
   await app.close();
   let state='connected';
   await web.route('**/shared/calendar/status?*',route=>{
    assert.equal(new URL(route.request().url()).searchParams.get('space'),selected);
    return route.fulfill({json:{status:state,account:state==='disconnected'?null:'fixture@example.test'}});
   });
   for(const [value,label] of [['connected','연결됨 · fixture@example.test'],['reconnect','재연결 필요 · fixture@example.test'],['disconnected','연결 전']]){
    state=value;
    await web.click('#settings');await web.locator('#credentialSetup summary').click();
    await web.locator('#calendarState').filter({hasText:label}).waitFor();
    await web.locator('#calendarSettings').getByText('모든 작업 공간에서 공유').waitFor();
    assert.equal(new URL(await web.locator('#calendarSettings a').evaluate(a=>a.href)).searchParams.get('space'),selected);
    await web.getByRole('button',{name:'설정 닫기'}).click();
   }
   await web.unroute('**/shared/calendar/status?*');
  }
  await web.emulateMedia({colorScheme:'dark'});
  for(const width of [375,970]){
   await web.setViewportSize({width,height:700});
   if(width===375)await web.click('#toggleNav');
   await web.click('#settings');
   const header=web.locator('#preferences header'),start=await header.boundingBox();
   await web.locator('#preferences').evaluate(dialog=>{
    for(const section of dialog.querySelectorAll('details:not([hidden])'))section.open=true;
    dialog.scrollTop=dialog.scrollHeight;
   });
   const end=await header.boundingBox();
   assert.ok(Math.abs(start.y-end.y)<2);
   assert.ok(await web.locator('#preferences').evaluate(d=>getComputedStyle(d,'::backdrop').backgroundColor.endsWith('0.68)')));
   await web.locator('#preferences').evaluate(d=>{for(const s of d.querySelectorAll('details'))s.open=false;d.scrollTop=0;});
   await web.locator('#chatSize').focus();await web.keyboard.press('End');
   await web.getByRole('button',{name:'설정 닫기'}).click();
   const layout=await web.evaluate(()=>{
    const history=document.querySelector('#messages'),thread=history.closest('.thread');
    thread.classList.remove('newConversation');
    const sample=document.createElement('div');sample.className='agent message';history.append(sample);
    renderAnswer(sample,'한 줄\n[파일](example.md) 링크\n\n| 항목 | 회의비 | 신청 일자 | 담당 부서 | 비고 |\n|---|---|---|---|---|\n| 가 | 나 | 다 | 라 | 마 |');
    const table=sample.querySelector('table'),link=sample.querySelector('.answerFile');
    const result={inline:getComputedStyle(link).display,overflow:table.scrollWidth>table.clientWidth,
     width:sample.querySelector('td').getBoundingClientRect().width,viewport:document.documentElement.scrollWidth<=innerWidth};
    sample.remove();thread.classList.add('newConversation');return result;
   });
   assert.equal(layout.inline,'inline');assert.ok(layout.viewport&&layout.overflow&&layout.width>=180,JSON.stringify(layout));
   await web.click('#settings');await web.click('#resetChatSize');
   assert.equal(await web.inputValue('#chatSize'),'100');await web.getByRole('button',{name:'설정 닫기'}).click();
   if(width===375)await web.click('#navClose');
   await web.fill('#prompt','한 줄 입력');
   assert.ok(await web.locator('#prompt').evaluate(e=>e.scrollHeight<=e.clientHeight+1));
   await web.fill('#prompt','');
  }
  await web.setViewportSize({width:1440,height:740});
  console.log('PASS dark 375/970px sticky settings, inline links, 200% table overflow, reset, single-line composer');

  await web.fill('#prompt','/help');await web.locator('#prompt').press('Enter');
  await web.getByRole('button',{name:'/compact · 이 기기의 대화 문맥 압축'}).click();
  assert.equal(await web.inputValue('#prompt'),'/compact');
  await web.fill('#prompt','');
  const formatted=await web.evaluate(()=>{
   const el=document.createElement('div');
   renderAnswer(el,'## 제목\n\n- **목록**\n\n|A|B|\n|---|---|\n|1|2|\n\n```js\nlet a = 1;\n```\n\n<b>문자</b> [링크](https://example.com) [차단](javascript:bad)');
   return [el.querySelector('h2')?.textContent,el.querySelector('li strong')?.textContent,el.querySelector('td')?.textContent,
    el.querySelector('pre code')?.textContent.trim(),el.querySelectorAll('a').length,el.querySelector('b')===null];
  });
  assert.deepEqual(formatted,['제목','목록','1','let a = 1;',1,true]);
  const folder=web.getByRole('button',{name:'출장',exact:true});
  await folder.focus();await folder.press('Space');assert.equal(await folder.getAttribute('aria-expanded'),'false');
  assert.ok(await web.locator('#chatList').isHidden());
  assert.ok(await folder.evaluate(b=>b===document.activeElement));
  await folder.press('Enter');assert.ok(await web.locator('#chatList').isVisible());
  // Real file bytes through the same drop and clipboard handlers as the UI.
  const imageBytes=Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO5W3ioAAAAASUVORK5CYII=','base64');
  const longName='이미지'.repeat(33)+'.png';
  await web.evaluate(({bytes,name})=>{
   const transfer=new DataTransfer();
   transfer.items.add(new File([new Uint8Array(50*1024*1024),Uint8Array.of(37)],'large.bin'));
   transfer.items.add(new File([Uint8Array.from(bytes)],name,{type:'image/png'}));
   const surface=document.querySelector('#messages');
   surface.dispatchEvent(new DragEvent('dragover',{bubbles:true,cancelable:true,dataTransfer:transfer}));
   if(document.querySelector('#dropHint').hidden)throw Error('missing drop feedback');
   surface.dispatchEvent(new DragEvent('drop',{bubbles:true,cancelable:true,dataTransfer:transfer}));
  },{bytes:Array.from(imageBytes),name:longName});
  await web.waitForFunction(()=>document.querySelectorAll('#attachmentDraft button').length===2);
  const large=(await api('phone','file_versions',{space:await currentSpace(web),path:'첨부/large.bin'})).versions[0];
  assert.equal(large.size,50*1024*1024+1);
  await web.getByRole('button',{name:'large.bin 첨부 제거'}).click();
  const archive=await web.evaluate(async()=>{
   const blob=new Blob([new Uint8Array(50*1024*1024),Uint8Array.of(41)]);
   const zip=await folderAttachment('test',[{path:'test',folder:true},{path:'test/file',read:()=>blob}]).prepare();
   const names=[];
   for await(const entry of phoneFolderEntries(zip)){
    names.push(entry.path);
    if(entry.folder)continue;
    const file=await entry.read();
    names.push(file.size,new Uint8Array(await file.slice(-1).arrayBuffer())[0]);
   }
   return names;
  });
  assert.deepEqual(archive,['test','test/file',50*1024*1024+1,41]);
  const chip=web.locator('#attachmentDraft button').first();
  const storedName=(await chip.getAttribute('aria-label')).replace(/ 첨부 제거$/,'');
  assert.ok(storedName.endsWith('.png')&&Buffer.byteLength(storedName)<=255);
  const owner=await currentSpace(web);
  const versions=await api('phone','file_versions',{space:owner,path:'첨부/'+storedName});
  const bytesFromServer=await phone.request.get(address+'file?'+new URLSearchParams({space:owner,id:versions.versions[0].id}));
  assert.deepEqual(await bytesFromServer.body(),imageBytes);
  await chip.click();
  assert.equal(await web.locator('#send').isDisabled(),true);
  await web.evaluate(bytes=>{
   const transfer=new DataTransfer();transfer.items.add(new File([Uint8Array.from(bytes)],'클립보드',{type:'image/png'}));
   document.querySelector('#prompt').dispatchEvent(new ClipboardEvent('paste',{bubbles:true,cancelable:true,clipboardData:transfer}));
  },Array.from(imageBytes));
  await web.getByRole('button',{name:'클립보드.png 첨부 제거'}).click();
  const smallHeight=await web.locator('#prompt').evaluate(n=>n.clientHeight);
  await web.fill('#prompt','첫 줄');await web.locator('#prompt').press('Shift+Enter');await web.locator('#prompt').press('a');
  assert.ok(await web.locator('#prompt').evaluate(n=>n.clientHeight)>smallHeight);
  await web.locator('#prompt').evaluate(n=>n.dispatchEvent(new KeyboardEvent('keydown',{key:'Enter',isComposing:true,bubbles:true,cancelable:true})));
  assert.equal(await web.inputValue('#prompt'),'첫 줄\na');
  console.log('PASS >50 MiB file and ZIP, multi-file drop, Unicode image name, phone byte round-trip, clipboard, draft sizing and IME');
  await web.fill('#prompt','/mo');
  await web.getByRole('button',{name:'/model · 모델 설정'}).click();
  await web.click('#send');
  await web.selectOption('#modelId','fixture');await web.selectOption('#modelEffort','high');await web.click('#saveModel');
  await web.locator('#modelDialog').waitFor({state:'hidden'});
  await web.click('#settings');await web.locator('#chooseModel').click();
  await web.waitForFunction(()=>document.querySelector('#modelEffort').value==='high');
  await web.click('#modelBack');await web.getByRole('button',{name:'설정 닫기'}).click();
  await web.locator('#attachmentPicker').setInputFiles({name:'remove-me.csv',mimeType:'text/csv',buffer:Buffer.from('a,b')});
  await web.getByRole('button',{name:'remove-me.csv 첨부 제거'}).click();
  await phone.waitForFunction(()=>document.querySelector('#chatList [aria-current=true]')?.dataset.id);
  const first=await web.locator('#chatList [aria-current=true]').getAttribute('data-id'),space=await currentSpace(web);
  await phone.fill('#prompt','보존할 초안');
  assert.equal(await web.locator('#host').count(),0);
  await phone.fill('#prompt','폰에서 확인');await phone.click('#send');
  await web.locator('#messages').getByText('폰에서 확인',{exact:true}).waitFor();
  await web.waitForFunction(()=>document.querySelector('#title').textContent==='폰에서 확인');
  await phone.fill('#prompt','보존할 초안');
  async function api(role,action,data={}){
   const resp=await pages[role].request.post(address+'api',{headers:role==='phone'?{Authorization:'Bearer '+keys.phone}:{Origin:keys.origin},data:{action,...data}});
   assert.equal(resp.status(),200);return resp.json();
  }
  const {turns}=await api('phone','inbox');
  const scope={chat:first,id:turns[0].id,runner:randomUUID()};
  await api('phone','claim',scope);
  await api('phone','bind',{...scope,session:randomUUID()});
  await api('phone','update',{...scope,state:'running',answer:'부분 응답',native:'fixture'});
  await web.locator('#messages').getByText('부분 응답',{exact:true}).waitFor();
  await web.reload();await web.locator('#messages').getByText('부분 응답',{exact:true}).waitFor();
  const resultDir='shared-results/'+scope.id+'/Downloads';
  for(const path of ['shared-results','shared-results/'+scope.id,resultDir])await api('web','file_mkdir',{space,path});
  const answer='휴대폰 확인 완료\n\n[Downloads 폴더](/state/data/workspaces/'+space+'/'+resultDir+') [**결과 이미지**](첨부/'+storedName+') [외부](https://example.org/)';
  await api('phone','update',{...scope,state:'completed',answer,native:'fixture',activity:[{at:'휴대폰 확인 완료'.length,label:'파일 변경',result:'fixture.txt',state:'completed',created:1}],tools:[{type:'workspace_write_text',phase:'returned'}],facts:[{exitCode:0}]});
  await web.locator('#messages').getByText('휴대폰 확인 완료',{exact:true}).waitFor();
  const stepGroup=web.locator('#messages .steps');
  assert.equal(await stepGroup.getAttribute('open'),null);
  await stepGroup.locator(':scope > summary').click();await stepGroup.locator('li summary').first().click();await stepGroup.getByText('fixture.txt',{exact:true}).waitFor();
  assert.equal(await stepGroup.evaluate(e=>e.previousElementSibling.textContent.trim()),'휴대폰 확인 완료');
  await stepGroup.locator(':scope > summary').press('Enter');
  await web.click('#settings');
  await web.locator('#chatSize').focus();await web.keyboard.press('End');
  assert.ok(await web.locator('#resetChatSize').isEnabled());
  assert.equal(await web.locator('#messages .message').first().evaluate(n=>getComputedStyle(n).fontSize),'34px');
  assert.equal(await web.locator('#prompt').evaluate(n=>getComputedStyle(n).fontSize),'17px');
  await web.click('#resetChatSize');assert.equal(await web.inputValue('#chatSize'),'100');assert.ok(await web.locator('#resetChatSize').isDisabled());
  await web.locator('#chatSize').focus();await web.keyboard.press('Home');
  assert.equal(await web.locator('#messages .message').first().evaluate(n=>getComputedStyle(n).fontSize),'8.5px');
  await web.reload();await web.getByRole('link',{name:'Downloads 폴더',exact:true}).waitFor();
  assert.equal(await web.locator('#chatSize').inputValue(),'50');
  const answerFolder=web.getByRole('link',{name:'Downloads 폴더',exact:true});
  const answerImage=web.getByRole('link',{name:'결과 이미지',exact:true});
  const linkMenu=web.locator('#fileMenu');
  assert.ok(await web.getByRole('link',{name:'외부',exact:true}).evaluate(a=>
   a.dispatchEvent(new MouseEvent('contextmenu',{bubbles:true,cancelable:true}))));
  await answerFolder.click({button:'right'});await linkMenu.waitFor();
  assert.deepEqual(await linkMenu.getByRole('menuitem').allTextContents(),['열기','파일 위치 보기']);
  await web.keyboard.press('Escape');
  assert.ok(await answerFolder.evaluate(a=>document.activeElement===a));
  await answerFolder.click();
  await web.locator('[role=treeitem][aria-selected=true][aria-expanded=true][data-path="'+resultDir+'"]').waitFor();
  await web.click('#toggleFiles');
  await answerImage.locator('strong').click({button:'right'});await linkMenu.waitFor();
  assert.deepEqual(await linkMenu.getByRole('menuitem').allTextContents(),['열기','파일 위치 보기','다운로드']);
  await linkMenu.getByText('파일 위치 보기').click();
  const revealed=web.locator('[role=treeitem][aria-selected=true][data-path="첨부/'+storedName+'"]');
  await revealed.waitFor();assert.ok(await revealed.evaluate(item=>document.activeElement===item));
  assert.ok(await web.locator('#fileDetail').isHidden());await web.click('#toggleFiles');
  await answerImage.press('Shift+F10');
  const [downloaded]=await Promise.all([web.waitForEvent('download'),linkMenu.getByText('다운로드').click()]);
  assert.equal(new URL(downloaded.url()).searchParams.get('id'),versions.versions[0].id);
  assert.deepEqual(await require('node:fs/promises').readFile(await downloaded.path()),imageBytes);
  await answerImage.click({button:'right'});await linkMenu.getByText('열기',{exact:true}).click();
  await web.locator('#filePreview img').waitFor();await web.click('#toggleFiles');
  await answerImage.click();
  await web.locator('#filePreview img').waitFor();
  assert.equal((await web.locator('#filePanel').boundingBox()).width,420);await web.click('#toggleFiles');
  const rejected=await web.evaluate(owner=>['/state/data/workspaces/other/file','../file','//external.invalid','file:///etc/a','%2e%2e/x'].every(path=>answerFilePath(path,owner)===null),space);
  assert.ok(rejected);
  assert.doesNotMatch(await web.locator('#messages').innerText(),/Ubuntu Codex|Android Codex|실행 기록|종료 코드|workspace_write_text/);
  assert.equal(await web.locator('#progress').innerText(),'');
  const stored=(await api('web','read',{chat:first})).turns.find(t=>t.id===scope.id);
  assert.equal(stored.tools[0].type,'workspace_write_text');assert.equal(stored.facts[0].exitCode,0);
  assert.equal(await web.locator('#messages').getByText('부분 응답',{exact:true}).count(),0);
  await phone.reload();await phone.locator('#messages').getByText('휴대폰 확인 완료',{exact:true}).waitFor();
  const phoneLink=phone.getByRole('link',{name:'결과 이미지',exact:true});
  await phoneLink.scrollIntoViewIfNeeded();
  const rect=await phoneLink.boundingBox(),touch=await phone.context().newCDPSession(phone);
  await touch.send('Emulation.setTouchEmulationEnabled',{enabled:true});
  await touch.send('Input.dispatchTouchEvent',{type:'touchStart',touchPoints:[{x:rect.x+rect.width/2,y:rect.y+rect.height/2}]});
  await phone.locator('#fileMenu').waitFor({timeout:3000});
  await touch.send('Input.dispatchTouchEvent',{type:'touchEnd',touchPoints:[]});
  await touch.send('Emulation.setTouchEmulationEnabled',{enabled:false});await touch.detach();
  await phone.locator('#fileMenu').getByText('파일 위치 보기').click();
  await phone.locator('[role=treeitem][aria-selected=true][data-path="첨부/'+storedName+'"]').waitFor();
  await phone.click('#toggleFiles');
  console.log('PASS answer file context menu, keyboard, original download and mobile long press');
  assert.equal(await phone.inputValue('#prompt'),'보존할 초안');
  await createSpace('다른 쓰레드');await phone.waitForTimeout(1600);
  assert.equal(await phone.locator('#chatList [aria-current=true]').getAttribute('data-id'),first);
  const beforeSelection=await currentSpace(web);
  if(await workspaceButton(web,space).getAttribute('aria-expanded')==='false')await workspaceButton(web,space).click();
  assert.equal(await currentSpace(web),beforeSelection);
  await web.locator('.chatList [data-id="'+first+'"]').click();
  await web.waitForFunction(id=>document.querySelector('#chatList [aria-current=true]')?.dataset.id===id,first);
  await web.fill('#prompt','/new');await web.click('#send');
  await web.waitForFunction(id=>document.querySelector('#chatList [aria-current=true]')?.dataset.id!==id,first);
  await web.locator('#chatList [data-id="'+first+'"]').click();
  await web.fill('#prompt','내 폰의 지도에서 서울역 열기');await web.click('#send');
  await phone.locator('#messages').getByText('내 폰의 지도에서 서울역 열기',{exact:true}).waitFor();
  assert.equal((await api('web','read',{chat:first})).turns.at(-1).host,'web');
  const submitted=(await api('web','read',{chat:first})).turns.at(-1);
  const runner=randomUUID(), target={chat:first,id:submitted.id};
  const worker=spawn('python3',['-c',
   'import sys; from store import dispatch,transaction; from phone_tool import request_intent; db,chat,id,runner=sys.argv[1:]\nwith transaction(db) as c: dispatch(c,"web",dict(action="claim",chat=chat,id=id,runner=runner),True)\nprint(request_intent(db,id,runner,{"kind":"start_activity","action":"android.intent.action.VIEW","data":"geo:0,0?q=Seoul"}))',
   keys.db,first,submitted.id,runner],{cwd:__dirname});
  const completed=require('node:events').once(worker,'exit');
  const link=phone.getByRole('link',{name:'요청 내용 확인 및 앱 실행'});
  await link.waitFor();
  assert.equal(await web.locator('#intentReview').isVisible(),false);
  const request=new URL(await link.getAttribute('href'),address).searchParams.get('request');
  const detail=await api('phone','intent_review',{...target,request});
  assert.equal(detail.intent.data,'geo:0,0?q=Seoul');
  await api('phone','intent_allow',{...target,request});
  await api('phone','intent_receipt',{...target,request,outcome:'dispatched'});
  assert.equal((await completed)[0],0);
  const originalSpace=randomUUID(), nativeChat=randomUUID(), session=randomUUID();
  await api('phone','create_workspace',{id:originalSpace,title:'기존 폰 쓰레드',chat:nativeChat});
  await api('phone','register_phone_chat',{space:originalSpace,workspaceTitle:'기존 폰 쓰레드',id:nativeChat,title:'대화 2',session});
  await workspaceButton(web,originalSpace).waitFor();
  await workspaceButton(web,originalSpace).click();
  await web.locator('.chatList [data-id="'+nativeChat+'"]').click();
  await web.waitForFunction(id=>document.querySelector('#chatList [aria-current=true]')?.dataset.id===id,nativeChat);
  await web.click('#addChat');
  await web.waitForFunction(id=>document.querySelector('#chatList [aria-current=true]')?.dataset.id!==id,nativeChat);
  const other=await web.locator('#chatList [aria-current=true]').getAttribute('data-id');
  assert.equal((await api('phone','list')).chats.find(c=>c.id===other).space,originalSpace);
  await phone.click('#toggleNav');await phone.locator('#navigation').waitFor();await phone.click('#navClose');
  await phone.emulateMedia({colorScheme:'dark'});
  assert.equal(await phone.evaluate(()=>document.documentElement.scrollWidth<=innerWidth),true);
  for(const page of [web,phone]){
   assert.equal(await page.locator('#filePanel').isHidden(),true);
   assert.equal(await page.getAttribute('#toggleFiles','aria-expanded'),'false');
  }
  async function openFilePanel(page){
   const open=page.getByRole('button',{name:'파일 열기',exact:true});
   const bounds=await open.boundingBox();
   assert.equal(await open.innerText(),'');const folderPath=await open.locator('svg path').getAttribute('d');
   await open.click();
   await page.click('#fileSearch');
   assert.equal(await page.locator('#fileSearch').evaluate(e=>getComputedStyle(e).outlineStyle),'none');
   const close=page.getByRole('button',{name:'파일 닫기',exact:true});
   assert.equal(await close.innerText(),'');assert.ok(await close.locator('svg path').isVisible());
   assert.equal(await close.locator('svg path').getAttribute('d'),folderPath);
   assert.deepEqual(await close.boundingBox(),bounds);
   assert.equal(await close.getAttribute('aria-expanded'),'true');
   assert.equal(await page.locator('#filePanel').getByRole('heading',{name:'파일',exact:true}).count(),0);
   for(const id of ['reloadFiles','folderCreate','chooseUpload']){
    assert.equal(await page.locator('#'+id).innerText(),'');
    const control=await page.locator('#'+id).boundingBox();
    assert.equal(control.y,bounds.y);
    assert.ok(control.x+control.width<=bounds.x);
   }
   return bounds;
  }
  // Both labels share one hit target even after the panel is resized or switched to a preview.
  const desktopToggle=await openFilePanel(web);
  const splitter=web.getByRole('separator',{name:'파일 패널 너비'});
  const bounds=await splitter.boundingBox(),before=(await web.locator('#filePanel').boundingBox()).width;
  assert.equal(before,300);
  await web.mouse.move(bounds.x+bounds.width/2,bounds.y+60);
  await web.mouse.down();await web.mouse.move(bounds.x-140,bounds.y+60);await web.mouse.up();
  const resized=(await web.locator('#filePanel').boundingBox()).width;
  assert.ok(resized>=before+135);
  await splitter.press('ArrowRight');assert.equal((await web.locator('#filePanel').boundingBox()).width,resized-32);
  assert.deepEqual(await web.locator('#toggleFiles').boundingBox(),desktopToggle);
  await splitter.press('Home');
  const uploadAtMinimum=await web.locator('#chooseUpload').boundingBox();
  assert.equal(uploadAtMinimum.y,desktopToggle.y);
  assert.ok(uploadAtMinimum.x+uploadAtMinimum.width<=desktopToggle.x);
  await splitter.press('End');
  const treeItem=(page,path)=>page.locator('[role=treeitem][data-path="'+path+'"]');
  for(const path of ['reports','reports/2026','notes'])await api('web','file_mkdir',{space:originalSpace,path});
  await web.click('#reloadFiles');
  await treeItem(web,'reports').locator('> .fileEntry').click();
  await treeItem(web,'reports/2026').waitFor();
  await treeItem(web,'notes').locator('> .fileEntry').click();
  await web.evaluate(()=>{
   const target=document.querySelector('[role=treeitem][data-path="notes"] > .fileEntry');
   const file=new File(['nested bytes'],'sample.txt'),transfer=new DataTransfer();
   transfer.items.add(file);
   const folder=(name,children)=>({isDirectory:true,name,createReader(){
    let unread=true;return {readEntries(ok){const result=unread?children:[];unread=false;ok(result);}};
   }});
   const original=DataTransferItem.prototype.webkitGetAsEntry;
   DataTransferItem.prototype.webkitGetAsEntry=()=>folder('drop-folder',[
    folder('empty',[]),folder('deep',[{isFile:true,name:file.name,file:ok=>ok(file)}])
   ]);
   try{
    target.dispatchEvent(new DragEvent('dragover',{bubbles:true,cancelable:true,dataTransfer:transfer}));
    if(!target.classList.contains('dropTarget'))throw Error('missing file-tree drop feedback');
    target.dispatchEvent(new DragEvent('drop',{bubbles:true,cancelable:true,dataTransfer:transfer}));
   }finally{DataTransferItem.prototype.webkitGetAsEntry=original;}
  });
  await web.locator('#fileStatus').getByText('파일 1개 저장 · 새 폴더 3개').waitFor();
  assert.equal((await api('phone','file_info',{space:originalSpace,path:'notes/drop-folder/empty'})).kind,'dir');
  const nested=(await api('phone','file_versions',{space:originalSpace,path:'notes/drop-folder/deep/sample.txt'})).versions[0];
  const bytes=await phone.request.get(address+'file?'+new URLSearchParams({space:originalSpace,id:nested.id}));
  assert.equal(await bytes.text(),'nested bytes');
  // Exercise the folder picker from the toolbar with a deterministic directory handle.
  await web.evaluate(()=>{
   const file=new File(['picked bytes'],'picked.txt');
   window.showDirectoryPicker=async()=>({name:'picked-folder',async *values(){
    yield {name:file.name,kind:'file',getFile:async()=>file};
   }});
  });
  await web.click('#chooseUpload');await web.getByRole('menuitem',{name:'폴더 올리기',exact:true}).click();
  await web.locator('#fileStatus').getByText('파일 1개 저장 · 새 폴더 1개').waitFor();
  assert.equal((await api('phone','file_versions',{space:originalSpace,path:'notes/picked-folder/picked.txt'})).versions.length,1);
  console.log('PASS direct folder drop, nested file bytes and empty directory on paired phone, toolbar folder import');
  const row=path=>treeItem(web,path).locator(':scope > .fileEntry');
  await row('notes/picked-folder').click();
  await row('notes/picked-folder/picked.txt').click({modifiers:['Control']});
  await row('notes/drop-folder').click({modifiers:['Shift']});
  assert.ok(await web.locator('#fileEntries [aria-selected=true]').count()>=2);
  // Reset the range, then select a file and an unrelated directory.
  await row('notes/picked-folder').click();
  await row('notes/picked-folder').click();
  await row('notes/picked-folder').click({modifiers:['Control']});
  await row('notes/picked-folder/picked.txt').click({modifiers:['Control']});
  await row('notes/drop-folder').click({modifiers:['Control']});
  assert.equal(await web.locator('#fileEntries [aria-selected=true]').count(),2);
  await row('notes/drop-folder').dragTo(row('reports'));
  await web.getByText('2개 항목을 이동했습니다.',{exact:true}).waitFor();
  for(const path of ['reports/drop-folder/deep/sample.txt','reports/picked.txt'])
   assert.equal((await api('phone','file_info',{space:originalSpace,path})).kind,'file');
  for(const path of ['notes/drop-folder','notes/picked-folder/picked.txt'])
   assert.equal((await api('phone','file_info',{space:originalSpace,path})).kind,'gone');
  await row('reports/drop-folder').click({modifiers:['Control']});
  await row('reports/picked.txt').dragTo(row('notes'));
  await web.getByText('1개 항목을 이동했습니다.',{exact:true}).waitFor();
  assert.equal((await api('phone','file_info',{space:originalSpace,path:'notes/picked.txt'})).kind,'file');
  await row('notes/picked.txt').scrollIntoViewIfNeeded();
  const sourceBox=await row('notes/picked.txt').boundingBox(),destBox=await row('reports/drop-folder').boundingBox();
  await web.mouse.move(sourceBox.x+20,sourceBox.y+sourceBox.height/2);await web.mouse.down();
  await web.mouse.move(sourceBox.x+30,sourceBox.y+sourceBox.height/2,{steps:4});
  await web.mouse.move(destBox.x+20,destBox.y+destBox.height/2,{steps:12});
  await treeItem(web,'reports/drop-folder/empty').waitFor();
  const nestedBox=await row('reports/drop-folder/empty').boundingBox();
  await web.mouse.move(nestedBox.x+16,nestedBox.y+nestedBox.height/2,{steps:8});await web.mouse.up();
  await web.waitForFunction(()=>document.querySelector('[data-path="reports/drop-folder/empty/picked.txt"]'));
  assert.equal((await api('phone','file_info',{space:originalSpace,path:'reports/drop-folder/empty/picked.txt'})).kind,'file');
  console.log('PASS workspace answer folder/file links, range selection, mixed and single moves, drag-hover expansion');
  assert.equal(await treeItem(web,'reports/2026').isVisible(),true);
  await treeItem(web,'reports/2026').locator('> .fileEntry').click();
  const png=Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAusB9WlKXLsAAAAASUVORK5CYII=','base64');
  await web.locator('#uploadFile').setInputFiles({name:'미리보기.png',mimeType:'image/png',buffer:png});
  await web.locator('#fileStatus').getByText('미리보기.png · v1 저장했습니다.').waitFor();
  const targetPath='reports/2026/미리보기.png',menuTarget=treeItem(web,targetPath);
  await treeItem(web,'reports').locator(':scope > .fileEntry').click({button:'right'});
  assert.equal(await web.getByRole('menuitem',{name:'폴더 첨부'}).count(),0);
  assert.equal(await web.getByRole('menuitem',{name:'폴더 펼치기 / 접기'}).count(),0);
  await web.keyboard.press('Escape');
  await web.locator('.panelBody').dispatchEvent('contextmenu',{bubbles:true,clientX:920,clientY:410});
  assert.deepEqual(await web.getByRole('menuitem').allTextContents(),['새 폴더','여기에 파일 올리기','여기에 폴더 올리기']);
  await web.keyboard.press('Escape');
  await web.fill('#prompt','확인할 파일 ');
  await menuTarget.locator(':scope > .fileEntry').click({button:'right'});
  assert.equal(await web.getByRole('menuitem',{name:'이 버전 첨부'}).count(),0);
  await web.getByRole('menuitem',{name:'대화에 파일 첨부'}).click();
  assert.equal(await web.inputValue('#prompt'),'확인할 파일 ');
  await web.getByRole('button',{name:'미리보기.png 첨부 제거'}).click();
  await web.context().grantPermissions(['clipboard-read','clipboard-write']);
  await menuTarget.focus();await web.keyboard.press('Shift+F10');
  await web.getByRole('menuitem',{name:'상대 경로 복사'}).click();
  assert.equal(await web.evaluate(()=>navigator.clipboard.readText()),targetPath);
  await menuTarget.focus();await web.keyboard.press('Shift+F10');await web.keyboard.press('Escape');
  assert.equal(await web.locator('#fileMenu').isVisible(),false);
  assert.equal(await web.locator('#filePanel').isVisible(),true);
  await menuTarget.locator(':scope > .fileEntry').click({button:'right'});
  web.once('dialog',d=>d.accept('이름 변경.png'));
  await web.getByRole('menuitem',{name:'이름 변경'}).click();
  const renamed=treeItem(web,'reports/2026/이름 변경.png');await renamed.waitFor();
  await renamed.getByRole('button',{name:'이름 변경.png 작업'}).click();
  web.once('dialog',d=>d.accept('미리보기.png'));await web.getByRole('menuitem',{name:'이름 변경'}).click();
  await menuTarget.waitFor();await web.fill('#prompt','');
  console.log('PASS file menu: mouse, keyboard, touch button, path copy, draft insertion and scoped rename');
  await web.locator('.fileEntry').filter({hasText:'미리보기.png'}).click();
  await web.locator('#filePreview img').waitFor();await web.waitForFunction(()=>document.querySelector('#filePreview img')?.naturalWidth===1);
  assert.deepEqual(await web.locator('#toggleFiles').boundingBox(),desktopToggle);
  const revision=await web.inputValue('#fileVersions');
  await web.click('#settings');await web.keyboard.press('Escape');
  assert.ok(await web.locator('#preferences').isHidden());
  assert.ok(await web.locator('#fileDetail').isVisible());
  assert.equal(await web.inputValue('#fileVersions'),revision);
  await web.setViewportSize({width:840,height:740});
  assert.ok(await splitter.isVisible());
  await splitter.press('Home');const narrow=await web.locator('#filePanel').boundingBox();
  await splitter.press('ArrowLeft');const wider=await web.locator('#filePanel').boundingBox();
  assert.equal(wider.width-narrow.width,32);
  await web.setViewportSize({width:1440,height:740});
  await splitter.press('End');
  assert.equal(await web.textContent('#fileName'),'reports/2026/미리보기.png');
  await web.click('#backFiles');
  assert.equal(await treeItem(web,'notes').getAttribute('aria-expanded'),'true');
  assert.equal(await treeItem(web,'reports/2026/미리보기.png').isVisible(),true);
  await treeItem(web,'reports').press('ArrowLeft');
  assert.equal(await treeItem(web,'reports/2026').count(),0);
  assert.equal(await treeItem(web,'notes').isVisible(),true);
  await web.fill('#fileSearch','미리보기');
  await treeItem(web,targetPath).waitFor();
  assert.equal(await web.locator('#fileSearch').evaluate(e=>e.spellcheck),false);
  await treeItem(web,targetPath).locator('> .fileEntry').click();await web.locator('#filePreview img').waitFor();
  await web.reload();
  await web.locator('#settings').waitFor();
  assert.equal(await web.locator('#filePanel').isHidden(),true);
  const boundsAfterReload=await openFilePanel(web);
  await web.mouse.click(boundsAfterReload.x+boundsAfterReload.width/2,boundsAfterReload.y+boundsAfterReload.height/2);
  assert.ok(await web.locator('#filePanel').isHidden());
  await phone.click('#toggleNav');if(await workspaceButton(phone,originalSpace).getAttribute('aria-expanded')==='false')await workspaceButton(phone,originalSpace).click();
  await phone.locator('.chatList [data-id="'+nativeChat+'"]').click();
  assert.equal(await web.locator('#toggleFiles').evaluate(e=>e===document.activeElement),true);
  await openFilePanel(phone);
  assert.equal(await phone.locator('#fileDivider').isVisible(),false);
  await treeItem(phone,'reports').locator('> .fileEntry').click();
  await treeItem(phone,'reports/2026').locator('> .fileEntry').click();
  await phone.locator('.fileEntry').filter({hasText:'미리보기.png'}).click();
  await phone.locator('#filePreview img').waitFor();
  assert.equal(await phone.inputValue('#fileVersions'),revision);
  await phone.click('#attachFile');await phone.getByRole('button',{name:'미리보기.png 첨부 제거'}).click();
  await phone.fill('#prompt','/model');await phone.click('#send');
  assert.equal(await phone.locator('#phoneModelLink').getAttribute('href'),'native-settings?page=model&space='+originalSpace);
  await phone.getByRole('button',{name:'모델 설정 닫기'}).click();
  await web.locator('#attachmentPicker').setInputFiles({name:'sample.csv',mimeType:'text/csv',buffer:Buffer.from('item,count\napple,2')});
  await web.getByRole('button',{name:'sample.csv 첨부 제거'}).waitFor();
  await web.reload();await web.getByRole('button',{name:'sample.csv 첨부 제거'}).waitFor();
  await web.fill('#prompt','표를 확인해 줘');await web.locator('#prompt').press('Enter');
  const posted=web.locator('.request').filter({hasText:'표를 확인해 줘'});
  const chipAbove=posted.getByRole('button',{name:'sample.csv',exact:true});
  await chipAbove.waitFor();assert.equal(await posted.locator('.user').innerText(),'표를 확인해 줘');
  const chipBox=await chipAbove.boundingBox(),bubbleBox=await posted.locator('.user').boundingBox();
  assert.ok(chipBox.y+chipBox.height<=bubbleBox.y);
  assert.ok(Math.abs(chipBox.x+chipBox.width-bubbleBox.x-bubbleBox.width)<1);
  await createSpace('삭제 동기화');
  const removedSpace=await currentSpace(web);
  const firstInSpace=(await api('phone','list')).chats.find(c=>c.space===removedSpace).id;
  const sibling=randomUUID(),queued=randomUUID();
  await api('phone','chat',{id:sibling,space:removedSpace,title:'같은 쓰레드의 대화'});
  await api('web','send',{chat:firstInSpace,id:queued,prompt:'삭제 차단 확인'});
  const deleteCurrent=async accept=>{
   await web.locator('#chatList [aria-current=true]').click({button:'right'});
   web.once('dialog',dialog=>accept?dialog.accept():dialog.dismiss());
   await web.getByRole('menuitem',{name:'대화 삭제',exact:true}).click();
  };
  await deleteCurrent(false);
  assert.equal((await api('phone','list')).chats.filter(c=>c.space===removedSpace).length,2);
  await deleteCurrent(true);
  await web.locator('#status').getByText('진행 상태를 먼저 확인해 주세요').waitFor();
  await api('web','cancel',{chat:firstInSpace,id:queued});
  await deleteCurrent(true);
  await web.locator('#undoDelete').waitFor();await web.click('#undoDelete');
  await web.waitForFunction(id=>document.querySelector('#chatList [aria-current=true]')?.dataset.id===id,firstInSpace);
  assert.ok((await api('phone','list')).chats.some(c=>c.id===firstInSpace));
  await deleteCurrent(true);await web.locator('#undoDelete').waitFor();
  assert.deepEqual((await api('phone','list')).chats.filter(c=>c.space===removedSpace).map(c=>c.id),[sibling]);
  await web.waitForFunction(id=>document.querySelector('#chatList [aria-current=true]')?.dataset.id===id,sibling);
  const erase=web.locator('#chatList [data-id="'+sibling+'"]');
  await erase.click({button:'right'});await web.getByRole('menuitem',{name:'대화 삭제'}).press('Escape');
  await erase.press('Shift+F10');web.once('dialog',dialog=>dialog.accept());
  await web.getByRole('menuitem',{name:'대화 삭제'}).click();
  await web.getByText('대화가 없습니다',{exact:true}).waitFor();
  await web.reload();
  await workspaceButton(web,removedSpace).waitFor();
  await workspaceButton(web,removedSpace).click();
  await web.getByText('대화가 없습니다',{exact:true}).waitFor();
  assert.equal(await currentSpace(web),removedSpace);
  console.log('PASS current chat delete cancelled, busy, retried, siblings retained and last chat removed from both catalogs');
  const survivors=(await api('web','list')).spaces.filter(s=>s.id!==removedSpace).map(s=>s.id);
  await api('phone','remove_space',{space:removedSpace});
  await web.waitForFunction(ids=>{
   const selected=document.querySelector('.spaceRow[aria-current=true]'), options=Array.from(document.querySelectorAll('.spaceRow'),b=>b.dataset.space);
   return JSON.stringify(options)===JSON.stringify(ids)&&ids.includes(selected?.dataset.space)
    &&document.querySelector('#workspaceName').textContent===selected.querySelector('span').textContent;
  },survivors,{timeout:10000});
  assert.deepEqual((await api('phone','list')).spaces.map(s=>s.id),survivors);
  console.log('PASS native phone workspace removal reaches open web selector and switches active workspace without reload');
  await createSpace('웹에서 삭제할 쓰레드');
  await web.getByRole('button',{name:'웹에서 삭제할 쓰레드',exact:true}).click({button:'right'});
  web.once('dialog',dialog=>dialog.accept());
  await web.getByRole('menuitem',{name:'작업 공간 삭제'}).click();
  await web.waitForFunction(ids=>JSON.stringify(Array.from(document.querySelectorAll('.spaceRow'),b=>b.dataset.space))===JSON.stringify(ids),survivors);
  assert.deepEqual((await api('phone','list')).spaces.map(s=>s.id),survivors);
  console.log('PASS web workspace removal reaches paired phone catalog');
  await createSpace('화면 QA');
  await web.setViewportSize({width:375,height:700});
  await web.fill('#prompt','복구 후에도 남을 초안');
  await web.route('**/shared/api',route=>route.fulfill({status:503,contentType:'text/plain',body:'no available server'}),{times:1});
  await web.evaluate(()=>refresh());await web.getByText('서버에 연결할 수 없어요. 잠시 후 다시 시도해 주세요.',{exact:true}).waitFor();
  const toastBox=await web.locator('#status').boundingBox(),clipBox=await web.locator('#addAttachment').boundingBox();
  assert.ok(toastBox.y+toastBox.height<clipBox.y);
  await web.waitForFunction(()=>document.querySelector('#status').textContent==='');
  assert.equal(await web.inputValue('#prompt'),'복구 후에도 남을 초안');
  async function holdAction(action){
   let release,complete;
   const gate=new Promise(resolve=>release=resolve),handled=new Promise(resolve=>complete=resolve);
   const handler=async route=>{
    if(route.request().postDataJSON().action!==action)return route.continue();
    await gate;await route.continue();complete();
   };
   await web.route('**/shared/api',handler);
   return async()=>{release();await handled;await web.unroute('**/shared/api',handler);};
  }
  await web.click('#toggleNav');await web.click('#settings');
  const modelsReady=await holdAction('web_models');await web.click('#chooseModel');
  await web.getByText('모델 목록을 읽는 중…').waitFor();await modelsReady();
  await web.locator('#saveModel').waitFor();await web.click('#modelBack');await web.getByRole('button',{name:'설정 닫기'}).click();
  await web.click('#navClose');
  const workspace=await currentSpace(web);
  const sample=await web.request.post(address+'upload?'+new URLSearchParams({space:workspace,path:'도구 모음.hwp'}),{headers:{Origin:keys.origin,'Content-Type':'application/octet-stream'},data:Buffer.from('layout fixture')});
  assert.equal(sample.status(),200);
  const treeReady=await holdAction('files');await web.click('#toggleFiles');await web.getByText('파일 목록을 읽는 중…').waitFor();await treeReady();
  await web.route('**/shared/preview?**',route=>route.fulfill({json:{kind:'page',pages:2,image:imageBytes.toString('base64')}}));
  await web.locator('[data-path="도구 모음.hwp"] > .fileEntry').click();
  await web.locator('#zoomPage').waitFor();
  assert.equal((await web.locator('#nextPage').boundingBox()).y,(await web.locator('#zoomPage').boundingBox()).y);
  await web.click('#nextPage');await web.getByText('2 / 2',{exact:true}).waitFor();
  await web.click('#zoomPage');assert.ok(await web.locator('#filePreview img.zoom').isVisible());
  const previewRect=await web.locator('#filePreview').boundingBox(),panelRect=await web.locator('#filePanel').boundingBox();
  assert.ok(panelRect.y+panelRect.height-previewRect.y-previewRect.height<40);
  await web.click('#toggleFiles');await web.unroute('**/shared/preview?**');
  await web.setViewportSize({width:970,height:740});
  console.log('PASS 503 recovery with draft, loading indicators, paged preview toolbar and available height');
  await web.click('#settings');await web.click('#logout');
  await web.getByRole('link',{name:'GitHub로 로그인'}).waitFor();
  assert.equal((await api('phone','list')).role,'phone');
  assert.equal((await web.request.post(address+'api',{headers:{Origin:keys.origin},data:{action:'list'}})).status(),401);
  console.log('PASS paired UI, origin-based execution, streamed snapshot, reload, draft, focus, /new, conversation selection and Ubuntu default.');
 }finally{await browser?.close();fixture.kill();}
})().catch(e=>{console.error(e);process.exitCode=1;});
