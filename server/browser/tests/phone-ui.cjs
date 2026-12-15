'use strict';
const assert=require('node:assert/strict');

module.exports=async function phoneUI(browser,base,keys){
 const context=await browser.newContext({viewport:{width:375,height:812},isMobile:true,hasTouch:true});
 try{
  await context.addCookies([{url:base,name:'shared',value:keys.phone}]);
  const phone=await context.newPage();
  await phone.goto(base+'?client=android84&sharedKeys=1&chat='+keys.other);
  await phone.waitForFunction(()=>document.querySelector('#app').hidden===false);
  // Same MessagePort protocol used by Android WebView. The device model catalog is a fixture.
  await phone.evaluate(()=>{
   const {port1,port2}=new MessageChannel();
   const selection={model:'device',effort:'low'};
   port1.onmessage=({data})=>{
    const {id,action,fields}=JSON.parse(data);let result={};
    if(action==='phone_account')result={connected:true};
    else if(action==='phone_model_selection')result={selection};
    else if(action==='phone_models')result={selection,models:[{id:'device',name:'휴대폰 모델',efforts:['low','high']}]};
    else if(action==='save_phone_model')result={selection:Object.assign(selection,{model:fields.model,effort:fields.effort})};
    else if(action==='pick_folder')result={path:'/shared/android-folder/test',name:'휴대폰.zip'};
    else if(action==='device_info')result={version:'0.41.0',sdk:35,runtime:'fixture',running:true,notifications:true,battery:false};
    else if(action==='credential_list')result={credentials:[]};
    else if(action==='credential_legacy_status')result={count:0};
    else throw Error(action);
    port1.postMessage(JSON.stringify({id,result}));
   };
   window.postMessage('android-agent-settings',location.origin,[port2]);
  });
  assert.ok(await phone.locator('#toggleBrowser').isHidden());
  await phone.click('#toggleNav');await phone.click('#settings');
  await phone.waitForFunction(()=>document.querySelector('#accountState').textContent==='연결됨');
  assert.ok(await phone.locator('#unpairDevice').isHidden());
  await phone.locator('#phoneSetup > summary').click();
  assert.ok(await phone.locator('#unpairDevice').isVisible());assert.ok(await phone.locator('#issuePhone').isHidden());
  await phone.locator('#deviceAbout > summary').click();
  await phone.getByText('Android Agent 0.41.0 · Android API 35 · FreeHand fixture').waitFor();
  await phone.locator('#deviceAbout > summary').click();
  await phone.locator('#credentialSetup > summary').click();
  await phone.getByText('등록된 공유 API 키가 없습니다.').waitFor();
  await phone.click('#chooseModel');await phone.selectOption('#modelEffort','high');
  await phone.click('#saveModel');
  await phone.waitForFunction(()=>document.querySelector('#selectedModel').textContent.includes('high'));
  assert.ok(await phone.locator('#credentialSetup[open]').isVisible());
  assert.ok(await phone.evaluate(()=>window.backFromSharedUI()));
  assert.ok(await phone.evaluate(()=>window.backFromSharedUI()));
  await phone.click('#toggleFiles');await phone.locator('#fileSearch').waitFor();
  await phone.locator('#fileList').getByText('sample.webm',{exact:true}).click();
  const video=phone.locator('#filePreview video');await video.waitFor();
  await video.evaluate(async v=>{v.muted=true;await v.play();v.pause();});
  assert.ok(await phone.evaluate(()=>window.backFromSharedUI()));
  assert.ok(await phone.evaluate(()=>window.backFromSharedUI()));
  await phone.click('#toggleNav');await phone.click('#addSpace');await phone.fill('#spaceName','새 폰 작업 공간');await phone.click('#spaceForm .primary');
  await phone.waitForFunction(()=>document.querySelector('#workspaceName').textContent==='새 폰 작업 공간');
  const zip=await phone.evaluate(()=>Array.from(fflate.zipSync({'휴대폰/':new Uint8Array(),'휴대폰/memo.txt':new TextEncoder().encode('메모')})));
  await phone.route('**/android-folder/test',route=>route.fulfill({contentType:'application/zip',body:Buffer.from(zip)}));
  await phone.click('#addFolder');await phone.locator('#attachmentDraft button').waitFor();
  await phone.fill('#prompt','폰 실행 확인');await phone.click('#send');
  const sent=phone.locator('#messages .request').last();await sent.waitFor();
  const chat=new URL(phone.url()).searchParams.get('chat');assert.ok(chat);
  const response=await context.request.post(base+'api',{headers:{Origin:new URL(base).origin},data:{action:'read',chat}});
  const row=(await response.json()).turns.at(-1);assert.equal(row.host,'phone');assert.equal(row.origin,'phone');
  await phone.goto(base+'?client=android84');
  await phone.locator('#messages .request').first().waitFor();assert.equal(new URL(phone.url()).searchParams.get('chat'),chat);
  await context.clearCookies();await phone.reload();await phone.getByRole('link',{name:'휴대폰 다시 연결'}).waitFor();
  console.log('PASS paired phone shared UI, model and credential forms, Android back, file panel, phone-host submission, restored selection and revoked pairing');
 }finally{await context.close();}
};
