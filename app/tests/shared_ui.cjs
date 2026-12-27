'use strict';
const assert=require('node:assert/strict');
const {chromium}=require('playwright');
const {readFileSync}=require('node:fs');
const path=require('node:path');
const documentFor=name=>readFileSync(path.join(__dirname,'../assets/shared-ui',name+'.html'),'utf8');
(async()=>{
 const browser=await chromium.launch();
 try{
  const p=await browser.newPage({viewport:{width:337,height:720}});
  await p.setContent(documentFor('pair'));
  await p.evaluate(()=>{
   const channel=new MessageChannel();channel.port1.onmessage=({data})=>{
    window.pairMessage=JSON.parse(data);channel.port1.postMessage('코드를 확인하세요.');
   };window.postMessage('pair-phone','*',[channel.port2]);
  });
  await p.locator('#code').fill('012345');await p.getByRole('button',{name:'연결'}).click();
  await p.getByText('코드를 확인하세요.').waitFor();
  assert.deepEqual(await p.evaluate(()=>window.pairMessage),{origin:'https://168.107.63.17',code:'012345'});
  await p.goto('about:blank');await p.setContent(documentFor('device'));await p.evaluate(()=>{
   const channel=new MessageChannel();let rows=[{name:'sample',origin:'https://example.test',updatedAt:'first'}];
   channel.port1.onmessage=({data})=>{
    const {action,fields}=JSON.parse(data);
    if(action==='transfer'){window.transferred=fields;rows=[];}
    channel.port1.postMessage(JSON.stringify({rows,destination:'https://shared.test'}));
   };window.postMessage('migrate','*',[channel.port2]);
  });
  assert.equal(await p.locator('#migrate input[type=password]').count(),0);
  await p.locator('#rows summary').click();
  p.once('dialog',d=>d.dismiss());await p.getByRole('button',{name:'이전'}).click();
  assert.equal(await p.evaluate(()=>window.transferred),undefined);
  await p.locator('#rows summary').click();
  p.once('dialog',d=>d.accept());await p.getByRole('button',{name:'이전'}).click();
  await p.locator('#rows .row').waitFor({state:'detached'});
  assert.deepEqual(await p.evaluate(()=>window.transferred),{name:'sample',revision:'first'});
  console.log('PASS pairing and migration consent on 337px viewport');
  for(const [initial,colorScheme,width] of [['automatic','light',360],['manual','dark',320]]){
   const page=await browser.newPage({viewport:{width,height:660},colorScheme});
   await page.setContent(documentFor('device'));
   await page.evaluate(mode=>{
    const channel=new MessageChannel();
    channel.port1.onmessage=({data})=>{
     const {action,fields}=JSON.parse(data);
     if(action==='set'&&!window.rejectNext)mode=fields.mode;
     channel.port1.postMessage(JSON.stringify(window.rejectNext?{error:'저장 실패'}:{mode,scopes:[]}));
    };
    window.postMessage('permissions','*',[channel.port2]);
   },initial);
   const toggle=page.getByRole('switch',{name:'명령 실행 전 확인'});
   await page.waitForSelector('#confirmCommands:enabled');
   assert.equal(await toggle.isChecked(),initial==='manual');
   assert(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth));
   await toggle.click();
   await page.waitForSelector('#confirmCommands:enabled');
   assert.equal(await toggle.isChecked(),initial!=='manual');
   await page.evaluate(()=>window.rejectNext=true);
   await toggle.click();
   await page.getByText('저장 실패').waitFor();
   assert.equal(await toggle.isChecked(),initial!=='manual');
   await page.close();
  }
  console.log('PASS workspace confirmation toggle, persistence response and save failure');
 }finally{await browser.close();}
})().catch(e=>{console.error(e);process.exitCode=1;});
