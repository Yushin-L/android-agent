// Test in a private network namespace with the real gateway and an empty X desktop.
'use strict';
const {chromium}=require('playwright');
const assert=require('node:assert/strict');
const {spawn}=require('node:child_process');
const {createInterface}=require('node:readline');
const {once}=require('node:events');
const path=require('node:path');
async function main(){
 const app=path.resolve(__dirname,'../../shared');
 const fixture=spawn('python3',[path.join(__dirname,'app_fixture.py')],{env:{...process.env,PYTHONPATH:app},stdio:['ignore','pipe','inherit']});
 let browser;
 try{
  const [line]=await once(createInterface({input:fixture.stdout}),'line');
  const {owner,phone}=JSON.parse(line);
  const origin='http://127.0.0.1:8090',base=origin+'/shared/manual-chrome/';
  browser=await chromium.launch();
  const page=await browser.newPage(),request=page.request;
  assert.equal((await request.get(base,{maxRedirects:0})).status(),302);
  assert.equal((await request.get(base+'vnc.html')).status(),401);
  assert.equal((await request.get(base+'socket',{headers:{Origin:origin}})).status(),401);
  assert.equal((await request.get(base+'vnc.html',{headers:{Authorization:'Bearer '+phone}})).status(),401);
  await page.context().addCookies([{url:origin,name:'web_session',value:owner}]);
  assert.equal((await request.get(base+'socket',{headers:{Origin:'https://untrusted.invalid'}})).status(),403);
  const errors=[];
  page.on('pageerror',e=>errors.push(e.message));
  const connected=page.waitForEvent('websocket');
  await page.goto(base);
  const ws=await connected;
  await page.waitForSelector('html.noVNC_connected canvas');
  await page.locator('canvas').click({position:{x:60,y:70}});
  await page.keyboard.press('q');
  assert.deepEqual(errors,[]);
  const closed=ws.waitForEvent('close',{timeout:10000});
  assert.equal((await request.post('http://127.0.0.1:8781/shared/api',{headers:{Origin:'http://127.0.0.1:8781'},data:{action:'logout'}})).status(),200);
  await closed;
  assert.equal((await request.get(base+'vnc.html')).status(),401);
  console.log('PASS: anonymous/phone/origin checks, signed noVNC canvas and input, logout disconnect');
 }finally{fixture.kill();await browser?.close();}
}
main().catch(e=>{console.error(e);process.exitCode=1;});
