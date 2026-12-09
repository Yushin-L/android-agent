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
   const channel=new MessageChannel();let rows=[];
   channel.port1.onmessage=({data})=>{
    const {action,fields}=JSON.parse(data);
    if(action==='create'){rows=[{name:fields.name,origin:fields.origin,header:fields.header,bearer:fields.bearer,updatedAt:'first'}];}
    if(action==='replace'){if(fields.revision!=='first')throw Error('revision');rows[0].updatedAt='second';}
    if(action==='delete'){if(fields.revision!=='second')throw Error('revision');rows=[];}
    channel.port1.postMessage(JSON.stringify({rows,message:'기기에 저장됨'}));
   };window.postMessage('credentials','*',[channel.port2]);
  });
  await p.getByRole('button',{name:'+ 인증정보 추가'}).click();
  await p.getByLabel('참조 이름').fill('sample');await p.getByLabel('허용할 HTTPS 서버').fill('https://example.test');
  await p.getByLabel('새 토큰').fill('temporary-fixture-value');await p.getByRole('button',{name:'저장',exact:true}).click();
  await p.locator('#rows summary').click();await p.getByRole('button',{name:'토큰 교체'}).click();
  assert.equal(await p.getByLabel('새 토큰').inputValue(),'');
  await p.getByLabel('새 토큰').fill('replacement-fixture-value');await p.getByRole('button',{name:'저장',exact:true}).click();
  await p.locator('#rows summary').click();p.once('dialog',d=>d.accept());await p.getByRole('button',{name:'삭제'}).click();
  await p.locator('#rows .row').waitFor({state:'detached'});
  console.log('PASS packaged pairing and device-only credential forms on 337px viewport');
 }finally{await browser.close();}
})().catch(e=>{console.error(e);process.exitCode=1;});
