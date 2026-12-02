// Exercise real tab activation without Playwright's always-focused page emulation.
const {mkdtempSync,readFileSync} = require('node:fs');
const {spawn} = require('node:child_process');
const {once} = require('node:events');
const assert = require('node:assert/strict');
const {setTimeout: delay} = require('node:timers/promises');

async function until(read) {
 for(let i=0;i<100;i++){const value=await read();if(value)return value;await delay(75);}
 throw Error('Timed out waiting for Chromium tab state');
}
module.exports = async function tabReturn(executable,base,keys) {
 const dir=mkdtempSync('/tmp/browser-tab-return-');
 const proc=spawn(executable,['--no-sandbox','--no-first-run','--disable-dev-shm-usage',
  '--remote-debugging-address=127.0.0.1','--remote-debugging-port=0','--user-data-dir='+dir,'about:blank'],
  {stdio:'ignore'});
 let socket;
 try {
  const port=await until(()=>{try{return readFileSync(dir+'/DevToolsActivePort','utf8').split('\n')[0];}catch{return null;}});
  const info=await (await fetch('http://127.0.0.1:'+port+'/json/version')).json();
  socket=new WebSocket(info.webSocketDebuggerUrl);await once(socket,'open');
  const pending=new Map();let seq=0;
  socket.addEventListener('message',event=>{
   const r=JSON.parse(event.data),cb=pending.get(r.id);if(!cb)return;
   pending.delete(r.id);if(r.error)cb.reject(Error(r.error.message));else cb.resolve(r.result);
  });
  const send=(method,params={},sessionId)=>new Promise((resolve,reject)=>{
   const id=++seq;pending.set(id,{resolve,reject});socket.send(JSON.stringify({id,method,params,sessionId}));
  });
  const {targetInfos}=await send('Target.getTargets');
  const first=targetInfos.find(t=>t.type==='page').targetId;
  const {sessionId}=await send('Target.attachToTarget',{targetId:first,flatten:true});
  const evaluate=async expression=>(await send('Runtime.evaluate',{expression,returnByValue:true},sessionId)).result.value;
  await send('Network.setCookie',{name:'web_session',value:keys.owner,url:base},sessionId);
  await send('Page.navigate',{url:base+'?chat='+keys.chat},sessionId);
  await until(()=>evaluate("document.querySelector('#toggleBrowser:not([hidden]):not(:disabled)')!==null"));
  await evaluate("document.querySelector('#toggleBrowser').click()");
  const currentTab="document.querySelector('#browserTabs [aria-selected=true]')?.dataset.id";
  await until(()=>evaluate("document.querySelector('#browserFrame')?.naturalWidth>0"));
  const selected=await evaluate(currentTab);
  const {targetId}=await send('Target.createTarget',{url:'about:blank',newWindow:false});
  await send('Target.activateTarget',{targetId});
  await until(()=>evaluate('document.hidden'));
  assert.equal(await evaluate("document.querySelector('#browserPanel').hidden"),false);
  await send('Target.activateTarget',{targetId:first});
  await until(()=>evaluate('!document.hidden'));
  await until(()=>evaluate("!document.querySelector('#browserPanel').hidden && !document.querySelector('#browserFrame').hidden && document.querySelector('#browserReconnect').hidden"));
  assert.equal(await evaluate(currentTab),selected);
  await evaluate("document.querySelector('#toggleBrowser').click()");
  console.log('PASS: native Chromium tabs emitted hidden/visible and retained the same open panel and tab');
 } finally {socket?.close();proc.kill();}
};
